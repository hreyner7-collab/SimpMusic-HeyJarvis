package com.maxrave.simpmusic.notch

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposePanel
import androidx.compose.ui.awt.RenderSettings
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
import com.maxrave.simpmusic.DesktopFrameGovernor
import com.maxrave.simpmusic.expect.shareUrl
import com.maxrave.simpmusic.ui.component.MacWindowDrag
import com.maxrave.simpmusic.utils.LocalPerformanceSettings
import com.maxrave.simpmusic.utils.PerformanceRuntime
import com.maxrave.simpmusic.utils.isWindowsHost
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Rectangle
import java.awt.Toolkit
import java.util.prefs.Preferences
import javax.swing.JComponent
import javax.swing.JWindow
import kotlin.math.roundToInt

/**
 * Computes logical (DPI-independent) window bounds for the floating Notch,
 * keeping it horizontally centered around [customCenterXDp] (or primary screen center)
 * and clamped inside [virtualBounds] when provided so unplugged monitors never strand it off-screen.
 */
internal fun computeNotchWindowBounds(
    screenWidthDp: Float,
    windowWidthDp: Float,
    windowHeightDp: Float,
    customCenterXDp: Float?,
    customYDp: Float?,
    topOffsetDp: Int,
    virtualBounds: Rectangle? = null,
): Rectangle {
    val width = windowWidthDp.roundToInt()
    val height = windowHeightDp.roundToInt()
    val centerX = customCenterXDp ?: (screenWidthDp / 2f)
    var left = (centerX - (windowWidthDp / 2f)).roundToInt()
    var top = (customYDp ?: topOffsetDp.toFloat()).roundToInt()
    if (virtualBounds != null && virtualBounds.width > 0 && virtualBounds.height > 0) {
        val maxLeft = (virtualBounds.x + virtualBounds.width - width).coerceAtLeast(virtualBounds.x)
        val maxTop = (virtualBounds.y + virtualBounds.height - height).coerceAtLeast(virtualBounds.y)
        left = left.coerceIn(virtualBounds.x, maxLeft)
        top = top.coerceIn(virtualBounds.y, maxTop)
    }
    return Rectangle(left, top, width, height)
}

private fun computeVirtualScreenBounds(): Rectangle? =
    runCatching {
        val devices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        if (devices.isEmpty()) return@runCatching null
        var union: Rectangle? = null
        for (device in devices) {
            val b = device.defaultConfiguration.bounds
            union = if (union == null) Rectangle(b) else union.union(b)
        }
        union
    }.getOrNull()

