package com.maxrave.simpmusic.handoff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHandoffSubnetSweepTest {
    @Test
    fun `buildSubnetSweepHosts enumerates all 253 LAN peers excluding self and rejects non-LAN IPs`() {
        val hosts = PlaybackHandoffWire.buildSubnetSweepHosts("192.168.0.204")
        assertEquals(253, hosts.size)
        assertTrue("192.168.0.12" in hosts)
        assertTrue("192.168.0.1" in hosts)
        assertTrue("192.168.0.254" in hosts)
        assertFalse("192.168.0.204" in hosts)

        assertTrue(PlaybackHandoffWire.buildSubnetSweepHosts("127.0.0.1").isEmpty())
        assertTrue(PlaybackHandoffWire.buildSubnetSweepHosts("169.254.12.3").isEmpty())
        assertTrue(PlaybackHandoffWire.buildSubnetSweepHosts("invalid").isEmpty())
    }
}
