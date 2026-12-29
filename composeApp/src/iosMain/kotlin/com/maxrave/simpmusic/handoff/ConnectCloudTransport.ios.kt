package com.maxrave.simpmusic.handoff

actual class ConnectCloudTransport actual constructor() {
    actual fun connect(
        wsUrl: String,
        onOpen: () -> Unit,
        onMessage: (String) -> Unit,
        onClosed: (reason: String) -> Unit,
    ) {}

    actual fun send(text: String): Boolean = false

    actual fun isConnected(): Boolean = false

    actual fun disconnect() {}
}
