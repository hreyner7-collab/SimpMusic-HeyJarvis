package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.player.AudioOutput
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.GenericCastState
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.Platform
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.expect.ui.rememberCastReceivers
import com.maxrave.simpmusic.expect.ui.rememberDeviceVolumeController
import com.maxrave.simpmusic.expect.ui.rememberSystemMultiSpeakerLauncher
import com.maxrave.simpmusic.getPlatform
import com.maxrave.simpmusic.handoff.PlaybackHandoffManager
import com.maxrave.simpmusic.handoff.RemoteSpeakerCommand
import com.maxrave.simpmusic.smarthome.SmartSpeakerManager
import com.maxrave.simpmusic.smarthome.WholeHomeAudioManager
import com.maxrave.simpmusic.smarthome.WholeHomeRole
import com.maxrave.simpmusic.ui.component.SurfaceDarkColors
import com.maxrave.simpmusic.ui.component.rememberSurfaceDarkColors
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.MusicCast
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.icon.Speaker
import com.maxrave.simpmusic.ui.theme.typo
import kotlinx.coroutines.launch
import multiplatform.network.cmptoast.ToastDuration
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.audio_output
import simpmusic.composeapp.generated.resources.audio_output_bluetooth
import simpmusic.composeapp.generated.resources.audio_output_cast
import simpmusic.composeapp.generated.resources.audio_output_hdmi
import simpmusic.composeapp.generated.resources.audio_output_playing_here
import simpmusic.composeapp.generated.resources.audio_output_system_default
import simpmusic.composeapp.generated.resources.audio_output_usb
import simpmusic.composeapp.generated.resources.audio_output_wired

/**
 * [AppleMusicOutputSheet] wired straight to the player, for the Now Playing styles that only need
 * the output list inside the sheet (Classic and M3 Expressive open it from their headphones button).
 */
@Composable
internal fun AudioOutputSheetHost(
    castState: GenericCastState,
    onDismiss: () -> Unit,
) {
    val player = koinInject<MediaPlayerHandler>().player
    val audioOutputs by player.audioOutputs.collectAsStateWithLifecycle()
    AppleMusicOutputSheet(
        outputs = audioOutputs,
        castState = castState,
        deviceVolumeController = rememberDeviceVolumeController(),
        onSelectOutput = { output -> player.selectAudioOutput(output.id) },
        onRefresh = { player.refreshAudioOutputs() },
        onDismiss = onDismiss,
    )
}

