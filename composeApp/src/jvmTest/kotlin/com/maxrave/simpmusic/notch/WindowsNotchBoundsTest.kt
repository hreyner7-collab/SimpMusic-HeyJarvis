package com.maxrave.simpmusic.notch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.awt.Rectangle

class WindowsNotchBoundsTest {
    @Test
    fun `computeNotchWindowBounds centers on primary screen and preserves custom center on resize`() {
        val collapsed =
            computeNotchWindowBounds(
                screenWidthDp = 1536f,
                windowWidthDp = 330f,
                windowHeightDp = 108f,
                customCenterXDp = null,
                customYDp = null,
                topOffsetDp = 12,
            )
        assertEquals(Rectangle(603, 12, 330, 108), collapsed)

        val expanded =
            computeNotchWindowBounds(
                screenWidthDp = 1536f,
                windowWidthDp = 372f,
                windowHeightDp = 316f,
                customCenterXDp = 500f,
                customYDp = 40f,
                topOffsetDp = 12,
            )
        assertEquals(Rectangle(314, 40, 372, 316), expanded)
    }

    @Test
    fun `buildNotchTrackShareUrl strips Video prefix and rejects local or blank ids`() {
        assertEquals("https://music.youtube.com/watch?v=V34DRNPVX0o", buildNotchTrackShareUrl("V34DRNPVX0o"))
        assertEquals("https://music.youtube.com/watch?v=V34DRNPVX0o", buildNotchTrackShareUrl("VideoV34DRNPVX0o"))
        assertNull(buildNotchTrackShareUrl(""))
        assertNull(buildNotchTrackShareUrl("   "))
        assertNull(buildNotchTrackShareUrl("local_12345"))
        assertNull(buildNotchTrackShareUrl("file:///music/song.mp3"))
    }
}