/**
 * Draggable floating Nooki Now Notch window for Windows / macOS / Linux desktop,
 * rendering the shared [NookiNotchIsland] Compose component and persisting custom screen placement.
 *
 * On Windows, hardware OpenGL swapchains cannot composite per-pixel alpha over the desktop,
 * while 1-bit `SetWindowRgn` clips anti-aliased corners and glows. Hosting just this small Notch
 * in a translucent `JWindow` with `ComposePanel(RenderSettings.SwingGraphics())` gives native HiDPI,
 * full 32-bit ARGB per-pixel transparency and click-through on every Windows GPU/driver while
 * keeping the main SimpMusic window on hardware `OPENGL`.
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

    fun persistLocation(
        leftDp: Float,
        topDp: Float,
    ) {
        val liveWidthDp = if (expanded && NowNotchStateHolder.state.value.hasTrack) 372f else 330f
        val centerDp = leftDp + (liveWidthDp / 2f)
        customCenterXDp = centerDp
        customYDp = topDp
        prefs.putFloat("centerX", centerDp)
        prefs.putFloat("windowY", topDp)
        isDragging = false
    }

    @Composable
    fun NotchContent(hostWindow: java.awt.Window) {
        var dragOffsetX by remember { mutableStateOf(0) }
        var dragOffsetY by remember { mutableStateOf(0) }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .pointerHoverIcon(PointerIcon(Cursor(Cursor.MOVE_CURSOR)))
                    .pointerInput(hostWindow) {
                        var nativeDrag = false
                        detectDragGestures(
                            onDragStart = {
                                isDragging = true
                                nativeDrag = MacWindowDrag.start(hostWindow)
                                if (nativeDrag) return@detectDragGestures
                                val mouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                dragOffsetX = mouse.x - hostWindow.x
                                dragOffsetY = mouse.y - hostWindow.y
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                if (nativeDrag) return@detectDragGestures
                                val mouse = MouseInfo.getPointerInfo()?.location ?: return@detectDragGestures
                                hostWindow.setLocation(mouse.x - dragOffsetX, mouse.y - dragOffsetY)
                            },
                            onDragEnd = { persistLocation(hostWindow.x.toFloat(), hostWindow.y.toFloat()) },
                            onDragCancel = { persistLocation(hostWindow.x.toFloat(), hostWindow.y.toFloat()) },
                        )
                    },
            contentAlignment = Alignment.TopCenter,
        ) {
            val liveState by NowNotchStateHolder.state.collectAsState()
            NookiNotchIsland(
                state = liveState,
                expanded = expanded,
                onExpandedChange = { expanded = it },
                onPrevious = { sharedViewModel.onUIEvent(UIEvent.Previous) },
                onPlayPause = { sharedViewModel.onUIEvent(UIEvent.PlayPause) },
                onNext = { sharedViewModel.onUIEvent(UIEvent.Next) },
                onToggleLike = { sharedViewModel.onUIEvent(UIEvent.ToggleLike) },
                onShare = {
                    buildNotchTrackShareUrl(liveState.videoId)?.let { url ->
                        shareUrl(liveState.title.ifBlank { "SimpMusic" }, url)
                    }
                },
                onSeekFraction = { frac ->
                    sharedViewModel.onUIEvent(UIEvent.UpdateProgress((frac.coerceIn(0f, 1f) * 100f)))
                },
                onSeekMs = { ms ->
                    val total = liveState.durationMs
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
            )
        }
    }

    val virtualBounds = computeVirtualScreenBounds()
    val targetBounds =
        computeNotchWindowBounds(
            screenWidthDp = screenWidthDp,
            windowWidthDp = windowWidthDp,
            windowHeightDp = windowHeightDp,
            customCenterXDp = customCenterXDp,
            customYDp = customYDp,
            topOffsetDp = state.settings.topOffsetDp,
            virtualBounds = virtualBounds,
        )

    if (isWindows) {
        WindowsTranslucentNotchHost(
            bounds = targetBounds,
            isDragging = isDragging,
            content = { hostWindow -> NotchContent(hostWindow) },
        )
        return
    }

    val windowState =
        remember {
            WindowState(
                placement = WindowPlacement.Floating,
                position = WindowPosition(targetBounds.x.dp, targetBounds.y.dp),
                size = DpSize(targetBounds.width.dp, targetBounds.height.dp),
            )
        }

    LaunchedEffect(targetBounds, isDragging) {
        windowState.size = DpSize(targetBounds.width.dp, targetBounds.height.dp)
        if (!isDragging) {
            windowState.position = WindowPosition(targetBounds.x.dp, targetBounds.y.dp)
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
        transparent = true,
        resizable = false,
        focusable = false,
        state = windowState,
    ) {
        DisposableEffect(window) {
            window.name = DesktopFrameGovernor.NOW_NOTCH_WINDOW_NAME
            onDispose {}
        }
        CompositionLocalProvider(LocalPerformanceSettings provides PerformanceRuntime.current) {
            NotchContent(window)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WindowsTranslucentNotchHost(
    bounds: Rectangle,
    isDragging: Boolean,
    content: @Composable (java.awt.Window) -> Unit,
) {
    val latestContent by rememberUpdatedState(content)
    val host =
        remember {
            val transparent = java.awt.Color(0, 0, 0, 0)
            val jWindow =
                JWindow().apply {
                    name = DesktopFrameGovernor.NOW_NOTCH_WINDOW_NAME
                    type = java.awt.Window.Type.UTILITY
                    isAlwaysOnTop = true
                    focusableWindowState = false
                    background = transparent
                    (contentPane as? JComponent)?.isOpaque = false
                    contentPane.background = transparent
                    contentPane.layout = BorderLayout()
                }
            val panel =
                ComposePanel(renderSettings = RenderSettings.SwingGraphics()).apply {
                    isOpaque = false
                    background = transparent
                }
            jWindow.contentPane.add(panel, BorderLayout.CENTER)
            panel.setContent {
                CompositionLocalProvider(LocalPerformanceSettings provides PerformanceRuntime.current) {
                    latestContent(jWindow)
                }
            }
            jWindow to panel
        }

    LaunchedEffect(bounds, isDragging) {
        val jWindow = host.first
        if (!isDragging) {
            if (jWindow.bounds != bounds) {
                jWindow.bounds = bounds
            }
        } else if (jWindow.width != bounds.width || jWindow.height != bounds.height) {
            jWindow.setSize(bounds.width, bounds.height)
        }
        if (!jWindow.isVisible) {
            jWindow.isVisible = true
        }
    }

    DisposableEffect(host) {
        onDispose {
            val (jWindow, panel) = host
            jWindow.isVisible = false
            panel.dispose()
            jWindow.dispose()
        }
    }
}
