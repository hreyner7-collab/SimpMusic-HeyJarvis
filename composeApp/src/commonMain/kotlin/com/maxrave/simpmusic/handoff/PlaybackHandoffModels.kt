package com.maxrave.simpmusic.handoff

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.FALSE
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class RemoteSpeakerOutput(
    val id: String,
    val name: String,
    val isActive: Boolean = false,
    val isSecondary: Boolean = false,
    val delayMs: Int = 0,
)

@Serializable
data class RemoteSpeakerCommand(
    val action: String,
    val id: String,
    val delayMs: Int = 0,
)

@Serializable
data class HandoffBeacon(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val httpPort: Int,
    val nowPlayingTitle: String = "",
    val nowPlayingArtist: String = "",
    val isPlaying: Boolean = false,
    val activeRoomCode: String? = null,
    val wholeHomeGroupId: String? = null,
    val speakers: List<RemoteSpeakerOutput> = emptyList(),
    val accountKey: String = "",
)

@Serializable
data class HandoffPeer(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val host: String,
    val httpPort: Int,
    val nowPlayingTitle: String = "",
    val nowPlayingArtist: String = "",
    val isPlaying: Boolean = false,
    val lastSeenMs: Long = 0L,
    val activeRoomCode: String? = null,
    val wholeHomeGroupId: String? = null,
    val speakers: List<RemoteSpeakerOutput> = emptyList(),
    val accountKey: String = "",
    val isCloudPeer: Boolean = false,
    val videoId: String = "",
    val thumbnailUrl: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val timestampUtcMs: Long = 0L,
    val isActiveConnectDevice: Boolean = false,
)

@Serializable
data class HandoffTrack(
    val videoId: String,
    val title: String,
    val artists: List<String> = emptyList(),
    val albumName: String? = null,
    val durationSeconds: Int = 0,
    val thumbnailUrl: String? = null,
) {
    fun toTrack(): Track =
        Track(
            album = albumName?.takeIf { it.isNotBlank() }?.let { Album(id = "", name = it) },
            artists = artists.map { Artist(id = null, name = it) },
            duration = formatDuration(durationSeconds),
            durationSeconds = durationSeconds,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "INDIFFERENT",
            thumbnails =
                thumbnailUrl?.takeIf { it.isNotBlank() }?.let {
                    listOf(Thumbnail(height = 544, url = it, width = 544))
                } ?: emptyList(),
            title = title,
            videoId = videoId,
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = "Song",
            feedbackTokens = null,
            resultType = "Song",
        )

    private fun formatDuration(sec: Int): String {
        if (sec <= 0) return ""
        val m = sec / 60
        val s = sec % 60
        return "$m:${s.toString().padStart(2, '0')}"
    }
}

fun Track.toHandoffTrack(): HandoffTrack =
    HandoffTrack(
        videoId = videoId,
        title = title,
        artists = artists.orEmpty().map { it.name }.filter { it.isNotBlank() },
        albumName = album?.name,
        durationSeconds = durationSeconds ?: 0,
        thumbnailUrl = thumbnails?.lastOrNull()?.url,
    )

@Serializable
data class HandoffPlaybackSnapshot(
    val senderDeviceId: String,
    val senderDeviceName: String,
    val tracks: List<HandoffTrack>,
    val currentIndex: Int = 0,
    val positionMs: Long = 0L,
    val isPlaying: Boolean = true,
    val isShuffle: Boolean = false,
    val repeatMode: Int = 0,
    val playlistId: String? = null,
    val playlistName: String? = null,
    val playlistTypeName: String? = null,
    val timestampUtcMs: Long = 0L,
)

object PlaybackHandoffWire {
    const val UDP_DISCOVERY_PORT = 49877
    const val DEFAULT_HTTP_PORT = 49878
    const val DISCOVER_PING = "SIMPMUSIC_HANDOFF_PING_V1"
    const val BEACON_PREFIX = "SIMPMUSIC_HANDOFF_BEACON_V1:"
    const val REMOTE_SPEAKER_PATH = "/remote-speaker"

    val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

    fun encodeBeacon(beacon: HandoffBeacon): String = BEACON_PREFIX + json.encodeToString(beacon)

    fun decodeBeacon(raw: String): HandoffBeacon? {
        if (!raw.startsWith(BEACON_PREFIX)) return null
        return runCatching {
            json.decodeFromString<HandoffBeacon>(raw.removePrefix(BEACON_PREFIX))
        }.getOrNull()
    }

    fun encodeSnapshot(snapshot: HandoffPlaybackSnapshot): String = json.encodeToString(snapshot)

    fun decodeSnapshot(raw: String): HandoffPlaybackSnapshot? =
        runCatching { json.decodeFromString<HandoffPlaybackSnapshot>(raw) }.getOrNull()

    /**
     * Generates all 253 peer IPv4 host strings on the same /24 LAN subnet as [localIpv4]
     * (excluding [localIpv4] itself) for unicast UDP discovery when routers drop L2 broadcasts.
     */
    fun buildSubnetSweepHosts(localIpv4: String): List<String> {
        val parts = localIpv4.trim().split('.')
        if (parts.size != 4) return emptyList()
        val octets = parts.map { it.toIntOrNull() ?: return emptyList() }
        if (octets.any { it !in 0..255 }) return emptyList()
        if (octets[0] == 127 || (octets[0] == 169 && octets[1] == 254)) return emptyList()
        val prefix = "${octets[0]}.${octets[1]}.${octets[2]}"
        val selfHost = octets[3]
        return (1..254).mapNotNull { host ->
            if (host == selfHost) null else "$prefix.$host"
        }
    }
}

