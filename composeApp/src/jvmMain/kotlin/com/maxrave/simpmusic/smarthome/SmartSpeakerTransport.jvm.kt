package com.maxrave.simpmusic.smarthome

import com.maxrave.logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections

private const val TAG = "SmartSpeakerJvm"

actual class SmartSpeakerTransport actual constructor() {
    actual suspend fun discoverSpeakers(timeoutMs: Long): List<SmartSpeakerDevice> =
        withContext(Dispatchers.IO) {
            val locations = Collections.synchronizedSet(LinkedHashSet<String>())
            val multicastAddr = InetAddress.getByName(SsdpProtocol.MULTICAST_ADDRESS)
            val targets = listOf(SsdpProtocol.ST_MEDIA_RENDERER, SsdpProtocol.ST_AV_TRANSPORT)
            val boundedTimeout = timeoutMs.coerceIn(500L, 4_000L)

            // Probe every active non-loopback IPv4 interface in parallel so multi-homed Windows PCs
            // (WSL/Hyper-V/VPN adapters) still send SSDP M-SEARCH out the real LAN/Wi-Fi NIC.
            val bindAddrs = activeLanIpv4Addresses().ifEmpty { listOf<InetAddress?>(null) }
            coroutineScope {
                bindAddrs.map { localAddr ->
                    async {
                        runCatching {
                            val socket =
                                if (localAddr != null) {
                                    DatagramSocket(InetSocketAddress(localAddr, 0))
                                } else {
                                    DatagramSocket()
                                }
                            socket.use { sock ->
                                sock.soTimeout = 350
                                sock.broadcast = true
                                for (st in targets) {
                                    val payload = SsdpProtocol.buildMSearchPayload(st).toByteArray(StandardCharsets.UTF_8)
                                    sock.send(DatagramPacket(payload, payload.size, multicastAddr, SsdpProtocol.MULTICAST_PORT))
                                }
                                val deadline = System.currentTimeMillis() + boundedTimeout
                                val buf = ByteArray(4096)
                                while (System.currentTimeMillis() < deadline) {
                                    val packet = DatagramPacket(buf, buf.size)
                                    try {
                                        sock.receive(packet)
                                        val raw = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
                                        SsdpProtocol.parseSsdpResponse(raw)?.let { resp ->
                                            locations.add(resp.location)
                                        }
                                    } catch (_: SocketTimeoutException) {
                                        // Poll until deadline expires
                                    }
                                }
                            }
                        }.onFailure {
                            Logger.w(TAG, "SSDP discovery error (${localAddr?.hostAddress ?: "default"}): ${it.message}")
                        }
                    }
                }.awaitAll()
            }

            val now = System.currentTimeMillis()
            val locationSnapshot = synchronized(locations) { locations.toList() }
            val devices =
                coroutineScope {
                    locationSnapshot.map { loc ->
                        async {
                            val xml = fetchXml(loc) ?: return@async null
                            UpnpDeviceParser.parseDeviceDescriptionXml(loc, xml, seenAtMs = now)
                        }
                    }.awaitAll().filterNotNull()
                }
            devices.distinctBy { it.udn }
        }

    private fun activeLanIpv4Addresses(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        result.add(addr)
                    }
                }
            }
        }
        return result.toList()
    }

    actual suspend fun sendSoapAction(
        controlUrl: String,
        serviceType: String,
        action: String,
        envelopeXml: String,
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = envelopeXml.toByteArray(StandardCharsets.UTF_8)
                val conn =
                    (URL(controlUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 3_000
                        readTimeout = 5_000
                        doOutput = true
                        setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                        setRequestProperty("SOAPACTION", UpnpSoapBuilder.soapActionHeader(serviceType, action))
                        setFixedLengthStreamingMode(bytes.size)
                    }
                try {
                    conn.outputStream.use { it.write(bytes) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                    if (code !in 200..299) {
                        error("UPnP $action failed (HTTP $code)")
                    }
                    body
                } finally {
                    conn.disconnect()
                }
            }
        }

    private fun fetchXml(locationUrl: String): String? =
        runCatching {
            val conn =
                (URL(locationUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2_000
                    readTimeout = 2_500
                }
            try {
                if (conn.responseCode !in 200..299) return null
                conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
}
