package com.crystaladb.tv.adb

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

object WolHelper {
    fun parseMac(macInput: String): ByteArray? {
        val clean = macInput.trim().replace("-", ":").replace(" ", "")
        val parts = clean.split(":")
        if (parts.size != 6) return null
        val out = ByteArray(6)
        for (i in 0 until 6) {
            if (parts[i].length != 2) return null
            out[i] = parts[i].toIntOrNull(16)?.toByte() ?: return null
        }
        return out
    }

    fun buildMagicPacket(mac: ByteArray): ByteArray {
        val packet = ByteArray(102)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 0 until 16) {
            System.arraycopy(mac, 0, packet, 6 + i * 6, 6)
        }
        return packet
    }

    suspend fun sendMagicPacket(macInput: String, localIpv4: String?): Result<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val mac = parseMac(macInput) ?: return@withContext Result.failure(IllegalArgumentException("MAC 格式不正确，请填 6 组十六进制，如 A8:5E:45:12:34:56"))
        val packet = buildMagicPacket(mac)
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val targets = mutableListOf("255.255.255.255")
                if (!localIpv4.isNullOrBlank() && localIpv4.contains('.')) {
                    targets.add(localIpv4.substringBeforeLast('.') + ".255")
                }
                targets.forEach { bcast ->
                    val addr = InetAddress.getByName(bcast)
                    socket.send(DatagramPacket(packet, packet.size, addr, 9))
                    socket.send(DatagramPacket(packet, packet.size, addr, 7))
                }
            }
            "已发送局域网唤醒魔术包（若无效请确认电视设置开启了网络唤醒/WoL，或直接使用红外电源键）"
        }
    }
}