/**
 * Where the sound goes — opened from the headphones half of the action row's capsule.
 *
 * The phone's own outputs and the Cast receivers are one list, the way Apple lists AirPlay speakers
 * beside the iPhone: they answer the same question, so they belong in the same place. Picking a
 * local output while casting ends the Cast session first. Built in the app's own sheet style (the
 * same card, handle and rows as the Now Playing ⋯ sheet), not a new one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppleMusicOutputSheet(
    outputs: List<AudioOutput>,
    castState: GenericCastState,
    deviceVolumeController: DeviceVolumeController?,
    onSelectOutput: (AudioOutput) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = rememberSurfaceDarkColors()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // A pick is the whole job: the sheet slides away and the caption under the button names the new
    // output. onDismiss runs however the slide ends — waiting for a finished hide is how a sheet gets
    // left parked half-way with no scrim to close it.
    val closeSheet: () -> Unit = { scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() } }
    val localDensity = LocalDensity.current
    // Scanning for receivers only while this is open: discovery keeps the radio busy.
    val cast = rememberCastReceivers(discover = true)
    val handoffManager = koinInject<PlaybackHandoffManager>()
    val handoffPeers by handoffManager.peers.collectAsStateWithLifecycle()
    val isCloudConnected by handoffManager.isCloudConnected.collectAsStateWithLifecycle()
    val smartSpeakerManager = koinInject<SmartSpeakerManager>()
    val smartSpeakers by smartSpeakerManager.speakers.collectAsStateWithLifecycle()
    val smartSpeakerState by smartSpeakerManager.state.collectAsStateWithLifecycle()
    val wholeHomeManager = koinInject<WholeHomeAudioManager>()
    val wholeHomeState by wholeHomeManager.state.collectAsStateWithLifecycle()
    val mediaPlayer = koinInject<MediaPlayerHandler>().player
    val secondaryOutputIds by mediaPlayer.secondaryAudioOutputIds.collectAsStateWithLifecycle()
    val outputDelaysMs by mediaPlayer.audioOutputDelaysMs.collectAsStateWithLifecycle()
    val systemMultiSpeakerLauncher = rememberSystemMultiSpeakerLauncher()
    // Devices coming and going update the list on their own; the system's own route changing does not.
    LaunchedEffect(Unit) {
        onRefresh()
        handoffManager.refreshPeers()
        smartSpeakerManager.scanForSpeakers()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = Color.Transparent,
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = .5f),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
            colors = CardDefaults.cardColors().copy(containerColor = colors.container),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier =
                        Modifier
                            .width(60.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(colors.handle),
                )
                Spacer(modifier = Modifier.height(5.dp))
                Text(
                    text = stringResource(Res.string.audio_output),
                    style = typo().labelMedium,
                    color = colors.content,
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
                )
                var connectingBtIds by remember { mutableStateOf(emptySet<String>()) }
                outputs.forEach { output ->
                    val isDisconnectedBt = output.id.startsWith("bt-connect:")
                    val isConnectingBt = output.id in connectingBtIds
                    val isSecondary = !isDisconnectedBt && mediaPlayer.multiOutputSupported && output.id in secondaryOutputIds
                    val playingHere = !isDisconnectedBt && (output.isActive || isSecondary) && !castState.isRemote
                    val canMultiAdd =
                        mediaPlayer.multiOutputSupported &&
                            output.id != "auto" &&
                            !(output.isActive && !isSecondary)
                    OutputRow(
                        icon = output.icon(),
                        name = output.displayName(),
                        status =
                            when {
                                isConnectingBt -> "Connecting via Bluetooth…"
                                isDisconnectedBt -> "Paired Bluetooth · Tap Connect"
                                isSecondary -> "Synced Multi-Speaker (${outputDelaysMs[output.id] ?: 0} ms)"
                                playingHere -> stringResource(Res.string.audio_output_playing_here)
                                else -> output.kindLabel()
                            },
                        selected = playingHere,
                        colors = colors,
                        trailingAction =
                            if (isDisconnectedBt) {
                                {
                                    FilledTonalButton(
                                        enabled = !isConnectingBt,
                                        onClick = {
                                            connectingBtIds = connectingBtIds + output.id
                                            mediaPlayer.toggleSecondaryAudioOutput(output.id)
                                            scope.launch {
                                                kotlinx.coroutines.delay(5_800L)
                                                connectingBtIds = connectingBtIds - output.id
                                                if (outputs.any { it.id == output.id }) {
                                                    showToast(
                                                        "Couldn't connect ${output.name}. For Alexa/Echo, say \"Alexa, disconnect\" then \"Alexa, connect to my computer\".",
                                                        duration = ToastDuration.Long,
                                                        gravity = ToastGravity.Bottom,
                                                    )
                                                }
                                            }
                                        },
                                        colors =
                                            ButtonDefaults.filledTonalButtonColors(
                                                containerColor = Color.White.copy(alpha = 0.14f),
                                                contentColor = colors.content,
                                            ),
                                        modifier = Modifier.padding(end = 6.dp),
                                    ) {
                                        Text(
                                            text = if (isConnectingBt) "Connecting…" else "Connect",
                                            style = typo().labelSmall,
                                        )
                                    }
                                }
                            } else if (canMultiAdd) {
                                {
                                    FilledTonalButton(
                                        onClick = { mediaPlayer.toggleSecondaryAudioOutput(output.id) },
                                        colors =
                                            ButtonDefaults.filledTonalButtonColors(
                                                containerColor =
                                                    if (isSecondary) {
                                                        Color(0xFF1DB954).copy(alpha = 0.25f)
                                                    } else {
                                                        Color.White.copy(alpha = 0.12f)
                                                    },
                                                contentColor = colors.content,
                                            ),
                                        modifier = Modifier.padding(end = 6.dp),
                                    ) {
                                        Text(
                                            text = if (isSecondary) "✓ Added" else "+ Add",
                                            style = typo().labelSmall,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                        onClick = {
                            if (isDisconnectedBt) {
                                if (!isConnectingBt) {
                                    connectingBtIds = connectingBtIds + output.id
                                    onSelectOutput(output)
                                    scope.launch {
                                        kotlinx.coroutines.delay(5_800L)
                                        connectingBtIds = connectingBtIds - output.id
                                        if (outputs.any { it.id == output.id }) {
                                            showToast(
                                                "Couldn't connect ${output.name}. For Alexa/Echo, say \"Alexa, disconnect\" then \"Alexa, connect to my computer\".",
                                                duration = ToastDuration.Long,
                                                gravity = ToastGravity.Bottom,
                                            )
                                        }
                                    }
                                }
                            } else if (isSecondary) {
                                mediaPlayer.toggleSecondaryAudioOutput(output.id)
                            } else {
                                // Coming back from a receiver: end the Cast session first, or the pick
                                // would route a local player that is not the one playing.
                                if (castState.isRemote) cast.disconnect()
                                onSelectOutput(output)
                                closeSheet()
                            }
                        },
                    )
                    if (isSecondary) {
                        val currentDelay = outputDelaysMs[output.id] ?: 0
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 78.dp, end = 20.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Speaker sync:",
                                style = typo().bodySmall,
                                color = colors.subtitle,
                            )
                            TextButton(onClick = { mediaPlayer.setAudioOutputDelayMs(output.id, currentDelay - 20) }) {
                                Text("−20ms", style = typo().labelSmall, color = colors.content)
                            }
                            Text(
                                text = "${currentDelay} ms",
                                style = typo().labelSmall,
                                color = colors.content,
                            )
                            TextButton(onClick = { mediaPlayer.setAudioOutputDelayMs(output.id, currentDelay + 20) }) {
                                Text("+20ms", style = typo().labelSmall, color = colors.content)
                            }
                        }
                    }
                }
                    if (systemMultiSpeakerLauncher != null) {
                        val hubPeers = handoffPeers.filter { it.speakers.isNotEmpty() }
                        hubPeers.forEach { hub ->
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                thickness = 1.dp,
                                color = Color.White.copy(alpha = 0.10f),
                            )
                            Text(
                                text = "${hub.deviceName} · Multi-Speaker Hub",
                                style = typo().bodySmall,
                                color = colors.subtitle,
                                modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 20.dp, top = 4.dp),
                            )
                            hub.speakers.forEach { spk ->
                                val active = spk.isActive || spk.isSecondary
                                OutputRow(
                                    icon = SimpIcons.Speaker,
                                    name = spk.name,
                                    status =
                                        when {
                                            spk.isSecondary -> "Synced Multi-Speaker (${spk.delayMs} ms)"
                                            spk.isActive -> "Primary PC Speaker"
                                            else -> "Ready on ${hub.deviceName}"
                                        },
                                    selected = active,
                                    colors = colors,
                                    trailingAction = {
                                        FilledTonalButton(
                                            onClick = {
                                                scope.launch {
                                                    if (!wholeHomeState.isActive && !hub.isPlaying) {
                                                        wholeHomeManager.startWholeHomePlayback(setOf(hub.deviceId))
                                                    }
                                                    val ok =
                                                        handoffManager.sendRemoteSpeakerCommand(
                                                            hub,
                                                            RemoteSpeakerCommand("toggle", spk.id),
                                                        )
                                                    if (!ok) {
                                                        showToast(
                                                            "Could not reach ${hub.deviceName}",
                                                            duration = ToastDuration.Short,
                                                            gravity = ToastGravity.Bottom,
                                                        )
                                                    }
                                                }
                                            },
                                            colors =
                                                ButtonDefaults.filledTonalButtonColors(
                                                    containerColor =
                                                        if (spk.isSecondary) {
                                                            Color(0xFF1DB954).copy(alpha = 0.25f)
                                                        } else {
                                                            Color.White.copy(alpha = 0.12f)
                                                        },
                                                    contentColor = colors.content,
                                                ),
                                            modifier = Modifier.padding(end = 6.dp),
                                        ) {
                                            Text(
                                                text = if (spk.isSecondary) "✓ Added" else "+ Add",
                                                style = typo().labelSmall,
                                            )
                                        }
                                    },
                                    onClick = {
                                        scope.launch {
                                            if (!wholeHomeState.isActive && !hub.isPlaying) {
                                                wholeHomeManager.startWholeHomePlayback(setOf(hub.deviceId))
                                            }
                                            handoffManager.sendRemoteSpeakerCommand(
                                                hub,
                                                RemoteSpeakerCommand(if (spk.isActive) "toggle" else "select", spk.id),
                                            )
                                        }
                                    },
                                )
                                if (spk.isSecondary) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(start = 78.dp, end = 20.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text("Speaker sync:", style = typo().bodySmall, color = colors.subtitle)
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    handoffManager.sendRemoteSpeakerCommand(
                                                        hub,
                                                        RemoteSpeakerCommand("delay", spk.id, spk.delayMs - 20),
                                                    )
                                                }
                                            },
                                        ) {
                                            Text("−20ms", style = typo().labelSmall, color = colors.content)
                                        }
                                        Text("${spk.delayMs} ms", style = typo().labelSmall, color = colors.content)
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    handoffManager.sendRemoteSpeakerCommand(
                                                        hub,
                                                        RemoteSpeakerCommand("delay", spk.id, spk.delayMs + 20),
                                                    )
                                                }
                                            },
                                        ) {
                                            Text("+20ms", style = typo().labelSmall, color = colors.content)
                                        }
                                    }
                                }
                            }
                        }
                        OutputRow(
                            icon = SimpIcons.Speaker,
                            name = "Multi-Speaker (Dual Audio / Auracast)",
                            status = "Samsung S23: swipe down → Media output → check both speakers",
                            selected = outputs.count { it.isActive } > 1,
                            colors = colors,
                            onClick = {
                                if (castState.isRemote) cast.disconnect()
                                // Clear single-speaker pin so Samsung Dual Audio / Auracast controls all BT speakers.
                                mediaPlayer.selectAudioOutput(null)
                                systemMultiSpeakerLauncher()
                                closeSheet()
                            },
                        )
                    }
                if (cast.receivers.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    Text(
                        text = stringResource(Res.string.audio_output_cast),
                        style = typo().bodySmall,
                        color = colors.subtitle,
                        modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 20.dp, top = 4.dp),
                    )
                    cast.receivers.forEach { receiver ->
                        OutputRow(
                            icon = SimpIcons.MusicCast,
                            name = receiver.name,
                            status = if (receiver.isConnected) stringResource(Res.string.audio_output_playing_here) else null,
                            selected = receiver.isConnected,
                            colors = colors,
                            onClick = { if (!receiver.isConnected) cast.connect(receiver.id) },
                        )
                    }
                }
                if (smartSpeakers.isNotEmpty() || smartSpeakerState.isCastingToSpeaker || smartSpeakerState.isScanning) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 20.dp, top = 4.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Smart Home Speakers (Sonos / DLNA)",
                            style = typo().bodySmall,
                            color = colors.subtitle,
                        )
                        TextButton(onClick = { smartSpeakerManager.scanForSpeakers() }) {
                            Text(
                                text = if (smartSpeakerState.isScanning) "Scanning…" else "Rescan",
                                color = colors.subtitle,
                                style = typo().bodySmall,
                            )
                        }
                    }
                    smartSpeakerState.activeSpeaker?.let { active ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${active.friendlyName} · ${smartSpeakerState.volumePercent}%",
                                    style = typo().labelSmall,
                                    color = colors.content,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (smartSpeakerState.isPlaying) "Playing ${smartSpeakerState.trackTitle}" else "Paused",
                                    style = typo().bodySmall,
                                    color = colors.subtitle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { scope.launch { smartSpeakerManager.togglePlayPause() } }) {
                                Text(if (smartSpeakerState.isPlaying) "Pause" else "Play", color = colors.content, style = typo().labelSmall)
                            }
                            if (active.renderingControlUrl != null) {
                                TextButton(onClick = { scope.launch { smartSpeakerManager.setVolume(smartSpeakerState.volumePercent - 10) } }) {
                                    Text("−", color = colors.content, style = typo().labelMedium)
                                }
                                TextButton(onClick = { scope.launch { smartSpeakerManager.setVolume(smartSpeakerState.volumePercent + 10) } }) {
                                    Text("+", color = colors.content, style = typo().labelMedium)
                                }
                            }
                            TextButton(onClick = { scope.launch { smartSpeakerManager.stopCasting() } }) {
                                Text("Stop", color = colors.content, style = typo().labelSmall)
                            }
                        }
                    }
                    smartSpeakers.forEach { speaker ->
                        val isConnected = smartSpeakerState.activeSpeaker?.udn == speaker.udn
                        OutputRow(
                            icon = SimpIcons.Speaker,
                            name = speaker.friendlyName,
                            status =
                                if (isConnected) {
                                    stringResource(Res.string.audio_output_playing_here)
                                } else {
                                    speaker.ecosystemLabel
                                },
                            selected = isConnected,
                            colors = colors,
                            onClick = {
                                scope.launch {
                                    val res = smartSpeakerManager.castCurrentTrackTo(speaker)
                                    showToast(
                                        res.getOrElse { it.message ?: "Speaker connection failed" },
                                        duration = ToastDuration.Short,
                                        gravity = ToastGravity.Bottom,
                                    )
                                    if (res.isSuccess) closeSheet()
                                }
                            },
                        )
                    }
                }
                if (handoffPeers.isNotEmpty() || wholeHomeState.isActive) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 20.dp, top = 4.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text =
                                if (isCloudConnected) {
                                    "SimpMusic Connect · Cloud & Wi-Fi Live"
                                } else {
                                    "SimpMusic Connect · Wi-Fi Handoff"
                                },
                            style = typo().bodySmall,
                            color = colors.subtitle,
                            modifier = Modifier.weight(1f),
                        )
                        if (wholeHomeState.isActive) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        wholeHomeManager.disbandOrLeaveGroup()
                                        showToast("Stopped Whole-Home Audio", duration = ToastDuration.Short, gravity = ToastGravity.Bottom)
                                    }
                                },
                            ) {
                                Text("Stop Group", color = colors.content, style = typo().labelSmall)
                            }
                        } else if (handoffPeers.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        val res = wholeHomeManager.startWholeHomePlayback()
                                        showToast(
                                            res.getOrElse { it.message ?: "Whole-Home sync failed" },
                                            duration = ToastDuration.Short,
                                            gravity = ToastGravity.Bottom,
                                        )
                                        if (res.isSuccess) closeSheet()
                                    }
                                },
                            ) {
                                Text("Play All Rooms", color = colors.content, style = typo().labelSmall)
                            }
                        }
                    }
                    if (wholeHomeState.isActive) {
                        Text(
                            text =
                                if (wholeHomeState.role == WholeHomeRole.LEADER) {
                                    "Whole-Home Group active · ${wholeHomeState.groupName}"
                                } else {
                                    "Synced to ${wholeHomeState.leaderDeviceName.orEmpty()}"
                                },
                            style = typo().bodySmall,
                            color = colors.content,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 2.dp),
                        )
                    }
                    handoffPeers.forEach { peer ->
                        val peerIcon = if (peer.platform == "ANDROID") SimpIcons.Smartphone else SimpIcons.Speaker
                        val inGroup = peer.deviceId in wholeHomeState.groupedPeerIds
                        val transportBadge =
                            when {
                                peer.isCloudPeer && peer.host.isNotBlank() -> "Cloud + Wi-Fi"
                                peer.isCloudPeer -> "Cloud Connect"
                                else -> "Wi-Fi"
                            }
                        val subtitle =
                            when {
                                inGroup -> "In Whole-Home Group"
                                peer.nowPlayingTitle.isNotBlank() && peer.isPlaying ->
                                    "Playing: ${peer.nowPlayingTitle} · $transportBadge"
                                peer.nowPlayingTitle.isNotBlank() ->
                                    "Paused: ${peer.nowPlayingTitle} · $transportBadge"
                                else -> "Ready · $transportBadge"
                            }
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                                    .clickable { wholeHomeManager.togglePeerInGroup(peer) }
                                    .padding(horizontal = 20.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                Icon(imageVector = peerIcon, contentDescription = null, tint = colors.content, modifier = Modifier.size(22.dp))
                            }
                            Column(modifier = Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(text = peer.deviceName, style = typo().labelSmall, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(text = subtitle, style = typo().bodySmall, color = colors.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(
                                onClick = {
                                    scope.launch {
                                        val res = handoffManager.sendPlaybackTo(peer)
                                        showToast(
                                            res.getOrElse { it.message ?: "Handoff failed" },
                                            duration = ToastDuration.Short,
                                            gravity = ToastGravity.Bottom,
                                        )
                                        if (res.isSuccess) closeSheet()
                                    }
                                },
                            ) {
                                Text("Send", color = colors.content, style = typo().labelSmall)
                            }
                            if (peer.nowPlayingTitle.isNotBlank()) {
                                if (peer.isCloudPeer) {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                val ok = handoffManager.sendRemoteControl(peer, action = "toggle")
                                                showToast(
                                                    if (ok) {
                                                        if (peer.isPlaying) "Paused ${peer.deviceName}" else "Resumed ${peer.deviceName}"
                                                    } else {
                                                        "Could not control ${peer.deviceName}"
                                                    },
                                                    duration = ToastDuration.Short,
                                                    gravity = ToastGravity.Bottom,
                                                )
                                            }
                                        },
                                    ) {
                                        Text(
                                            if (peer.isPlaying) "Pause" else "Play",
                                            color = colors.content,
                                            style = typo().labelSmall,
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val res = handoffManager.pullPlaybackFrom(peer)
                                            showToast(
                                                res.getOrElse { it.message ?: "Pull failed" },
                                                duration = ToastDuration.Short,
                                                gravity = ToastGravity.Bottom,
                                            )
                                            if (res.isSuccess) closeSheet()
                                        }
                                    },
                                ) {
                                    Text("Pull", color = colors.content, style = typo().labelSmall)
                                }
                            }
                        }
                    }
                }
                deviceVolumeController?.let { controller ->
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                        thickness = 1.dp,
                        color = Color.White.copy(alpha = 0.10f),
                    )
                    AppleMusicVolumeRow(controller = controller, modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp))
                }
                Spacer(
                    modifier =
                        Modifier.height(
                            with(localDensity) { WindowInsets.systemBars.getBottom(localDensity).toDp() } + 12.dp,
                        ),
                )
            }
        }
    }
}

// One output: the ⋯ sheet's ActionButton metrics (48dp icon box, labelSmall), with a status line
// under the name and a tick on the one playing.
@Composable
private fun OutputRow(
    icon: ImageVector,
    name: String,
    status: String?,
    selected: Boolean,
    colors: SurfaceDarkColors,
    trailingAction: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(60.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Icon(imageVector = icon, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
            Text(text = name, style = typo().labelSmall, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (status != null) {
                Text(text = status, style = typo().bodySmall, color = colors.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailingAction != null) {
            trailingAction()
        }
        AnimatedVisibility(visible = selected, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
            Icon(imageVector = SimpIcons.Check, contentDescription = null, tint = colors.content, modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * What to call an output. A backend leaves the name blank when all it has is meaningless — the
 * desktop's "auto", or a wire reporting the phone's own model — and the kind names it instead.
 */
