package com.crystaladb.tv.store

import org.json.JSONArray
import org.json.JSONObject

data class AssetCandidate(val name: String, val url: String, val sizeBytes: Long)

data class StoreResolved(
    val tag: String,
    val version: String,
    val assetName: String,
    val assetUrl: String,
    val sizeBytes: Long,
    val checkedAt: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("tag", tag).put("version", version).put("assetName", assetName)
        .put("assetUrl", assetUrl).put("sizeBytes", sizeBytes).put("checkedAt", checkedAt)

    companion object {
        fun fromJson(o: JSONObject) = StoreResolved(
            tag = o.optString("tag", ""),
            version = o.optString("version", ""),
            assetName = o.optString("assetName", ""),
            assetUrl = o.optString("assetUrl", ""),
            sizeBytes = o.optLong("sizeBytes", 0L),
            checkedAt = o.optLong("checkedAt", 0L)
        )
    }
}

data class StoreApp(
    val id: String,
    val name: String,
    val emoji: String = "📺",
    val category: String = "工具桌面",
    val sourceType: String = "github", // github | official
    val repo: String = "",
    val assetRegex: String = "",
    val stableOnly: Boolean = true,
    val packageName: String = "",
    val launcherActivity: String = "",
    val tag: String = "",
    val version: String = "",
    val assetName: String = "",
    val assetUrl: String = "",
    val sizeBytes: Long = 0L,
    val sha256: String = "",
    val minSdk: Int = 21,
    val license: String = "",
    val description: String = "",
    val note: String = "",
    val leanback: Boolean = true,
    val customAdded: Boolean = false
) {
    val cleanVersion: String get() = version.removePrefix("v").removePrefix("V")

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("emoji", emoji).put("category", category)
        .put("sourceType", sourceType).put("repo", repo).put("assetRegex", assetRegex)
        .put("stableOnly", stableOnly).put("packageName", packageName).put("launcherActivity", launcherActivity)
        .put("tag", tag).put("version", version).put("assetName", assetName).put("assetUrl", assetUrl)
        .put("sizeBytes", sizeBytes).put("sha256", sha256).put("minSdk", minSdk).put("license", license)
        .put("description", description).put("note", note).put("leanback", leanback).put("customAdded", customAdded)

    fun withResolved(r: StoreResolved, clearSha: Boolean = true): StoreApp = copy(
        tag = r.tag, version = r.version, assetName = r.assetName, assetUrl = r.assetUrl,
        sizeBytes = if (r.sizeBytes > 0) r.sizeBytes else sizeBytes,
        sha256 = if (clearSha) "" else sha256
    )

    companion object {
        fun fromJson(o: JSONObject) = StoreApp(
            id = o.optString("id", "").ifBlank { o.optString("repo", o.optString("name", "")).hashCode().toString() },
            name = o.optString("name", "未命名应用"),
            emoji = o.optString("emoji", "📺").ifBlank { "📺" },
            category = o.optString("category", "工具桌面"),
            sourceType = o.optString("sourceType", if (o.optString("repo", "").isNotBlank()) "github" else "official"),
            repo = o.optString("repo", ""),
            assetRegex = o.optString("assetRegex", ""),
            stableOnly = o.optBoolean("stableOnly", true),
            packageName = o.optString("packageName", ""),
            launcherActivity = o.optString("launcherActivity", ""),
            tag = o.optString("tag", ""),
            version = o.optString("version", ""),
            assetName = o.optString("assetName", ""),
            assetUrl = o.optString("assetUrl", ""),
            sizeBytes = o.optLong("sizeBytes", 0L),
            sha256 = o.optString("sha256", ""),
            minSdk = o.optInt("minSdk", 21),
            license = o.optString("license", ""),
            description = o.optString("description", ""),
            note = o.optString("note", ""),
            leanback = o.optBoolean("leanback", true),
            customAdded = o.optBoolean("customAdded", false)
        )
    }
}

object StoreLogic {
    const val DEFAULT_MIRROR_CDN = "https://cdn.jsdelivr.net/gh/jk518/CrystalADB-TV@main/appstore/tv_apps.json"
    const val DEFAULT_MIRROR_RAW = "https://raw.githubusercontent.com/jk518/CrystalADB-TV/main/appstore/tv_apps.json"

