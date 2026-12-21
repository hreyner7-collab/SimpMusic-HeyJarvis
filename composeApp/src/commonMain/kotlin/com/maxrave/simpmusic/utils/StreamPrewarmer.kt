package com.maxrave.simpmusic.utils

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.extension.isBefore
import com.maxrave.domain.extension.now
import com.maxrave.domain.extension.plusSeconds
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.domain.utils.getPlaybackBlocklist
import com.maxrave.domain.utils.isLive
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.expect.platformSynchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.getKoin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val TAG = "StreamPrewarmer"

/**
 * Speculatively resolves stream URLs for the top track(s) of a screen the user just opened
 * (Playlist, Album, Local Playlist, or Search results) into [StreamRepository]'s in-memory URL
 * cache so tapping Play starts near-instantly.
 *
 * Bounded by concurrency ([maxConcurrent]), per-track cooldown ([cooldown]), and cancellation:
 *  - Skips live streams, blank IDs, blocked tracks, and tracks already downloaded offline.
 *  - Shares [StreamRepository]'s single-flight map so tapping Play mid-prewarm joins the in-flight
 *    request rather than issuing a duplicate network call.
 */
class StreamPrewarmer(
    private val streamRepository: StreamRepository,
    private val dataStoreManager: DataStoreManager,
    private val songRepository: SongRepository? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxConcurrent: Int = 3,
    private val cooldown: Duration = 120.seconds,
    private val resolveTimeoutMs: Long = 12_000L,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
    private val vipSemaphore = Semaphore(2)
    private val lock = Any()
    private val recentMarks = LinkedHashMap<String, TimeMark>(64)
    private val activeJobs = LinkedHashMap<String, Job>(16)
    private var consecutiveFailures: Int = 0
    private var backoffStartMark: TimeMark? = null
    private var backoffDuration: Duration = Duration.ZERO

    /**
     * Cancels speculative background prewarms for OTHER tracks the instant the user taps a song so
     * Track #0 gets 100% VIP network bandwidth and CPU, while keeping any in-flight resolution for
     * [targetVideoId] alive so single-flight deduplication piggybacks on its head start.
     */
    fun onUserPlaybackRequested(targetVideoId: String?) {
        val toCancel =
            platformSynchronized(lock) {
                val others = activeJobs.entries.filter { it.key != targetVideoId }
                for ((vid, _) in others) {
                    activeJobs.remove(vid)
                    recentMarks.remove(vid)
                }
                others.map { it.value }
            }
        toCancel.forEach { it.cancel() }
    }

    /**
     * Triggered on pointer-down (~60-150ms before tap release) or 30ms desktop hover dwell so
     * stream extraction starts before the click callback even fires.
     *
     * Bypasses the background screen-prewarm [semaphore] (using [vipSemaphore]) so a hovered or
     * pressed song NEVER stalls behind lower-priority list prewarms. When [cancelOthers] is true
     * (finger/mouse press-down), competing background prewarms are cancelled immediately.
     */
    fun prewarmImmediate(
        videoId: String,
        cancelOthers: Boolean = false,
    ): List<Job> {
        if (videoId.isBlank()) return emptyList()
        if (cancelOthers) {
            onUserPlaybackRequested(videoId)
        }
        if (!claimSlot(videoId)) return emptyList()
        val job = launchPrewarmJob(videoId = videoId, track = null, gate = vipSemaphore, respectBackoff = false)
        return listOf(job)
    }

    fun prewarmTracks(
        tracks: List<Track>,
        maxTracks: Int = 2,
    ): List<Job> {
        if (tracks.isEmpty()) return emptyList()
        com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(tracks)
        if (maxTracks <= 0) return emptyList()
        if (isInFailureBackoff()) return emptyList()
        val candidates =
            tracks
                .asSequence()
                .filter { it.videoId.isNotBlank() && !it.isLive }
                .distinctBy { it.videoId }
                .take(maxTracks)
                .toList()
        return prewarmVideoIds(candidates.map { it.videoId }, candidates, maxTracks = maxTracks)
    }

    fun prewarmVideoIds(
        videoIds: List<String>,
        tracksForBlocklist: List<Track> = emptyList(),
        maxTracks: Int = 2,
    ): List<Job> {
        if (videoIds.isEmpty() || maxTracks <= 0) return emptyList()
        if (isInFailureBackoff()) return emptyList()
        val byId = tracksForBlocklist.associateBy { it.videoId }
        val selected =
            videoIds
                .asSequence()
                .filter { it.isNotBlank() }
                .distinct()
                .take(maxTracks)
                .filter { claimSlot(it) }
                .toList()
        if (selected.isEmpty()) return emptyList()

        return selected.map { videoId ->
            launchPrewarmJob(videoId = videoId, track = byId[videoId], gate = semaphore, respectBackoff = true)
        }
    }

    private fun launchPrewarmJob(
        videoId: String,
        track: Track?,
        gate: Semaphore,
        respectBackoff: Boolean,
    ): Job {
        val job =
            scope.launch {
                gate.withPermit {
                    if (respectBackoff && isInFailureBackoff()) return@withPermit
                    try {
                        val blocklist = runCatching { dataStoreManager.getPlaybackBlocklist() }.getOrNull()
                        if (blocklist != null && track != null && blocklist.isTrackBlocked(track)) {
                            return@withPermit
                        }
                        val localSong =
                            songRepository?.let { repo ->
                                runCatching { repo.getSongById(videoId).firstOrNull() }.getOrNull()
                            }
                        if (localSong?.downloadState == DownloadState.STATE_DOWNLOADED) {
                            return@withPermit
                        }
                        if (localSong?.isLive == true) {
                            return@withPermit
                        }
                        val cachedFormat =
                            runCatching { streamRepository.getNewFormat(videoId).firstOrNull() }.getOrNull()
                        if (cachedFormat != null &&
                            !cachedFormat.audioUrl.isNullOrBlank() &&
                            !cachedFormat.expiredTime.isBefore(now().plusSeconds(120))
                        ) {
                            return@withPermit
                        }
                        val resolvedUrl =
                            withTimeoutOrNull(resolveTimeoutMs) {
                                streamRepository
                                    .getStream(
                                        dataStoreManager = dataStoreManager,
                                        videoId = videoId,
                                        isDownloading = false,
                                        isVideo = false,
                                    ).lastOrNull()
                            }
                        if (!resolvedUrl.isNullOrBlank()) {
                            recordSuccess()
                        } else if (respectBackoff) {
                            recordFailure(videoId)
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        if (respectBackoff) recordFailure(videoId)
                        Logger.d(TAG, "Prewarm skipped for $videoId: ${e.message}")
                    }
                }
            }
        platformSynchronized(lock) {
            activeJobs[videoId] = job
        }
        job.invokeOnCompletion {
            platformSynchronized(lock) {
                if (activeJobs[videoId] === job) {
                    activeJobs.remove(videoId)
                }
            }
        }
        return job
    }

    internal fun clearCooldowns() {
        platformSynchronized(lock) {
            recentMarks.clear()
            consecutiveFailures = 0
            backoffStartMark = null
            backoffDuration = Duration.ZERO
        }
    }

    private fun isInFailureBackoff(): Boolean =
        platformSynchronized(lock) {
            val start = backoffStartMark ?: return@platformSynchronized false
            if (start.elapsedNow() < backoffDuration) {
                true
            } else {
                backoffStartMark = null
                backoffDuration = Duration.ZERO
                false
            }
        }

    private fun recordSuccess() {
        platformSynchronized(lock) {
            consecutiveFailures = 0
            backoffStartMark = null
            backoffDuration = Duration.ZERO
        }
    }

    private fun recordFailure(videoId: String) {
        val pausedSec =
            platformSynchronized(lock) {
                consecutiveFailures++
                if (consecutiveFailures >= FAILURE_BACKOFF_THRESHOLD) {
                    val shift = (consecutiveFailures - FAILURE_BACKOFF_THRESHOLD).coerceAtMost(3)
                    val seconds = 30L shl shift
                    backoffStartMark = timeSource.markNow()
                    backoffDuration = seconds.seconds
                    seconds
                } else {
                    0L
                }
            }
        if (pausedSec > 0L) {
            Logger.w(TAG, "Prewarm failed for $videoId ($consecutiveFailures consecutive); pausing prewarm for ${pausedSec}s")
        }
    }

    private companion object {
        const val FAILURE_BACKOFF_THRESHOLD = 2
    }

    private fun claimSlot(videoId: String): Boolean =
        platformSynchronized(lock) {
            val prev = recentMarks[videoId]
            if (prev != null && prev.elapsedNow() < cooldown) {
                return@platformSynchronized false
            }
            if (recentMarks.size >= 160) {
                val oldest = recentMarks.keys.firstOrNull()
                if (oldest != null) recentMarks.remove(oldest)
            }
            recentMarks[videoId] = timeSource.markNow()
            true
        }
}

/**
 * Speculatively starts resolving a song's stream URL on finger/mouse press-down (`PointerEventType.Press`,
 * ~60-150ms before click release) and after a 75ms desktop mouse hover dwell (`PointerEventType.Enter`),
 * without consuming any pointer events or interfering with clicks, drags, or swipes.
 */
@Composable
fun Modifier.prewarmTrackOnInteract(
    videoId: String?,
    isLive: Boolean = false,
): Modifier {
    if (videoId.isNullOrBlank() || isLive) return this
    val prewarmer =
        org.koin.mp.KoinPlatformTools
            .defaultContext()
            .getOrNull()
            ?.getOrNull<StreamPrewarmer>() ?: return this
    val scope = rememberCoroutineScope()
    return this.pointerInput(videoId) {
        var hoverJob: Job? = null
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                when (event.type) {
                    PointerEventType.Press -> {
                        hoverJob?.cancel()
                        hoverJob = null
                        prewarmer.prewarmImmediate(videoId, cancelOthers = true)
                    }

                    PointerEventType.Enter -> {
                        hoverJob?.cancel()
                        hoverJob =
                            scope.launch {
                                delay(30L)
                                prewarmer.prewarmImmediate(videoId, cancelOthers = false)
                            }
                    }

                    PointerEventType.Exit -> {
                        hoverJob?.cancel()
                        hoverJob = null
                    }
                }
            }
        }
    }
}
