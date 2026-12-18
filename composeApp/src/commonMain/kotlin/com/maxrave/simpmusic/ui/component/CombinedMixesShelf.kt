package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.Shuffle
import com.maxrave.simpmusic.ui.icon.SimpIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.domain.data.model.home.CombinedMix
import com.maxrave.domain.data.model.home.CombinedMixTrack
import com.maxrave.domain.data.model.home.MixSource
import com.maxrave.simpmusic.extension.mouseDragScroll
import com.maxrave.simpmusic.ui.theme.typo

private val YouTubeRed = Color(0xFFFF0033)
private val SpotifyGreen = Color(0xFF1DB954)

/**
 * YouTube Music-style "Mixed for you" shelf powered by BOTH YouTube and Spotify listening signals.
 * Cards show a crisp 2x2 artwork collage, source badge (YouTube / Spotify / Both), mix title,
 * featured artist subtitle, and a quick Play button. Tapping a card opens [CombinedMixDetailSheet].
 */
@Composable
fun CombinedMixesShelf(
    mixes: List<CombinedMix>,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onPlayMix: (mix: CombinedMix, startIndex: Int, shuffle: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (mixes.isEmpty() && !isRefreshing) return

    var selectedMix by remember { mutableStateOf<CombinedMix?>(null) }
    val listState = rememberLazyListState()
    val snapProvider = remember(listState) { SnapLayoutInfoProvider(lazyListState = listState) }
    val flingBehavior = rememberSnapFlingBehavior(snapProvider)

    selectedMix?.let { mix ->
        CombinedMixDetailSheet(
            mix = mix,
            onDismiss = { selectedMix = null },
            onPlayAll = {
                selectedMix = null
                onPlayMix(mix, 0, false)
            },
            onShuffle = {
                selectedMix = null
                onPlayMix(mix, 0, true)
            },
            onPlayTrack = { index ->
                selectedMix = null
                onPlayMix(mix, index, false)
            },
        )
    }

    Column(modifier = modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "MIXED FOR YOU · YOUTUBE & SPOTIFY",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Your Combined Mixes",
                    style = typo().headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = SimpIcons.Refresh,
                        contentDescription = "Refresh mixes",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        LazyRow(
            modifier = Modifier.mouseDragScroll(listState, flingBehavior),
            state = listState,
            flingBehavior = flingBehavior,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(end = 8.dp),
        ) {
            items(mixes, key = { it.id }) { mix ->
                CombinedMixCard(
                    mix = mix,
                    onClick = { selectedMix = mix },
                    onQuickPlay = { onPlayMix(mix, 0, false) },
                )
            }
        }
    }
}

@Composable
private fun CombinedMixCard(
    mix: CombinedMix,
    onClick: () -> Unit,
    onQuickPlay: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .width(168.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onClick)
                .padding(bottom = 4.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(168.dp)
                    .clip(RoundedCornerShape(14.dp)),
        ) {
            MixArtworkCollage(
                thumbnails = mix.thumbnails,
                title = mix.title,
                modifier = Modifier.fillMaxSize(),
            )
            // Subtle bottom scrim so the badge and play button stay legible on bright art.
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)),
                            ),
                        ),
            )
            MixSourceBadge(
                source = mix.source,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.94f),
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onQuickPlay),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = SimpIcons.PlayArrow,
                        contentDescription = "Play ${mix.title}",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = mix.title,
            style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = mix.subtitle,
            style = typo().bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MixArtworkCollage(
    thumbnails: List<String>,
    title: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalPlatformContext.current
    val gradientFallback =
        remember(title) {
            when {
                title.contains("Supermix", ignoreCase = true) ->
                    listOf(Color(0xFFFF0033), Color(0xFF1DB954))
                title.contains("Discover", ignoreCase = true) ->
                    listOf(Color(0xFF6A11CB), Color(0xFF2575FC))
                else ->
                    listOf(Color(0xFF2C3E50), Color(0xFF4CA1AF))
            }
        }

    when {
        thumbnails.size >= 4 -> {
            Column(modifier = modifier) {
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    MixThumbImage(thumbnails[0], context, Modifier.weight(1f).fillMaxSize())
                    MixThumbImage(thumbnails[1], context, Modifier.weight(1f).fillMaxSize())
                }
                Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    MixThumbImage(thumbnails[2], context, Modifier.weight(1f).fillMaxSize())
                    MixThumbImage(thumbnails[3], context, Modifier.weight(1f).fillMaxSize())
                }
            }
        }
        thumbnails.isNotEmpty() -> {
            MixThumbImage(thumbnails.first(), context, modifier)
        }
        else -> {
            Box(
                modifier = modifier.background(Brush.linearGradient(gradientFallback)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = title.take(2).uppercase(),
                    style = typo().headlineLarge,
                    color = Color.White,
                )
            }
        }
    }
}

