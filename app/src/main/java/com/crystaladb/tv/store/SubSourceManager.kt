package com.crystaladb.tv.store

import android.content.Context
import com.crystaladb.tv.adb.AdbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.IDN
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

data class SubSourceItem(
    val id: String,
    val name: String,
    val url: String,
    val kind: String = "m3u", // m3u / tvbox / cms / multirepo / other
    val builtin: Boolean = false,
    val enabled: Boolean = true,
    val channelCount: Int = -1,
    val siteCount: Int = -1,
    val contentHash: String = "",
    val statusText: String = "尚未检测",
    val lastChecked: Long = 0L,
    val lastChangedAt: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("url", url).put("kind", kind)
        .put("builtin", builtin).put("enabled", enabled)
        .put("channelCount", channelCount).put("siteCount", siteCount)
        .put("contentHash", contentHash).put("statusText", statusText)
        .put("lastChecked", lastChecked).put("lastChangedAt", lastChangedAt)

    companion object {
        fun fromJson(o: JSONObject): SubSourceItem = SubSourceItem(
            id = o.optString("id"),
            name = o.optString("name"),
            url = o.optString("url"),
            kind = o.optString("kind", "m3u"),
            builtin = o.optBoolean("builtin", false),
            enabled = o.optBoolean("enabled", true),
            channelCount = o.optInt("channelCount", -1),
            siteCount = o.optInt("siteCount", -1),
            contentHash = o.optString("contentHash", ""),
            statusText = o.optString("statusText", "尚未检测"),
            lastChecked = o.optLong("lastChecked", 0L),
            lastChangedAt = o.optLong("lastChangedAt", 0L)
        )
    }
}

data class SubParseResult(
    val kind: String,
    val kindLabel: String,
    val channelCount: Int,
    val siteCount: Int,
    val summary: String,
    val embeddedLiveUrls: List<Pair<String, String>> = emptyList(),
    val embeddedCmsCandidates: List<Pair<String, String>> = emptyList(),
    val repoEntries: List<Pair<String, String>> = emptyList(),
    val isM3u: Boolean = false
)

data class CmsCategory(val id: Int, val name: String)

data class CmsVideo(
    val id: String,
    val name: String,
    val typeName: String,
    val remarks: String,
    val pic: String,
    val playUrl: String,
    val intro: String
)

data class CmsPageData(
    val page: Int,
    val pageCount: Int,
    val total: Int,
    val categories: List<CmsCategory>,
    val videos: List<CmsVideo>
)

object SubSourceParser {
    private val groupRegex = Regex("group-title=\"([^\"]+)\"")
    private val b64Alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val b64Table = IntArray(128) { -1 }.apply {
        for (i in b64Alphabet.indices) this[b64Alphabet[i].code] = i
    }

