package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.maxrave.domain.repository.SpotifyImportProgress
import com.maxrave.domain.repository.SpotifyLibraryItem
import com.maxrave.domain.repository.SpotifyLibraryLoadProgress
import com.maxrave.domain.utils.LocalResource
import com.maxrave.simpmusic.expect.ui.DesktopMiniPlayerClearance
import com.maxrave.simpmusic.expect.ui.VerticalScrollBar
import com.maxrave.simpmusic.extension.isScrollingUp
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.PlaylistAdd
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Sync
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun SpotifyLibraryTab(
    connected: Boolean,
    libraryState: LocalResource<List<SpotifyLibraryItem>>,
    loadProgress: SpotifyLibraryLoadProgress? = null,
    importProgress: SpotifyImportProgress?,
    contentPadding: PaddingValues,
    onConnectSpotify: () -> Unit,
    onOpenOwnAppDialog: () -> Unit = {},
    onOpenLinkImport: () -> Unit,
    onRefresh: () -> Unit,
    onSyncAll: () -> Unit,
    onSyncItem: (SpotifyLibraryItem) -> Unit,
    onOpenLocalPlaylist: (Long) -> Unit,
    onDismissProgress: () -> Unit,
    onScrolling: (Boolean) -> Unit = {},
) {
    val isBusy = importProgress != null && !importProgress.isFinished

    if (!connected) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Sync Your Spotify Library",
                        style = typo().titleMedium,
                    )
                    Text(
                        text =
                            "Connect your own Spotify app (recommended — avoids shared rate limits) or sign in via Spotify Web, or import any public Spotify / YouTube link right now without signing in.",
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(onClick = onOpenOwnAppDialog) {
                            Text("Use Own Spotify App")
                        }
                        FilledTonalButton(onClick = onConnectSpotify) {
                            Text("Connect Spotify Web")
                        }
                        OutlinedButton(onClick = onOpenLinkImport) {
                            Icon(
                                imageVector = SimpIcons.PlaylistAdd,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Import Link")
                        }
                    }
                }
            }
        }
        return
    }

    val items = libraryState.data.orEmpty()
    val gridState = rememberLazyGridState()
    val isScrollingUp by gridState.isScrollingUp()
    var pendingAutoOpenTitle by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(importProgress?.isFinished, importProgress?.targetLocalPlaylistId) {
        val createdId = importProgress?.targetLocalPlaylistId
        if (importProgress?.isFinished == true && createdId != null && pendingAutoOpenTitle != null) {
            pendingAutoOpenTitle = null
            onOpenLocalPlaylist(createdId)
        }
    }

    LaunchedEffect(gridState) {
        snapshotFlow { gridState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect {
                if (it <= 1) {
                    onScrolling(true)
                } else {
                    onScrolling(isScrollingUp)
                }
            }
    }

    val pullToRefreshState = rememberPullToRefreshState()
    PullToRefreshBox(
        modifier = Modifier.fillMaxSize(),
        state = pullToRefreshState,
        onRefresh = onRefresh,
        isRefreshing = libraryState is LocalResource.Loading,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullToRefreshState,
                isRefreshing = libraryState is LocalResource.Loading,
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = contentPadding.calculateTopPadding()),
                containerColor = PullToRefreshDefaults.indicatorContainerColor,
                color = PullToRefreshDefaults.indicatorColor,
                maxDistance = PullToRefreshDefaults.PositionalThreshold,
            )
        },
    ) {
        LazyVerticalGrid(
            columns = LibraryGridCells,
            state = gridState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "spotify_header_actions", span = { GridItemSpan(maxLineSpan) }, contentType = "spotify_header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = onSyncAll,
                        enabled = !isBusy && items.isNotEmpty(),
                    ) {
                        Icon(
                            imageVector = SimpIcons.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Sync All")
                    }
                    OutlinedButton(
                        onClick = onOpenLinkImport,
                        enabled = !isBusy,
                    ) {
                        Icon(
                            imageVector = SimpIcons.PlaylistAdd,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import Link")
                    }
                    TextButton(
                        onClick = onOpenOwnAppDialog,
                        enabled = !isBusy,
                    ) {
                        Text("Own App")
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    IconButton(onClick = onRefresh, enabled = !isBusy) {
                        Icon(
                            imageVector = SimpIcons.Refresh,
                            contentDescription = "Refresh Spotify library",
                        )
                    }
                }
            }

            if (loadProgress != null && items.isNotEmpty()) {
                item(key = "spotify_refresh_progress", span = { GridItemSpan(maxLineSpan) }, contentType = "spotify_refresh_progress") {
                    Box(Modifier.padding(horizontal = 12.dp)) {
                        SpotifyLiveLoadProgressCard(loadProgress = loadProgress)
                    }
                }
            }

            if (importProgress != null) {
                item(key = "spotify_import_progress", span = { GridItemSpan(maxLineSpan) }, contentType = "spotify_progress") {
                    val rawFraction =
                        importProgress.progressFraction
                            ?: if (importProgress.total > 0) {
                                (importProgress.processed.toFloat() / importProgress.total.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0.08f
                            }
                    val animatedFraction by animateFloatAsState(
                        targetValue = if (importProgress.isFinished) 1f else rawFraction.coerceIn(0.02f, 1f),
                        animationSpec = tween(durationMillis = 220),
                        label = "spotifyImportProgress",
                    )
                    val pct = (animatedFraction * 100f).takeIf { it.isFinite() }?.roundToInt()?.coerceIn(0, 100) ?: 0
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        colors =
                            CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            ),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text =
                                        if (importProgress.isFinished) {
                                            if (importProgress.errorMessage != null) {
                                                "Sync failed"
                                            } else {
                                                "Synced ${importProgress.playlistTitle}"
                                            }
                                        } else {
                                            importProgress.stageMessage.ifBlank { "Syncing ${importProgress.playlistTitle}" }
                                        },
                                    style = typo().titleSmall,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!importProgress.isFinished) {
                                    Text(
                                        text = "$pct% · ${importProgress.matched} matched",
                                        style = typo().labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                } else {
                                    IconButton(
                                        onClick = onDismissProgress,
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = SimpIcons.Close,
                                            contentDescription = "Dismiss",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                            if (!importProgress.isFinished) {
                                LinearProgressIndicator(
                                    progress = { animatedFraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                val detailLine =
                                    buildString {
                                        if (importProgress.total > 0) {
                                            append("${importProgress.processed}/${importProgress.total}")
                                            if (importProgress.currentTitle.isNotBlank()) append(" · ")
                                        }
                                        append(importProgress.currentTitle.ifBlank { "Syncing with Spotify…" })
                                    }
                                Text(
                                    text = detailLine,
                                    style = typo().bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Text(
                                    text =
                                        importProgress.errorMessage
                                            ?: "Matched ${importProgress.matched} tracks (${importProgress.failed} unmatched).",
                                    style = typo().bodySmall,
                                )
                                importProgress.targetLocalPlaylistId?.let { createdId ->
                                    TextButton(
                                        onClick = { onOpenLocalPlaylist(createdId) },
                                        contentPadding = PaddingValues(0.dp),
                                    ) {
                                        Text("Open Playlist")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            when {
                libraryState is LocalResource.Loading && items.isEmpty() -> {
                    item(key = "spotify_loading", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            SpotifyLiveLoadProgressCard(
                                loadProgress =
                                    loadProgress
                                        ?: SpotifyLibraryLoadProgress(
                                            stage = "Connecting to Spotify",
                                            detail = "Fetching your playlists and Liked Songs…",
                                            progress = 0.12f,
                                        ),
                            )
                        }
                    }
                }

                libraryState is LocalResource.Error && items.isEmpty() -> {
                    item(key = "spotify_error", span = { GridItemSpan(maxLineSpan) }, contentType = "spotify_error") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = libraryState.message ?: "Failed to load Spotify library",
                                style = typo().bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(onClick = onOpenOwnAppDialog) {
                                    Text("Use Own Spotify App")
                                }
                                OutlinedButton(onClick = onRefresh) {
                                    Text("Retry")
                                }
                                FilledTonalButton(onClick = onConnectSpotify) {
                                    Text("Reconnect Spotify")
                                }
                                OutlinedButton(onClick = onOpenLinkImport) {
                                    Text("Import Link")
                                }
                            }
                        }
                    }
                }

                items.isEmpty() -> {
                    item(key = "spotify_empty", span = { GridItemSpan(maxLineSpan) }, contentType = "spotify_empty") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "No Spotify playlists or liked songs found.",
                                style = typo().bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                else -> {
                    items(
                        items = items,
                        key = { "${it.kind.name}:${it.id}" },
                        contentType = { "spotify_tile" },
                    ) { item ->
                        HomeItemContentPlaylist(
                            onClick = {
                                val existingLocalId = item.localPlaylistId
                                if (existingLocalId != null) {
                                    onOpenLocalPlaylist(existingLocalId)
                                } else if (!isBusy) {
                                    pendingAutoOpenTitle = item.title
                                    onSyncItem(item)
                                }
                            },
                            data = item,
                            thumbSize = 132.dp,
                            fillMaxWidth = true,
                        )
                    }
                    item(key = "spotify_end_of_page", span = { GridItemSpan(maxLineSpan) }) {
                        EndOfPage()
                    }
                }
            }
        }
        VerticalScrollBar(
            scrollState = gridState,
            modifier = Modifier.padding(top = contentPadding.calculateTopPadding(), bottom = DesktopMiniPlayerClearance),
        )
    }
}

@Composable
private fun SpotifyLiveLoadProgressCard(loadProgress: SpotifyLibraryLoadProgress) {
    val animatedProgress by animateFloatAsState(
        targetValue = loadProgress.progress.coerceIn(0.05f, 1f),
        animationSpec = tween(durationMillis = 250),
        label = "spotifyLibraryLoadProgress",
    )
    val pct = (animatedProgress * 100f).roundToInt().coerceIn(0, 100)
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = loadProgress.stage,
                    style = typo().titleSmall,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "$pct%",
                    style = typo().labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier.fillMaxWidth(),
            )
            if (loadProgress.detail.isNotBlank()) {
                Text(
                    text = loadProgress.detail,
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
