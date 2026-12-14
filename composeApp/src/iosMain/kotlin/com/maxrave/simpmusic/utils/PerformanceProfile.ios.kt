package com.maxrave.simpmusic.utils

import platform.Foundation.NSProcessInfo

actual fun detectHardwareProfile(): HardwareProfile {
    val info = NSProcessInfo.processInfo
    val totalRamMb = (info.physicalMemory / (1024uL * 1024uL)).toLong().coerceAtLeast(1024L)
    val cpuCores = info.processorCount.toInt().coerceAtLeast(2)
    // iPhone 11 / XR / SE2 / 12 / 13 (3–4 GB RAM) run dramatically smoother and avoid Jetsam OOM
    // crashes when blur, liquid-glass, ambient glow, and heavy animations are automatically disabled.
    val isLowEnd = totalRamMb <= 4608L
    return HardwareProfile(
        cpuCores = cpuCores,
        totalRamMb = totalRamMb,
        isLowEndHardware = isLowEnd,
    )
}

actual fun applyPlatformPerformanceSettings(settings: PerformanceSettings) {}

actual fun readDesktopRendererOverride(): String = "AUTO"

actual fun writeDesktopRendererOverride(api: String) {}

actual fun readDesktopAudioDriverOverride(): String = "AUTO"

actual fun writeDesktopAudioDriverOverride(driver: String) {}

actual fun isJarvisLowRamEnabled(): Boolean = false

actual fun setJarvisLowRamEnabled(enabled: Boolean) {}

actual fun isWindowsHost(): Boolean = false
