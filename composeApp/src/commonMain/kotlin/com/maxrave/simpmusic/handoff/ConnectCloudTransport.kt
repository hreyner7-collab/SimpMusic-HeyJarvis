package com.maxrave.simpmusic.handoff

/**
 * Platform WebSocket transport for SimpMusic Connect (Cloudflare Durable Object signaling).
 * Uses OkHttp WebSocket on Android and JVM/Desktop, and a no-op stub on iOS.
 */
expect class ConnectCloudTransport() {
    fun connect(
        wsUrl: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onClosed: (reason: String) -> Unit,
    )

    fun send(text: String): Boolean

    fun isConnected(): Boolean

    fun disconnect()
}
