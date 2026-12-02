package com.maxrave.simpmusic.notch

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.simpmusic.ui.component.MacWindowDrag
import com.maxrave.simpmusic.utils.isWindowsHost
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.UIEvent
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.awt.Cursor
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Toolkit
import java.util.prefs.Preferences

/**
 * Computes Win32 `CreateRoundRectRgn(x1, y1, x2, y2, w, h)` parameters from a [NotchRegionRect],
 * clamping coordinates to non-negative pixels and the ellipse diameter to the smaller dimension.
 */
internal fun NotchRegionRect.toRoundRectRgnParams(): IntArray? {
    if (!isValid) return null
    val x1 = leftPx.coerceAtLeast(0)
    val y1 = topPx.coerceAtLeast(0)
    val x2 = rightPx.coerceAtLeast(x1 + 1)
    val y2 = bottomPx.coerceAtLeast(y1 + 1)
    val maxDiameter = minOf(x2 - x1, y2 - y1)
    val diameter = (cornerRadiusPx.coerceAtLeast(0) * 2).coerceAtMost(maxDiameter)
    return intArrayOf(x1, y1, x2, y2, diameter, diameter)
}

/**
 * Win32 DWM window-region clipper for the floating Notch window on Windows.
 *
 * Hardware OpenGL (`WGL`) swapchains on Windows bypass both AWT per-pixel alpha and GDI
 * `WS_EX_LAYERED` / `LWA_COLORKEY`, leaving a solid black rectangle behind the rounded pills.
 * Clipping the top-level HWND directly with `SetWindowRgn(CreateRoundRectRgn + CombineRgn)`
 * trims the compositor geometry itself, making everything outside the pills 100% transparent
 * and click-through across OpenGL, Direct3D, and Software on every Windows GPU and DPI scale.
 */
private object WindowsNotchRegionClipper {
    private const val GWL_EXSTYLE = -20
    private const val WS_EX_TOOLWINDOW = 0x00000080
    private const val WS_EX_LAYERED = 0x00080000
    private const val RGN_OR = 2

    private interface User32 : Library {
        fun GetWindowLongW(
            hWnd: Pointer,
            nIndex: Int,
        ): Int

        fun SetWindowLongW(
            hWnd: Pointer,
            nIndex: Int,
            dwNewLong: Int,
        ): Int

        fun SetWindowRgn(
            hWnd: Pointer,
            hRgn: Pointer?,
            bRedraw: Boolean,
        ): Int
    }

    private interface Gdi32 : Library {
        fun CreateRoundRectRgn(
            x1: Int,
            y1: Int,
            x2: Int,
            y2: Int,
            w: Int,
            h: Int,
        ): Pointer?

        fun CreateRectRgn(
            x1: Int,
            y1: Int,
            x2: Int,
            y2: Int,
        ): Pointer?

        fun CombineRgn(
            hrgnDst: Pointer,
            hrgnSrc1: Pointer,
            hrgnSrc2: Pointer,
            iMode: Int,
        ): Int

        fun DeleteObject(ho: Pointer): Boolean
    }

    private val user32: User32? by lazy {
        if (!isWindowsHost()) null else runCatching { Native.load("user32", User32::class.java) }.getOrNull()
    }

    private val gdi32: Gdi32? by lazy {
        if (!isWindowsHost()) null else runCatching { Native.load("gdi32", Gdi32::class.java) }.getOrNull()
    }

    fun applyToolWindowStyle(window: java.awt.Window) {
        val u32 = user32 ?: return
        val task = {
            runCatching {
                val hwnd = Native.getWindowPointer(window) ?: return@runCatching
                val exStyle = u32.GetWindowLongW(hwnd, GWL_EXSTYLE)
                val nextStyle = (exStyle or WS_EX_TOOLWINDOW) and WS_EX_LAYERED.inv()
                if (nextStyle != exStyle) {
                    u32.SetWindowLongW(hwnd, GWL_EXSTYLE, nextStyle)
                }
            }
        }
        if (EventQueue.isDispatchThread()) task() else EventQueue.invokeLater { task() }
    }

