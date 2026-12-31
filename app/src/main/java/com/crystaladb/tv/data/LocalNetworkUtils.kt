package com.crystaladb.tv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Centralised local-network identity & subnet helpers.
 * Prevents the app from ever scanning its own cellular / VPN subnet or treating its own Wi-Fi IP
 * (where adbd also listens on :5555 for wireless debugging) as a TV.
 */
object LocalNetworkUtils {

    fun prefix24OfIpv4(ip: String): String? {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return null
        if (parts.any { p -> p.toIntOrNull()?.let { n -> n in 0..255 } != true }) return null
        if (ip.startsWith("169.254.")) return null
        return parts.take(3).joinToString(".")
    }

    fun isSiteLocalIpv4(ip: String): Boolean {
        val p = ip.trim().split('.')
        if (p.size != 4) return false
        val a = p.getOrNull(0)?.toIntOrNull() ?: return false
        val b = p.getOrNull(1)?.toIntOrNull() ?: return false
        return when {
            a == 10 -> !(b == 0 && (p.getOrNull(2)?.toIntOrNull() ?: -1) == 2) // skip 10.0.2.x emulator host loop
            a == 172 && b in 16..31 -> true
            a == 192 && b == 168 -> true
            else -> false
        }
    }

    /** Collect every IPv4 address currently assigned to this device (all interfaces, including cellular/VPN). */
    fun localIpv4Addresses(context: Context? = null): Set<String> {
        val out = linkedSetOf<String>()
        out.add("127.0.0.1")
        if (context != null) {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    for (net in cm.allNetworks) {
                        val lp = cm.getLinkProperties(net) ?: continue
                        for (la in lp.linkAddresses) {
                            val addr = la.address
                            if (addr is Inet4Address) {
                                val s = addr.hostAddress?.trim().orEmpty()
                                if (s.isNotBlank()) out.add(s)
                            }
                        }
                    }
                }
            } catch (_: Throwable) { }
        }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return out
            for (ni in ifaces.toList()) {
                try {
                    for (addr in ni.inetAddresses.toList()) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val s = addr.hostAddress?.trim().orEmpty()
                            if (s.isNotBlank()) out.add(s)
                        }
                    }
                } catch (_: Throwable) { }
            }
        } catch (_: Throwable) { }
        return out
    }

    fun isSelfIp(context: Context, hostInput: String): Boolean {
        val h = hostInput.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
            .let { if (it.contains(":") && it.count { c -> c == ':' } == 1) it.substringBefore(":") else it }
        if (h.equals("localhost", ignoreCase = true)) return true
        val self = localIpv4Addresses(context)
        if (h in self) return true
        return false
    }

    /**
     * Returns (localIpv4, subnet24Prefix) ONLY from Wi-Fi / Ethernet networks — never from cellular (rmnet) or VPN (tun).
     * Does not require internet validation so offline / router-less local Wi-Fi networks still work.
     */
    fun wifiOrEthernetSubnet24(context: Context): Pair<String, String>? {
        data class Cand(val priority: Int, val ip: String)

        val candidates = mutableListOf<Cand>()
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                for (net in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                    val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isWifi && !isEth) continue
                    val lp = cm.getLinkProperties(net) ?: continue
                    for (la in lp.linkAddresses) {
                        val addr = la.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val ip = addr.hostAddress?.trim().orEmpty()
                            val p24 = prefix24OfIpv4(ip) ?: continue
                            if (!isSiteLocalIpv4(ip) && !ip.startsWith("100.")) continue
                            candidates.add(Cand(if (isWifi) 0 else 1, ip))
                        }
                    }
                }
            }
        } catch (_: Throwable) { }

        if (candidates.isNotEmpty()) {
            val best = candidates.minByOrNull { it.priority }!!
            return Pair(best.ip, best.ip.substringBeforeLast('.'))
        }

        // Fallback for devices where allNetworks omits Wi-Fi (restricted OEM ROMs)
        val fallback = mutableListOf<Pair<Int, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in ifaces.toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                if (!name.startsWith("wlan") && !name.startsWith("eth") && !name.startsWith("ap")) continue
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress?.trim().orEmpty()
                        if (prefix24OfIpv4(ip) != null && isSiteLocalIpv4(ip)) {
                            fallback.add(Pair(if (name.startsWith("wlan")) 0 else 1, ip))
                        }
                    }
                }
            }
        } catch (_: Throwable) { }
        val best = fallback.minByOrNull { it.first }
        return best?.let { Pair(it.second, it.second.substringBeforeLast('.')) }
    }
}
