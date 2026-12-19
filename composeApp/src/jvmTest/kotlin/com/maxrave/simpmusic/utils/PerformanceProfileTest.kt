package com.maxrave.simpmusic.utils

import com.maxrave.common.LibraryChipType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PerformanceProfileTest {
    @Test
    fun performanceModesScaleMemoryAndIdleFpsMonotonically() {
        val hw = HardwareProfile(cpuCores = 8, totalRamMb = 16384L, isLowEndHardware = false)
        val ultra = resolvePerformanceSettings(PerformanceMode.ULTRA_LIGHT, hw)
        val balanced = resolvePerformanceSettings(PerformanceMode.BALANCED, hw)
        val full = resolvePerformanceSettings(PerformanceMode.FULL_VISUALS, hw)

        assertTrue(ultra.coilMemoryCachePercent <= balanced.coilMemoryCachePercent)
        assertTrue(balanced.coilMemoryCachePercent <= full.coilMemoryCachePercent)
        assertTrue(full.coilMemoryCachePercent <= 0.15)

        assertTrue(ultra.unfocusedFps <= balanced.unfocusedFps)
        assertTrue(balanced.unfocusedFps <= full.unfocusedFps)
        assertTrue(ultra.unfocusedFps <= 5)
    }

    @Test
    fun spAndYtMusicLibraryChipRoundTripsCleanly() {
        val serialized = LibraryChipType.SP_AND_YT_MUSIC.toStringValue()
        assertEquals("sp_and_yt_music", serialized)
        assertEquals(LibraryChipType.SP_AND_YT_MUSIC, LibraryChipType.fromStringValue(serialized))
    }
}
