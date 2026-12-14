package com.maxrave.simpmusic

import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.simpmusic.expect.ui.isLyricsBlurSupported
import com.maxrave.simpmusic.utils.PerformanceRuntime
import com.maxrave.simpmusic.utils.detectHardwareProfile
import com.maxrave.simpmusic.viewModel.AlbumViewModel
import com.maxrave.simpmusic.viewModel.AnalyticsViewModel
import com.maxrave.simpmusic.viewModel.ArtistViewModel
import com.maxrave.simpmusic.viewModel.AutoEqViewModel
import com.maxrave.simpmusic.viewModel.BrowseViewModel
import com.maxrave.simpmusic.viewModel.CommentsViewModel
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.maxrave.simpmusic.viewModel.LibraryDynamicPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LibraryViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherSettingsViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherViewModel
import com.maxrave.simpmusic.viewModel.LocalPlaylistViewModel
import com.maxrave.simpmusic.viewModel.MoodViewModel
import com.maxrave.simpmusic.viewModel.MoreAlbumsViewModel
import com.maxrave.simpmusic.viewModel.NotificationViewModel
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetViewModel
import com.maxrave.simpmusic.viewModel.PlaylistViewModel
import com.maxrave.simpmusic.viewModel.PodcastViewModel
import com.maxrave.simpmusic.viewModel.SearchViewModel
import com.maxrave.simpmusic.viewModel.SettingsViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.TasteViewModel
import com.maxrave.simpmusic.viewModel.WrappedViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatform
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.pause
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import kotlin.time.TimeSource

/**
 * Automated Simulator verification harness. Only activates when launched with `--sim-audit`
 * from CI/xcrun simctl; never runs for normal users on physical iPhones.
 */