object PlaybackHandoffSettings {
    const val KEY_ENABLED = "playback_handoff_enabled_v1"
    const val KEY_DEVICE_NAME = "playback_handoff_device_name_v1"

    fun DataStoreManager.playbackHandoffEnabledFlow(): Flow<Boolean> =
        getString(KEY_ENABLED).map { it != FALSE }

    suspend fun DataStoreManager.setPlaybackHandoffEnabled(enabled: Boolean) {
        putString(KEY_ENABLED, if (enabled) TRUE else FALSE)
    }

    fun DataStoreManager.playbackHandoffDeviceNameFlow(): Flow<String> =
        getString(KEY_DEVICE_NAME).map { it.orEmpty() }

    suspend fun DataStoreManager.setPlaybackHandoffDeviceName(name: String) {
        putString(KEY_DEVICE_NAME, name.trim())
    }

    suspend fun DataStoreManager.effectiveHandoffDeviceName(defaultName: String): String =
        getString(KEY_DEVICE_NAME).first()?.takeIf { it.isNotBlank() } ?: defaultName
}

object ConnectCloudConfig {
    const val DEFAULT_WS_URL = "wss://simpmusic-alexa.hreyner7.workers.dev/connect/ws"
}

@Serializable
data class ConnectDevicePayload(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val nowPlayingTitle: String = "",
    val nowPlayingArtist: String = "",
    val videoId: String = "",
    val thumbnailUrl: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val timestampUtcMs: Long = 0L,
    val isPlaying: Boolean = false,
    val activeRoomCode: String? = null,
    val wholeHomeGroupId: String? = null,
    val speakers: List<RemoteSpeakerOutput> = emptyList(),
    val lastSeenMs: Long = 0L,
)

@Serializable
data class ConnectOutboundHello(
    val type: String = "state",
    val device: ConnectDevicePayload,
)

@Serializable
data class ConnectOutboundTransfer(
    val type: String = "transfer",
    val requestId: String,
    val targetDeviceId: String,
    val snapshot: HandoffPlaybackSnapshot,
)

@Serializable
data class ConnectOutboundControl(
    val type: String = "control",
    val requestId: String,
    val targetDeviceId: String,
    val action: String,
    val positionMs: Long? = null,
    val speakerCommand: RemoteSpeakerCommand? = null,
)

@Serializable
data class ConnectInboundMessage(
    val type: String = "",
    val activeDeviceId: String? = null,
    val devices: List<ConnectDevicePayload> = emptyList(),
    val fromDeviceId: String? = null,
    val targetDeviceId: String? = null,
    val requestId: String? = null,
    val delivered: Boolean = false,
    val reason: String? = null,
    val action: String? = null,
    val positionMs: Long? = null,
    val speakerCommand: RemoteSpeakerCommand? = null,
    val snapshot: HandoffPlaybackSnapshot? = null,
    val serverTimestampUtcMs: Long = 0L,
)

/**
 * Privacy-preserving deterministic account room key derivation for SimpMusic Connect.
 * Only devices signed into the exact same YouTube or Spotify account derive the same room key.
 */
object ConnectAccountKey {
    fun deriveRoomKey(
        youtubeEmail: String? = null,
        spotifyIdentity: String? = null,
    ): String? {
        val yt = youtubeEmail?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (yt != null) {
            return "yt_" + sha256Hex("simpmusic-connect:yt:$yt").take(32)
        }
        val sp = spotifyIdentity?.trim()?.takeIf { it.isNotBlank() }
        if (sp != null) {
            return "sp_" + sha256Hex("simpmusic-connect:sp:$sp").take(32)
        }
        return null
    }

    fun sha256Hex(input: String): String {
        val data = input.encodeToByteArray()
        val k =
            intArrayOf(
                0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
                0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
                0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
                0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
                0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
                0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
                0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
                0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
                0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
                0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
                0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
                0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
                0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
                0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
                0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
                0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
            )
        var h0 = 0x6a09e667
        var h1 = 0xbb67ae85.toInt()
        var h2 = 0x3c6ef372
        var h3 = 0xa54ff53a.toInt()
        var h4 = 0x510e527f
        var h5 = 0x9b05688c.toInt()
        var h6 = 0x1f83d9ab
        var h7 = 0x5be0cd19

        val bitLen = data.size.toLong() * 8L
        val paddedLen = ((data.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedLen)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedLen - 1 - i] = ((bitLen ushr (i * 8)) and 0xffL).toByte()
        }

        val w = IntArray(64)
        var offset = 0
        while (offset < paddedLen) {
            for (i in 0 until 16) {
                val j = offset + i * 4
                w[i] =
                    ((padded[j].toInt() and 0xff) shl 24) or
                    ((padded[j + 1].toInt() and 0xff) shl 16) or
                    ((padded[j + 2].toInt() and 0xff) shl 8) or
                    (padded[j + 3].toInt() and 0xff)
            }
            for (i in 16 until 64) {
                val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4
            var f = h5
            var g = h6
            var h = h7
            for (i in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = h + s1 + ch + k[i] + w[i]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = s0 + maj
                h = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            h5 += f
            h6 += g
            h7 += h
            offset += 64
        }

        val words = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
        val hex = CharArray(64)
        val digits = "0123456789abcdef"
        for (i in words.indices) {
            val word = words[i]
            for (n in 0 until 8) {
                hex[i * 8 + n] = digits[(word ushr ((7 - n) * 4)) and 0xf]
            }
        }
        return hex.concatToString()
    }
}
