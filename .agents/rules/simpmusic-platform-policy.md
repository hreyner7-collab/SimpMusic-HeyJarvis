---
trigger: always_on
---

# SimpMusic-HeyJarvis Platform & Release Policy (Always Active)

Read and apply these rules on EVERY message and EVERY task touching SimpMusic (even quick updates or new features):

1. **Always ship Windows PC builds as an `.exe` installer (never `.zip`-only):**
   - Build `:desktopApp:createDistributable`, then package it with `scripts\windows\build_installer_exe.ps1` into `SimpMusic-HeyJarvis-vX.Y.Z-Setup.exe`.
   - Upload the `.exe` installer to the PC GitHub release so both manual installs and in-app `AppUpdater.jvm.kt` (`--silent --dir=...`) work cleanly.

2. **Strict separate releases for PC and Android (never mix or overwrite):**
   - Repo: `hreyner7-collab/SimpMusic-HeyJarvis`
   - **Windows PC releases:** tag `pc-vX.Y.Z-heyjarvis`, title `PC (Windows) — SimpMusic HeyJarvis vX.Y.Z`, asset `SimpMusic-HeyJarvis-vX.Y.Z-Setup.exe`.
   - **Android releases:** tag `android-vX.Y.Z-heyjarvis`, title `Android — SimpMusic HeyJarvis vX.Y.Z`, asset `SimpMusic-HeyJarvis-vX.Y.Z-arm64-release.apk` (NEVER remove or overwrite the other platform's release).
   - Both apps use platform-aware `AppUpdater` (`selectPlatformRelease`) so PC only auto-updates from PC releases and Android only auto-updates from Android releases.

3. **Never mix Android optimizations into PC or PC optimizations into Android:**
   - Before implementing any update, feature, or performance change, research what **Android** (ART, Media3/ExoPlayer, hardware RenderEffect blur, touch scrolling) needs vs what **Windows PC** (JVM/G1GC, Skiko OpenGL/Direct3D, libmpv/WASAPI, mouse-wheel scrolling, 2-physical-core affinity cap) needs.
   - Gate all platform-specific behavior cleanly (`Platform.Android` vs `Platform.Desktop` / `isWindowsHost()` / `androidMain` vs `jvmMain`) so Android stays blazing fast and Windows stays smooth without cross-platform regressions.
   - Always keep the Windows 2-physical-core affinity cap (`selectTwoPhysicalCoreMask` / `0x14` off CPU 0), `0.50s` mpv audio buffer, and never commit `.local-signing/` or secrets.
   - Work strictly inside `C:\Users\henry\Downloads\SimpMusic` (never touch `SimpMusic-dev (1)`).