    fun parseCatalog(jsonText: String): List<StoreApp> {
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("apps") ?: return emptyList()
        val list = mutableListOf<StoreApp>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val app = runCatching { StoreApp.fromJson(o) }.getOrNull() ?: continue
            if (app.name.isBlank() || (app.assetUrl.isBlank() && app.repo.isBlank())) continue
            list.add(app)
        }
        return list
    }

    fun catalogJson(apps: List<StoreApp>): String {
        val root = JSONObject().put("schema", 1).put("updatedAt", System.currentTimeMillis())
        val arr = JSONArray()
        apps.forEach { arr.put(it.toJson()) }
        root.put("apps", arr)
        return root.toString(2)
    }

    /** 支持 owner/repo、https://github.com/owner/repo(.git) 等输入，统一返回 owner/repo。 */
    fun normalizeRepo(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.startsWith("https://", true) || s.startsWith("http://", true)) {
            val u = runCatching { java.net.URL(s) }.getOrNull() ?: return ""
            if (!u.host.contains("github.com", true)) return ""
            s = u.path.trim('/')
        }
        s = s.removePrefix("github.com/").removeSuffix(".git").trim('/')
        val parts = s.split('/')
        if (parts.size < 2) return ""
        val owner = parts[0].filter { it.isLetterOrDigit() || it == '-' }.take(39)
        val repo = parts[1].filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }.take(100)
        return if (owner.isNotBlank() && repo.isNotBlank()) "$owner/$repo" else ""
    }

    /** 仅对 github.com 下载链接套用加速前缀，避免给官方 CDN 链接或已加速链接重复拼接。 */
    fun wrapMirror(url: String, mirror: String): String {
        val m = mirror.trim().trimEnd('/')
        if (m.isBlank()) return url
        if (url.startsWith(m, ignoreCase = true)) return url
        if (!url.startsWith("https://github.com/", true) && !url.startsWith("http://github.com/", true)) return url
        return "$m/$url"
    }

    /** 从 GitHub Releases API assets 中挑最适合电视 CPU 架构的安装包。 */
    fun pickApkAsset(assets: List<AssetCandidate>, assetRegex: String, abis: List<String>): AssetCandidate? {
        val apks = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) && it.url.isNotBlank() &&
                !it.name.contains("symbols", true) && !it.name.contains("androidTest", true)
        }
        if (apks.isEmpty()) return null
        val regexMatched = runCatching {
            val rx = Regex(assetRegex.trim(), RegexOption.IGNORE_CASE)
            apks.filter { rx.matches(it.name) || rx.containsMatchIn(it.name) }
        }.getOrDefault(emptyList())

        val pool: List<AssetCandidate> = if (assetRegex.isNotBlank() && regexMatched.isNotEmpty()) {
            regexMatched
        } else {
            apks.filter { !it.name.contains("debug", true) }.ifEmpty { apks }
        }
        if (pool.size == 1) return pool.first()

        val abiLower = abis.map { it.lowercase() }
        val has64Arm = abiLower.any { it.contains("arm64") || it.contains("aarch64") }
        val hasArm = abiLower.any { it.contains("arm") } || abiLower.isEmpty()
        val hasX64 = abiLower.any { it.contains("x86_64") }
        val hasX86 = abiLower.any { it == "x86" || it.startsWith("x86,") } || hasX64

        fun score(c: AssetCandidate): Int {
            var s = if (regexMatched.contains(c)) 100 else 0
            val n = c.name.lowercase()
            val isUniversal = n.contains("universal") || n.contains("-all-") || n.contains("_all") || n.contains("-all.") || n.contains("fat")
            when {
                n.contains("arm64") || n.contains("arm64-v8a") || n.contains("aarch64") -> {
                    if (has64Arm) s += 42 else s -= 35
                }
                n.contains("armeabi") || n.contains("armv7") || n.contains("arm32") -> {
                    if (hasArm && !has64Arm) s += 42 else if (hasArm) s += 24
                }
                n.contains("x86_64") -> {
                    if (hasX64) s += 45 else s -= 30
                }
                Regex("(^|[^0-9a-z])x86([^0-9a-z]|$)").containsMatchIn(n) -> {
                    if (hasX86 && !has64Arm) s += 35 else s -= 25
                }
                isUniversal -> {
                    s += 30
                }
            }
            if (isUniversal && abis.isEmpty()) s += 20
            if (n.contains("release")) s += 6
            if (n.contains("leanback") || n.contains("-tv") || n.contains("_tv")) s += 8
            // 若用户写明了匹配规则但匹配到多架构，加权重给 TV 包名提示
            return s
        }
        return pool.sortedWith(compareByDescending<AssetCandidate> { score(it) }.thenBy { it.name.lowercase() }).firstOrNull()
    }

    /** 解析 GitHub releases/expanded_assets 网页片段中的 APK 下载链接（不依赖 GitHub API 配额）。 */
    fun parseExpandedAssetsHtml(html: String): List<AssetCandidate> {
        val primary = Regex("href=\"(/[^\"]+/releases/download/[^\"]+\\.apk)\"[^>]*>\\s*<span[^>]*class=\"[^\"]*text-bold[^\"]*\"[^>]*>([^<]+)</span>", RegexOption.IGNORE_CASE)
        val out = mutableListOf<AssetCandidate>()
        val seen = mutableSetOf<String>()
        primary.findAll(html).forEach { m ->
            val href = java.net.URLDecoder.decode(m.groupValues[1], "UTF-8")
            val name = m.groupValues[2].trim()
            if (seen.add(name) && !name.contains("symbols", true) && !name.contains("androidTest", true)) {
                out.add(AssetCandidate(name = name, url = "https://github.com$href", sizeBytes = 0L))
            }
        }
        if (out.isEmpty()) {
            val loose = Regex("href=\"(/[^\"]+/releases/download/[^\"]+\\.apk)\"", RegexOption.IGNORE_CASE)
            loose.findAll(html).forEach { m ->
                val href = java.net.URLDecoder.decode(m.groupValues[1], "UTF-8")
                val name = href.substringAfterLast('/')
                if (seen.add(name) && !name.contains("symbols", true) && !name.contains("debug", true)) {
                    out.add(AssetCandidate(name = name, url = "https://github.com$href", sizeBytes = 0L))
                }
            }
        }
        return out
    }

    /** 比较版本数字段，a>b 返回正数，a==b 返回 0。 */
    fun compareVersions(a: String, b: String): Int {
        val na = Regex("\\d+").findAll(a).map { it.value.toIntOrNull() ?: 0 }.toList()
        val nb = Regex("\\d+").findAll(b).map { it.value.toIntOrNull() ?: 0 }.toList()
        val n = maxOf(na.size, nb.size)
        for (i in 0 until n) {
            val va = na.getOrElse(i) { 0 }
            val vb = nb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "大小以仓库为准"
        val mb = bytes / 1024.0 / 1024.0
        return if (mb >= 1024) String.format("%.2f GB", mb / 1024.0) else String.format("%.1f MB", mb)
    }
}