    fun applyRegion(
        window: java.awt.Window,
        pill: NotchRegionRect?,
        subBar: NotchRegionRect?,
    ) {
        val u32 = user32 ?: return
        val g32 = gdi32 ?: return
        val p1 = pill?.toRoundRectRgnParams() ?: return
        val p2 = subBar?.toRoundRectRgnParams()

        fun applyOnEdt() {
            runCatching {
                val hwnd = Native.getWindowPointer(window) ?: return@runCatching
                val rgn1 = g32.CreateRoundRectRgn(p1[0], p1[1], p1[2], p1[3], p1[4], p1[5]) ?: return@runCatching
                val finalRgn =
                    if (p2 != null) {
                        val rgn2 = g32.CreateRoundRectRgn(p2[0], p2[1], p2[2], p2[3], p2[4], p2[5])
                        val combined = g32.CreateRectRgn(0, 0, 0, 0)
                        if (rgn2 != null && combined != null) {
                            g32.CombineRgn(combined, rgn1, rgn2, RGN_OR)
                            g32.DeleteObject(rgn1)
                            g32.DeleteObject(rgn2)
                            combined
                        } else {
                            if (rgn2 != null) g32.DeleteObject(rgn2)
                            if (combined != null) g32.DeleteObject(combined)
                            rgn1
                        }
                    } else {
                        rgn1
                    }
                // On non-zero return, Windows takes ownership of finalRgn; only delete on failure.
                if (u32.SetWindowRgn(hwnd, finalRgn, true) == 0) {
                    g32.DeleteObject(finalRgn)
                }
            }
        }

        if (EventQueue.isDispatchThread() && window.isDisplayable) {
            applyOnEdt()
        } else {
            EventQueue.invokeLater { applyOnEdt() }
        }
    }
}

/**
 * Draggable floating Nooki Now Notch window for Windows / macOS / Linux desktop,
 * rendering the shared [NookiNotchIsland] Compose component and persisting custom screen placement.
 */
