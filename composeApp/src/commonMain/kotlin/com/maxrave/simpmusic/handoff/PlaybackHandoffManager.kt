package com.maxrave.simpmusic.handoff

import com.maxrave.common.Config
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.repository.AccountRepository
import com.maxrave.logger.Logger
import com.maxrave.simpmusic.handoff.PlaybackHandoffSettings.effectiveHandoffDeviceName
import com.maxrave.simpmusic.handoff.PlaybackHandoffSettings.playbackHandoffEnabledFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private const val TAG = "PlaybackHandoff"
private const val PEER_STALE_MS = 35_000L
private const val PERIODIC_PING_INTERVAL_MS = 12_000L
private const val CLOUD_STATE_HEARTBEAT_MS = 10_000L
private const val CLOUD_ACK_TIMEOUT_MS = 3_500L

expect class PlaybackHandoffTransport() {
    fun defaultDeviceName(): String

    fun platformLabel(): String

    fun startServer(
        preferredPort: Int,
        beaconProvider: () -> HandoffBeacon,
        onGetState: (pauseLocal: Boolean) -> HandoffPlaybackSnapshot?,
        onReceiveTransfer: (HandoffPlaybackSnapshot) -> Unit,
        onPeerDiscovered: (HandoffPeer) -> Unit,
        onReceiveCustomPost: (path: String, body: String) -> Boolean = { _, _ -> false },
    ): Int

    fun broadcastDiscoverPing()

    suspend fun sendSnapshot(
        peer: HandoffPeer,
        snapshot: HandoffPlaybackSnapshot,
    ): Boolean

    suspend fun sendCustomPost(
        peer: HandoffPeer,
        path: String,
        body: String,
    ): Boolean

    suspend fun pullSnapshot(
        peer: HandoffPeer,
        pauseRemote: Boolean = true,
    ): HandoffPlaybackSnapshot?

    fun stopServer()
}

/**
 * Coordinates Spotify Connect-style Phone <-> PC Playback Handoff & Live Remote Control.
 *
 * Dual-layer transport (strictly isolated to the signed-in YouTube or Spotify account):
 *  1. **Cloudflare Connect WebSocket (`ConnectRoom` Durable Object)**: Works across Wi-Fi & 4G/5G
 *     with real-time presence, millisecond-compensated playback transfer, and live remote controls.
 *  2. **Local Wi-Fi LAN (UDP + HTTP)**: Sub-50ms local discovery & direct transfer on the same Wi-Fi,
 *     filtered by matching hashed `accountKey` so other users on the Wi-Fi never appear.
 */