@Composable
private fun MixThumbImage(
    url: String,
    context: coil3.PlatformContext,
    modifier: Modifier = Modifier,
) {
    AsyncImage(
        model =
            ImageRequest
                .Builder(context)
                .data(url)
                .size(256)
                .diskCachePolicy(CachePolicy.ENABLED)
                .diskCacheKey(url)
                .crossfade(true)
                .build(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier,
    )
}

@Composable
private fun MixSourceBadge(
    source: MixSource,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val label =
        when (source) {
            MixSource.BOTH -> if (compact) "YT+SP" else "YT + Spotify"
            MixSource.SPOTIFY -> if (compact) "SP" else "Spotify"
            MixSource.YOUTUBE -> if (compact) "YT" else "YouTube"
        }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = Color.Black.copy(alpha = 0.72f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 6.dp else 8.dp, vertical = if (compact) 2.dp else 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (source == MixSource.YOUTUBE || source == MixSource.BOTH) {
                SourceDot(color = YouTubeRed, size = if (compact) 5.dp else 6.dp)
            }
            if (source == MixSource.SPOTIFY || source == MixSource.BOTH) {
                SourceDot(color = SpotifyGreen, size = if (compact) 5.dp else 6.dp)
            }
            Text(
                text = label,
                style = typo().labelSmall,
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SourceDot(
    color: Color,
    size: Dp,
) {
    Box(
        modifier =
            Modifier
                .size(size)
                .clip(CircleShape)
                .background(color),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CombinedMixDetailSheet(
    mix: CombinedMix,
    onDismiss: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onPlayTrack: (Int) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                MixArtworkCollage(
                    thumbnails = mix.thumbnails,
                    title = mix.title,
                    modifier = Modifier.size(96.dp).aspectRatio(1f).clip(RoundedCornerShape(14.dp)),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MixSourceBadge(source = mix.source)
                    Text(
                        text = mix.title,
                        style = typo().titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${mix.youtubeCount} YouTube · ${mix.spotifyCount} Spotify · ${mix.tracks.size} tracks",
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = mix.description,
                style = typo().bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onPlayAll,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(SimpIcons.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Play Mix")
                }
                FilledTonalButton(
                    onClick = onShuffle,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(SimpIcons.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Shuffle")
                }
            }
            Spacer(Modifier.height(14.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(340.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(mix.tracks, key = { idx, t -> "${mix.id}_${t.videoId}_$idx" }) { index, track ->
                    CombinedMixTrackRow(
                        track = track,
                        onClick = { onPlayTrack(index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CombinedMixTrackRow(
    track: CombinedMixTrack,
    onClick: () -> Unit,
) {
    val context = LocalPlatformContext.current
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClick)
                .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val thumb = track.thumbnailUrl
        if (!thumb.isNullOrBlank()) {
            MixThumbImage(
                url = thumb,
                context = context,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)),
            )
        } else {
            Box(
                modifier =
                    Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = typo().bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artists.joinToString(", ").ifBlank { "Unknown artist" },
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (track.isDiscovery) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = "New",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        MixSourceBadge(source = track.source, compact = true)
    }
}