@Composable
fun DesktopNowNotchWindow(
    sharedViewModel: SharedViewModel,
    onRestoreApp: () -> Unit,
) {
    val state by NowNotchStateHolder.state.collectAsState()
    if (!state.settings.enabled) return
    if (!state.hasTrack && state.settings.idleMode == NowNotchIdleMode.HIDDEN) return

    val dataStoreManager = koinInject<DataStoreManager>()
    val mediaPlayerHandler = koinInject<MediaPlayerHandler>()
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }

    val prefs = remember { Preferences.userRoot().node("SimpMusic/NowNotch") }
    var customCenterXDp by remember {
        val saved = prefs.getFloat("centerX", Float.NaN)
        mutableStateOf(saved.takeUnless { it.isNaN() })
    }
    var customYDp by remember {
        val saved = prefs.getFloat("windowY", Float.NaN)
        mutableStateOf(saved.takeUnless { it.isNaN() })
    }

    val windowWidthDp = if (expanded && state.hasTrack) 372f else 330f
    val windowHeightDp = if (expanded && state.hasTrack) 316f else 108f

    val isWindows = remember { isWindowsHost() }
    val screenWidthDp = remember {
        runCatching {
            GraphicsEnvironment
                .getLocalGraphicsEnvironment()
                .defaultScreenDevice
                .defaultConfiguration
                .bounds
                .width
                .toFloat()
        }.getOrElse {
            runCatching { Toolkit.getDefaultToolkit().screenSize.width.toFloat() }.getOrDefault(1440f)
        }
    }

    val windowState =
        remember {
            val startX = (customCenterXDp ?: (screenWidthDp / 2f)) - (windowWidthDp / 2f)
            val startY = customYDp ?: state.settings.topOffsetDp.toFloat()
            WindowState(
                placement = WindowPlacement.Floating,
                position = WindowPosition(startX.dp, startY.dp),
                size = DpSize(windowWidthDp.dp, windowHeightDp.dp),
            )
        }

    var isDragging by remember { mutableStateOf(false) }
    var lastResetCounter by remember { mutableStateOf(DesktopNowNotchManager.resetPositionCounter) }
    var lastObservedOffsetDp by remember { mutableStateOf(state.settings.topOffsetDp) }

    LaunchedEffect(DesktopNowNotchManager.resetPositionCounter) {
        val count = DesktopNowNotchManager.resetPositionCounter
        if (count != lastResetCounter) {
            lastResetCounter = count
            customCenterXDp = null
            customYDp = null
            prefs.remove("centerX")
            prefs.remove("windowY")
        }
    }

    LaunchedEffect(state.settings.topOffsetDp) {
        if (state.settings.topOffsetDp != lastObservedOffsetDp) {
            lastObservedOffsetDp = state.settings.topOffsetDp
            customYDp = null
            prefs.remove("windowY")
        }
    }

    LaunchedEffect(windowWidthDp, windowHeightDp, customCenterXDp, customYDp, state.settings.topOffsetDp, isDragging) {
        windowState.size = DpSize(windowWidthDp.dp, windowHeightDp.dp)
        if (!isDragging) {
            val center = customCenterXDp ?: (screenWidthDp / 2f)
            val top = customYDp ?: state.settings.topOffsetDp.toFloat()
            windowState.position = WindowPosition((center - (windowWidthDp / 2f)).dp, top.dp)
        }
    }

    Window(
        onCloseRequest = {
            scope.launch {
                dataStoreManager.updateNowNotchSettings { it.copy(enabled = false) }
            }
        },
        title = "SimpMusic Now Notch",
        alwaysOnTop = true,
        undecorated = true,
        // On Windows, hardware OpenGL/D3D surfaces fail per-pixel alpha and ignore LWA_COLORKEY,
        // leaving a black box; use an opaque undecorated surface clipped by Win32 SetWindowRgn so
        // everything outside the rounded pills is 100% transparent and click-through on every GPU.
        transparent = !isWindows,
        resizable = false,
        focusable = false,
        state = windowState,
    ) {
        var lastAppliedRegion by remember(window) {
            mutableStateOf<Pair<NotchRegionRect?, NotchRegionRect?>>(null to null)
        }
        if (isWindows) {
            LaunchedEffect(window) {
                WindowsNotchRegionClipper.applyToolWindowStyle(window)
            }
        }
        var dragOffsetX by remember { mutableStateOf(0) }
        var dragOffsetY by remember { mutableStateOf(0) }

        fun persistWindowLocation() {
            val pos = windowState.position as? WindowPosition.Absolute
            val leftDp = pos?.x?.value ?: window.x.toFloat()
            val topDp = pos?.y?.value ?: window.y.toFloat()
            val centerDp = leftDp + (windowWidthDp / 2f)
            customCenterXDp = centerDp
            customYDp = topDp
            prefs.putFloat("centerX", centerDp)
            prefs.putFloat("windowY", topDp)
            isDragging = false
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(if (isWindows) Color.Black else Color.Transparent)
                    .pointerHoverIcon(PointerIcon(Cursor(Cursor.MOVE_CURSOR)))
                    .pointerInput(window) {
                        var nativeDrag = false
                        detectDragGestures(
                            onDragStart = {
                                isDragging = true
                                nativeDrag = MacWindowDrag.start(window)
                                if (nativeDrag) return@detectDragGestures
                                val mouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                dragOffsetX = mouse.x - window.x
                                dragOffsetY = mouse.y - window.y
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                if (nativeDrag) return@detectDragGestures
                                val mouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                window.setLocation(mouse.x - dragOffsetX, mouse.y - dragOffsetY)
                            },
                            onDragEnd = { persistWindowLocation() },
                            onDragCancel = { persistWindowLocation() },
                        )
                    },
            contentAlignment = Alignment.TopCenter,
        ) {
            NookiNotchIsland(
                state = state,
                expanded = expanded,
                onExpandedChange = { expanded = it },
                onPrevious = { sharedViewModel.onUIEvent(UIEvent.Previous) },
                onPlayPause = { sharedViewModel.onUIEvent(UIEvent.PlayPause) },
                onNext = { sharedViewModel.onUIEvent(UIEvent.Next) },
                onToggleLike = { mediaPlayerHandler.toggleLike() },
                onSeekFraction = { frac ->
                    sharedViewModel.onUIEvent(UIEvent.UpdateProgress((frac.coerceIn(0f, 1f) * 100f)))
                },
                onSeekMs = { ms ->
                    val total = state.durationMs
                    if (total > 0L) {
                        sharedViewModel.onUIEvent(
                            UIEvent.UpdateProgress(((ms.toFloat() * 100f) / total.toFloat()).coerceIn(0f, 100f)),
                        )
                    }
                },
                onOpenApp = onRestoreApp,
                onHide = {
                    scope.launch {
                        dataStoreManager.updateNowNotchSettings { it.copy(enabled = false) }
                    }
                },
                onRegionBoundsChanged = { pill, subBar ->
                    if (isWindows) {
                        val next = pill to subBar
                        if (next != lastAppliedRegion) {
                            lastAppliedRegion = next
                            WindowsNotchRegionClipper.applyRegion(window, pill, subBar)
                        }
                    }
                },
            )
        }
    }
}
