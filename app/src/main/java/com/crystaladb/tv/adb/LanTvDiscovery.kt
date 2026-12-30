package com.crystaladb.tv.adb

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.util.Locale

data class BrandGuess(
    val brandId: String?,
    val label: String,
    val nonAndroidSuspect: Boolean = false
)

data class LanTvCandidate(
    val host: String,
    val port: Int = 5555,
    val manufacturer: String = "",
    val modelName: String = "",
    val friendlyName: String = "",
    val guess: BrandGuess = BrandGuess(null, ""),
    val source: String = "",
    val adbPortOpen: Boolean = false
) {
    val title: String
        get() = when {
            friendlyName.isNotBlank() && friendlyName.length <= 32 -> friendlyName
            manufacturer.isNotBlank() || modelName.isNotBlank() -> "$manufacturer $modelName".trim()
            else -> "局域网设备"
        }
}

object LanTvParsers {
    fun parseSsdpHeaders(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        raw.lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim().lowercase(Locale.ROOT)
                val v = line.substring(idx + 1).trim()
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun tag(xml: String, name: String): String {
        val re = Regex("<(?:[a-zA-Z0-9]+:)?$name(?:\\s[^>]*)?>([\\s\\S]*?)</(?:[a-zA-Z0-9]+:)?$name>", RegexOption.IGNORE_CASE)
        val rawVal = re.find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        return rawVal
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .take(120)
    }

    fun parseDeviceDescriptionXml(xml: String): Triple<String, String, String> {
        return Triple(tag(xml, "manufacturer"), tag(xml, "modelName"), tag(xml, "friendlyName"))
    }

    /** Ordered specific rules first (雷鸟 before TCL, 统帅/卡萨帝 before 海尔). */
    private val brandRules: List<Triple<List<String>, String, Boolean>> = listOf(
        Triple(listOf("ffalcon", "雷鸟"), "ffalcon", false),
        Triple(listOf("tcl"), "tcl", false),
        Triple(listOf("vidda", "hisense", "vidaa", "海信"), "hisense", false),
        Triple(listOf("skyworth", "创维"), "skyworth", false),
        Triple(listOf("coocaa", "酷开"), "coocaa", false),
        Triple(listOf("konka", "kktv", "康佳"), "konka", false),
        Triple(listOf("changhong", "长虹"), "changhong_manual", false),
        Triple(listOf("xiaomi", "小米", "redmi", "红米"), "xiaomi", false),
        Triple(listOf("casarte", "卡萨帝"), "casarte_tv", false),
        Triple(listOf("leader", "统帅"), "leader_tv", false),
        Triple(listOf("haier", "海尔"), "haier", false),
        Triple(listOf("sony", "索尼", "bravia"), "sony", false),
        Triple(listOf("philips", "飞利浦"), "philips", false),
        Triple(listOf("toshiba", "东芝"), "toshiba", false),
        Triple(listOf("sharp", "夏普"), "sharp", false),
        Triple(listOf("panasonic", "松下"), "panasonic", false),
        Triple(listOf("letv", "乐视"), "letv", false),
        Triple(listOf("lenovo", "联想"), "lenovo_tv", false),
        Triple(listOf("huawei", "华为"), "huawei_tv", false),
        Triple(listOf("honor", "荣耀"), "honor_tv", false),
        Triple(listOf("oneplus", "一加"), "oneplus_tv", false),
        Triple(listOf("oppo"), "oppo_tv", false),
        Triple(listOf("realme", "真我"), "realme_tv", false),
        Triple(listOf("samsung", "三星", "tizen"), "samsung", true),
        Triple(listOf("lg electronics", "webos", "netcast", "lg"), "lg", true),
        Triple(listOf("roku"), "roku", true)
    )

    fun guessBrand(manufacturer: String, modelName: String, friendlyName: String): BrandGuess {
        val all = "$manufacturer $modelName $friendlyName".lowercase(Locale.ROOT)
        val nonAndroidText = all.contains("tizen") || all.contains("webos") || all.contains("netcast") || all.contains("roku os")
        for ((needles, id, nonAndroid) in brandRules) {
            if (needles.any { all.contains(it.lowercase(Locale.ROOT)) }) {
                return BrandGuess(id, id, nonAndroid || nonAndroidText)
            }
        }
        return BrandGuess(null, "", nonAndroidText)
    }
}

class LanTvDiscovery(private val context: Context) {