    fun normalizeSourceUrl(raw: String): String {
        var u = raw.trim().trim('"', '\'').replace(Regex("\\s+"), "")
        if (u.isEmpty()) return u
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) {
            val hostPart = u.substringBefore("/").substringBefore("?").removePrefix("[")
            val isIpOrLocal = Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?$").matches(hostPart) ||
                hostPart.lowercase(Locale.US).startsWith("localhost") ||
                u.startsWith(":")
            u = (if (isIpOrLocal) "http://" else "https://") + u
        }
        // 中文域名 IDN 转 punycode、非 ASCII 路径/参数转百分号编码，避免 HttpURLConnection 中文主机报错
        runCatching {
            val pIdx = u.indexOf("://")
            if (pIdx > 0) {
                val scheme = u.substring(0, pIdx).lowercase(Locale.US)
                val rest = u.substring(pIdx + 3)
                val endIdx = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
                val auth = rest.substring(0, endIdx)
                val tail = rest.substring(endIdx)
                u = "$scheme://${convertAuthorityIdn(auth)}${encodeNonAsciiPercent(tail)}"
            }
        }
        val m = Regex("^https?://github\\.com/([^/]+)/([^/]+)/blob/([^/]+)/(.+)$").find(u)
        if (m != null) {
            u = "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}/${m.groupValues[4]}"
        }
        return u
    }

    private fun convertAuthorityIdn(auth: String): String {
        if (auth.isEmpty()) return auth
        val atIdx = auth.lastIndexOf('@')
        val prefix = if (atIdx >= 0) auth.substring(0, atIdx + 1) else ""
        val hostPort = if (atIdx >= 0) auth.substring(atIdx + 1) else auth
        if (hostPort.startsWith("[")) return prefix + hostPort
        val colonIdx = hostPort.lastIndexOf(':')
        val host = if (colonIdx >= 0) hostPort.substring(0, colonIdx) else hostPort
        val portPart = if (colonIdx >= 0) hostPort.substring(colonIdx) else ""
        if (host.all { it.code < 128 }) return prefix + host + portPart
        val cleanHost = host.replace('。', '.').replace('．', '.')
        val ascii = runCatching { IDN.toASCII(cleanHost) }.getOrDefault(cleanHost)
        return prefix + ascii + portPart
    }

    private fun encodeNonAsciiPercent(s: String): String {
        if (s.all { it.code < 128 }) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.code < 128) { sb.append(c); i++ }
            else {
                val chunk = if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                    i += 2; s.substring(i - 2, i)
                } else {
                    i++; s.substring(i - 1, i)
                }
                for (b in chunk.toByteArray(Charsets.UTF_8)) sb.append('%').append(String.format(Locale.US, "%02X", b.toInt() and 0xFF))
            }
        }
        return sb.toString()
    }

    private fun isIpv4(host: String): Boolean {
        val parts = host.split(".")
        return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && p.length <= 3 && p.toInt() in 0..255 }
    }

    fun isValidHttpSourceUrl(u: String): Boolean {
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return false
        val rest = u.substringAfter("://")
        if (rest.isEmpty()) return false
        val authority = rest.substringBefore("/").substringBefore("?").substringBefore("#")
        if (authority.isEmpty()) return false
        val hostPort = authority.substringAfterLast("@")
        val host: String
        val portStr: String?
        if (hostPort.startsWith("[")) {
            val end = hostPort.indexOf(']')
            if (end <= 1) return false
            host = hostPort.substring(1, end)
            val after = hostPort.substring(end + 1)
            portStr = if (after.isEmpty()) null else if (after.startsWith(":")) after.substring(1) else return false
            if (!host.contains(":")) return false
        } else {
            val idx = hostPort.lastIndexOf(':')
            if (idx >= 0) {
                host = hostPort.substring(0, idx)
                portStr = hostPort.substring(idx + 1)
            } else {
                host = hostPort
                portStr = null
            }
        }
        val hostOk = isIpv4(host) || host.equals("localhost", true) ||
            (Regex("^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$").matches(host) &&
                host.substringAfterLast('.').let { it.length >= 2 && it.any { ch -> ch.isLetter() } })
        if (!hostOk) return false
        if (portStr != null && (portStr.isEmpty() || !portStr.all { it.isDigit() } || portStr.toIntOrNull() !in 1..65535)) return false
        return true
    }

    fun isStreamLine(line: String): Boolean {
        val l = line.trim().lowercase(Locale.US)
        return l.startsWith("http://") || l.startsWith("https://") || l.startsWith("rtmp://") || l.startsWith("rtsp://") || l.startsWith("udp://")
    }

    fun mirrorCandidates(url: String): List<String> {
        val list = linkedSetOf(url)
        // jsDelivr 家族镜像互备 + gh-proxy 回退
        val jsM = Regex("^https?://(?:fastly|cdn|testingcf)\\.jsdelivr\\.net/gh/([^/]+)/([^/]+)@([^/]+)/(.+)$").find(url)
        if (jsM != null) {
            val owner = jsM.groupValues[1]; val repo = jsM.groupValues[2]; val br = jsM.groupValues[3]; val path = jsM.groupValues[4]
            list.add("https://cdn.jsdelivr.net/gh/$owner/$repo@$br/$path")
            list.add("https://fastly.jsdelivr.net/gh/$owner/$repo@$br/$path")
            list.add("https://testingcf.jsdelivr.net/gh/$owner/$repo@$br/$path")
            list.add("https://gh-proxy.com/https://raw.githubusercontent.com/$owner/$repo/$br/$path")
        }
        // 特定源已知镜像互备（老刘备原仓直连快但偶发慢；拾光 dc.txt 与清洗 JSON 互备）
        if (url.equals("https://raw.liucn.cc/box/m.json", true)) {
            list.add("https://fastly.jsdelivr.net/gh/Lightconer/tvbox-ysc-config@main/output/laoliubei.json")
            list.add("https://cdn.jsdelivr.net/gh/Lightconer/tvbox-ysc-config@main/output/laoliubei.json")
        }
        if (url.contains("Lightconer/tvbox-ysc-config@main/output/shiguang.json")) {
            list.add("http://xmbjm.fh4u.org/dc.txt")
        }

        val ghRaw = Regex("^https?://gh-proxy\\.com/(https://raw\\.githubusercontent\\.com/.+)$").find(url)?.groupValues?.get(1)
        if (ghRaw != null) list.add(ghRaw)
        val rawTarget = ghRaw ?: url
        if (rawTarget.contains("raw.githubusercontent.com/")) {
            val m = Regex("^https?://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$").find(rawTarget)
            if (m != null) {
                list.add("https://cdn.jsdelivr.net/gh/${m.groupValues[1]}/${m.groupValues[2]}@${m.groupValues[3]}/${m.groupValues[4]}")
            }
            list.add("https://gh-proxy.com/$rawTarget")
        }
        return list.take(5).toList()
    }

    fun sha256Short(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.take(16)
    }

    /** 纯状态机去除字符串外的 // 与 块注释 以及尾逗号，绝不破坏字符串里的 https:// */
    fun stripJsonCommentsAndTrailingCommas(raw: String): String {
        val input = raw.trimStart('\uFEFF')
        val pass1 = StringBuilder(input.length)
        var i = 0
        var inStr = false
        var quote = '"'
        var esc = false
        while (i < input.length) {
            val c = input[i]
            if (inStr) {
                pass1.append(c)
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == quote) inStr = false
                i++
                continue
            }
            if (c == '"' || c == '\'') { inStr = true; quote = c; pass1.append(c); i++; continue }
            if (c == '/' && i + 1 < input.length && input[i + 1] == '/') {
                while (i < input.length && input[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < input.length && input[i + 1] == '*') {
                i += 2
                while (i + 1 < input.length && !(input[i] == '*' && input[i + 1] == '/')) i++
                i += 2
                continue
            }
            pass1.append(c)
            i++
        }
        val s1 = pass1.toString()
        val out = StringBuilder(s1.length)
        i = 0
        inStr = false; quote = '"'; esc = false
        while (i < s1.length) {
            val c = s1[i]
            if (inStr) {
                out.append(c)
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == quote) inStr = false
                i++
                continue
            }
            if (c == '"' || c == '\'') { inStr = true; quote = c; out.append(c); i++; continue }
            if (c == ',') {
                var j = i + 1
                while (j < s1.length && s1[j].isWhitespace()) j++
                if (j < s1.length && (s1[j] == ']' || s1[j] == '}')) { i++; continue }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    fun isBinaryOrStegoBody(raw: String): Boolean {
        val head = raw.take(80)
        if (head.contains('\u0000')) return true
        if (head.startsWith("ÿØ") || head.contains("JFIF") || head.startsWith("‰PNG") || head.startsWith("GIF89") || head.startsWith("GIF87") || head.startsWith("RIFF")) return true
        return false
    }

    private fun decodeBase64Text(text: String): String? {
        val clean = text.filter { !it.isWhitespace() }.replace('-', '+').replace('_', '/')
        if (clean.length < 16 || !clean.all { it.code < 128 && (b64Table[it.code] >= 0 || it == '=') }) return null
        val padCount = clean.count { it == '=' }
        val unpadded = clean.trimEnd('=')
        val bytes = ByteArrayOutputStream(unpadded.length * 3 / 4 + 3)
        var i = 0
        while (i + 4 <= unpadded.length) {
            val n = (b64Table[unpadded[i].code] shl 18) or (b64Table[unpadded[i + 1].code] shl 12) or
                (b64Table[unpadded[i + 2].code] shl 6) or b64Table[unpadded[i + 3].code]
            bytes.write((n shr 16) and 0xFF); bytes.write((n shr 8) and 0xFF); bytes.write(n and 0xFF)
            i += 4
        }
        val rem = unpadded.length % 4
        if (rem == 2) {
            val n = (b64Table[unpadded[i].code] shl 18) or (b64Table[unpadded[i + 1].code] shl 12)
            bytes.write((n shr 16) and 0xFF)
        } else if (rem == 3) {
            val n = (b64Table[unpadded[i].code] shl 18) or (b64Table[unpadded[i + 1].code] shl 12) or (b64Table[unpadded[i + 2].code] shl 6)
            bytes.write((n shr 16) and 0xFF); bytes.write((n shr 8) and 0xFF)
        } else if (padCount == 0 && rem != 0) {
            return null
        }
        val b = bytes.toByteArray()
        if (b.any { it.toInt() == 0 }) return null
        return String(b, Charsets.UTF_8)
    }

    fun extractJsonCandidate(raw: String): String? {
        val direct = stripJsonCommentsAndTrailingCommas(raw).trim()
        if (direct.startsWith("{") || direct.startsWith("[")) return direct
        // JSONP / 前导说明文字包裹：取第一个 { 到最后一个 }
        val b0 = direct.indexOfFirst { it == '{' || it == '[' }
        val e0 = direct.lastIndexOf('}')
        if (b0 >= 0 && e0 > b0) {
            val slice = direct.substring(b0, e0 + 1)
            if (slice.startsWith("{")) return slice
        }
        // 尝试 Base64 编码的 JSON（部分伪装 .txt/.webp 接口）
        val b64dec = decodeBase64Text(direct.trim())
        if (b64dec != null) {
            val s2 = stripJsonCommentsAndTrailingCommas(b64dec).trim()
            if (s2.startsWith("{") || s2.startsWith("[")) return s2
        }
        return null
    }

    private fun resolveRelativeUrl(baseUrl: String, target: String): String {
        val t = target.trim()
        if (t.startsWith("http://", true) || t.startsWith("https://", true)) return normalizeSourceUrl(t)
        return runCatching { normalizeSourceUrl(URL(URL(baseUrl), t).toExternalForm()) }.getOrDefault(t)
    }

    private fun parseUrlEntriesFromJsonArray(arr: JSONArray, baseUrl: String): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        for (i in 0 until arr.length()) {
            when (val item = arr.opt(i)) {
                is JSONObject -> {
                    val rawU = item.optString("url").trim()
                    if (rawU.isNotEmpty()) {
                        val u = resolveRelativeUrl(baseUrl, rawU)
                        val nm = item.optString("name").trim()
                        if (u.startsWith("http") && !out.containsKey(u)) out[u] = nm.ifBlank { "线路${out.size + 1}" }
                    }
                }
                is String -> {
                    val rawU = item.trim()
                    if (rawU.isNotEmpty()) {
                        val u = normalizeSourceUrl(resolveRelativeUrl(baseUrl, rawU))
                        if (u.startsWith("http") && isValidHttpSourceUrl(u) && !out.containsKey(u)) out[u] = "线路${out.size + 1}"
                    }
                }
            }
        }
        return out.map { it.value to it.key }
    }

    private fun parseTextRepoLines(body: String): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        for (lRaw in body.lines()) {
            val l = lRaw.trim()
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("//")) continue
            when {
                l.startsWith("http://", true) || l.startsWith("https://", true) -> {
                    val u = normalizeSourceUrl(l)
                    if (isValidHttpSourceUrl(u) && !out.containsKey(u)) out[u] = "线路${out.size + 1}"
                }
                l.contains('$') -> {
                    val nm = l.substringBefore('$').trim()
                    val rawU = l.substringAfter('$').trim()
                    if (rawU.startsWith("http://", true) || rawU.startsWith("https://", true)) {
                        val u = normalizeSourceUrl(rawU)
                        if (isValidHttpSourceUrl(u) && !out.containsKey(u)) out[u] = nm.ifBlank { "线路${out.size + 1}" }
                    }
                }
            }
        }
        return out.map { it.value to it.key }
    }

    private fun optFlexibleInt(o: JSONObject, key: String, def: Int): Int {
        val v = o.opt(key) ?: return def
        return when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: def
            else -> def
        }
    }

    fun parse(url: String, rawBody: String): SubParseResult {
        val body = rawBody.trimStart('\uFEFF')
        require(body.isNotBlank()) { "订阅源返回空内容" }
        val headLower = body.take(300).lowercase(Locale.US)
        require(!(headLower.startsWith("<!doctype") || headLower.startsWith("<html") || (body.trimStart().startsWith("<") && "<html" in headLower))) {
            "上游返回的是网页（HTML），不是有效订阅源（链接可能已失效或需登录）"
        }
        require(!isBinaryOrStegoBody(body)) {
            "上游返回图片/二进制隐写配置（非纯文本 JSON），App 无法直接解析；请改用内置的每日同步 JSON 镜像源"
        }
        val headTrimmed = body.trimStart()
        val isJsonLike = headTrimmed.startsWith("{") || headTrimmed.startsWith("[")
        val isM3u = !isJsonLike && (headTrimmed.startsWith("#EXTM3U") || body.lineSequence().any { it.trimStart().startsWith("#EXTINF:") })
        if (isM3u) {
            val lines = body.lines()
            val extLines = lines.filter { it.trimStart().startsWith("#EXTINF") }
            val streamLineCount = lines.count { isStreamLine(it) }
            val count = if (extLines.isNotEmpty()) maxOf(extLines.size, streamLineCount) else streamLineCount
            require(count > 0) { "未解析到有效直播频道（返回内容可能不是有效 M3U 列表）" }
            val names = extLines.map { it.substringAfterLast(',').trim() }.filter { it.isNotBlank() }
            val groups = extLines.mapNotNull { l -> groupRegex.find(l)?.groupValues?.getOrNull(1)?.takeIf { g -> g.isNotBlank() } }.distinct()
            val preview = names.take(5).joinToString("、")
            val groupInfo = if (groups.isNotEmpty()) " · 分组如 ${groups.take(3).joinToString("/")}" else ""
            val previewInfo = if (preview.isNotBlank()) " · 含：$preview 等" else ""
            return SubParseResult("m3u", "直播 M3U", count, -1, "$count 个直播频道$groupInfo$previewInfo", isM3u = true)
        }

        val jsonCandidate = extractJsonCandidate(body)
        if (jsonCandidate != null) {
            if (jsonCandidate.startsWith("{")) {
                val obj = runCatching { JSONObject(jsonCandidate) }.getOrNull()
                if (obj != null) {
                    // 1) 苹果 CMS 直连接口
                    val listArr = obj.optJSONArray("list")
                    val isCms = listArr != null && obj.optJSONArray("sites") == null &&
                        (obj.has("class") || obj.has("pagecount") || obj.has("limit") || url.contains("provide/vod") || url.contains("json.html") || listArr.optJSONObject(0)?.has("vod_name") == true) &&
                        (listArr.length() == 0 || listArr.optJSONObject(0)?.has("vod_name") == true || listArr.optJSONObject(0)?.has("vod_id") == true)
                    if (isCms && listArr != null) {
                        val cats = obj.optJSONArray("class")?.length() ?: 0
                        val total = optFlexibleInt(obj, "total", listArr.length())
                        val sampleNames = (0 until minOf(listArr.length(), 5)).mapNotNull { listArr.optJSONObject(it)?.optString("vod_name") }.filter { it.isNotBlank() }
                        val sum = "${maxOf(total, listArr.length())} 部影片" +
                            (if (cats > 0) " · $cats 个分类" else "") +
                            (if (sampleNames.isNotEmpty()) " · 最新如：${sampleNames.take(3).joinToString("、")}" else "")
                        return SubParseResult("cms", "苹果CMS点播源", listArr.length(), cats.takeIf { it > 0 } ?: -1, sum, isM3u = false)
                    }

                    // 2) 多仓/线路清单（影视仓 urls 数组）
                    val urlsArr = obj.optJSONArray("urls")
                    if (urlsArr != null) {
                        val entries = parseUrlEntriesFromJsonArray(urlsArr, url)
                        require(entries.isNotEmpty()) { "多仓 urls 列表为空或未找到有效线路 URL" }
                        return SubParseResult(
                            "multirepo", "多仓线路清单", -1, entries.size,
                            "${entries.size} 条多仓线路 · 可一键展开为独立点播源或推送到电视影视仓",
                            repoEntries = entries.take(80), isM3u = false
                        )
                    }

                    // 3) TVBox / 影视仓单接口配置
                    val sites = obj.optJSONArray("sites")
                    val lives = obj.optJSONArray("lives")
                    val parses = obj.optJSONArray("parses")
                    if (sites != null || lives != null || parses != null || obj.has("spider") || obj.has("rules")) {
                        val siteCount = sites?.length() ?: 0
                        val siteNames = mutableListOf<String>()
                        val embedded = LinkedHashMap<String, String>()
                        val cmsCand = LinkedHashMap<String, String>()
                        if (sites != null) {
                            for (i in 0 until sites.length()) {
                                val s = sites.optJSONObject(i) ?: continue
                                val n = s.optString("name").trim()
                                if (i < 60 && n.isNotBlank() && siteNames.size < 6) siteNames.add(n)
                                val api = s.optString("api").trim()
                                val tp = s.opt("type")
                                val isHttpSite = api.startsWith("http://", true) || api.startsWith("https://", true)
                                val tpInt = (tp as? Number)?.toInt() ?: tp?.toString()?.toIntOrNull()
                                if (isHttpSite && (tpInt == null || tpInt == 1 || tpInt == 0) && cmsCand.size < 40) {
                                    val normApi = normalizeSourceUrl(api)
                                    if (isValidHttpSourceUrl(normApi) && !cmsCand.containsKey(normApi)) {
                                        cmsCand[normApi] = n.ifBlank { "CMS站点${cmsCand.size + 1}" }
                                    }
                                }
                            }
                        }
                        if (lives != null) {
                            for (i in 0 until lives.length()) {
                                val l = lives.optJSONObject(i) ?: continue
                                val u = normalizeSourceUrl(l.optString("url"))
                                val n = l.optString("name").trim().ifBlank { "直播源${i + 1}" }
                                if (u.startsWith("http") && !embedded.containsKey(u) && embedded.size < 30) embedded[u] = n
                            }
                        }
                        val parts = mutableListOf<String>()
                        if (sites != null) parts.add("$siteCount 个影视点播站点")
                        if (lives != null) parts.add("${lives.length()} 个内嵌直播源")
                        if (parses != null) parts.add("${parses.length()} 个解析器")
                        val tail = if (siteNames.isNotEmpty()) " · 站点如：${siteNames.take(4).joinToString("、")}" else ""
                        return SubParseResult(
                            "tvbox", "TVBox/影视仓点播接口", -1, siteCount,
                            parts.joinToString(" · ") + tail, embedded.map { it.value to it.key },
                            embeddedCmsCandidates = cmsCand.map { it.value to it.key }, isM3u = false
                        )
                    }
                } else {
                    throw IllegalArgumentException("JSON 解析失败：返回内容格式异常或被中转页拦截")
                }
            } else if (jsonCandidate.startsWith("[")) {
                val arr = runCatching { JSONArray(jsonCandidate) }.getOrNull()
                if (arr != null) {
                    val entries = parseUrlEntriesFromJsonArray(arr, url)
                    if (entries.isNotEmpty()) {
                        return SubParseResult("multirepo", "多仓线路清单", -1, entries.size, "${entries.size} 条线路 · 可一键展开", repoEntries = entries.take(80))
                    }
                }
            }
        }

        // 文本型多仓（每行 名称$URL 或 纯 URL）
        val textEntries = parseTextRepoLines(body)
        if (textEntries.size >= 2) {
            return SubParseResult("multirepo", "线路文本列表", -1, textEntries.size, "${textEntries.size} 条线路（文本配置） · 可一键展开", repoEntries = textEntries.take(80))
        }

        val pathOnly = url.substringAfter("://").substringAfter("/", "").substringBefore("?").lowercase(Locale.US)
        require(!(pathOnly.endsWith(".m3u") || pathOnly.endsWith(".m3u8"))) {
            "该 .m3u 地址未返回有效的直播频道列表（链接可能已失效）"
        }
        val nonEmpty = body.lines().count { it.trim().startsWith("http") }
        return SubParseResult("other", "文本/自定义源", nonEmpty.takeIf { it > 0 } ?: -1, -1, "文本配置（${body.length} 字符）", isM3u = false)
    }

    fun mergeM3u(texts: List<String>): Pair<String, Int> {
        val out = LinkedHashSet<String>()
        val seenUrls = HashSet<String>()
        for (raw in texts) {
            val lines = raw.trimStart('\uFEFF').lines()
            var pending = StringBuilder()
            for (lineRaw in lines) {
                val line = lineRaw.trim()
                if (line.isEmpty() || line.startsWith("#EXTM3U")) continue
                if (line.startsWith("#EXTINF")) {
                    pending = StringBuilder(line)
                    continue
                }
                if (line.startsWith("#")) {
                    if (pending.isNotEmpty()) pending.append('\n').append(line)
                    continue
                }
                if (isStreamLine(line) && seenUrls.add(line)) {
                    if (pending.isNotEmpty()) {
                        out.add(pending.toString()); out.add(line)
                    } else {
                        out.add(line)
                    }
                }
                pending = StringBuilder()
            }
        }
        val content = buildString {
            append("#EXTM3U\n")
            for (s in out) append(s).append('\n')
        }
        return content to seenUrls.size
    }

    // ==================== 苹果 CMS 点播辅助 ====================

    fun normalizeCmsBaseUrl(url: String): String {
        val u = normalizeSourceUrl(url).replace(Regex("/at/xml/?"), "/")
        val qIdx = u.indexOf('?')
        val rawBase = if (qIdx < 0) u else u.substring(0, qIdx)
        val base = if (rawBase.substringAfter("://", "").contains("/")) rawBase.trimEnd('/') else rawBase
        if (qIdx < 0) return base
        val query = u.substring(qIdx + 1)
        val kept = query.split('&').filter { pair ->
            val k = pair.substringBefore('=').lowercase(Locale.US)
            k !in setOf("ac", "wd", "t", "pg", "ids")
        }
        return if (kept.isEmpty()) base else base + "?" + kept.joinToString("&")
    }

    fun buildCmsUrl(base: String, params: Map<String, String>): String {
        val clean = normalizeCmsBaseUrl(base)
        val q = params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        return clean + (if (clean.contains('?')) "&" else "?") + q
    }

    fun parseCmsCategories(jsonText: String): List<CmsCategory> {
        val cleaned = extractJsonCandidate(jsonText) ?: jsonText.trimStart('\uFEFF')
        val obj = runCatching { JSONObject(cleaned) }.getOrNull() ?: return emptyList()
        val arr = obj.optJSONArray("class") ?: return emptyList()
        val out = LinkedHashMap<Int, String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = optFlexibleInt(o, "type_id", 0)
            val name = o.optString("type_name").trim()
            if (id > 0 && name.isNotBlank() && !out.containsKey(id)) out[id] = name
        }
        return out.map { CmsCategory(it.key, it.value) }
    }

    fun parseCmsPage(jsonText: String): CmsPageData {
        val cleaned = extractJsonCandidate(jsonText) ?: jsonText.trimStart('\uFEFF')
        val obj = JSONObject(cleaned)
        val arr = obj.optJSONArray("list") ?: JSONArray()
        val videos = ArrayList<CmsVideo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("vod_name").trim()
            if (name.isEmpty()) continue
            videos.add(
                CmsVideo(
                    id = o.opt("vod_id")?.toString() ?: "",
                    name = name,
                    typeName = o.optString("type_name").trim(),
                    remarks = o.optString("vod_remarks").trim(),
                    pic = o.optString("vod_pic").trim(),
                    playUrl = o.optString("vod_play_url").trim(),
                    intro = o.optString("vod_content").replace(Regex("<[^>]+>"), "").trim().take(200)
                )
            )
        }
        return CmsPageData(
            page = optFlexibleInt(obj, "page", 1),
            pageCount = optFlexibleInt(obj, "pagecount", 1),
            total = optFlexibleInt(obj, "total", videos.size),
            categories = parseCmsCategories(cleaned),
            videos = videos
        )
    }

    /** 多线路 vod_play_url（$$$ 分隔）优先挑 m3u8/mp4 直链最多的线路，返回 (集名, 地址) */
    fun parseBestEpisodes(playUrl: String): List<Pair<String, String>> {
        if (playUrl.isBlank()) return emptyList()
        val lines = playUrl.split("\$\$\$")
        fun parseLine(line: String): List<Pair<String, String>> {
            val eps = ArrayList<Pair<String, String>>()
            for (ep in line.split('#')) {
                val e = ep.trim()
                if (e.isEmpty()) continue
                val dollar = e.indexOf('$')
                val u: String
                val nm: String
                if (dollar >= 0) {
                    nm = e.substring(0, dollar).trim()
                    u = e.substring(dollar + 1).trim()
                } else {
                    val httpIdx = e.indexOf("http", ignoreCase = true)
                    if (httpIdx >= 0) {
                        nm = e.substring(0, httpIdx).trim()
                        u = e.substring(httpIdx).trim()
                    } else {
                        nm = ""
                        u = e
                    }
                }
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    eps.add((nm.ifBlank { "第${eps.size + 1}集" }) to u)
                }
            }
            return eps
        }
        val parsed = lines.map { parseLine(it) }.filter { it.isNotEmpty() }
        val best = parsed.maxByOrNull { list ->
            val direct = list.count { it.second.lowercase(Locale.US).let { u -> ".m3u8" in u || ".mp4" in u } }
            direct * 10_000 + list.size
        } ?: emptyList()
        return best
    }

    fun extractStreamUrlFromHtml(html: String): String? {
        val unescaped = html.replace("\\/", "/")
        val matches = Regex("""https?://[^\s"'<>\\]+\.(?:m3u8|mp4)(?:\?[^\s"'<>\\]*)?""").findAll(unescaped).map { it.value }.toList()
        return matches.firstOrNull { ".m3u8" in it } ?: matches.firstOrNull()
    }
}

class SubSourceManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("crystal_sub_sources", Context.MODE_PRIVATE)

    var autoRefresh: Boolean
        get() = prefs.getBoolean("auto_refresh", true)
        set(v) { prefs.edit().putBoolean("auto_refresh", v).apply() }

    var autoSyncToTv: Boolean
        get() = prefs.getBoolean("auto_sync_tv", false)
        set(v) { prefs.edit().putBoolean("auto_sync_tv", v).apply() }

    var lastAutoRefreshAt: Long
        get() = prefs.getLong("last_auto_refresh_at", 0L)
        set(v) { prefs.edit().putLong("last_auto_refresh_at", v).apply() }

    fun builtinDefaults(): List<SubSourceItem> = defaultBuiltins()

    private fun save(list: List<SubSourceItem>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("items_json", arr.toString()).apply()
    }

    fun load(): List<SubSourceItem> {
        val raw = prefs.getString("items_json", null)
        if (raw != null) {
            val arr = runCatching { JSONArray(raw) }.getOrNull()
            if (arr != null) {
                val list = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { SubSourceItem.fromJson(it) } }
                    .filter { it.id.isNotBlank() && it.url.isNotBlank() }
                if (list.isNotEmpty()) {
                    if (prefs.getInt("builtin_set_ver", 1) < BUILTIN_SET_VER) {
                        val migrated = migrateBuiltinList(list, builtinDefaults())
                        save(migrated)
                        prefs.edit().putInt("builtin_set_ver", BUILTIN_SET_VER).apply()
                        return migrated
                    }
                    return list
                }
            }
        }
        val def = builtinDefaults()
        save(def)
        prefs.edit().putInt("builtin_set_ver", BUILTIN_SET_VER).apply()
        return def
    }

    fun addOrUpdate(item: SubSourceItem) {
        val norm = item.copy(url = SubSourceParser.normalizeSourceUrl(item.url))
        val cur = load().toMutableList()
        val idx = cur.indexOfFirst { it.url.equals(norm.url, ignoreCase = true) }
        if (idx >= 0) {
            val old = cur[idx]
            cur[idx] = norm.copy(id = old.id, builtin = old.builtin, enabled = old.enabled, contentHash = if (old.name != norm.name) old.contentHash else norm.contentHash)
        } else {
            cur.add(0, norm)
        }
        save(cur)
    }

    fun remove(id: String) { save(load().filterNot { it.id == id }) }

    fun setEnabled(id: String, enabled: Boolean) {
        save(load().map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun updateItem(updated: SubSourceItem) {
        save(load().map { if (it.id == updated.id) updated else it })
    }

    fun restoreBuiltins(): List<SubSourceItem> {
        val cur = load().toMutableList()
        for (b in builtinDefaults()) if (cur.none { it.url.equals(b.url, true) }) cur.add(b)
        save(cur)
        return cur
    }

    private fun fetchUrlOnce(targetUrl: String): Pair<String, Long> {
        val start = System.currentTimeMillis()
        var current = SubSourceParser.normalizeSourceUrl(targetUrl)
        var hops = 0
        while (true) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 9_000
                conn.readTimeout = 13_000
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36")
                conn.setRequestProperty("Accept", "*/*")
                conn.setRequestProperty("Cache-Control", "no-cache, no-store")
                conn.setRequestProperty("Pragma", "no-cache")
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("重定向缺少 Location（HTTP $code）")
                    if (hops >= 8) throw IllegalStateException("重定向次数过多")
                    current = SubSourceParser.normalizeSourceUrl(URL(URL(current), loc).toExternalForm())
                    hops++
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                val bos = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                var total = 0L
                val cap = 24L * 1024L * 1024L
                conn.inputStream.use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        bos.write(buf, 0, n)
                        total += n
                        if (total > cap) break
                    }
                }
                val txt = bos.toString("UTF-8").trimStart('\uFEFF')
                return txt to (System.currentTimeMillis() - start)
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 强制从上游拉最新内容（禁用缓存，自动跟随重定向），失败自动切换加速镜像 */
    suspend fun fetchLatestRaw(url: String): Pair<String, Long> = withContext(Dispatchers.IO) {
        val candidates = SubSourceParser.mirrorCandidates(url)
        var lastErr: Throwable? = null
        for (c in candidates) {
            try {
                return@withContext fetchUrlOnce(c)
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        throw IllegalStateException(lastErr?.message ?: "无法访问订阅源地址")
    }

    suspend fun refreshItem(item: SubSourceItem): Pair<SubSourceItem, String> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        try {
            val (body, ms) = fetchLatestRaw(item.url)
            val parsed = SubSourceParser.parse(item.url, body)
            val h = SubSourceParser.sha256Short(body)
            val timeStr = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(now))
            val changed = item.contentHash.isNotBlank() && item.contentHash != h
            val status = when {
                changed -> "🔄 上游刚更新 · ${parsed.summary} · ${ms}ms（已同步 $timeStr）"
                item.contentHash == h -> "✅ 已是最新 · ${parsed.summary} · ${ms}ms（核对 $timeStr）"
                else -> "✅ 拉取成功 · ${parsed.summary} · ${ms}ms（同步 $timeStr）"
            }
            val updated = item.copy(
                kind = parsed.kind, channelCount = parsed.channelCount, siteCount = parsed.siteCount,
                contentHash = h, statusText = status, lastChecked = now,
                lastChangedAt = if (changed || item.lastChangedAt == 0L) now else item.lastChangedAt
            )
            updated to body
        } catch (e: Throwable) {
            item.copy(statusText = "❌ 更新失败：${e.message ?: "网络超时"}", lastChecked = now) to ""
        }
    }

    /** 批量刷新已启用源（分批并发 6 路，避免移动网络瞬时连接过多），若开启同步电视则重推 M3U */
    suspend fun refreshEnabledBatch(items: List<SubSourceItem>, adb: AdbManager?, autoPush: Boolean): Triple<List<SubSourceItem>, Int, String> = coroutineScope {
        val enabled = items.filter { it.enabled }
        val results = mutableListOf<Pair<SubSourceItem, String>>()
        for (chunk in enabled.chunked(6)) {
            results.addAll(chunk.map { async { refreshItem(it) } }.map { it.await() })
        }
        val byId = results.associate { it.first.id to it.first }
        val newList = items.map { byId[it.id] ?: it }
        val changedCount = results.count { r -> r.first.statusText.startsWith("🔄") }
        lastAutoRefreshAt = System.currentTimeMillis()
        var pushNote = ""
        if (autoPush && adb != null && adb.state.value.connected && results.any { it.second.isNotBlank() }) {
            val bodies = results.map { it.second }.filter { it.trimStart().startsWith("#EXTM3U") || it.contains("#EXTINF") }
            if (bodies.isNotEmpty()) {
                val (merged, count) = SubSourceParser.mergeM3u(bodies)
                val f = File(context.filesDir, "subs/auto_live.m3u")
                f.parentFile?.mkdirs()
                f.writeText(merged, Charsets.UTF_8)
                adb.push(f, TV_SYNC_REMOTE_PATH)
                    .onSuccess { pushNote = "；已自动把最新 $count 频道覆盖推送到电视固定文件" }
                    .onFailure { pushNote = "；推送电视失败：${it.message}" }
            }
        }
        Triple(newList, changedCount, pushNote)
    }

    suspend fun mergeEnabledAndPushToTv(items: List<SubSourceItem>, adb: AdbManager): String = withContext(Dispatchers.IO) {
        val enabled = items.filter { it.enabled && it.kind !in setOf("tvbox", "cms", "multirepo") }
        require(enabled.isNotEmpty()) { "请先勾选至少一个「直播」源再合并（点播/多仓源请用卡片上的推送或电视打开功能）" }
        val bodies = mutableListOf<String>()
        var fetchedOk = 0
        val errors = mutableListOf<String>()
        enabled.forEach { s ->
            val res = refreshItem(s)
            updateItem(res.first)
            if (res.second.isNotBlank()) {
                val parsed = SubSourceParser.parse(s.url, res.second)
                if (parsed.isM3u) { bodies.add(res.second); fetchedOk++ }
                else errors.add("${s.name}（非直接 M3U 格式，请先提取直播源）")
            } else errors.add("${s.name}（拉取失败）")
        }
        require(bodies.isNotEmpty()) { "没有可用于合并的 M3U 源：${errors.joinToString("、")}" }
        val (merged, count) = SubSourceParser.mergeM3u(bodies)
        val f = File(context.filesDir, "subs/auto_live.m3u")
        f.parentFile?.mkdirs()
        f.writeText(merged, Charsets.UTF_8)
        adb.push(f, TV_SYNC_REMOTE_PATH).getOrThrow()
        val skipNote = if (errors.isNotEmpty()) "（跳过 ${errors.size} 个不可用/非M3U源）" else ""
        "✅ 已从上游实时拉取 $fetchedOk 个源合并去重为 $count 个频道$skipNote，推送至电视 $TV_SYNC_REMOTE_PATH"
    }

    // ==================== 苹果 CMS 点播接口 ====================

    private suspend fun fillMissingPlayUrls(baseUrl: String, videos: List<CmsVideo>): List<CmsVideo> {
        val missing = videos.filter { it.playUrl.isBlank() && it.id.isNotBlank() }.distinctBy { it.id }
        if (missing.isEmpty()) return videos
        val fetched = LinkedHashMap<String, CmsVideo>()
        for (chunk in missing.take(24).chunked(16)) {
            try {
                val u = SubSourceParser.buildCmsUrl(baseUrl, mapOf("ac" to "detail", "ids" to chunk.joinToString(",") { it.id }))
                val (body, _) = fetchLatestRaw(u)
                val page = SubSourceParser.parseCmsPage(body)
                page.videos.forEach { fetched[it.id] = it }
            } catch (_: Throwable) {}
        }
        if (fetched.isEmpty()) return videos
        return videos.map { v ->
            val f = fetched[v.id]
            if (f != null && v.playUrl.isBlank()) v.copy(playUrl = f.playUrl, intro = if (v.intro.isBlank()) f.intro else v.intro) else v
        }
    }

    suspend fun cmsList(baseUrl: String, typeId: Int? = null, page: Int = 1, typeNameHint: String? = null): CmsPageData = withContext(Dispatchers.IO) {
        val params = linkedMapOf("ac" to "list", "pg" to page.toString())
        if (typeId != null) params["t"] = typeId.toString()
        val (body, _) = fetchLatestRaw(SubSourceParser.buildCmsUrl(baseUrl, params))
        var pageData = SubSourceParser.parseCmsPage(body)
        // 部分站点 t= 过滤存在 bug 只返回 0~4 条，回退 videolist 客户端过滤
        if (typeId != null && pageData.videos.size < 5 && !typeNameHint.isNullOrBlank()) {
            runCatching {
                val (vb, _) = fetchLatestRaw(SubSourceParser.buildCmsUrl(baseUrl, mapOf("ac" to "videolist", "pg" to page.toString())))
                val vData = SubSourceParser.parseCmsPage(vb)
                val filtered = vData.videos.filter { it.typeName.contains(typeNameHint) }
                if (filtered.isNotEmpty()) pageData = pageData.copy(videos = filtered, categories = pageData.categories.ifEmpty { vData.categories })
            }
        }
        val filled = fillMissingPlayUrls(baseUrl, pageData.videos)
        pageData.copy(videos = filled)
    }

    suspend fun cmsSearch(baseUrl: String, keyword: String): List<CmsVideo> = withContext(Dispatchers.IO) {
        var videos = emptyList<CmsVideo>()
        try {
            val (b1, _) = fetchLatestRaw(SubSourceParser.buildCmsUrl(baseUrl, mapOf("ac" to "videolist", "wd" to keyword, "pg" to "1")))
            videos = SubSourceParser.parseCmsPage(b1).videos
        } catch (_: Throwable) {}
        if (videos.isEmpty()) {
            val (b2, _) = fetchLatestRaw(SubSourceParser.buildCmsUrl(baseUrl, mapOf("ac" to "list", "wd" to keyword, "pg" to "1")))
            videos = SubSourceParser.parseCmsPage(b2).videos
        }
        fillMissingPlayUrls(baseUrl, videos)
    }

    suspend fun cmsEpisodes(baseUrl: String, vodId: String): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val (body, _) = fetchLatestRaw(SubSourceParser.buildCmsUrl(baseUrl, mapOf("ac" to "detail", "ids" to vodId)))
        val first = SubSourceParser.parseCmsPage(body).videos.firstOrNull() ?: return@withContext emptyList()
        SubSourceParser.parseBestEpisodes(first.playUrl)
    }

    /** 若剧集地址为网页分享链而非 m3u8/mp4，轻量提取页面里的真实播放流地址 */
    suspend fun resolveDirectStreamIfNeeded(url: String): String = withContext(Dispatchers.IO) {
        val low = url.lowercase(java.util.Locale.US)
        if (".m3u8" in low || ".mp4" in low) return@withContext url
        try {
            val (txt, _) = fetchUrlOnce(url)
            SubSourceParser.extractStreamUrlFromHtml(txt) ?: url
        } catch (_: Throwable) { url }
    }

    /** 从 TVBox 单接口的 HTTP 候选站点中实测筛选真正可用的苹果 CMS 点播源 */
    suspend fun extractVerifiedCms(candidates: List<Pair<String, String>>): List<Triple<String, String, String>> = coroutineScope {
        val distinct = candidates.distinctBy { SubSourceParser.normalizeCmsBaseUrl(it.second) }.take(36)
        val found = mutableListOf<Triple<String, String, String>>()
        for (chunk in distinct.chunked(6)) {
            if (found.size >= 12) break
            val part = chunk.map { (nm, api) ->
                async {
                    try {
                        val clean = SubSourceParser.normalizeCmsBaseUrl(api)
                        val (body, ms) = fetchLatestRaw(SubSourceParser.buildCmsUrl(clean, mapOf("ac" to "videolist", "pg" to "1")))
                        val page = SubSourceParser.parseCmsPage(body)
                        if (page.videos.size >= 3 && page.videos.any { it.playUrl.isNotBlank() }) {
                            Triple(nm, clean, "${page.videos.size} 部样本影片实测拉通 · ${ms}ms")
                        } else null
                    } catch (_: Throwable) { null }
                }
            }.map { it.await() }.filterNotNull()
            found.addAll(part)
        }
        found.distinctBy { it.second }.take(12)
    }

    companion object {
        const val TV_SYNC_REMOTE_PATH = "/sdcard/Download/CrystalADB_直播源_自动更新.m3u"
        const val BUILTIN_SET_VER = 4

        private const val XY_RAW = "https://fastly.jsdelivr.net/gh/xycvip/tvbox-ysc-config@main/output"
        private const val LC_RAW = "https://fastly.jsdelivr.net/gh/Lightconer/tvbox-ysc-config@main/output"

        /** 面向中国大陆实测可达、可持续更新的预置源：7 个国内直播源 + 18 个点播/多仓源（含截图 13 个同名源 + App 内直接搜片 CMS 源） */
        fun defaultBuiltins(): List<SubSourceItem> = listOf(
            // ---- 7 个国内直播源 ----
            SubSourceItem("cn_guovin_pages", "国内综合精选·央视卫视（GitHub Pages 直连）", "https://guovin.github.io/iptv-api/result.m3u", builtin = true),
            SubSourceItem("cn_vbsky_ipv4", "国内 IPv4 IPTV 高清源（GitHub Pages 直连）", "https://vbskycn.github.io/iptv/tv/iptv4.m3u", builtin = true),
            SubSourceItem("cn_guovin_ipv4_mirror", "国内 IPv4 每日高速源（加速镜像）", "https://gh-proxy.com/https://raw.githubusercontent.com/Guovin/iptv-api/gd/output/ipv4/result.m3u", builtin = true),
            SubSourceItem("cn_yuechan_gntv", "中文卫视与港台精选 GNTV", "https://gh-proxy.com/https://raw.githubusercontent.com/YueChan/Live/main/GNTV.m3u", builtin = true),
            SubSourceItem("cn_yuechan_iptv", "中文高清 IPTV 精选源", "https://gh-proxy.com/https://raw.githubusercontent.com/YueChan/Live/main/IPTV.m3u", builtin = true),
            SubSourceItem("cn_fan_itv", "运营商 ITV 频道源", "https://gh-proxy.com/https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/itv.m3u", builtin = true),
            SubSourceItem("cn_fan_ipv6", "IPv6 央视卫视源（需宽带支持 IPv6）", "https://gh-proxy.com/https://raw.githubusercontent.com/fanmingming/live/main/tv/m3u/ipv6.m3u", builtin = true),

            // ---- 截图同款预置点播源（上游每日 CI 自动追源清洗 + 原入口镜像回退，确保后续可更新） ----
            SubSourceItem("cms_taopian", "淘片点播·苹果CMS直连（App内直接搜片）", "https://taopianapi.com/cjapi/mc/vod/json.html", kind = "cms", builtin = true),
            SubSourceItem("cms_huya", "虎牙资源·苹果CMS直连（App内直接搜片）", "https://www.huyaapi.com/api.php/provide/vod/", kind = "cms", builtin = true),
            SubSourceItem("cms_baidu", "百度资源·苹果CMS直连（App内直接搜片）", "https://api.apibdzy.com/api.php/provide/vod/", kind = "cms", builtin = true),
            SubSourceItem("vod_feimao", "肥猫点播（每日自动同步·清洗版）", "$XY_RAW/feimao.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_fantaiying", "饭太硬点播（每日自动同步·解决图片隐写）", "$XY_RAW/fantaiying.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_wangerxiao", "王二小点播（每日自动同步·99站点）", "$XY_RAW/wangerxiao.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_moyuer", "摸鱼儿点播（每日自动同步·100站点）", "$XY_RAW/moyuer.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_aowu", "嗷呜点播（每日自动同步）", "$XY_RAW/aowu.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_xiaosa", "潇洒点播（每日自动同步）", "$XY_RAW/xiaosa.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_laoliubei", "老刘备点播（原仓直连+镜像兜底）", "https://raw.liucn.cc/box/m.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_xiaoma", "小马点播（高速镜像·62站点）", "$XY_RAW/xiaoma.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_4k", "小盒子4K点播（每日自动同步）", "$LC_RAW/4k.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_xiaohezi", "小盒子单仓点播（123站点·每日同步）", "$LC_RAW/xiaohezi.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_xiaohezi_dc", "小盒子多仓（18仓·可展开）", "http://xhztv.top/dc", kind = "multirepo", builtin = true),
            SubSourceItem("vod_shiguang", "拾光多仓（54仓·每日同步）", "$LC_RAW/shiguang.json", kind = "multirepo", builtin = true),
            SubSourceItem("vod_tinghao", "挺好分享多仓（32仓·每日同步）", "$LC_RAW/tinghao.json", kind = "multirepo", builtin = true),
            SubSourceItem("vod_baohe", "宝盒点播（每日自动同步·70站点）", "$XY_RAW/baohe.json", kind = "tvbox", builtin = true),
            SubSourceItem("vod_agg_all", "全网点播聚合大仓（600+站点·每日同步）", "$LC_RAW/%E5%8D%95%E4%BB%93%E8%81%9A%E5%90%88.json", kind = "tvbox", builtin = true),

            // ---- App 内直接搜片选集推电视的苹果 CMS 源（无需 TVBox 壳） ----
        )

        /** 升级预置源版本时：移除旧的内置预置源、换上新内置源，完整保留用户自定义源 */
        fun migrateBuiltinList(existing: List<SubSourceItem>, newBuiltins: List<SubSourceItem>): List<SubSourceItem> {
            val customs = existing.filterNot { it.builtin }.filter { old -> newBuiltins.none { it.url.equals(old.url, true) } }
            return newBuiltins + customs
        }
    }
}
