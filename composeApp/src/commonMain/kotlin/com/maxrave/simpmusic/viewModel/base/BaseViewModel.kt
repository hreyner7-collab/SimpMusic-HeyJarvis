package com.maxrave.simpmusic.viewModel.base

import com.maxrave.simpmusic.expect.platformSynchronized

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.maxrave.common.Config
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.home.CombinedMixBuilder
import com.maxrave.domain.data.model.streams.YouTubeWatchEndpoint
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.CombinedMixRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.isRadioQueueId
import com.maxrave.logger.LogLevel
import com.maxrave.logger.Logger
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.StringResource
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.error
import simpmusic.composeapp.generated.resources.loading

abstract class BaseViewModel :
    ViewModel(),
    KoinComponent {
    protected val mediaPlayerHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()
    private val _nowPlayingVideoId: MutableStateFlow<String> = MutableStateFlow("")

    /**
     * Get now playing video id
     * If empty, no video is playing
     */
    val nowPlayingVideoId: StateFlow<String> get() = _nowPlayingVideoId

    /**
     * Tag for logging
     */
    protected val tag: String = this::class.simpleName ?: "BaseViewModel"

    /**
     * Log with viewModel tag
     */
    protected fun log(
        message: String,
        logType: LogLevel = LogLevel.DEBUG,
    ) {
        when (logType) {
            LogLevel.DEBUG -> Logger.d(tag, message)
            LogLevel.INFO -> Logger.i(tag, message)
            LogLevel.WARN -> Logger.w(tag, message)
            LogLevel.ERROR -> Logger.e(tag, message)
        }
    }

    /**
     * Cancel all jobs
     */
    override fun onCleared() {
        super.onCleared()
        viewModelScope.cancel()
        log("ViewModel cleared", LogLevel.WARN)
    }

    init {
        getNowPlayingVideoId()
    }

    fun makeToast(message: String?) {
        showToast(
            message = message ?: "NO MESSAGE",
            duration = ToastDuration.Short,
            gravity = ToastGravity.Bottom,
        )
    }

    private val stringCache = HashMap<StringResource, String>()

    protected fun getString(resId: StringResource): String {
        val cached = platformSynchronized(stringCache) { stringCache[resId] }
        if (cached != null) return cached
        val resolved =
            runBlocking {
                org.jetbrains.compose.resources
                    .getString(resId)
            }
        platformSynchronized(stringCache) {
            stringCache[resId] = resolved
        }
        return resolved
    }

    // Loading dialog — initialize lazily with "" so constructing any ViewModel never blocks the Main thread with runBlocking.
    private val _showLoadingDialog: MutableStateFlow<Pair<Boolean, String>> = MutableStateFlow(false to "")
    val showLoadingDialog: StateFlow<Pair<Boolean, String>> get() = _showLoadingDialog

    fun showLoadingDialog(message: String? = null) {
        _showLoadingDialog.value = true to (message ?: getString(Res.string.loading))
    }

    fun hideLoadingDialog() {
        _showLoadingDialog.value = false to ""
    }

    private fun getNowPlayingVideoId() {
        viewModelScope.launch {
            combine(mediaPlayerHandler.nowPlayingState, mediaPlayerHandler.controlState) { nowPlayingState, controlState ->
                Pair(nowPlayingState, controlState)
            }.collect { (nowPlayingState, controlState) ->
                if (controlState.isPlaying) {
                    _nowPlayingVideoId.value = nowPlayingState.songEntity?.videoId ?: ""
                } else {
                    _nowPlayingVideoId.value = ""
                }
            }
        }
    }

    /**
     * Communicate with SimpleMediaServiceHandler to load media item
     */
    fun setQueueData(queueData: QueueData.Data) {
        mediaPlayerHandler.reset()
        mediaPlayerHandler.setQueueData(queueData)
    }

    fun <T> loadMediaItem(
        anyTrack: T,
        type: String,
        index: Int? = null,
    ) {
        val targetVideoId =
            when (anyTrack) {
                is Track -> anyTrack.videoId
                is com.maxrave.domain.data.entities.SongEntity -> anyTrack.videoId
                else -> null
            }
        runCatching {
            getKoin().getOrNull<com.maxrave.simpmusic.utils.StreamPrewarmer>()?.onUserPlaybackRequested(targetVideoId)
        }
        viewModelScope.launch {
            mediaPlayerHandler.loadMediaItem(
                anyTrack = anyTrack,
                type = type,
                index = index,
            )
        }
    }

    fun setShuffle(enabled: Boolean) {
        mediaPlayerHandler.setShuffle(enabled)
    }

    fun shufflePlaylist(firstPlayIndex: Int = 0) {
        mediaPlayerHandler.setShuffle(true)
        mediaPlayerHandler.shufflePlaylist(firstPlayIndex)
    }

    private val playbackSongRepository: SongRepository by inject<SongRepository>()
    private val combinedMixRepository: CombinedMixRepository by inject<CombinedMixRepository>()

    /**
     * Plays what a YouTube play button points at, as the queue `/next` returns for it: a song's
     * radio (an `RD…` id), or a playlist, an album, a shelf's "Play all" as a plain list. Used by
     * Home's card play buttons and shelf headers, so they never need to open a page first.
     */
    fun playFromEndpoint(
        endpoint: YouTubeWatchEndpoint,
        name: String,
    ) {
        val pid = endpoint.playlistId
        if (pid != null && pid.startsWith("combined_")) {
            viewModelScope.launch {
                val mix =
                    combinedMixRepository.getMixById(pid)
                        ?: combinedMixRepository
                            .getCombinedMixes(forceRefresh = false)
                            .let { flow ->
                                var latest: List<com.maxrave.domain.data.model.home.CombinedMix> = emptyList()
                                flow.collect { latest = it }
                                latest.firstOrNull { it.id == pid }
                            }
                val tracks =
                    mix
                        ?.tracks
                        ?.filter { CombinedMixBuilder.isPlayableVideoId(it.videoId) }
                        ?.map { it.toTrack() }
                        .orEmpty()
                if (tracks.isNotEmpty()) {
                    setShuffle(false)
                    setQueueData(
                        QueueData.Data(
                            listTracks = tracks.toCollection(arrayListOf<Track>()),
                            firstPlayedTrack = tracks.first(),
                            playlistId = pid,
                            playlistName = mix?.title ?: name,
                            playlistType = PlaylistType.PLAYLIST,
                            continuation = null,
                        ),
                    )
                    loadMediaItem(tracks.first(), Config.PLAYLIST_CLICK, 0)
                } else {
                    makeToast(getString(Res.string.error))
                }
            }
            return
        }
        viewModelScope.launch {
            playbackSongRepository.getRadioFromEndpoint(endpoint).collectLatest { res ->
                val tracks = res.data?.first
                if (res is Resource.Success && !tracks.isNullOrEmpty()) {
                    val isRadio = endpoint.playlistId?.isRadioQueueId() == true
                    setShuffle(false)
                    setQueueData(
                        QueueData.Data(
                            listTracks = tracks.toCollection(arrayListOf<Track>()),
                            firstPlayedTrack = tracks.first(),
                            playlistId = endpoint.playlistId,
                            playlistName = name,
                            playlistType = if (isRadio) PlaylistType.RADIO else PlaylistType.PLAYLIST,
                            continuation = res.data?.second,
                        ),
                    )
                    loadMediaItem(tracks.first(), if (isRadio) Config.RADIO_CLICK else Config.PLAYLIST_CLICK, 0)
                } else {
                    makeToast(res.message ?: getString(Res.string.error))
                }
            }
        }
    }
}