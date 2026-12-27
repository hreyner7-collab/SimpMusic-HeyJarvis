@file:Suppress("ktlint:standard:no-wildcard-imports")

package com.maxrave.simpmusic.viewModel

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewModelScope
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADED
import com.maxrave.domain.data.entities.DownloadState.STATE_DOWNLOADING
import com.maxrave.domain.data.entities.PlaylistEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.playlist.Author
import com.maxrave.domain.data.model.browse.playlist.PlaylistBrowse
import com.maxrave.domain.data.model.browse.playlist.PlaylistState
import com.maxrave.domain.extension.now
import com.maxrave.domain.mediaservice.handler.DownloadHandler
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.CombinedMixRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.collectLatestResource
import com.maxrave.domain.utils.isRadioPlaylistId
import com.maxrave.domain.utils.toListVideoId
import com.maxrave.domain.utils.toPlaylistEntity
import com.maxrave.domain.utils.toSongEntity
import com.maxrave.domain.utils.toTrack
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.utils.FastPageCache
import com.maxrave.simpmusic.utils.StreamPrewarmer
import com.maxrave.simpmusic.viewModel.PlaylistUIState.Error
import com.maxrave.simpmusic.viewModel.PlaylistUIState.Loading
import com.maxrave.simpmusic.viewModel.PlaylistUIState.Success
import com.maxrave.simpmusic.viewModel.base.BaseViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted.Companion.WhileSubscribed
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.singleOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.inject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.auto_created_by_youtube_music
import simpmusic.composeapp.generated.resources.downloading
import simpmusic.composeapp.generated.resources.error
import simpmusic.composeapp.generated.resources.playlist
import simpmusic.composeapp.generated.resources.playlist_is_empty
import simpmusic.composeapp.generated.resources.radio
import simpmusic.composeapp.generated.resources.radio_not_available
import simpmusic.composeapp.generated.resources.shuffle
import simpmusic.composeapp.generated.resources.shuffle_not_available
import simpmusic.composeapp.generated.resources.synced
import simpmusic.composeapp.generated.resources.syncing
import simpmusic.composeapp.generated.resources.view_count

