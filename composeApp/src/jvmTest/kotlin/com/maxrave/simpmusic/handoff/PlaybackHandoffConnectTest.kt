package com.maxrave.simpmusic.handoff

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackHandoffConnectTest {
    @Test
    fun deriveRoomKey_isDeterministicAndCaseInsensitiveForYouTube() {
        val a = ConnectAccountKey.deriveRoomKey(youtubeEmail = "Henry.Test@Gmail.com ")
        val b = ConnectAccountKey.deriveRoomKey(youtubeEmail = "henry.test@gmail.com")
        assertNotNull(a)
        assertEquals(a, b)
        assertTrue(a.startsWith("yt_"))
        assertEquals(35, a.length)
    }

    @Test
    fun deriveRoomKey_isolatesDifferentAccountsAndFallsBackToSpotify() {
        val yt1 = ConnectAccountKey.deriveRoomKey(youtubeEmail = "alice@gmail.com")
        val yt2 = ConnectAccountKey.deriveRoomKey(youtubeEmail = "bob@gmail.com")
        val sp = ConnectAccountKey.deriveRoomKey(youtubeEmail = null, spotifyIdentity = "sp_token_abc123")
        val none = ConnectAccountKey.deriveRoomKey(youtubeEmail = "  ", spotifyIdentity = "")

        assertNotNull(yt1)
        assertNotNull(yt2)
        assertNotEquals(yt1, yt2)
        assertNotNull(sp)
        assertTrue(sp.startsWith("sp_"))
        assertNotEquals(yt1, sp)
        assertNull(none)
    }

    @Test
    fun beacon_roundTripsAccountKey() {
        val beacon =
            HandoffBeacon(
                deviceId = "sm-1234",
                deviceName = "Henry PC",
                platform = "DESKTOP",
                httpPort = 49878,
                accountKey = "yt_0123456789abcdef0123456789abcdef",
            )
        val encoded = PlaybackHandoffWire.encodeBeacon(beacon)
        val decoded = PlaybackHandoffWire.decodeBeacon(encoded)
        assertNotNull(decoded)
        assertEquals(beacon.accountKey, decoded.accountKey)
        assertEquals(beacon.deviceId, decoded.deviceId)
    }

    @Test
    fun connectInboundPresenceAndTransfer_decodeCleanly() {
        val presenceJson =
            """{"type":"presence","activeDeviceId":"pc-1","devices":[{"deviceId":"pc-1","deviceName":"Henry PC","platform":"DESKTOP","nowPlayingTitle":"Blinding Lights","nowPlayingArtist":"The Weeknd","videoId":"fHI8X4OXluQ","positionMs":42000,"durationMs":200000,"timestampUtcMs":1700000000000,"isPlaying":true}],"serverTimestampUtcMs":1700000000100}"""
        val msg = PlaybackHandoffWire.json.decodeFromString(ConnectInboundMessage.serializer(), presenceJson)
        assertEquals("presence", msg.type)
        assertEquals("pc-1", msg.activeDeviceId)
        assertEquals(1, msg.devices.size)
        assertEquals("Blinding Lights", msg.devices[0].nowPlayingTitle)
        assertEquals(42000L, msg.devices[0].positionMs)
    }
}
