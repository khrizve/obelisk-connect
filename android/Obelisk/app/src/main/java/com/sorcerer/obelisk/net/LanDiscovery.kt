package com.sorcerer.obelisk.net

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.MessageDigest

/**
 * Zero-config UDP discovery so 1-tap rebind automatically locates the trusted
 * PC when switching between home Wi-Fi, Phone Hotspot, Laptop Hotspot, or USB
 * tethering without ever sending the raw pairKey over the network.
 */
object LanDiscovery {

    const val DISCOVERY_PORT = 53213
    private const val PROBE_INTERVAL_MS = 350L
    private const val SOCKET_TIMEOUT_MS = 250

    data class DiscoveredHost(
        val ip: String,
        val port: Int,
        val hostName: String?
    )

    fun discover(pairKey: String, timeoutMs: Int = 900): DiscoveredHost? {
        if (pairKey.isBlank()) return null

        val payload = JSONObject()
            .put("type", "discover")
            .put("pairKeyHash", sha256Hex(pairKey))
            .toString()
            .toByteArray(Charsets.UTF_8)

        val targets = collectBroadcastTargets()
        if (targets.isEmpty()) return null

        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = SOCKET_TIMEOUT_MS
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            var nextSendAt = 0L
            val recvBuf = ByteArray(1024)

            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now >= nextSendAt) {
                    targets.forEach { addr ->
                        runCatching {
                            socket.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                        }
                    }
                    nextSendAt = now + PROBE_INTERVAL_MS
                }

                try {
                    val packet = DatagramPacket(recvBuf, recvBuf.size)
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val json = runCatching { JSONObject(text) }.getOrNull() ?: continue
                    if (json.optString("type") != "discover_reply") continue
                    val port = json.optInt("port", 0)
                    if (port <= 0) continue
                    val rawIp = packet.address?.hostAddress?.substringBefore('%') ?: continue
                    if (rawIp.isBlank()) continue
                    val hostName = json.optString("hostName").ifBlank { null }
                    return DiscoveredHost(ip = rawIp, port = port, hostName = hostName)
                } catch (_: SocketTimeoutException) {
                    // Loop until deadline, sending a second burst after PROBE_INTERVAL_MS.
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun collectBroadcastTargets(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        runCatching { result.add(InetAddress.getByName("255.255.255.255")) }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (entry in iface.interfaceAddresses) {
                    val addr = entry.address
                    val bcast = entry.broadcast
                    if (addr is Inet4Address && bcast is Inet4Address) {
                        result.add(bcast)
                    }
                }
            }
        }
        return result.toList()
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append(Character.forDigit(v ushr 4, 16))
            hex.append(Character.forDigit(v and 0x0F, 16))
        }
        return hex.toString()
    }
}
