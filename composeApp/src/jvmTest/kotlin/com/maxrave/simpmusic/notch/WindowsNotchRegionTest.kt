package com.maxrave.simpmusic.notch

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WindowsNotchRegionTest {
    @Test
    fun `toRoundRectRgnParams clamps diameter to smaller dimension and rejects empty rects`() {
        assertNull(NotchRegionRect(10, 10, 10, 50, 16).toRoundRectRgnParams())
        assertNull(NotchRegionRect(10, 50, 200, 40, 16).toRoundRectRgnParams())

        // Corner radius 28px -> diameter 56px, clamped to height 44px for a full-pill shape.
        val pill = NotchRegionRect(leftPx = 60, topPx = 0, rightPx = 280, bottomPx = 44, cornerRadiusPx = 28)
        assertArrayEquals(intArrayOf(60, 0, 280, 44, 44, 44), pill.toRoundRectRgnParams())

        // Expanded card with 32px corner radius -> 64px diameter within 350x290.
        val expanded = NotchRegionRect(leftPx = 10, topPx = 0, rightPx = 360, bottomPx = 290, cornerRadiusPx = 32)
        assertArrayEquals(intArrayOf(10, 0, 360, 290, 64, 64), expanded.toRoundRectRgnParams())
    }
}
