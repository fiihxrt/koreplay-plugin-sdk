package com.github.tvbox.osc.mobile.ext.ssh

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Validates a MAC address in any of the common separator styles (`:`, `-`, or none). */
private val macPattern = Regex("^([0-9a-fA-F]{2})[:-]?([0-9a-fA-F]{2})[:-]?([0-9a-fA-F]{2})[:-]?([0-9a-fA-F]{2})[:-]?([0-9a-fA-F]{2})[:-]?([0-9a-fA-F]{2})$")

internal fun macAddressError(mac: String): String? {
    val trimmed = mac.trim()
    if (trimmed.isEmpty()) return null // Optional field.
    return if (macPattern.matches(trimmed)) null else "请输入有效的 MAC 地址，例如 AA:BB:CC:DD:EE:FF"
}

private fun macBytes(mac: String): ByteArray? {
    val match = macPattern.matchEntire(mac.trim()) ?: return null
    return ByteArray(6) { index -> match.groupValues[index + 1].toInt(16).toByte() }
}

/**
 * Sends a Wake-on-LAN magic packet to the local broadcast address on the usual WOL ports.
 * This is a best-effort UDP broadcast: there is no acknowledgement from the target machine,
 * so success here only means the packet left this device, not that the server woke up.
 */
internal fun sendWakeOnLan(mac: String): Result<Unit> = runCatching {
    val address = macBytes(mac) ?: throw IllegalArgumentException("MAC 地址格式不正确")
    val payload = ByteArray(6 + 16 * 6)
    for (i in 0 until 6) payload[i] = 0xFF.toByte()
    for (block in 0 until 16) address.copyInto(payload, 6 + block * 6)
    val broadcast = InetAddress.getByName("255.255.255.255")
    DatagramSocket().use { socket ->
        socket.broadcast = true
        for (port in intArrayOf(9, 7)) {
            try {
                socket.send(DatagramPacket(payload, payload.size, broadcast, port))
            } catch (_: IOException) {
                // Try the remaining port before giving up entirely.
            }
        }
    }
}
