package com.maxrave.simpmusic.handoff

import com.maxrave.logger.Logger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "ConnectCloudAndroid"

actual class ConnectCloudTransport actual constructor() {
    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .pingInterval(25, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

    @Volatile
    private var webSocket: WebSocket? = null
    private val connected = AtomicBoolean(false)

    actual fun connect(
        wsUrl: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onClosed: (reason: String) -> Unit,
    ) {
        disconnect()
        val request = Request.Builder().url(wsUrl).build()
        webSocket =
            client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(
                        ws: WebSocket,
                        response: Response,
                    ) {
                        if (ws !== webSocket) return
                        connected.set(true)
                        onOpen()
                    }

                    override fun onMessage(
                        ws: WebSocket,
                        text: String,
                    ) {
                        if (ws !== webSocket) return
                        onMessage(text)
                    }

                    override fun onClosing(
                        ws: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        ws.close(1000, null)
                    }

                    override fun onClosed(
                        ws: WebSocket,
                        code: Int,
                        reason: String,
                    ) {
                        if (ws !== webSocket) return
                        connected.set(false)
                        onClosed(reason.ifBlank { "closed:$code" })
                    }

                    override fun onFailure(
                        ws: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        if (ws !== webSocket) return
                        connected.set(false)
                        Logger.w(TAG, "Connect WS failure: ${t.message}")
                        onClosed(t.message ?: "failure")
                    }
                },
            )
    }

    actual fun send(text: String): Boolean {
        val ws = webSocket ?: return false
        if (!connected.get()) return false
        return runCatching { ws.send(text) }.getOrDefault(false)
    }

    actual fun isConnected(): Boolean = connected.get()

    actual fun disconnect() {
        connected.set(false)
        val old = webSocket
        webSocket = null
        runCatching { old?.close(1000, "Client disconnect") }
    }
}