    /** Returns (localIpv4, subnet24Prefix) e.g. ("192.168.1.23", "192.168.1"). */
    fun localSubnet(): Pair<String, String>? {
        // Prefer Android ConnectivityManager active network link addresses on Wi-Fi / Ethernet.
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val lp: LinkProperties? = active?.let { cm.getLinkProperties(it) }
            val linkAddr = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }?.address as? Inet4Address
            if (linkAddr != null) {
                val ip = linkAddr.hostAddress.orEmpty()
                if (ip.isNotBlank() && !ip.startsWith("169.254.")) return Pair(ip, ip.substringBeforeLast('.'))
            }
        } catch (_: Throwable) { }

        val candidates = mutableListOf<Pair<Boolean, String>>()
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in ifaces.toList()) {
                if (!ni.isUp || ni.isLoopback || ni.name.startsWith("tun") || ni.name.startsWith("ppp")) continue
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress.orEmpty()
                        if (ip.isBlank() || ip.startsWith("169.254.") || ip.startsWith("10.0.2.")) continue
                        val preferWlan = ni.name.startsWith("wlan")
                        candidates.add(Pair(preferWlan, ip))
                    }
                }
            }
        } catch (_: Throwable) { }
        val best = candidates.firstOrNull { it.first } ?: candidates.firstOrNull()
        return best?.let { Pair(it.second, it.second.substringBeforeLast('.')) }
    }

    suspend fun isPortOpen(host: String, port: Int, timeoutMs: Int = 450): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    suspend fun scanOpenAdbPorts(subnet24: String, port: Int = 5555): Set<String> = coroutineScope {
        val sem = Semaphore(64)
        (1..254).map { last ->
            async(Dispatchers.IO) {
                val ip = "$subnet24.$last"
                sem.withPermit { if (isPortOpen(ip, port, 380)) ip else null }
            }
        }.awaitAll().filterNotNull().toSet()
    }

    private fun sendSsdpMsearch(st: String, timeoutMs: Int = 1800): List<Map<String, String>> {
        val out = mutableListOf<Map<String, String>>()
        val msg = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 1\r\n" +
                "ST: $st\r\n" +
                "USER-AGENT: Android CrystalADB/1.3 UPnP/1.1\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 250
                socket.broadcast = true
                val target = InetAddress.getByName("239.255.255.250")
                repeat(2) {
                    socket.send(DatagramPacket(msg, msg.size, target, 1900))
                    try { Thread.sleep(60) } catch (_: InterruptedException) { }
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        socket.receive(pkt)
                        val raw = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        out.add(parseSafeHeaders(raw))
                    } catch (_: java.net.SocketTimeoutException) {
                        // continue polling until deadline
                    } catch (_: Throwable) { }
                }
            }
        } catch (_: Throwable) { }
        return out
    }

    private fun parseSafeHeaders(raw: String): Map<String, String> = LanTvParsers.parseSsdpHeaders(raw)

    private suspend fun fetchXmlBrief(urlStr: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            if (url.protocol != "http" && url.protocol != "https") return@withContext null
            conn = (url.openConnection() as? HttpURLConnection) ?: return@withContext null
            conn.connectTimeout = 1200
            conn.readTimeout = 1200
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "CrystalADB/1.3")
            if (conn.responseCode !in 200..299) return@withContext null
            conn.inputStream.buffered().use { input ->
                val buf = ByteArray(65536)
                val text = StringBuilder()
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    text.append(String(buf, 0, n, Charsets.UTF_8))
                    if (text.length > 160_000) break
                }
                text.toString()
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    /**
     * Combined discovery:
     * 1) SSDP M-SEARCH (DIAL + rootdevice + ssdp:all) -> HTTP XML manufacturer/model -> brand guess
     * 2) Parallel /24 TCP port 5555 (or customPort) scan -> ADB-already-open candidates
     */
    suspend fun discover(customPort: Int = 5555): Pair<List<LanTvCandidate>, String> = coroutineScope {
        val subnetInfo = localSubnet()
        val subnetText = subnetInfo?.second ?: "未识别到局域网网段"
        val openIpsDeferred = if (subnetInfo != null) {
            async { scanOpenAdbPorts(subnetInfo.second, customPort) }
        } else null

        val locations = mutableSetOf<String>()
        val directHeaders = mutableListOf<Map<String, String>>()
        for (st in listOf("urn:dial-multiscreen-org:service:dial:1", "upnp:rootdevice", "ssdp:all")) {
            val found = withContext(Dispatchers.IO) { runCatching { sendSsdpMsearch(st, 1300) }.getOrDefault(emptyList()) }
            directHeaders.addAll(found)
            found.forEach { h -> h["location"]?.let { if (it.startsWith("http")) locations.add(it) } }
        }

        val fromSsdp = coroutineScope {
            locations.take(24).map { loc ->
                async(Dispatchers.IO) {
                    val xml = fetchXmlBrief(loc) ?: return@async null
                    val host = runCatching { URL(loc).host }.getOrNull().orEmpty()
                    if (host.isBlank()) return@async null
                    val (mfg, model, friendly) = LanTvParsers.parseDeviceDescriptionXml(xml)
                    val guess = LanTvParsers.guessBrand(mfg, model, friendly)
                    // Keep likely TV / projector / box devices, or anything matching a known brand
                    val looksTv = guess.brandId != null ||
                        listOf("tv", "television", "bravia", "cast", "dial", "mediarenderer", "android").any {
                            (model + " " + friendly + " " + xml.take(4000)).lowercase(Locale.ROOT).contains(it)
                        }
                    if (!looksTv) return@async null
                    LanTvCandidate(host = host, port = customPort, manufacturer = mfg, modelName = model, friendlyName = friendly, guess = guess, source = "UPnP/SSDP 识别")
                }
            }.awaitAll().filterNotNull()
        }

        val openIps = openIpsDeferred?.await() ?: emptySet()
        val merged = linkedMapOf<String, LanTvCandidate>()
        fromSsdp.forEach { c ->
            val alreadyOpen = openIps.contains(c.host)
            merged[c.host] = c.copy(adbPortOpen = alreadyOpen, source = if (alreadyOpen) "UPnP 识别 + ADB 端口已开放" else c.source)
        }
        openIps.sorted().forEach { ip ->
            if (!merged.containsKey(ip)) {
                merged[ip] = LanTvCandidate(host = ip, port = customPort, adbPortOpen = true, source = "局域网扫描发现 ADB 端口($customPort)开放")
            }
        }
        // Also surface non-Android DIAL TVs from headers (Samsung/LG sometimes lack model in friendlyName)
        directHeaders.forEach { h ->
            val loc = h["location"].orEmpty()
            val host = runCatching { URL(loc).host }.getOrNull().orEmpty()
            if (host.isNotBlank() && !merged.containsKey(host) && openIps.contains(host)) {
                merged[host] = LanTvCandidate(host = host, port = customPort, adbPortOpen = true, source = "局域网 ADB 端口开放")
            }
        }

        val list = merged.values.sortedWith(
            compareByDescending<LanTvCandidate> { it.adbPortOpen }
                .thenByDescending { it.guess.brandId != null }
        )
        Pair(list, "本机局域网 $subnetText.x · 发现 ${list.size} 台候选电视/设备（其中 ${openIps.size} 台 ADB 端口已开放）")
    }
}