class PlaylistViewModel(
    private val songRepository: SongRepository,
    private val localPlaylistRepository: LocalPlaylistRepository,
    private val playlistRepository: PlaylistRepository,
    private val combinedMixRepository: CombinedMixRepository,
) : BaseViewModel() {
    val downloadUtils: DownloadHandler by inject<DownloadHandler>()
    private val streamPrewarmer: StreamPrewarmer? by lazy { runCatching { getKoin().get<StreamPrewarmer>() }.getOrNull() }
    private var _uiState = MutableStateFlow<PlaylistUIState>(Loading)
    val uiState: StateFlow<PlaylistUIState> = _uiState

    private var _listColors = MutableStateFlow<List<Color>>(emptyList())
    val listColors: StateFlow<List<Color>> = _listColors

    private var _continuation = MutableStateFlow<String?>(null)
    val continuation: StateFlow<String?> = _continuation

    private var _playlistEntity: MutableStateFlow<PlaylistEntity?> = MutableStateFlow(null)
    var playlistEntity: StateFlow<PlaylistEntity?> = _playlistEntity

    val downloadState = _playlistEntity.map { it?.downloadState ?: 0 }.stateIn(viewModelScope, WhileSubscribed(1000), 0)
    val liked = _playlistEntity.map { it?.liked == true }.stateIn(viewModelScope, WhileSubscribed(1000), false)

    private var _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks

    private var _tracksListState = MutableStateFlow<ListState>(ListState.IDLE)
    val tracksListState: StateFlow<ListState> = _tracksListState

    private var collectDownloadedJob: Job? = null
    private var _downloadedList = MutableStateFlow<List<String>>(emptyList())
    val downloadedList: StateFlow<List<String>> = _downloadedList

    private var playlistEntityJob: Job? = null
    private var newUpdateJob: Job? = null
    private var checkDownloadedPlaylist: Job? = null
    private var loadDataJob: Job? = null

    init {
        viewModelScope.launch {
            val listTrackStringJob =
                launch(Dispatchers.IO) {
                    downloadState
                        .collectLatest { state ->
                            newUpdateJob?.cancel()
                            val id = playlistEntity.value?.id ?: return@collectLatest
                            if (state == STATE_DOWNLOADING || state == STATE_DOWNLOADED) {
                                getFullTracks { tracks ->
                                    newUpdateJob =
                                        launch {
                                            val listSongs = songRepository.getSongsByListVideoId(tracks.toListVideoId()).firstOrNull() ?: emptyList()
                                            if (state == STATE_DOWNLOADED && listSongs.isNotEmpty()) {
                                                listSongs.filter { it.downloadState != STATE_DOWNLOADED }.let { notDownloaded ->
                                                    if (notDownloaded.isNotEmpty()) {
                                                        downloadTracks(notDownloaded.map { it.videoId })
                                                        updatePlaylistDownloadState(id, STATE_DOWNLOADING)
                                                    } else {
                                                        updatePlaylistDownloadState(id, STATE_DOWNLOADED)
                                                    }
                                                }
                                            }
                                            downloadUtils.downloads.collectLatest { downloads ->
                                                if (tracks.isEmpty()) return@collectLatest
                                                var count = 0
                                                tracks.forEachIndexed { index, track ->
                                                    val trackDownloadState = downloads[track.videoId]?.first?.state
                                                    val videoDownloadState =
                                                        downloads[track.videoId]?.second?.state ?: DownloadHandler.State.STATE_COMPLETED
                                                    if (trackDownloadState == DownloadHandler.State.STATE_DOWNLOADING ||
                                                        videoDownloadState == DownloadHandler.State.STATE_DOWNLOADING
                                                    ) {
                                                        updatePlaylistDownloadState(id, STATE_DOWNLOADING)
                                                    } else if (trackDownloadState == DownloadHandler.State.STATE_COMPLETED &&
                                                        videoDownloadState == DownloadHandler.State.STATE_COMPLETED
                                                    ) {
                                                        count++
                                                    }
                                                    if (count == tracks.size) {
                                                        updatePlaylistDownloadState(id, STATE_DOWNLOADED)
                                                    }
                                                }
                                            }
                                        }
                                }
                            }
                        }
                }
            listTrackStringJob.join()
        }
    }

    private fun updatePlaylistDownloadState(
        id: String,
        state: Int,
    ) {
        viewModelScope.launch {
            playlistRepository.updatePlaylistDownloadState(id, state)
            _playlistEntity.update {
                it?.copy(downloadState = state)
            }
        }
    }

    private fun downloadTracks(listJob: List<String>) {
        viewModelScope.launch {
            listJob.forEach { videoId ->
                songRepository.getSongById(videoId).singleOrNull()?.let { song ->
                    if (song.downloadState != STATE_DOWNLOADED) {
                        downloadUtils.downloadTrack(videoId, song.title, song.thumbnails ?: "")
                    }
                }
            }
        }
    }

    private fun resetData() {
        _uiState.value = Loading
        _playlistEntity.value = null
        _tracks.value = emptyList()
        _continuation.value = null
        _tracksListState.value = ListState.IDLE
        _downloadedList.value = emptyList()
        _listColors.value = emptyList()
        checkDownloadedPlaylist?.cancel()
        checkDownloadedPlaylist = null
    }

    fun getData(id: String) {
        loadDataJob?.cancel()
        val cachedPlaylist = FastPageCache.getPlaylist(id)
        if (cachedPlaylist != null) {
            val data = cachedPlaylist.browse
            com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(data.tracks)
            _uiState.value =
                Success(
                    data =
                        PlaylistState(
                            id = data.id,
                            title = data.title,
                            isRadio = cachedPlaylist.isRadio,
                            author = data.author,
                            thumbnail = data.thumbnails.lastOrNull()?.url,
                            description = data.description,
                            trackCount = data.trackCount,
                            year = data.year,
                            shuffleEndpoint = if (cachedPlaylist.isRadio) null else data.shuffleEndpoint,
                            radioEndpoint = if (cachedPlaylist.isRadio) null else data.radioEndpoint,
                        ),
                )
            _tracks.value = data.tracks
            streamPrewarmer?.prewarmTracks(data.tracks, maxTracks = 5)
            _continuation.value = cachedPlaylist.continuation
            _tracksListState.value =
                if (cachedPlaylist.continuation.isNullOrEmpty()) ListState.PAGINATION_EXHAUST else ListState.IDLE
            if (!cachedPlaylist.isRadio) {
                getPlaylistEntity(id = data.id, playlistBrowse = data)
            }
            return
        }
        resetData()
        loadDataJob =
            viewModelScope.launch(Dispatchers.IO) {
            if (id.startsWith("combined_")) {
                val mix =
                    combinedMixRepository.getMixById(id)
                        ?: run {
                            var latest: List<com.maxrave.domain.data.model.home.CombinedMix> = emptyList()
                            combinedMixRepository.getCombinedMixes(forceRefresh = false).collect { latest = it }
                            latest.firstOrNull { it.id == id }
                        }
                if (mix != null) {
                    val browse = mix.toPlaylistBrowse(now().year.toString())
                    com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(browse.tracks)
                    FastPageCache.putPlaylist(
                        id,
                        FastPageCache.PlaylistSnapshot(
                            browse = browse,
                            continuation = null,
                            isRadio = false,
                        ),
                    )
                    _uiState.value =
                        Success(
                            data =
                                PlaylistState(
                                    id = browse.id,
                                    title = browse.title,
                                    isRadio = false,
                                    author = browse.author,
                                    thumbnail = browse.thumbnails.firstOrNull()?.url,
                                    description = browse.description,
                                    trackCount = browse.trackCount,
                                    year = browse.year,
                                ),
                        )
                    _tracks.value = browse.tracks
                    streamPrewarmer?.prewarmTracks(browse.tracks, maxTracks = 5)
                    _continuation.value = null
                    _tracksListState.value = ListState.PAGINATION_EXHAUST
                    getPlaylistEntity(id = browse.id, playlistBrowse = browse)
                } else {
                    _uiState.value = Error("Mix not found")
                }
                return@launch
            }
            // Check radio
            if (id.isRadioPlaylistId()) {
                var emitted = false
                playlistRepository
                    .getRadio(
                        id,
                        radioString = getString(Res.string.radio),
                        defaultDescription = getString(Res.string.auto_created_by_youtube_music),
                        viewString = getString(Res.string.view_count),
                    ).collect { res ->
                        emitted = true
                        val data = res.data
                        when (res) {
                            is Resource.Success if (data != null && data.first.tracks.isNotEmpty()) -> {
                                com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(data.first.tracks)
                                FastPageCache.putPlaylist(
                                    id,
                                    FastPageCache.PlaylistSnapshot(
                                        browse = data.first,
                                        continuation = data.second,
                                        isRadio = true,
                                    ),
                                )
                                _uiState.value =
                                    Success(
                                        data =
                                            PlaylistState(
                                                id = data.first.id,
                                                title = data.first.title,
                                                isRadio = true,
                                                author = data.first.author,
                                                thumbnail =
                                                    data.first.thumbnails
                                                        .lastOrNull()
                                                        ?.url,
                                                description = data.first.description,
                                                trackCount = data.first.trackCount,
                                                year = data.first.year,
                                            ),
                                    )
                                _tracks.value = data.first.tracks
                                streamPrewarmer?.prewarmTracks(data.first.tracks, maxTracks = 5)
                                _continuation.value = data.second
                                _tracksListState.value =
                                    if (data.second.isNullOrEmpty()) ListState.PAGINATION_EXHAUST else ListState.IDLE
                                playlistRepository.insertRadioPlaylist(data.first.toPlaylistEntity())
                            }

                            else -> {
                                _uiState.value = Error(res.message ?: "Empty response")
                            }
                        }
                    }
                if (!emitted) {
                    _uiState.value = Error("Failed to load mix")
                }
            } else {
                // Stale-while-revalidate: if this playlist is already in local Room DB, render its
                // cached header & tracks immediately (<20 ms) while fresh YouTube data loads in parallel.
                var showedLocalSnapshot = false
                val localPlaylist = runCatching { playlistRepository.getPlaylist(id).firstOrNull() }.getOrNull()
                if (localPlaylist != null && !localPlaylist.tracks.isNullOrEmpty()) {
                    val cachedSongs =
                        runCatching {
                            songRepository.getSongsByListVideoId(localPlaylist.tracks!!).firstOrNull()
                        }.getOrNull()
                    if (!cachedSongs.isNullOrEmpty()) {
                        val mapped = cachedSongs.map { s -> s.toTrack() }
                        com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(mapped)
                        _playlistEntity.value = localPlaylist
                        _uiState.value =
                            Success(
                                data =
                                    PlaylistState(
                                        id = localPlaylist.id,
                                        title = localPlaylist.title,
                                        isRadio = false,
                                        author = Author(id = "", name = localPlaylist.author ?: ""),
                                        thumbnail = localPlaylist.thumbnails,
                                        description = localPlaylist.description,
                                        trackCount = localPlaylist.trackCount,
                                        year = localPlaylist.year ?: now().year.toString(),
                                    ),
                            )
                        _tracks.value = mapped
                        streamPrewarmer?.prewarmTracks(mapped, maxTracks = 5)
                        showedLocalSnapshot = true
                    }
                }
                // This is an online playlist
                var emitted = false
                playlistRepository
                    .getPlaylistData(id, getString(Res.string.view_count))
                    .collect { res ->
                        emitted = true
                        val data = res.data
                        when (res) {
                            is Resource.Success if (data != null) -> {
                                com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(data.first.tracks)
                                FastPageCache.putPlaylist(
                                    id,
                                    FastPageCache.PlaylistSnapshot(
                                        browse = data.first,
                                        continuation = data.second,
                                        isRadio = false,
                                    ),
                                )
                                _uiState.value =
                                    Success(
                                        data =
                                            PlaylistState(
                                                id = data.first.id,
                                                title = data.first.title,
                                                isRadio = false,
                                                author = data.first.author,
                                                thumbnail =
                                                    data.first.thumbnails
                                                        .lastOrNull()
                                                        ?.url,
                                                description = data.first.description,
                                                trackCount = data.first.trackCount,
                                                year = data.first.year,
                                                shuffleEndpoint = data.first.shuffleEndpoint,
                                                radioEndpoint = data.first.radioEndpoint,
                                            ),
                                    )
                                _tracks.value = data.first.tracks
                                streamPrewarmer?.prewarmTracks(data.first.tracks, maxTracks = 5)
                                _continuation.value = data.second
                                _tracksListState.value =
                                    if (data.second.isNullOrEmpty()) ListState.PAGINATION_EXHAUST else ListState.IDLE
                                getPlaylistEntity(id = data.first.id, playlistBrowse = data.first)
                            }

                            else -> {
                                if (!showedLocalSnapshot) {
                                    getPlaylistEntity(id, fallbackErrorMessage = res.message)
                                } else {
                                    _tracksListState.value = ListState.PAGINATION_EXHAUST
                                }
                            }
                        }
                    }
                if (!emitted && !showedLocalSnapshot) {
                    getPlaylistEntity(id, fallbackErrorMessage = "Failed to load playlist")
                }
            }
        }
    }

    fun getContinuationTrack(
        playlistId: String,
        continuation: String?,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (continuation.isNullOrEmpty()) {
                _tracksListState.value = ListState.PAGINATION_EXHAUST
                return@launch
            } else {
                _tracksListState.value = ListState.PAGINATING
                songRepository
                    .getContinueTrack(
                        playlistId,
                        continuation,
                        fromPlaylist = true,
                    ).collectLatest { res ->
                        val appended = res.first.orEmpty()
                        com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(appended)
                        // Publish appended tracks to the UI immediately before persisting to SQLite.
                        _tracks.update {
                            val newList = it.toMutableList()
                            newList.addAll(appended)
                            newList
                        }
                        if (res.second.isNullOrEmpty()) {
                            _continuation.value = null
                            _tracksListState.value = ListState.PAGINATION_EXHAUST
                        } else {
                            _continuation.value = res.second
                            _tracksListState.value = ListState.IDLE
                        }
                        if (uiState.value.data?.isRadio != true && appended.isNotEmpty()) {
                            launch(Dispatchers.IO) {
                                appended.forEach { track ->
                                    runCatching {
                                        songRepository
                                            .insertSong(
                                                track
                                                    .toSongEntity()
                                                    .copy(
                                                        inLibrary = Config.REMOVED_SONG_DATE_TIME,
                                                    ),
                                            ).firstOrNull()
                                    }
                                }
                            }
                        }
                    }
            }
        }
    }

    private fun getPlaylistEntity(
        id: String,
        playlistBrowse: PlaylistBrowse? = null,
        fallbackErrorMessage: String? = null,
    ) {
        playlistEntityJob?.cancel()
        playlistEntityJob =
            viewModelScope.launch(Dispatchers.IO) {
                val playlistEntity = playlistRepository.getPlaylist(id).firstOrNull()
                if (playlistBrowse != null) {
                    if (playlistEntity == null) {
                        playlistRepository.insertAndReplacePlaylist(
                            playlistBrowse.toPlaylistEntity(),
                        )
                        val inserted = playlistRepository.getPlaylist(id).firstOrNull()
                        _playlistEntity.value = inserted
                        playlistRepository.updatePlaylistInLibrary(
                            playlistId = id,
                            inLibrary = now(),
                        )
                    } else {
                        _playlistEntity.value = playlistEntity
                        playlistRepository.updatePlaylistInLibrary(
                            playlistId = id,
                            inLibrary = now(),
                        )
                    }
                    // Persist tracks in the background without blocking playlist UI transitions.
                    launch(Dispatchers.IO) {
                        playlistBrowse.tracks.forEach { tracks ->
                            runCatching {
                                songRepository
                                    .insertSong(
                                        tracks.toSongEntity().copy(
                                            inLibrary = Config.REMOVED_SONG_DATE_TIME,
                                        ),
                                    ).firstOrNull()
                            }
                        }
                    }
                } else if (playlistEntity != null && !playlistEntity.tracks.isNullOrEmpty()) {
                    _playlistEntity.value = playlistEntity
                    playlistRepository.updatePlaylistInLibrary(
                        playlistId = id,
                        inLibrary = now(),
                    )
                    _uiState.value =
                        Success(
                            data =
                                PlaylistState(
                                    id = playlistEntity.id,
                                    title = playlistEntity.title,
                                    isRadio = false,
                                    author =
                                        Author(
                                            id = "",
                                            name = playlistEntity.author ?: "",
                                        ),
                                    thumbnail = playlistEntity.thumbnails,
                                    description = playlistEntity.description,
                                    trackCount = playlistEntity.trackCount,
                                    year = playlistEntity.year ?: now().year.toString(),
                                ),
                        )
                    _tracksListState.value = ListState.LOADING
                    playlistEntity.tracks?.let {
                        songRepository
                            .getSongsByListVideoId(it)
                            .singleOrNull()
                            ?.let { song ->
                                val mapped = song.map { s -> s.toTrack() }
                                com.maxrave.domain.data.player.TrackMetadataRegistry.putAll(mapped)
                                _tracks.value = mapped
                            }
                    }
                    _tracksListState.value = ListState.PAGINATION_EXHAUST
                    if (playlistEntity.downloadState != STATE_DOWNLOADED) {
                        checkDownloadedPlaylist =
                            launch {
                                val listSong =
                                    songRepository
                                        .getSongsByListVideoId(
                                            playlistEntity.tracks ?: emptyList(),
                                        ).firstOrNull()
                                Logger.d(tag, "List song: $listSong")
                                if (!listSong.isNullOrEmpty() && listSong.size == playlistEntity.tracks?.size &&
                                    listSong.all {
                                        it.downloadState == STATE_DOWNLOADED
                                    }
                                ) {
                                    updatePlaylistDownloadState(playlistEntity.id, STATE_DOWNLOADED)
                                }
                            }
                    }
                } else {
                    _uiState.value = Error(fallbackErrorMessage ?: "Empty response")
                }
            }
    }

    fun setBrush(listColors: List<Color>) {
        _listColors.value = listColors
    }

    fun updatePlaylistLiked(
        liked: Boolean,
        id: String,
    ) {
        viewModelScope.launch {
            val tempLiked = if (liked) 1 else 0
            playlistRepository.updatePlaylistLiked(id, tempLiked)
            _playlistEntity.update {
                it?.copy(
                    liked = tempLiked == 1,
                )
            }
            getFullTracks { }
        }
    }

    private fun shuffleLoadedTracksLocally(data: PlaylistState): Boolean {
        val loadedList = tracks.value
        if (loadedList.isEmpty()) return false
        val startIndex = kotlin.random.Random.nextInt(loadedList.size)
        val firstSong = loadedList[startIndex]
        setShuffle(true)
        setQueueData(
            QueueData.Data(
                listTracks = loadedList.toCollection(arrayListOf<Track>()),
                firstPlayedTrack = firstSong,
                playlistId = data.id,
                playlistName = "\"${data.title}\" ${getString(Res.string.shuffle)}",
                playlistType = PlaylistType.PLAYLIST,
                continuation = continuation.value,
            ),
        )
        loadMediaItem(
            firstSong,
            Config.PLAYLIST_CLICK,
            startIndex,
        )
        return true
    }

    fun onUIEvent(event: PlaylistUIEvent) {
        val data = uiState.value.data ?: return
        when (event) {
            is PlaylistUIEvent.ItemClick -> {
                val videoId = event.videoId
                val loadedList = tracks.value
                val clickedSong = loadedList.firstOrNull { it.videoId == videoId } ?: return
                val index = loadedList.indexOf(clickedSong).coerceAtLeast(0)
                setShuffle(false)
                setQueueData(
                    QueueData.Data(
                        listTracks = loadedList.toCollection(arrayListOf<Track>()),
                        firstPlayedTrack = clickedSong,
                        playlistId = data.id,
                        playlistName = "${
                            getString(
                                Res.string.playlist,
                            )
                        } \"${data.title}\"",
                        playlistType = if (data.isRadio) PlaylistType.RADIO else PlaylistType.PLAYLIST,
                        continuation = continuation.value,
                    ),
                )
                loadMediaItem(
                    clickedSong,
                    if (data.isRadio) Config.RADIO_CLICK else Config.PLAYLIST_CLICK,
                    index,
                )
            }

            PlaylistUIEvent.PlayAll -> {
                val loadedList = tracks.value
                if (loadedList.isEmpty()) {
                    makeToast(
                        getString(Res.string.playlist_is_empty),
                    )
                    return
                }
                val clickedSong = loadedList.first()
                setShuffle(false)
                setQueueData(
                    QueueData.Data(
                        listTracks = loadedList.toCollection(arrayListOf<Track>()),
                        firstPlayedTrack = clickedSong,
                        playlistId = data.id,
                        playlistName = "${
                            getString(
                                Res.string.playlist,
                            )
                        } \"${data.title}\"",
                        playlistType = if (data.isRadio) PlaylistType.RADIO else PlaylistType.PLAYLIST,
                        continuation = continuation.value,
                    ),
                )
                loadMediaItem(
                    clickedSong,
                    if (data.isRadio) Config.RADIO_CLICK else Config.PLAYLIST_CLICK,
                    0,
                )
            }

            PlaylistUIEvent.Shuffle -> {
                // When the full playlist is already loaded in memory (no remaining continuation pages),
                // shuffle locally right away: zero network wait, genuine random starting track, all
                // tracks preserved, and toggling Shuffle off in Now Playing restores original order.
                if (continuation.value.isNullOrEmpty() && shuffleLoadedTracksLocally(data)) {
                    return
                }
                val shuffleEndpoint = data.shuffleEndpoint
                if (shuffleEndpoint == null) {
                    if (!shuffleLoadedTracksLocally(data)) {
                        makeToast(
                            getString(Res.string.shuffle_not_available),
                        )
                    }
                    return
                } else {
                    viewModelScope.launch {
                        songRepository.getRadioFromEndpoint(shuffleEndpoint).collectLatest { res ->
                            val result = res.data
                            when (res) {
                                is Resource.Success if (result != null && result.first.isNotEmpty()) -> {
                                    Logger.d(tag, "Shuffle data: ${result.first.size}")
                                    val loadedPrefixIds = tracks.value.take(minOf(5, result.first.size)).map { it.videoId }
                                    val endpointPrefixIds = result.first.take(minOf(5, result.first.size)).map { it.videoId }
                                    val shuffledTracks =
                                        if (result.first.size > 1 && loadedPrefixIds.size >= 2 && endpointPrefixIds == loadedPrefixIds) {
                                            result.first.shuffled()
                                        } else {
                                            result.first
                                        }
                                    val firstTrack = shuffledTracks.firstOrNull() ?: return@collectLatest
                                    setShuffle(true)
                                    setQueueData(
                                        QueueData.Data(
                                            listTracks = shuffledTracks.toCollection(arrayListOf<Track>()),
                                            firstPlayedTrack = firstTrack,
                                            playlistId = data.id,
                                            playlistName = "\"${data.title}\" ${getString(Res.string.shuffle)}",
                                            playlistType = PlaylistType.RADIO,
                                            continuation = result.second,
                                        ),
                                    )
                                    loadMediaItem(
                                        firstTrack,
                                        Config.RADIO_CLICK,
                                        0,
                                    )
                                }

                                else -> {
                                    if (!shuffleLoadedTracksLocally(data)) {
                                        makeToast(
                                            res.message ?: getString(Res.string.error),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            PlaylistUIEvent.StartRadio -> {
                val radioEndpoint =
                    data.radioEndpoint
                        ?: tracks.value.firstOrNull()?.videoId?.takeIf { it.isNotBlank() }?.let { firstId ->
                            com.maxrave.domain.data.model.streams.YouTubeWatchEndpoint(
                                videoId = firstId,
                                playlistId = "RDAMVM$firstId",
                            )
                        }
                if (radioEndpoint == null) {
                    makeToast(
                        getString(Res.string.radio_not_available),
                    )
                    return
                } else {
                    viewModelScope.launch {
                        songRepository.getRadioFromEndpoint(radioEndpoint).collectLatest { res ->
                            val result = res.data
                            when (res) {
                                is Resource.Success if (result != null && result.first.isNotEmpty()) -> {
                                    Logger.d(tag, "Radio data: ${result.first.size}")
                                    val firstTrack = result.first.firstOrNull() ?: return@collectLatest
                                    setShuffle(false)
                                    setQueueData(
                                        QueueData.Data(
                                            listTracks = result.first.toCollection(arrayListOf<Track>()),
                                            firstPlayedTrack = firstTrack,
                                            playlistId = radioEndpoint.playlistId,
                                            playlistName = "\"${data.title}\" ${getString(Res.string.radio)}",
                                            playlistType = PlaylistType.RADIO,
                                            continuation = result.second,
                                        ),
                                    )
                                    loadMediaItem(
                                        firstTrack,
                                        Config.RADIO_CLICK,
                                        0,
                                    )
                                }

                                else -> {
                                    makeToast(
                                        res.message ?: getString(Res.string.error),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            PlaylistUIEvent.Download -> {
                downloadFullPlaylist()
            }

            PlaylistUIEvent.Favorite -> {
                updatePlaylistLiked(!liked.value, data.id)
            }
        }
    }

    fun getFullTracks(callback: (List<Track>) -> Unit) {
        viewModelScope.launch {
            if (tracksListState.value == ListState.PAGINATION_EXHAUST) {
                _playlistEntity.value
                    ?.copy(
                        tracks = tracks.value.toListVideoId(),
                        trackCount = tracks.value.size,
                    )?.let {
                        playlistRepository.insertAndReplacePlaylist(it)
                    }
                callback(tracks.value)
            } else {
                val id = uiState.value.data?.id ?: return@launch
                tracksListState.collectLatest { state ->
                    if (state == ListState.PAGINATION_EXHAUST) {
                        _playlistEntity.value
                            ?.copy(
                                tracks = tracks.value.toListVideoId(),
                                trackCount = tracks.value.size,
                            )?.let {
                                playlistRepository.insertAndReplacePlaylist(it)
                            }
                        callback(tracks.value)
                    } else if (state != ListState.PAGINATING) {
                        getContinuationTrack(id, continuation.value)
                    }
                }
            }
        }
    }

    fun saveToLocal(tracks: List<Track>) {
        viewModelScope.launch {
            val data = uiState.value.data ?: return@launch
            localPlaylistRepository
                .syncYouTubePlaylistToLocalPlaylist(
                    data,
                    tracks,
                    getString(Res.string.synced),
                    getString(Res.string.error),
                ).collectLatestResource(
                    onSuccess = {
                        makeToast(it)
                    },
                    onLoading = {
                        makeToast(getString(Res.string.syncing))
                    },
                    onError = {
                        makeToast(it)
                    },
                )
        }
    }

    fun downloadFullPlaylist() {
        viewModelScope.launch {
            val id = playlistEntity.value?.id ?: return@launch
            makeToast(getString(Res.string.downloading))
            updatePlaylistDownloadState(id, STATE_DOWNLOADING)
            getFullTracks { tracks ->
                tracks.forEach {
                    viewModelScope.launch {
                        downloadUtils.downloadTrack(it.videoId, it.title, it.thumbnails?.lastOrNull()?.url ?: "")
                    }
                }
            }
        }
    }

    fun updatePlaylistTitle(
        title: String,
        id: String,
    ) {
        viewModelScope.launch {
            playlistRepository
                .updateYourYouTubePlaylistTitle(
                    id,
                    title,
                ).collect {
                    when (it) {
                        is Resource.Success -> {
                            FastPageCache.invalidatePlaylist(id)
                            getData(id)
                            makeToast(it.data ?: getString(Res.string.synced))
                        }

                        is Resource.Error -> {
                            makeToast(it.message ?: getString(Res.string.error))
                        }
                    }
                }
        }
    }

    override fun onCleared() {
        super.onCleared()
        collectDownloadedJob?.cancel()
        playlistEntityJob?.cancel()
    }
}

sealed class PlaylistUIState(
    val data: PlaylistState? = null,
    val message: String? = null,
) {
    data object Loading : PlaylistUIState()

    class Success(
        data: PlaylistState,
    ) : PlaylistUIState(
            data = data,
        )

    class Error(
        message: String? = null,
    ) : PlaylistUIState(
            message = message,
        )
}

sealed class PlaylistUIEvent {
    data object PlayAll : PlaylistUIEvent()

    data object Shuffle : PlaylistUIEvent()

    data object StartRadio : PlaylistUIEvent()

    data class ItemClick(
        val videoId: String,
    ) : PlaylistUIEvent()

    data object Favorite : PlaylistUIEvent()

    data object Download : PlaylistUIEvent()
}

enum class ListState {
    IDLE,
    LOADING,
    PAGINATING,
    ERROR,
    PAGINATION_EXHAUST,
}