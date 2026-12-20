package com.maxrave.simpmusic.ui.screen.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.common.LibraryChipType
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.taste.TasteProfile
import com.maxrave.domain.data.type.PlaylistType
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.utils.LocalResource
import com.maxrave.domain.utils.musicOnlyModeFlow
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.DesktopMiniPlayerClearance
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.expect.ui.layerBackdrop
import com.maxrave.simpmusic.expect.ui.rememberBackdrop
import com.maxrave.simpmusic.extension.LocalIsScrolling
import com.maxrave.simpmusic.extension.copy
import com.maxrave.simpmusic.extension.isScrollingUp
import com.maxrave.simpmusic.extension.optionalHazeSource
import com.maxrave.simpmusic.extension.optionalUltraThinBarBlur
import com.maxrave.simpmusic.extension.ultraThinBarStyle
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.ui.component.AddToPlaylistModalBottomSheet
import com.maxrave.simpmusic.ui.component.Chip
import com.maxrave.simpmusic.ui.component.CreateLocalPlaylistSheet
import com.maxrave.simpmusic.ui.component.EndOfPage
import com.maxrave.simpmusic.ui.component.GridLibraryPlaylist
import com.maxrave.simpmusic.ui.component.ImportPlaylistLinkDialog
import com.maxrave.simpmusic.ui.component.LibraryItem
import com.maxrave.simpmusic.ui.component.LibraryItemState
import com.maxrave.simpmusic.ui.component.LibraryItemType
import com.maxrave.simpmusic.ui.component.LibraryTilingBox
import com.maxrave.simpmusic.ui.component.LocalAudioLibrarySheet
import com.maxrave.simpmusic.ui.component.PinnedLibraryKind
import com.maxrave.simpmusic.ui.component.PinnedLibrarySection
import com.maxrave.simpmusic.ui.component.PlaylistPortabilitySheet
import com.maxrave.simpmusic.ui.component.SmartPlaylistsSheet
import com.maxrave.simpmusic.ui.component.SpotifyLibraryTab
import com.maxrave.simpmusic.ui.component.SpotifyOwnAppDialog
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.maxrave.simpmusic.ui.component.pinnedLibraryItemsFlow
import com.maxrave.simpmusic.ui.component.togglePinLibraryItem
import com.maxrave.simpmusic.ui.component.taste.ShareTasteSheet
import com.maxrave.simpmusic.ui.component.taste.TasteCard
import com.maxrave.simpmusic.ui.component.ListenTogetherIconButton
import com.maxrave.simpmusic.ui.component.RippleIconButton
import com.maxrave.simpmusic.ui.component.selection.SelectedSongsBottomSheet
import com.maxrave.simpmusic.ui.component.selection.SongSelectionTopAppBar
import com.maxrave.simpmusic.ui.component.selection.rememberSongSelectionState
import com.maxrave.simpmusic.ui.icon.Groups
import com.maxrave.simpmusic.ui.icon.LibraryMusic
import com.maxrave.simpmusic.ui.icon.PeopleAlt
import com.maxrave.simpmusic.ui.icon.PlaylistAdd
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Tune
import com.maxrave.simpmusic.ui.navigation.destination.dj.DjDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.ListenTogetherDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.SettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDynamicPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.LocalPlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.login.SpotifyLoginDestination
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.LibraryViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.TasteUiState
import com.maxrave.simpmusic.viewModel.TasteViewModel
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.chart
import simpmusic.composeapp.generated.resources.downloaded_playlists
import simpmusic.composeapp.generated.resources.favorite_playlists
import simpmusic.composeapp.generated.resources.favorite_podcasts
import simpmusic.composeapp.generated.resources.library
import simpmusic.composeapp.generated.resources.mix_for_you
import simpmusic.composeapp.generated.resources.no_YouTube_playlists
import simpmusic.composeapp.generated.resources.no_charts_found
import simpmusic.composeapp.generated.resources.no_favorite_playlists
import simpmusic.composeapp.generated.resources.no_favorite_podcasts
import simpmusic.composeapp.generated.resources.no_playlists_added
import simpmusic.composeapp.generated.resources.no_playlists_downloaded
import simpmusic.composeapp.generated.resources.simpmusic_charts
import simpmusic.composeapp.generated.resources.wrapped
import simpmusic.composeapp.generated.resources.your_library
import simpmusic.composeapp.generated.resources.your_playlists
import simpmusic.composeapp.generated.resources.your_youtube_playlists

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    innerPadding: PaddingValues,
    viewModel: LibraryViewModel = koinViewModel(),
    homeViewModel: HomeViewModel = koinViewModel(),
    sharedViewModel: SharedViewModel = koinInject(),
    navController: NavController,
    onScrolling: (onTop: Boolean) -> Unit = {},
) {
    val density = LocalDensity.current

    val loggedIn by viewModel.youtubeLoggedIn.collectAsStateWithLifecycle(initialValue = false)
    // Wrapped and its recaps are built entirely from playback_event, so the chip follows the same
    // setting the Analytics tab does.
    val localTrackingEnabled by viewModel.localTrackingEnabled.collectAsStateWithLifecycle(initialValue = false)
    val monthlyRecaps by viewModel.monthlyRecaps.collectAsStateWithLifecycle()
    val nowPlaying by viewModel.nowPlayingVideoId.collectAsStateWithLifecycle()
    val youTubePlaylist by viewModel.youTubePlaylist.collectAsStateWithLifecycle()
    val listCanvasSong by viewModel.listCanvasSong.collectAsStateWithLifecycle()
    val yourLocalPlaylist by viewModel.yourLocalPlaylist.collectAsStateWithLifecycle()
    val favoritePlaylist by viewModel.favoritePlaylist.collectAsStateWithLifecycle()
    val downloadedPlaylist by viewModel.downloadedPlaylist.collectAsStateWithLifecycle()
    val favoritePodcasts by viewModel.favoritePodcasts.collectAsStateWithLifecycle()
    val chartPlaylists by viewModel.chartPlaylists.collectAsStateWithLifecycle()
    val spotifyConnected by viewModel.spotifyConnected.collectAsStateWithLifecycle()
    val spotifyLibrary by viewModel.spotifyLibrary.collectAsStateWithLifecycle()
    val spotifyLoadProgress by viewModel.spotifyLoadProgress.collectAsStateWithLifecycle()
    val spotifyImportProgress by viewModel.spotifyImportProgress.collectAsStateWithLifecycle()
    var showImportLinkDialog by rememberSaveable { mutableStateOf(false) }
    var showSpotifyOwnAppDialog by rememberSaveable { mutableStateOf(false) }
    val dataStoreManager: DataStoreManager = koinInject()
    val libScope = rememberCoroutineScope()
    val pinnedItemsFlow = remember(dataStoreManager) { dataStoreManager.pinnedLibraryItemsFlow() }
    val pinnedItems by pinnedItemsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val musicOnlyFlow = remember(dataStoreManager) { dataStoreManager.musicOnlyModeFlow() }
    val musicOnlyMode by musicOnlyFlow.collectAsStateWithLifecycle(initialValue = false)
    val recentlyAdded by viewModel.recentlyAdded.collectAsStateWithLifecycle()
    val libraryOverview by viewModel.libraryOverview.collectAsStateWithLifecycle()
    val cachedPreview by viewModel.cachedPreview.collectAsStateWithLifecycle()
    // The player cache is no table to observe, so the Cached card is read again each time the
    // screen is shown — coming back from the list after removing a song included.
    if (getPlatform() == Platform.Android) {
        LaunchedEffect(Unit) { viewModel.refreshCachedPreview() }
    }

    val selectionState = rememberSongSelectionState()
    val selectionViewModel: SongSelectionViewModel = koinViewModel()
    val tasteViewModel: TasteViewModel = koinViewModel()
    // Held here rather than inside the list item, so the sheet does not close if its card scrolls
    // out of composition behind it.
    var sharingTaste by remember { mutableStateOf<TasteProfile?>(null) }
    var showSelectionSheet by rememberSaveable { mutableStateOf(false) }
    var showSelectionAddToPlaylist by rememberSaveable { mutableStateOf(false) }
    val accountThumbnail by viewModel.accountThumbnail.collectAsStateWithLifecycle()
    val hazeState =
        rememberHazeState()

    var topAppBarHeight by remember {
        mutableStateOf(0.dp)
    }
    var showAddSheet by remember { mutableStateOf(false) }
    var showLocalAudioSheet by rememberSaveable { mutableStateOf(false) }
    var showSmartPlaylistsSheet by rememberSaveable { mutableStateOf(false) }
    var showPortabilitySheet by rememberSaveable { mutableStateOf(false) }
    var showAutoFlowSheet by rememberSaveable { mutableStateOf(false) }
    val yourLibraryListState = rememberLazyListState()

    LaunchedEffect(nowPlaying) {
        Logger.w("LibraryScreen", "Check nowPlaying: $nowPlaying")
        viewModel.getRecentlyAdded()
    }

    val chipRowState = rememberScrollState()
    val currentFilter by viewModel.currentScreen.collectAsStateWithLifecycle()
    // A chip asked for by a deep link (simpmusic://library?tab=…), applied once and cleared.
    val libraryTabRequest by sharedViewModel.libraryTabRequest.collectAsStateWithLifecycle()
    LaunchedEffect(libraryTabRequest) {
        libraryTabRequest?.let {
            viewModel.setCurrentScreen(it)
            sharedViewModel.requestLibraryTab(null)
        }
    }

    LaunchedEffect(currentFilter, musicOnlyMode, spotifyConnected) {
        if (musicOnlyMode && (currentFilter == LibraryChipType.FAVORITE_PODCAST || currentFilter == LibraryChipType.CHART)) {
            viewModel.setCurrentScreen(LibraryChipType.YOUR_LIBRARY)
            return@LaunchedEffect
        }
        when (currentFilter) {
            LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> {
                if (youTubePlaylist.data.isNullOrEmpty()) {
                    viewModel.getYouTubePlaylist()
                }
            }

            // Mix for you has its own nav tab now. The filter is persisted, so a build upgraded
            // while it was selected would land here with no chip to match — send it back to the
            // default. The enum value itself stays so older persisted values still parse.
            LibraryChipType.YOUTUBE_MIX_FOR_YOU -> {
                viewModel.setCurrentScreen(LibraryChipType.YOUR_LIBRARY)
            }

            LibraryChipType.YOUR_LIBRARY -> {
                viewModel.getCanvasSong()
                viewModel.getRecentlyAdded()
                if (yourLocalPlaylist.data == null) {
                    viewModel.getLocalPlaylist()
                }
            }

            LibraryChipType.LOCAL_PLAYLIST -> {
                viewModel.getLocalPlaylist()
            }

            LibraryChipType.FAVORITE_PLAYLIST -> {
                viewModel.getPlaylistFavorite()
            }

            LibraryChipType.DOWNLOADED_PLAYLIST -> {
                viewModel.getDownloadedPlaylist()
            }

            LibraryChipType.FAVORITE_PODCAST -> {
                viewModel.getFavoritePodcasts()
            }

            LibraryChipType.CHART -> {
                if (chartPlaylists.data.isNullOrEmpty()) {
                    viewModel.getChartPlaylists()
                }
            }

            LibraryChipType.WRAPPED -> {
                viewModel.getMonthlyRecaps()
            }

            LibraryChipType.SPOTIFY_PLAYLIST -> {
                if (spotifyConnected) {
                    viewModel.loadSpotifyLibrary(forceRefresh = false)
                }
            }

            LibraryChipType.SP_AND_YT_MUSIC -> {
                homeViewModel.refreshCombinedMixes(forceRefresh = false)
                if (yourLocalPlaylist.data == null) {
                    viewModel.getLocalPlaylist()
                }
                if (loggedIn && youTubePlaylist.data.isNullOrEmpty()) {
                    viewModel.getYouTubePlaylist()
                }
                if (spotifyConnected) {
                    viewModel.loadSpotifyLibrary(forceRefresh = false)
                }
            }
        }
    }

    // The floating chip row refracts the page scrolling under it, so the page is the glass source and
    // the row its sibling (nesting the row inside the source is the RuntimeShader feedback loop).
    val chipBackdrop = rememberBackdrop(MaterialTheme.colorScheme.background)
    val enableBlur = com.maxrave.simpmusic.utils.LocalPerformanceSettings.current.enableBlur
    CompositionLocalProvider(
        LocalIsScrolling provides (enableBlur && currentFilter == LibraryChipType.YOUR_LIBRARY && yourLibraryListState.isScrollInProgress),
    ) {
    Crossfade(
        modifier = Modifier.then(if (LocalLiquidGlassEnabled.current) Modifier.layerBackdrop(chipBackdrop) else Modifier).optionalHazeSource(hazeState),
        targetState = currentFilter,
    ) { filter ->
        when (filter) {
            LibraryChipType.YOUR_LIBRARY -> {
                val state = yourLibraryListState
                val isScrollingUp by state.isScrollingUp()
                LaunchedEffect(state) {
                    snapshotFlow { state.firstVisibleItemIndex }
                        .collect {
                            if (it <= 1) {
                                onScrolling.invoke(true)
                            } else {
                                onScrolling.invoke(isScrollingUp)
                            }
                        }
                }
                // Desktop windows run wide; this tab keeps to the floating capsule player's width
                // so its cards line up with the capsule instead of stretching edge to edge. Done
                // as content padding rather than by narrowing the list, so the side gutters stay
                // part of it and the wheel still scrolls there.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val layoutDirection = LocalLayoutDirection.current
                    val innerStart = innerPadding.calculateStartPadding(layoutDirection)
                    val innerEnd = innerPadding.calculateEndPadding(layoutDirection)
                    val sideInset =
                        if (getPlatform() == Platform.Desktop) {
                            ((maxWidth - innerStart - innerEnd - YOUR_LIBRARY_MAX_WIDTH) / 2).coerceAtLeast(0.dp)
                        } else {
                            0.dp
                        }
                    LazyColumn(
                        contentPadding =
                            innerPadding.copy(
                                start = innerStart + sideInset,
                                top = topAppBarHeight,
                                end = innerEnd + sideInset,
                            ),
                        state = state,
                    ) {
                        item(key = "dj", contentType = "dj_card") {
                            com.maxrave.simpmusic.ui.component.DjCard(
                                Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                                onClick = {
                                    navController.navigate(com.maxrave.simpmusic.ui.navigation.destination.dj.DjDestination)
                                },
                            )
                        }

                        item(key = "power_tools", contentType = "power_tools") {
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AssistChip(
                                    onClick = { showLocalAudioSheet = true },
                                    label = { Text("Local Audio") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = SimpIcons.LibraryMusic,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                )
                                AssistChip(
                                    onClick = { showSmartPlaylistsSheet = true },
                                    label = { Text("Smart Playlists") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = SimpIcons.Tune,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                )
                                AssistChip(
                                    onClick = { showAutoFlowSheet = true },
                                    label = { Text("Auto-Flow DJ") },
                                )
                                AssistChip(
                                    onClick = { showPortabilitySheet = true },
                                    label = { Text("Import / Export") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = SimpIcons.PlaylistAdd,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                )
                            }
                        }

                        item(key = "pinned_section", contentType = "pinned_section") {
                            PinnedLibrarySection(
                                pinnedItems = pinnedItems,
                                localPlaylists = yourLocalPlaylist.data.orEmpty(),
                                onOpenItem = { pinned ->
                                    when (pinned.kind) {
                                        PinnedLibraryKind.AI_DJ -> navController.navigate(DjDestination)
                                        PinnedLibraryKind.LIKED_SONGS ->
                                            navController.navigate(
                                                LibraryDynamicPlaylistDestination(LibraryDynamicPlaylistType.Favorite.toStringParams()),
                                            )
                                        PinnedLibraryKind.DOWNLOADED ->
                                            navController.navigate(
                                                LibraryDynamicPlaylistDestination(LibraryDynamicPlaylistType.Downloaded.toStringParams()),
                                            )
                                        PinnedLibraryKind.SPOTIFY_TAB -> viewModel.setCurrentScreen(LibraryChipType.SPOTIFY_PLAYLIST)
                                        PinnedLibraryKind.LOCAL_PLAYLIST ->
                                            pinned.id.toLongOrNull()?.let { id ->
                                                navController.navigate(LocalPlaylistDestination(id))
                                            }
                                    }
                                },
                                onTogglePin = { item ->
                                    libScope.launch { dataStoreManager.togglePinLibraryItem(item) }
                                },
                            )
                        }

                        item(key = "tiling_box", contentType = "library_tiling") {
                            LibraryTilingBox(navController, libraryOverview, cachedPreview)
                        }

                        // The reading is drawn from playback_event, so the card follows the same
                        // setting the Wrapped chip and the Analytics tab do.
                        if (localTrackingEnabled) {
                            item(key = "taste", contentType = "taste_card") {
                                val tasteState by tasteViewModel.uiState.collectAsStateWithLifecycle()
                                if (tasteState != TasteUiState.Hidden) {
                                    TasteCard(
                                        state = tasteState,
                                        onGenerate = tasteViewModel::generate,
                                        onOpenSettings = { navController.navigate(SettingsDestination) },
                                        onShare = { sharingTaste = it },
                                        modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 8.dp),
                                    )
                                }
                            }
                        }

                        if (!listCanvasSong.data.isNullOrEmpty()) {
                            item(key = "canvas_songs", contentType = "canvas_shelf") {
                                LibraryItem(
                                    state =
                                        LibraryItemState(
                                            type = LibraryItemType.CanvasSong,
                                            data = listCanvasSong.data ?: emptyList(),
                                            isLoading = listCanvasSong is LocalResource.Loading,
                                        ),
                                    navController = navController,
                                )
                            }
                        }

                        item(key = "recently_added", contentType = "recently_added_shelf") {
                            LibraryItem(
                                state =
                                    LibraryItemState(
                                        type =
                                            LibraryItemType.RecentlyAdded(
                                                playingVideoId = nowPlaying,
                                            ),
                                        data = recentlyAdded.data ?: emptyList(),
                                        isLoading = recentlyAdded is LocalResource.Loading,
                                    ),
                                navController = navController,
                                selectionState = selectionState,
                            )
                        }
                        item(key = "end_of_page", contentType = "end_of_page") {
                            EndOfPage()
                        }
                    }
                    VerticalScrollBar(
                        scrollState = state,
                        modifier = Modifier.padding(top = topAppBarHeight, bottom = DesktopMiniPlayerClearance),
                    )
                }
            }

            LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    youTubePlaylist,
                    emptyText = Res.string.no_YouTube_playlists,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getYouTubePlaylist()
                }
            }

            // Nothing to draw: MixForYouScreen owns this content now, and the effect above bounces
            // the filter back to YOUR_LIBRARY the moment it lands here.
            LibraryChipType.YOUTUBE_MIX_FOR_YOU -> Unit

            LibraryChipType.LOCAL_PLAYLIST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    yourLocalPlaylist,
                    onScrolling = onScrolling,
                    emptyText = Res.string.no_playlists_added,
                    createNewPlaylist = {
                        showAddSheet = true
                    },
                ) {
                    viewModel.getLocalPlaylist()
                }
            }

            LibraryChipType.FAVORITE_PLAYLIST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    favoritePlaylist,
                    emptyText = Res.string.no_favorite_playlists,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getPlaylistFavorite()
                }
            }

            LibraryChipType.DOWNLOADED_PLAYLIST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    downloadedPlaylist,
                    emptyText = Res.string.no_playlists_downloaded,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getDownloadedPlaylist()
                }
            }

            LibraryChipType.FAVORITE_PODCAST -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    favoritePodcasts,
                    emptyText = Res.string.no_favorite_podcasts,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getFavoritePodcasts()
                }
            }

            LibraryChipType.CHART -> {
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    chartPlaylists,
                    emptyText = Res.string.no_charts_found,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getChartPlaylists()
                }
            }

            LibraryChipType.WRAPPED -> {
                LibraryWrappedTab(
                    navController = navController,
                    contentPadding = innerPadding.copy(top = topAppBarHeight),
                    recaps = monthlyRecaps,
                    onScrolling = onScrolling,
                ) {
                    viewModel.getMonthlyRecaps()
                }
            }

            LibraryChipType.SPOTIFY_PLAYLIST -> {
                SpotifyLibraryTab(
                    connected = spotifyConnected,
                    libraryState = spotifyLibrary,
                    loadProgress = spotifyLoadProgress,
                    importProgress = spotifyImportProgress,
                    contentPadding = innerPadding.copy(top = topAppBarHeight),
                    onConnectSpotify = { navController.navigate(SpotifyLoginDestination) },
                    onOpenOwnAppDialog = { showSpotifyOwnAppDialog = true },
                    onOpenLinkImport = { showImportLinkDialog = true },
                    onRefresh = { viewModel.loadSpotifyLibrary(forceRefresh = true) },
                    onSyncAll = viewModel::syncAllSpotifyLibrary,
                    onSyncItem = viewModel::importSpotifyItem,
                    onOpenLocalPlaylist = { id -> navController.navigate(LocalPlaylistDestination(id)) },
                    onDismissProgress = viewModel::clearSpotifyImportProgress,
                    onScrolling = onScrolling,
                )
            }

            LibraryChipType.SP_AND_YT_MUSIC -> {
                val combinedMixes by homeViewModel.combinedMixes.collectAsStateWithLifecycle()
                val isRefreshingMixes by homeViewModel.isRefreshingCombinedMixes.collectAsStateWithLifecycle()
                val spAndYtPlaylists: LocalResource<List<PlaylistType>> =
                    remember(combinedMixes, yourLocalPlaylist, youTubePlaylist, isRefreshingMixes) {
                        val merged = ArrayList<PlaylistType>()
                        merged.addAll(combinedMixes)
                        yourLocalPlaylist.data?.let { merged.addAll(it) }
                        youTubePlaylist.data?.let { merged.addAll(it) }
                        when {
                            merged.isNotEmpty() -> LocalResource.Success(merged)
                            isRefreshingMixes || yourLocalPlaylist is LocalResource.Loading || youTubePlaylist is LocalResource.Loading ->
                                LocalResource.Loading()
                            else -> LocalResource.Success(emptyList())
                        }
                    }
                GridLibraryPlaylist(
                    navController,
                    innerPadding.copy(top = topAppBarHeight),
                    spAndYtPlaylists,
                    emptyText = Res.string.no_playlists_added,
                    onScrolling = onScrolling,
                ) {
                    homeViewModel.refreshCombinedMixes(forceRefresh = true)
                    viewModel.getLocalPlaylist()
                    if (loggedIn) viewModel.getYouTubePlaylist()
                    if (spotifyConnected) viewModel.loadSpotifyLibrary(forceRefresh = true)
                }
            }
        }
    }
    sharingTaste?.let { profile ->
        ShareTasteSheet(profile = profile, onDismiss = { sharingTaste = null })
    }
    if (showAddSheet) {
        CreateLocalPlaylistSheet(
            onDismiss = { showAddSheet = false },
            onCreate = viewModel::createPlaylist,
        )
    }
    Column(
        Modifier
            .background(Color.Transparent)
            .optionalUltraThinBarBlur(hazeState).onGloballyPositioned { coordinates ->
                topAppBarHeight = with(density) { coordinates.size.height.toDp() }
            },
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(Res.string.library),
                    style = typo().titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            },
            colors =
                TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            navigationIcon = {
                AnimatedVisibility(
                    !accountThumbnail.isNullOrEmpty(),
                    modifier = Modifier.padding(horizontal = 12.dp),
                    enter = fadeIn() + expandHorizontally(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    AsyncImage(
                        model =
                            ImageRequest
                                .Builder(LocalPlatformContext.current)
                                .data(accountThumbnail)
                                .crossfade(120)
                                .build(),
                        placeholder = rememberVectorPainter(SimpIcons.PeopleAlt),
                        error = rememberVectorPainter(SimpIcons.PeopleAlt),
                        contentDescription = null,
                        modifier =
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape),
                    )
                }
            },
            // The Library bar had no actions slot at all — added for the Listen Together entry,
            // which the design canvas puts on Home AND Library.
            actions = {
                IconButton(onClick = { showImportLinkDialog = true }) {
                    Icon(
                        imageVector = SimpIcons.PlaylistAdd,
                        contentDescription = "Import playlist from link",
                    )
                }
                ListenTogetherIconButton { navController.navigate(ListenTogetherDestination) }
            },
        )
        AnimatedVisibility(visible = selectionState.isActive) {
            SongSelectionTopAppBar(
                state = selectionState,
                // Stacked BELOW the Library TopAppBar in the same Column, which already consumed
                // the status-bar inset — leaving the default here reserved it twice and opened a
                // status-bar-sized band of dead blur between the two bars. Same fix as Search;
                // the overlay-style call sites (Album, Artist, Recently…) keep the default because
                // they COVER their normal bar instead of standing under it.
                windowInsets = WindowInsets(0),
                onSelectAll = {
                    selectionState.toggleSelectAll(
                        (recentlyAdded.data ?: emptyList())
                            .filterIsInstance<SongEntity>()
                            .map { it.videoId },
                    )
                },
                onOpenActions = { showSelectionSheet = true },
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
            )
        }
        Row(
            modifier =
                Modifier
                    .horizontalScroll(chipRowState)
                    .padding(horizontal = 15.dp)
                    .padding(bottom = 8.dp)
                    .background(Color.Transparent),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LibraryChipType.entries.forEach { type ->
                // Mix for you left this row for a tab of its own.
                if (type == LibraryChipType.YOUTUBE_MIX_FOR_YOU) {
                    return@forEach
                }
                if (type == LibraryChipType.YOUTUBE_MUSIC_PLAYLIST && !loggedIn) {
                    return@forEach
                }
                // Nothing to recap without the plays — gated exactly as the YouTube chip above
                // is gated on being logged in.
                if (type == LibraryChipType.WRAPPED && !localTrackingEnabled) {
                    return@forEach
                }
                if (musicOnlyMode && (type == LibraryChipType.FAVORITE_PODCAST || type == LibraryChipType.CHART)) {
                    return@forEach
                }
                Chip(
                    isAnimated = false,
                    isSelected = type == currentFilter,
                    text =
                        when (type) {
                            LibraryChipType.YOUR_LIBRARY -> stringResource(Res.string.your_library)
                            LibraryChipType.YOUTUBE_MUSIC_PLAYLIST -> stringResource(Res.string.your_youtube_playlists)
                            LibraryChipType.YOUTUBE_MIX_FOR_YOU -> stringResource(Res.string.mix_for_you)
                            LibraryChipType.LOCAL_PLAYLIST -> stringResource(Res.string.your_playlists)
                            LibraryChipType.FAVORITE_PLAYLIST -> stringResource(Res.string.favorite_playlists)
                            LibraryChipType.DOWNLOADED_PLAYLIST -> stringResource(Res.string.downloaded_playlists)
                            LibraryChipType.FAVORITE_PODCAST -> stringResource(Res.string.favorite_podcasts)
                            LibraryChipType.CHART -> stringResource(Res.string.simpmusic_charts)
                            LibraryChipType.WRAPPED -> stringResource(Res.string.wrapped)
                            LibraryChipType.SPOTIFY_PLAYLIST -> "Spotify"
                            LibraryChipType.SP_AND_YT_MUSIC -> "SP & YT Music"
                        },
                    backdrop = chipBackdrop,
                ) {
                    viewModel.setCurrentScreen(type)
                }
            }
        }
        if (showSelectionSheet) {
            val selectedIds = selectionState.selected.toList()
            SelectedSongsBottomSheet(
                count = selectedIds.size,
                onDismiss = { showSelectionSheet = false },
                onPlayNext = {
                    selectionViewModel.playNext(selectedIds)
                    selectionState.exit()
                },
                onAddToQueue = {
                    selectionViewModel.addToQueue(selectedIds)
                    selectionState.exit()
                },
                onAddToPlaylist = { showSelectionAddToPlaylist = true },
                onDownload = {
                    selectionViewModel.download(selectedIds)
                    selectionState.exit()
                },
                onAddToFavorite = {
                    selectionViewModel.addToFavorite(selectedIds)
                    selectionState.exit()
                },
            )
        }
        if (showSelectionAddToPlaylist) {
            val selectedIds = selectionState.selected.toList()
            val localPlaylists by selectionViewModel.listLocalPlaylist.collectAsStateWithLifecycle()
            AddToPlaylistModalBottomSheet(
                isBottomSheetVisible = true,
                listLocalPlaylist = localPlaylists,
                listYouTubePlaylist = emptyList(),
                onDismiss = { showSelectionAddToPlaylist = false },
                onClick = { playlist ->
                    selectionViewModel.addToPlaylist(playlist.id, selectedIds)
                    selectionState.exit()
                },
                onYTPlaylistClick = {},
            )
        }
        if (showImportLinkDialog) {
            ImportPlaylistLinkDialog(
                progress = spotifyImportProgress,
                onImport = viewModel::importFromLink,
                onDismiss = {
                    showImportLinkDialog = false
                    viewModel.clearSpotifyImportProgress()
                },
                onOpenPlaylist = { id ->
                    navController.navigate(LocalPlaylistDestination(id))
                },
            )
        }
        if (showSpotifyOwnAppDialog) {
            SpotifyOwnAppDialog(
                onDismiss = {
                    showSpotifyOwnAppDialog = false
                    if (spotifyConnected) {
                        viewModel.loadSpotifyLibrary(forceRefresh = true)
                    }
                },
            )
        }
        if (showLocalAudioSheet) {
            LocalAudioLibrarySheet(
                manager = koinInject(),
                onDismiss = { showLocalAudioSheet = false },
            )
        }
        if (showSmartPlaylistsSheet) {
            SmartPlaylistsSheet(
                manager = koinInject(),
                onDismiss = { showSmartPlaylistsSheet = false },
            )
        }
        if (showAutoFlowSheet) {
            com.maxrave.simpmusic.ui.component.AutoFlowQueueSheet(
                manager = koinInject(),
                onDismiss = { showAutoFlowSheet = false },
            )
        }
        if (showPortabilitySheet) {
            PlaylistPortabilitySheet(
                manager = koinInject(),
                playlists = yourLocalPlaylist.data.orEmpty(),
                onDismiss = { showPortabilitySheet = false },
            )
        }
    }
    }
}

/**
 * How wide the Your Library tab may get on Desktop: the floating capsule player's own width plus
 * the 10dp gutter every row of this list already carries, so the cards' edges land on the
 * capsule's. The capsule has no width constant of its own — `MiniPlayer`'s Desktop row sums to
 * 16 + 200 (controls) + 29 (divider) + 300 (track) + 29 (divider) + 232 (heart cell 40 + four
 * 48dp icon buttons) + 16 = 822dp — so this must follow if that row changes.
 */
private val YOUR_LIBRARY_MAX_WIDTH = 842.dp