@Composable
internal fun AudioOutput.displayName(): String =
    name.ifBlank {
        when (kind) {
            AudioOutputKind.DEVICE_SPEAKER -> stringResource(Res.string.audio_output_system_default)
            AudioOutputKind.WIRED -> stringResource(Res.string.audio_output_wired)
            AudioOutputKind.BLUETOOTH -> stringResource(Res.string.audio_output_bluetooth)
            AudioOutputKind.USB -> stringResource(Res.string.audio_output_usb)
            AudioOutputKind.HDMI -> stringResource(Res.string.audio_output_hdmi)
            AudioOutputKind.OTHER -> stringResource(Res.string.audio_output_system_default)
        }
    }

// The second line under a device that is not playing: what kind of connection it is, when the name
// alone does not say so.
@Composable
private fun AudioOutput.kindLabel(): String? =
    when (kind) {
        AudioOutputKind.BLUETOOTH -> stringResource(Res.string.audio_output_bluetooth)
        AudioOutputKind.USB -> if (name.isNotBlank()) stringResource(Res.string.audio_output_usb) else null
        AudioOutputKind.HDMI -> if (name.isNotBlank()) stringResource(Res.string.audio_output_hdmi) else null
        else -> null
    }

private fun AudioOutput.icon(): ImageVector =
    when (kind) {
        // The phone's own speaker on Android; the system default on desktop, which is a computer.
        AudioOutputKind.DEVICE_SPEAKER -> if (getPlatform() != Platform.Desktop) SimpIcons.Smartphone else SimpIcons.Speaker
        AudioOutputKind.WIRED, AudioOutputKind.BLUETOOTH, AudioOutputKind.USB -> SimpIcons.Headphones
        AudioOutputKind.HDMI, AudioOutputKind.OTHER -> SimpIcons.Speaker
    }