internal fun maybeRunSimulatorSelfAudit() {
    val args = NSProcessInfo.processInfo.arguments
    val enabled = args.any { it.toString() == "--sim-audit" }
    if (!enabled) return

    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        delay(1_500L)
        val failures = mutableListOf<String>()
        val clock = TimeSource.Monotonic
        println("SIM_AUDIT: === STARTING AUTOMATED iOS AUDIT ===")

        // 1. Hardware & performance profile check
        val hw = detectHardwareProfile()
        val perf = PerformanceRuntime.current
        println(
            "SIM_AUDIT: [HARDWARE] ram=${hw.totalRamMb}MB cores=${hw.cpuCores} " +
                "lowEnd=${hw.isLowEndHardware} blur=${perf.enableBlur} " +
                "lyricsBlur=${isLyricsBlurSupported()} reduceAnim=${perf.reduceAnimations}",
        )

        // 2. Koin graph check across ALL active iOS ViewModels (catches Settings crash & any missing binding)
        val koin = KoinPlatform.getKoin()
        val vmChecks: List<Pair<String, () -> Any>> =
            listOf(
                "SharedViewModel" to { koin.get<SharedViewModel>() },
                "HomeViewModel" to { koin.get<HomeViewModel>() },
                "SearchViewModel" to { koin.get<SearchViewModel>() },
                "LibraryViewModel" to { koin.get<LibraryViewModel>() },
                "SettingsViewModel" to { koin.get<SettingsViewModel>() },
                "AutoEqViewModel" to { koin.get<AutoEqViewModel>() },
                "AlbumViewModel" to { koin.get<AlbumViewModel>() },
                "ArtistViewModel" to { koin.get<ArtistViewModel>() },
                "PlaylistViewModel" to { koin.get<PlaylistViewModel>() },
                "LocalPlaylistViewModel" to { koin.get<LocalPlaylistViewModel>() },
                "LibraryDynamicPlaylistViewModel" to { koin.get<LibraryDynamicPlaylistViewModel>() },
                "NowPlayingBottomSheetViewModel" to { koin.get<NowPlayingBottomSheetViewModel>() },
                "SongSelectionViewModel" to { koin.get<SongSelectionViewModel>() },
                "PodcastViewModel" to { koin.get<PodcastViewModel>() },
                "MoreAlbumsViewModel" to { koin.get<MoreAlbumsViewModel>() },
                "MoodViewModel" to { koin.get<MoodViewModel>() },
                "BrowseViewModel" to { koin.get<BrowseViewModel>() },
                "NotificationViewModel" to { koin.get<NotificationViewModel>() },
                "AnalyticsViewModel" to { koin.get<AnalyticsViewModel>() },
                "WrappedViewModel" to { koin.get<WrappedViewModel>() },
                "TasteViewModel" to { koin.get<TasteViewModel>() },
                "CommentsViewModel" to { koin.get<CommentsViewModel>() },
                "ListenTogetherViewModel" to { koin.get<ListenTogetherViewModel>() },
                "ListenTogetherSettingsViewModel" to { koin.get<ListenTogetherSettingsViewModel>() },
            )
        var vmPassed = 0
        val vmMark = clock.markNow()
        for ((name, resolver) in vmChecks) {
            val res = runCatching { resolver() }
            if (res.isSuccess) {
                vmPassed++
            } else {
                val err = res.exceptionOrNull()?.message ?: res.exceptionOrNull().toString()
                println("SIM_AUDIT: [FAIL] Koin ViewModel $name: $err")
                failures.add("Koin:$name:$err")
            }
        }
        println("SIM_AUDIT: [KOIN] $vmPassed/${vmChecks.size} ViewModels resolved in ${vmMark.elapsedNow().inWholeMilliseconds}ms")

        // 3. Coil3 Darwin image load check (verifies album artwork loads without CIO TLS failures)
        val imgMark = clock.markNow()
        val imgResult =
            runCatching {
                val loader = SingletonImageLoader.get(PlatformContext.INSTANCE)
                val req =
                    ImageRequest
                        .Builder(PlatformContext.INSTANCE)
                        .data("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
                        .build()
                loader.execute(req)
            }
        val imgVal = imgResult.getOrNull()
        if (imgVal is SuccessResult && imgVal.image.width > 0 && imgVal.image.height > 0) {
            println(
                "SIM_AUDIT: [PASS] Coil3 Darwin artwork decode ${imgVal.image.width}x${imgVal.image.height} " +
                    "in ${imgMark.elapsedNow().inWholeMilliseconds}ms",
            )
        } else {
            val err = imgResult.exceptionOrNull()?.toString() ?: imgVal?.toString() ?: "null"
            println("SIM_AUDIT: [FAIL] Coil3 artwork decode failed in ${imgMark.elapsedNow().inWholeMilliseconds}ms: $err")
            failures.add("CoilArtwork:$err")
        }

        // 4. Stream resolution + AVPlayer ReadyToPlay check (tests Brotli fix + 320k AAC + YouTube fallback)
        val streamMark = clock.markNow()
        val testVideoId = "dQw4w9WgXcQ"
        val songRepo = koin.get<SongRepository>()
        val streamRepo = koin.get<StreamRepository>()
        val dataStore = koin.get<DataStoreManager>()
        // Ensure MediaPlayerHandler singleton initializes cleanly too
        runCatching { koin.get<MediaPlayerHandler>() }.onFailure {
            failures.add("MediaPlayerHandler:$it")
        }

        runCatching {
            songRepo
                .insertSong(
                    SongEntity(
                        videoId = testVideoId,
                        albumId = null,
                        albumName = "Whenever You Need Somebody",
                        artistId = null,
                        artistName = listOf("Rick Astley"),
                        duration = "3:33",
                        durationSeconds = 213,
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = "INDIFFERENT",
                        thumbnails = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                        title = "Never Gonna Give You Up",
                        videoType = "SONG",
                        category = "Song",
                        resultType = "Song",
                        liked = false,
                    ),
                ).lastOrNull()
        }

        val resolvedUrl =
            withTimeoutOrNull(20_000L) {
                runCatching {
                    streamRepo
                        .getStream(
                            dataStoreManager = dataStore,
                            videoId = testVideoId,
                            isDownloading = false,
                            isVideo = false,
                            muxed = false,
                        ).firstOrNull { !it.isNullOrBlank() }
                }.onFailure { err ->
                    println("SIM_AUDIT: [FAIL] getStream threw: $err")
                }.getOrNull()
            }

        if (resolvedUrl.isNullOrBlank()) {
            println("SIM_AUDIT: [FAIL] Stream resolution returned null after ${streamMark.elapsedNow().inWholeMilliseconds}ms")
            failures.add("StreamResolve:null")
        } else {
            val host = NSURL.URLWithString(resolvedUrl)?.host ?: "unknown"
            println("SIM_AUDIT: [PASS] Stream resolved via $host in ${streamMark.elapsedNow().inWholeMilliseconds}ms")

            // Verify real AVPlayer can open and reach ReadyToPlay on the resolved URL
            val avMark = clock.markNow()
            val avStatus =
                withContext(Dispatchers.Main) {
                    val nsUrl = NSURL.URLWithString(resolvedUrl)
                    if (nsUrl == null) {
                        "invalid_url"
                    } else {
                        val item =
                            if (host.contains("googlevideo.com", ignoreCase = true)) {
                                val asset =
                                    AVURLAsset.URLAssetWithURL(
                                        URL = nsUrl,
                                        options =
                                            mapOf(
                                                "AVURLAssetHTTPHeaderFieldsKey" to
                                                    mapOf(
                                                        "User-Agent" to
                                                            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36",
                                                    ),
                                            ),
                                    )
                                AVPlayerItem.playerItemWithAsset(asset)
                            } else {
                                AVPlayerItem.playerItemWithURL(nsUrl)
                            }
                        val probePlayer = AVPlayer()
                        probePlayer.replaceCurrentItemWithPlayerItem(item)
                        var waited = 0
                        while (waited < 10_000 &&
                            item.status != AVPlayerItemStatusReadyToPlay &&
                            item.status != AVPlayerItemStatusFailed
                        ) {
                            delay(200L)
                            waited += 200
                        }
                        val statusStr =
                            when (item.status) {
                                AVPlayerItemStatusReadyToPlay -> "READY_TO_PLAY"
                                AVPlayerItemStatusFailed -> "FAILED:${item.error?.localizedDescription}"
                                else -> "TIMEOUT(status=${item.status})"
                            }
                        probePlayer.pause()
                        probePlayer.replaceCurrentItemWithPlayerItem(null)
                        statusStr
                    }
                }
            if (avStatus == "READY_TO_PLAY") {
                println("SIM_AUDIT: [PASS] AVPlayer reached READY_TO_PLAY in ${avMark.elapsedNow().inWholeMilliseconds}ms")
            } else {
                println("SIM_AUDIT: [FAIL] AVPlayer status=$avStatus after ${avMark.elapsedNow().inWholeMilliseconds}ms")
                failures.add("AVPlayer:$avStatus")
            }
        }

        if (failures.isEmpty()) {
            println("SIM_AUDIT_SUMMARY: PASS")
        } else {
            println("SIM_AUDIT_SUMMARY: FAIL (${failures.joinToString("; ")})")
        }
    }
}