@OptIn(ExperimentalTime::class)
class PlaybackHandoffManager(
    private val mediaPlayerHandler: MediaPlayerHandler,
    private val dataStoreManager: DataStoreManager,
    private val transport: PlaybackHandoffTransport = PlaybackHandoffTransport(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val accountRepository: AccountRepository? = null,
    private val cloudTransport: ConnectCloudTransport = ConnectCloudTransport(),
) {
    val localDeviceId: String = "sm-${Random.nextLong().toULong().toString(16)}"

    private val _peers = MutableStateFlow<List<HandoffPeer>>(emptyList())
    val peers: StateFlow<List<HandoffPeer>> = _peers.asStateFlow()

    private val _lanPeers = MutableStateFlow<Map<String, HandoffPeer>>(emptyMap())
    private val _cloudPeers = MutableStateFlow<Map<String, HandoffPeer>>(emptyMap())

    private val _boundPort = MutableStateFlow(0)
    val boundPort: StateFlow<Int> = _boundPort.asStateFlow()

    private val _accountRoomKey = MutableStateFlow<String?>(null)
    val accountRoomKey: StateFlow<String?> = _accountRoomKey.asStateFlow()

    private val _isCloudConnected = MutableStateFlow(false)
    val isCloudConnected: StateFlow<Boolean> = _isCloudConnected.asStateFlow()

    private val _activeConnectDeviceId = MutableStateFlow<String?>(null)
    val activeConnectDeviceId: StateFlow<String?> = _activeConnectDeviceId.asStateFlow()

    private val _lastStatusMessage = MutableStateFlow<String?>(null)
    val lastStatusMessage: StateFlow<String?> = _lastStatusMessage.asStateFlow()

    @Volatile
    private var cachedDeviceName: String = transport.defaultDeviceName()

    @Volatile
    private var activeRoomCodeProvider: () -> String? = { null }

    @Volatile
    private var wholeHomeGroupIdProvider: () -> String? = { null }

    @Volatile
    private var customPostHandlers: Map<String, (String) -> Boolean> = emptyMap()

    @Volatile
    private var pendingTransferAcks: Map<String, CompletableDeferred<Boolean>> = emptyMap()

    @Volatile
    private var pendingControlAcks: Map<String, CompletableDeferred<Boolean>> = emptyMap()

    @Volatile
    private var pendingPullDeferred: CompletableDeferred<HandoffPlaybackSnapshot?>? = null

    fun currentDeviceName(): String = cachedDeviceName

    fun registerBeaconProviders(
        roomCodeProvider: (() -> String?)? = null,
        groupIdProvider: (() -> String?)? = null,
    ) {
        if (roomCodeProvider != null) activeRoomCodeProvider = roomCodeProvider
        if (groupIdProvider != null) wholeHomeGroupIdProvider = groupIdProvider
    }

    fun registerCustomPostHandler(
        pathPrefix: String,
        handler: (String) -> Boolean,
    ) {
        customPostHandlers = customPostHandlers + (pathPrefix to handler)
    }

    suspend fun sendCustomPostToPeer(
        peer: HandoffPeer,
        path: String,
        body: String,
    ): Boolean = runCatching { transport.sendCustomPost(peer, path, body) }.getOrDefault(false)

    suspend fun sendRemoteSpeakerCommand(
        peer: HandoffPeer,
        command: RemoteSpeakerCommand,
    ): Boolean {
        val body = PlaybackHandoffWire.json.encodeToString(RemoteSpeakerCommand.serializer(), command)
        val lanOk =
            if (peer.host.isNotBlank() && peer.httpPort > 0) {
                sendCustomPostToPeer(peer, PlaybackHandoffWire.REMOTE_SPEAKER_PATH, body)
            } else {
                false
            }
        if (lanOk) {
            delay(250L)
            runCatching { transport.broadcastDiscoverPing() }
            return true
        }
        return sendRemoteControl(peer = peer, action = "speaker", speakerCommand = command)
    }

    /**
     * Sends a Spotify Connect-style remote playback command ("play", "pause", "toggle",
     * "next", "prev", "seek", "pull", "speaker") over the Cloudflare Connect WebSocket.
     */
    suspend fun sendRemoteControl(
        peer: HandoffPeer,
        action: String,
        positionMs: Long? = null,
        speakerCommand: RemoteSpeakerCommand? = null,
    ): Boolean {
        if (!cloudTransport.isConnected()) return false
        val requestId = "ctrl-${Random.nextLong().toULong().toString(16)}"
        val ack = CompletableDeferred<Boolean>()
        pendingControlAcks = pendingControlAcks + (requestId to ack)
        val payload =
            PlaybackHandoffWire.json.encodeToString(
                ConnectOutboundControl.serializer(),
                ConnectOutboundControl(
                    requestId = requestId,
                    targetDeviceId = peer.deviceId,
                    action = action,
                    positionMs = positionMs,
                    speakerCommand = speakerCommand,
                ),
            )
        val sent = cloudTransport.send(payload)
        if (!sent) {
            pendingControlAcks = pendingControlAcks - requestId
            return false
        }
        val delivered = withTimeoutOrNull(CLOUD_ACK_TIMEOUT_MS) { ack.await() } ?: false
        pendingControlAcks = pendingControlAcks - requestId
        return delivered
    }

    private var lifecycleJob: Job? = null
    private var accountObserverJob: Job? = null
    private var cloudReconnectJob: Job? = null
    private var cloudStatePushJob: Job? = null
    private var pruneJob: Job? = null

    @Volatile
    private var transportStarted: Boolean = false

    @Volatile
    private var handoffEnabled: Boolean = true

    fun start() {
        if (lifecycleJob?.isActive == true) return
        lifecycleJob =
            scope.launch {
                cachedDeviceName =
                    runCatching {
                        dataStoreManager.effectiveHandoffDeviceName(transport.defaultDeviceName())
                    }.getOrDefault(transport.defaultDeviceName())

                dataStoreManager
                    .playbackHandoffEnabledFlow()
                    .distinctUntilChanged()
                    .collect { enabled ->
                        handoffEnabled = enabled
                        if (enabled) {
                            startTransportInternal()
                            startAccountAndCloudSync()
                        } else {
                            stopCloudSync()
                            stopTransportInternal()
                        }
                    }
            }
    }

    private fun startAccountAndCloudSync() {
        if (accountObserverJob?.isActive == true) return
        val ytEmailFlow =
            accountRepository?.getUsedGoogleAccount()?.map { it?.email } ?: flowOf(null)
        val spIdentityFlow =
            combine(
                dataStoreManager.spotifyOAuthRefreshToken,
                dataStoreManager.spdc,
            ) { refresh, spdc ->
                refresh.takeIf { it.isNotBlank() } ?: spdc.takeIf { it.isNotBlank() }
            }
        accountObserverJob =
            scope.launch {
                combine(ytEmailFlow, spIdentityFlow) { ytEmail, spId ->
                    ConnectAccountKey.deriveRoomKey(
                        youtubeEmail = ytEmail,
                        spotifyIdentity = spId,
                    )
                }.distinctUntilChanged().collect { roomKey ->
                    _accountRoomKey.value = roomKey
                    if (roomKey == null || !handoffEnabled) {
                        disconnectCloudSocket()
                        _cloudPeers.value = emptyMap()
                        recomputeMergedPeers()
                    } else {
                        connectCloudLoop(roomKey)
                    }
                }
            }

        // Push live state updates to ConnectRoom whenever track or play/pause changes.
        if (cloudStatePushJob?.isActive != true) {
            cloudStatePushJob =
                scope.launch {
                    launch {
                        combine(
                            mediaPlayerHandler.nowPlayingState.map { np ->
                                Triple(
                                    np.songEntity?.videoId ?: np.track?.videoId ?: "",
                                    np.songEntity?.title ?: np.track?.title ?: "",
                                    np.songEntity?.artistName?.joinToString(", ")
                                        ?: np.track?.artists?.joinToString(", ") { it.name }
                                        ?: "",
                                )
                            },
                            mediaPlayerHandler.controlState.map { it.isPlaying },
                        ) { trackKey, isPlaying ->
                            trackKey to isPlaying
                        }.distinctUntilChanged().collect {
                            pushLocalStateToCloud()
                        }
                    }
                    // Periodic heartbeat while playing so other devices stay millisecond-accurate.
                    while (true) {
                        delay(CLOUD_STATE_HEARTBEAT_MS)
                        if (cloudTransport.isConnected() && mediaPlayerHandler.controlState.value.isPlaying) {
                            pushLocalStateToCloud()
                        }
                    }
                }
        }
    }

    private fun connectCloudLoop(roomKey: String) {
        cloudReconnectJob?.cancel()
        cloudReconnectJob =
            scope.launch {
                var backoffMs = 2_000L
                while (handoffEnabled && _accountRoomKey.value == roomKey) {
                    val closedSignal = CompletableDeferred<String>()
                    val wsUrl = buildConnectWsUrl(roomKey)
                    cloudTransport.connect(
                        wsUrl = wsUrl,
                        onOpen = {
                            _isCloudConnected.value = true
                            backoffMs = 2_000L
                            Logger.i(TAG, "SimpMusic Connect cloud WS connected (room=${roomKey.take(12)}...)")
                            pushLocalStateToCloud()
                        },
                        onMessage = { raw ->
                            handleCloudMessage(raw)
                        },
                        onClosed = { reason ->
                            _isCloudConnected.value = false
                            if (!closedSignal.isCompleted) closedSignal.complete(reason)
                        },
                    )
                    closedSignal.await()
                    if (!handoffEnabled || _accountRoomKey.value != roomKey) break
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                }
            }
    }

    private fun buildConnectWsUrl(roomKey: String): String {
        val safeName = urlEncodeQuery(cachedDeviceName)
        val safePlatform = urlEncodeQuery(transport.platformLabel())
        return "${ConnectCloudConfig.DEFAULT_WS_URL}?room=$roomKey&deviceId=$localDeviceId&deviceName=$safeName&platform=$safePlatform"
    }

    private fun urlEncodeQuery(raw: String): String =
        buildString {
            for (ch in raw) {
                when {
                    ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' -> append(ch)
                    ch == ' ' -> append("%20")
                    else -> {
                        for (b in ch.toString().encodeToByteArray()) {
                            val hi = (b.toInt() ushr 4) and 0xf
                            val lo = b.toInt() and 0xf
                            append('%')
                            append("0123456789ABCDEF"[hi])
                            append("0123456789ABCDEF"[lo])
                        }
                    }
                }
            }
        }

    private fun pushLocalStateToCloud() {
        if (!cloudTransport.isConnected()) return
        val device = buildCloudDevicePayload()
        val msg =
            PlaybackHandoffWire.json.encodeToString(
                ConnectOutboundHello.serializer(),
                ConnectOutboundHello(type = "state", device = device),
            )
        cloudTransport.send(msg)
    }

    private fun buildCloudDevicePayload(): ConnectDevicePayload {
        val np = mediaPlayerHandler.nowPlayingState.value
        val title = np.songEntity?.title ?: np.track?.title ?: ""
        val artist =
            np.songEntity?.artistName?.joinToString(", ")
                ?: np.track?.artists?.joinToString(", ") { it.name }
                ?: ""
        val videoId = np.songEntity?.videoId ?: np.track?.videoId ?: ""
        val thumb = np.songEntity?.thumbnails ?: np.track?.thumbnails?.lastOrNull()?.url ?: ""
        val posMs = runCatching { mediaPlayerHandler.player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val durMs = runCatching { mediaPlayerHandler.player.duration.coerceAtLeast(0L) }.getOrDefault(0L)
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val beacon = buildLocalBeacon()
        return ConnectDevicePayload(
            deviceId = localDeviceId,
            deviceName = cachedDeviceName,
            platform = transport.platformLabel(),
            nowPlayingTitle = title,
            nowPlayingArtist = artist,
            videoId = videoId,
            thumbnailUrl = thumb,
            positionMs = posMs,
            durationMs = durMs,
            timestampUtcMs = nowMs,
            isPlaying = mediaPlayerHandler.controlState.value.isPlaying,
            activeRoomCode = beacon.activeRoomCode,
            wholeHomeGroupId = beacon.wholeHomeGroupId,
            speakers = beacon.speakers,
            lastSeenMs = nowMs,
        )
    }

    internal fun handleCloudMessage(raw: String) {
        val msg =
            runCatching {
                PlaybackHandoffWire.json.decodeFromString(ConnectInboundMessage.serializer(), raw)
            }.getOrNull() ?: return

        when (msg.type) {
            "presence" -> {
                _activeConnectDeviceId.value = msg.activeDeviceId
                val roomKey = _accountRoomKey.value.orEmpty()
                val nowMs = Clock.System.now().toEpochMilliseconds()
                val cloudMap =
                    msg.devices
                        .filter { it.deviceId.isNotBlank() && it.deviceId != localDeviceId }
                        .associate { d ->
                            d.deviceId to
                                HandoffPeer(
                                    deviceId = d.deviceId,
                                    deviceName = d.deviceName,
                                    platform = d.platform,
                                    host = "",
                                    httpPort = 0,
                                    nowPlayingTitle = d.nowPlayingTitle,
                                    nowPlayingArtist = d.nowPlayingArtist,
                                    isPlaying = d.isPlaying,
                                    lastSeenMs = nowMs,
                                    activeRoomCode = d.activeRoomCode,
                                    wholeHomeGroupId = d.wholeHomeGroupId,
                                    speakers = d.speakers,
                                    accountKey = roomKey,
                                    isCloudPeer = true,
                                    videoId = d.videoId,
                                    thumbnailUrl = d.thumbnailUrl,
                                    positionMs = d.positionMs,
                                    durationMs = d.durationMs,
                                    timestampUtcMs = d.timestampUtcMs,
                                    isActiveConnectDevice = d.deviceId == msg.activeDeviceId,
                                )
                        }
                _cloudPeers.value = cloudMap
                recomputeMergedPeers()
            }

            "transfer" -> {
                val snap = msg.snapshot ?: return
                val pullWaiter = pendingPullDeferred
                if (pullWaiter != null && !pullWaiter.isCompleted) {
                    pendingPullDeferred = null
                    pullWaiter.complete(snap)
                    return
                }
                // Spotify Connect millisecond compensation for transit latency.
                val nowMs = Clock.System.now().toEpochMilliseconds()
                val baseUtc = snap.timestampUtcMs.takeIf { it > 0L } ?: msg.serverTimestampUtcMs
                val driftMs =
                    if (snap.isPlaying && baseUtc > 0L) {
                        (nowMs - baseUtc).coerceIn(0L, 5_000L)
                    } else {
                        0L
                    }
                applyIncomingSnapshot(snap.copy(positionMs = snap.positionMs + driftMs))
            }

            "transfer_ack" -> {
                val reqId = msg.requestId ?: return
                pendingTransferAcks[reqId]?.complete(msg.delivered)
            }

            "control" -> {
                handleIncomingCloudControl(msg)
            }

            "control_ack" -> {
                val reqId = msg.requestId ?: return
                pendingControlAcks[reqId]?.complete(msg.delivered)
            }
        }
    }

    private fun handleIncomingCloudControl(msg: ConnectInboundMessage) {
        scope.launch {
            when (msg.action) {
                "play" -> {
                    if (!mediaPlayerHandler.controlState.value.isPlaying) {
                        runCatching { mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause) }
                    }
                }
                "pause" -> {
                    if (mediaPlayerHandler.controlState.value.isPlaying) {
                        runCatching { mediaPlayerHandler.player.pause() }
                    }
                }
                "toggle" -> {
                    runCatching { mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause) }
                }
                "next" -> {
                    runCatching { mediaPlayerHandler.onPlayerEvent(PlayerEvent.Next) }
                }
                "prev" -> {
                    runCatching { mediaPlayerHandler.onPlayerEvent(PlayerEvent.Previous) }
                }
                "seek" -> {
                    val targetPos = msg.positionMs ?: return@launch
                    runCatching { mediaPlayerHandler.player.seekTo(targetPos.coerceAtLeast(0L)) }
                }
                "pull" -> {
                    val fromId = msg.fromDeviceId ?: return@launch
                    val snap = buildCurrentSnapshot() ?: return@launch
                    if (mediaPlayerHandler.controlState.value.isPlaying) {
                        runCatching { mediaPlayerHandler.player.pause() }
                    }
                    val reqId = "pull-${Random.nextLong().toULong().toString(16)}"
                    val transferMsg =
                        PlaybackHandoffWire.json.encodeToString(
                            ConnectOutboundTransfer.serializer(),
                            ConnectOutboundTransfer(
                                requestId = reqId,
                                targetDeviceId = fromId,
                                snapshot = snap,
                            ),
                        )
                    cloudTransport.send(transferMsg)
                }
                "speaker" -> {
                    val cmd = msg.speakerCommand ?: return@launch
                    val raw = PlaybackHandoffWire.json.encodeToString(RemoteSpeakerCommand.serializer(), cmd)
                    handleRemoteSpeakerPost(raw)
                }
            }
            delay(150L)
            pushLocalStateToCloud()
        }
    }

    private fun disconnectCloudSocket() {
        cloudReconnectJob?.cancel()
        cloudReconnectJob = null
        _isCloudConnected.value = false
        cloudTransport.disconnect()
    }

    private fun stopCloudSync() {
        accountObserverJob?.cancel()
        accountObserverJob = null
        cloudStatePushJob?.cancel()
        cloudStatePushJob = null
        disconnectCloudSocket()
        _cloudPeers.value = emptyMap()
        recomputeMergedPeers()
    }

    fun refreshPeers() {
        scope.launch {
            cachedDeviceName =
                runCatching {
                    dataStoreManager.effectiveHandoffDeviceName(transport.defaultDeviceName())
                }.getOrDefault(transport.defaultDeviceName())
            if (_boundPort.value <= 0) {
                startTransportInternal()
            }
            pruneStalePeers()
            runCatching { transport.broadcastDiscoverPing() }
            if (cloudTransport.isConnected()) {
                pushLocalStateToCloud()
            } else {
                _accountRoomKey.value?.let { key ->
                    if (handoffEnabled && cloudReconnectJob?.isActive != true) {
                        connectCloudLoop(key)
                    }
                }
            }
        }
    }

    fun buildCurrentSnapshot(): HandoffPlaybackSnapshot? {
        val queue = mediaPlayerHandler.queueData.value?.data
        val tracks = queue?.listTracks.orEmpty()
        val nowTrack = mediaPlayerHandler.nowPlayingState.value.track
        val resolvedTracks =
            if (tracks.isNotEmpty()) {
                tracks.map { it.toHandoffTrack() }
            } else if (nowTrack != null) {
                listOf(nowTrack.toHandoffTrack())
            } else {
                return null
            }
        val idx = mediaPlayerHandler.currentOrderIndex().coerceIn(0, resolvedTracks.lastIndex)
        val control = mediaPlayerHandler.controlState.value
        val posMs = mediaPlayerHandler.player.currentPosition.coerceAtLeast(0L)
        return HandoffPlaybackSnapshot(
            senderDeviceId = localDeviceId,
            senderDeviceName = cachedDeviceName,
            tracks = resolvedTracks,
            currentIndex = idx,
            positionMs = posMs,
            isPlaying = control.isPlaying,
            isShuffle = control.isShuffle,
            repeatMode = mediaPlayerHandler.player.repeatMode,
            playlistId = queue?.playlistId,
            playlistName = queue?.playlistName,
            playlistTypeName = queue?.playlistType?.name,
            timestampUtcMs = Clock.System.now().toEpochMilliseconds(),
        )
    }

    suspend fun sendPlaybackTo(peer: HandoffPeer): Result<String> {
        val snapshot =
            buildCurrentSnapshot()
                ?: return Result.failure(IllegalStateException("Nothing is playing to hand off."))

        // 1. Try direct local Wi-Fi HTTP first if peer has a LAN host+port.
        var delivered =
            if (peer.host.isNotBlank() && peer.httpPort > 0) {
                runCatching { transport.sendSnapshot(peer, snapshot) }.getOrDefault(false)
            } else {
                false
            }

        // 2. Fall back to Cloudflare Connect WebSocket (works across Wi-Fi / 4G / strict routers).
        if (!delivered && cloudTransport.isConnected()) {
            val requestId = "tx-${Random.nextLong().toULong().toString(16)}"
            val ack = CompletableDeferred<Boolean>()
            pendingTransferAcks = pendingTransferAcks + (requestId to ack)
            val payload =
                PlaybackHandoffWire.json.encodeToString(
                    ConnectOutboundTransfer.serializer(),
                    ConnectOutboundTransfer(
                        requestId = requestId,
                        targetDeviceId = peer.deviceId,
                        snapshot = snapshot,
                    ),
                )
            if (cloudTransport.send(payload)) {
                delivered = withTimeoutOrNull(CLOUD_ACK_TIMEOUT_MS) { ack.await() } ?: false
            }
            pendingTransferAcks = pendingTransferAcks - requestId
        }

        if (!delivered) {
            return Result.failure(IllegalStateException("Could not reach ${peer.deviceName}. Make sure it is open and signed into the same account."))
        }

        // Pause locally after confirming the target accepted playback.
        if (mediaPlayerHandler.controlState.value.isPlaying) {
            runCatching { mediaPlayerHandler.player.pause() }
        }
        pushLocalStateToCloud()
        val msg = "Handed off playback to ${peer.deviceName}"
        _lastStatusMessage.value = msg
        return Result.success(msg)
    }

    suspend fun pullPlaybackFrom(peer: HandoffPeer): Result<String> {
        // 1. Try direct LAN pull if peer is on same Wi-Fi.
        var snapshot =
            if (peer.host.isNotBlank() && peer.httpPort > 0) {
                runCatching { transport.pullSnapshot(peer, pauseRemote = true) }.getOrNull()
            } else {
                null
            }

        // 2. Fall back to Cloudflare Connect pull command over WebSocket.
        if (snapshot == null && cloudTransport.isConnected()) {
            val waiter = CompletableDeferred<HandoffPlaybackSnapshot?>()
            pendingPullDeferred = waiter
            val sent = sendRemoteControl(peer = peer, action = "pull")
            if (sent) {
                snapshot = withTimeoutOrNull(CLOUD_ACK_TIMEOUT_MS) { waiter.await() }
            }
            if (pendingPullDeferred === waiter) {
                pendingPullDeferred = null
            }
        }

        if (snapshot == null) {
            return Result.failure(IllegalStateException("${peer.deviceName} has nothing playing or is unreachable."))
        }
        applyIncomingSnapshot(snapshot)
        val msg = "Continued playback from ${peer.deviceName}"
        _lastStatusMessage.value = msg
        return Result.success(msg)
    }

    fun applyIncomingSnapshot(snapshot: HandoffPlaybackSnapshot) {
        if (snapshot.tracks.isEmpty()) return
        scope.launch {
            try {
                val tracks = snapshot.tracks.map { it.toTrack() }
                val safeIndex = snapshot.currentIndex.coerceIn(0, tracks.lastIndex)
                val targetTrack = tracks[safeIndex]
                val playlistType =
                    snapshot.playlistTypeName?.let { name ->
                        runCatching { PlaylistType.valueOf(name) }.getOrNull()
                    } ?: PlaylistType.PLAYLIST

                mediaPlayerHandler.reset()
                mediaPlayerHandler.setShuffle(snapshot.isShuffle)
                mediaPlayerHandler.player.repeatMode = snapshot.repeatMode
                mediaPlayerHandler.setQueueData(
                    QueueData.Data(
                        listTracks = tracks.toCollection(ArrayList()),
                        firstPlayedTrack = targetTrack,
                        playlistId = snapshot.playlistId ?: "HANDOFF_${snapshot.senderDeviceId}",
                        playlistName = snapshot.playlistName ?: "From ${snapshot.senderDeviceName}",
                        playlistType = playlistType,
                        continuation = null,
                    ),
                )
                mediaPlayerHandler.loadMediaItem(
                    anyTrack = targetTrack,
                    type = Config.PLAYLIST_CLICK,
                    index = safeIndex,
                )
                // Wait briefly for the player to load the track, then seek to exact handoff timestamp.
                if (snapshot.positionMs > 1_000L) {
                    delay(450L)
                    mediaPlayerHandler.player.seekTo(snapshot.positionMs)
                }
                if (!snapshot.isPlaying) {
                    delay(150L)
                    mediaPlayerHandler.onPlayerEvent(PlayerEvent.PlayPause)
                }
                _lastStatusMessage.value = "Playback received from ${snapshot.senderDeviceName}"
                pushLocalStateToCloud()
                Logger.i(TAG, "Applied handoff from ${snapshot.senderDeviceName}: ${targetTrack.title} @ ${snapshot.positionMs}ms")
            } catch (e: Exception) {
                Logger.e(TAG, "Failed to apply incoming handoff: ${e.message}", e)
            }
        }
    }

    private fun startTransportInternal() {
        if (transportStarted && _boundPort.value > 0) return
        transportStarted = true
        val port =
            runCatching {
                transport.startServer(
                    preferredPort = PlaybackHandoffWire.DEFAULT_HTTP_PORT,
                    beaconProvider = { buildLocalBeacon() },
                    onGetState = { pauseLocal ->
                        val snap = buildCurrentSnapshot()
                        if (pauseLocal && snap != null && mediaPlayerHandler.controlState.value.isPlaying) {
                            runCatching { mediaPlayerHandler.player.pause() }
                        }
                        snap
                    },
                    onReceiveTransfer = { snapshot ->
                        applyIncomingSnapshot(snapshot)
                    },
                    onPeerDiscovered = { peer ->
                        if (peer.deviceId == localDeviceId) return@startServer
                        // Enforce same-account isolation on LAN too whenever signed into YouTube or Spotify.
                        val myKey = _accountRoomKey.value
                        if (!myKey.isNullOrBlank() && peer.accountKey.isNotBlank() && peer.accountKey != myKey) {
                            return@startServer
                        }
                        val stamped = peer.copy(lastSeenMs = Clock.System.now().toEpochMilliseconds())
                        _lanPeers.update { it + (stamped.deviceId to stamped) }
                        recomputeMergedPeers()
                    },
                    onReceiveCustomPost = { path, body ->
                        if (path.startsWith(PlaybackHandoffWire.REMOTE_SPEAKER_PATH)) {
                            handleRemoteSpeakerPost(body)
                        } else {
                            val handler =
                                customPostHandlers.entries.firstOrNull { (prefix, _) -> path.startsWith(prefix) }?.value
                            handler?.invoke(body) ?: false
                        }
                    },
                )
            }.getOrDefault(0)
        _boundPort.value = port
        if (port > 0) {
            pruneJob?.cancel()
            pruneJob =
                scope.launch {
                    var elapsedSincePing = 0L
                    while (true) {
                        delay(5_000L)
                        elapsedSincePing += 5_000L
                        pruneStalePeers()
                        if (elapsedSincePing >= PERIODIC_PING_INTERVAL_MS) {
                            elapsedSincePing = 0L
                            runCatching { transport.broadcastDiscoverPing() }
                        }
                    }
                }
            runCatching { transport.broadcastDiscoverPing() }
        } else {
            transportStarted = false
        }
    }

    private fun stopTransportInternal() {
        transportStarted = false
        pruneJob?.cancel()
        pruneJob = null
        runCatching { transport.stopServer() }
        _boundPort.value = 0
        _lanPeers.value = emptyMap()
        recomputeMergedPeers()
    }

    private fun handleRemoteSpeakerPost(rawBody: String): Boolean {
        val cmd =
            runCatching {
                PlaybackHandoffWire.json.decodeFromString(RemoteSpeakerCommand.serializer(), rawBody)
            }.getOrNull() ?: return false
        val player = mediaPlayerHandler.player
        if (!player.multiOutputSupported) return false
        when (cmd.action) {
            "toggle" -> player.toggleSecondaryAudioOutput(cmd.id)
            "select" -> player.selectAudioOutput(cmd.id)
            "delay" -> player.setAudioOutputDelayMs(cmd.id, cmd.delayMs)
            else -> return false
        }
        scope.launch {
            delay(200L)
            runCatching { transport.broadcastDiscoverPing() }
            pushLocalStateToCloud()
        }
        return true
    }

    private fun buildLocalBeacon(): HandoffBeacon {
        val np = mediaPlayerHandler.nowPlayingState.value
        val title = np.songEntity?.title ?: np.track?.title ?: ""
        val artist = np.songEntity?.artistName?.joinToString(", ") ?: np.track?.artists?.joinToString(", ") { it.name } ?: ""
        val player = mediaPlayerHandler.player
        val remoteSpeakers =
            if (player.multiOutputSupported) {
                val secIds = player.secondaryAudioOutputIds.value
                val delays = player.audioOutputDelaysMs.value
                player.audioOutputs.value
                    .filter { it.id != "auto" && it.name.isNotBlank() }
                    .take(10)
                    .map { out ->
                        RemoteSpeakerOutput(
                            id = out.id,
                            name = out.name,
                            isActive = out.isActive,
                            isSecondary = out.id in secIds,
                            delayMs = delays[out.id] ?: 0,
                        )
                    }
            } else {
                emptyList()
            }
        return HandoffBeacon(
            deviceId = localDeviceId,
            deviceName = cachedDeviceName,
            platform = transport.platformLabel(),
            httpPort = _boundPort.value,
            nowPlayingTitle = title,
            nowPlayingArtist = artist,
            isPlaying = mediaPlayerHandler.controlState.value.isPlaying,
            activeRoomCode = runCatching { activeRoomCodeProvider() }.getOrNull(),
            wholeHomeGroupId = runCatching { wholeHomeGroupIdProvider() }.getOrNull(),
            speakers = remoteSpeakers,
            accountKey = _accountRoomKey.value.orEmpty(),
        )
    }

    private fun pruneStalePeers() {
        val cutoff = Clock.System.now().toEpochMilliseconds() - PEER_STALE_MS
        _lanPeers.update { map -> map.filterValues { it.lastSeenMs >= cutoff } }
        recomputeMergedPeers()
    }

    private fun recomputeMergedPeers() {
        val lan = _lanPeers.value
        val cloud = _cloudPeers.value
        val allIds = (lan.keys + cloud.keys)
        val merged =
            allIds.mapNotNull { id ->
                val l = lan[id]
                val c = cloud[id]
                when {
                    l != null && c != null ->
                        l.copy(
                            deviceName = c.deviceName.ifBlank { l.deviceName },
                            nowPlayingTitle = c.nowPlayingTitle.ifBlank { l.nowPlayingTitle },
                            nowPlayingArtist = c.nowPlayingArtist.ifBlank { l.nowPlayingArtist },
                            isPlaying = c.isPlaying || l.isPlaying,
                            speakers = if (c.speakers.isNotEmpty()) c.speakers else l.speakers,
                            isCloudPeer = true,
                            videoId = c.videoId,
                            thumbnailUrl = c.thumbnailUrl,
                            positionMs = c.positionMs,
                            durationMs = c.durationMs,
                            timestampUtcMs = c.timestampUtcMs,
                            isActiveConnectDevice = c.isActiveConnectDevice,
                        )
                    c != null -> c
                    else -> l
                }
            }.sortedBy { it.deviceName.lowercase() }
        _peers.value = merged
    }

    fun stop() {
        lifecycleJob?.cancel()
        lifecycleJob = null
        stopCloudSync()
        stopTransportInternal()
    }
}
