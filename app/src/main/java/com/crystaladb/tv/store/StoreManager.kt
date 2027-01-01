package com.crystaladb.tv.store

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.crystaladb.tv.BuildConfig
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.data.LocalNetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class StoreManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("crystal_store_prefs", Context.MODE_PRIVATE)
    private val ioMutex = Mutex()

    /** 已下载 APK 文件名 -> SHA-256，目录未提供哈希时用于二次命中缓存防篡改。 */
    private val shaMap: MutableMap<String, String> by lazy { loadShaMap() }

    private fun loadShaMap(): MutableMap<String, String> {
        val raw = prefs.getString("downloaded_sha_map_json", null) ?: return mutableMapOf()
        return runCatching {
            val o = JSONObject(raw)
            val m = mutableMapOf<String, String>()
            o.keys().forEach { k -> m[k] = o.optString(k, "") }
            m
        }.getOrDefault(mutableMapOf())
    }

    private fun saveShaMap() {
        val o = JSONObject()
        shaMap.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString("downloaded_sha_map_json", o.toString()).apply()
    }

    private val defaultCatalogText: String? by lazy {
        runCatching {
            context.assets.open("store_catalog_default.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
    }

    private val defaultCatalog: List<StoreApp> by lazy {
        defaultCatalogText?.let { t -> runCatching { StoreLogic.parseCatalog(t) }.getOrDefault(emptyList()) } ?: emptyList()
    }

    fun loadLocalCatalog(): List<StoreApp> {
        val cached = prefs.getString("catalog_cache_json", null)
        if (!cached.isNullOrBlank()) {
            val parsed = runCatching { StoreLogic.parseCatalog(cached) }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) {
                // 若内置默认目录比历史缓存更新/更全（如升级 App 后从 10 个扩到上百个），优先用内置新目录并刷新缓存
                if (defaultCatalog.isNotEmpty() && defaultCatalog.size > parsed.size && customCatalogUrl.isBlank()) {
                    defaultCatalogText?.let { prefs.edit().putString("catalog_cache_json", it).apply() }
                    return mergeWithCustomRepos(defaultCatalog)
                }
                return mergeWithCustomRepos(parsed)
            }
        }
        return mergeWithCustomRepos(defaultCatalog)
    }

    fun mergeWithCustomRepos(base: List<StoreApp>): List<StoreApp> {
        val custom = loadCustomRepos()
        if (custom.isEmpty()) return base
        val ids = base.map { it.id }.toHashSet()
        return base + custom.filter { it.id !in ids }
    }

    fun loadCustomRepos(): List<StoreApp> {
        val raw = prefs.getString("custom_repos_json", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { StoreApp.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun saveCustomRepos(list: List<StoreApp>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("custom_repos_json", arr.toString()).apply()
    }

    fun addOrUpdateCustomRepo(app: StoreApp) {
        val list = loadCustomRepos().toMutableList()
        val idx = list.indexOfFirst { it.repo.equals(app.repo, ignoreCase = true) && it.category == app.category }
        if (idx >= 0) list[idx] = app else list.add(app)
        saveCustomRepos(list)
    }

    fun removeCustomRepo(id: String) {
        saveCustomRepos(loadCustomRepos().filterNot { it.id == id })
    }

    var customCatalogUrl: String
        get() = prefs.getString("catalog_custom_url", "") ?: ""
        set(v) { prefs.edit().putString("catalog_custom_url", v.trim()).apply() }

    var downloadMirror: String
        get() = prefs.getString("download_mirror", "") ?: ""
        set(v) { prefs.edit().putString("download_mirror", v.trim()).apply() }

    var autoLaunch: Boolean
        get() = prefs.getBoolean("auto_launch_after_install", true)
        set(v) { prefs.edit().putBoolean("auto_launch_after_install", v).apply() }

    private fun loadResolvedCache(): MutableMap<String, StoreResolved> {
        val map = mutableMapOf<String, StoreResolved>()
        runCatching {
            val obj = JSONObject(prefs.getString("resolved_map_json", "{}") ?: "{}")
            obj.keys().forEach { k -> map[k] = StoreResolved.fromJson(obj.getJSONObject(k)) }
        }
        return map
    }

    private fun saveResolvedCache(map: Map<String, StoreResolved>) {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v.toJson()) }
        prefs.edit().putString("resolved_map_json", obj.toString()).apply()
    }

    fun applyResolvedCache(apps: List<StoreApp>): List<StoreApp> {
        val cache = loadResolvedCache()
        return apps.map { app ->
            if (app.sourceType != "github") app
            else cache[cacheKey(app)]?.let { app.withResolved(it) } ?: app
        }
    }

    private fun cacheKey(app: StoreApp): String = if (app.repo.isNotBlank()) "${app.repo}|${app.assetRegex}" else app.id

    private fun clearResolvedCacheFor(app: StoreApp) {
        val map = loadResolvedCache()
        map.remove(cacheKey(app))
        saveResolvedCache(map)
    }

    private fun open(url: String, timeoutMs: Int = 18_000): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs + 12_000
        conn.setRequestProperty("User-Agent", "CrystalADB-TV/${BuildConfig.VERSION_NAME} (Android; GitHub-Release-Client)")
        conn.setRequestProperty("Accept", "application/json, application/octet-stream, */*")
        return conn
    }

    /** 拉取远端目录 JSON（用户自定义源 -> jsDelivr CDN -> raw.githubusercontent 回退）。 */
    suspend fun fetchRemoteCatalog(customUrl: String = this.customCatalogUrl): Result<Pair<List<StoreApp>, String>> = withContext(Dispatchers.IO) {
        val candidates = linkedSetOf<String>()
        if (customUrl.isNotBlank()) candidates.add(customUrl.trim())
        candidates.add(StoreLogic.DEFAULT_MIRROR_CDN)
        candidates.add(StoreLogic.DEFAULT_MIRROR_RAW)
        var lastErr: Throwable? = null
        for (u in candidates) {
            runCatching {
                val conn = open(u, 15_000)
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) throw IllegalStateException("HTTP $code")
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val list = StoreLogic.parseCatalog(text)
                    if (list.isEmpty()) throw IllegalStateException("远端目录为空或格式不符")
                    if (customUrl.isBlank() && defaultCatalog.isNotEmpty() && list.size < defaultCatalog.size) {
                        throw IllegalStateException("在线目录(${list.size}款)少于本机内置(${defaultCatalog.size}款，CDN可能缓存旧版)，已保留本机内置目录")
                    }
                    prefs.edit().putString("catalog_cache_json", text).apply()
                    return@withContext Result.success(mergeWithCustomRepos(list) to u)
                } finally {
                    conn.disconnect()
                }
            }.onFailure { lastErr = it }
        }
        Result.failure(IllegalStateException("网络拉取目录失败（已保留本机目录）：${lastErr?.message ?: "连接超时"}"))
    }

    private fun selectRelease(apps: List<StoreApp>, releases: JSONArray, abis: List<String>): StoreResolved {
        val candidates = mutableListOf<JSONObject>()
        for (i in 0 until releases.length()) {
            val r = releases.optJSONObject(i) ?: continue
            if (r.optBoolean("draft", false)) continue
            candidates.add(r)
            if (candidates.size >= 4) break
        }
        if (candidates.isEmpty()) throw IllegalStateException("该仓库暂无已发布的 Release")

        val app = apps.first()
        val preferred = if (app.stableOnly) candidates.filter { !it.optBoolean("prerelease", false) }.ifEmpty { candidates } else candidates
        var lastErr: Exception? = null
        for (rel in preferred) {
            val tag = rel.optString("tag_name", "")
            val arr = rel.optJSONArray("assets") ?: JSONArray()
            val list = mutableListOf<AssetCandidate>()
            for (j in 0 until arr.length()) {
                val a = arr.optJSONObject(j) ?: continue
                list.add(AssetCandidate(a.optString("name", ""), a.optString("browser_download_url", ""), a.optLong("size", 0L)))
            }
            // 若首选 release 无匹配资产且后面还有 release，继续看下一个（仅限 tag 解析，最多再试一个）
            val picked = StoreLogic.pickApkAsset(list, app.assetRegex, abis)
            if (picked != null) {
                return StoreResolved(tag = tag, version = tag.removePrefix("v").removePrefix("V"), assetName = picked.name, assetUrl = picked.url, sizeBytes = picked.sizeBytes)
            }
            lastErr = IllegalStateException("Release $tag 中未找到匹配规则的 APK 资产（共 ${list.size} 个文件）")
        }
        throw lastErr ?: IllegalStateException("未匹配到可用 APK")
    }

    suspend fun fetchLatestRelease(app: StoreApp, abis: List<String>): StoreResolved = withContext(Dispatchers.IO) {
        val repo = StoreLogic.normalizeRepo(app.repo)
        if (repo.isBlank()) throw IllegalArgumentException("仓库名不合法：${app.repo}")
        val apiRes = runCatching { fetchLatestReleaseApi(repo, app, abis) }
        val resolved = apiRes.getOrElse { apiErr ->
            // API 限流或网络不通时，自动改走 github.com 发布页网页解析（不占 API 配额）
            try {
                fetchLatestReleaseViaWeb(repo, app, abis)
            } catch (webErr: Throwable) {
                if (apiErr is IllegalStateException) throw apiErr
                throw IllegalStateException("查询最新版失败：${apiErr.message ?: ""} / ${webErr.message ?: "网页解析也不可达"}")
            }
        }
        val map = loadResolvedCache()
        map[cacheKey(app)] = resolved
        saveResolvedCache(map)
        resolved
    }

    private fun fetchLatestReleaseApi(repo: String, app: StoreApp, abis: List<String>): StoreResolved {
        val url = "https://api.github.com/repos/$repo/releases?per_page=8"
        val conn = open(url, 12_000)
        try {
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                when (code) {
                    403, 429 -> throw IllegalStateException("GitHub API 频率受限（匿名约 60 次/小时/IP）")
                    404 -> throw IllegalStateException("未找到仓库 $repo 的公开 Release（404）")
                    else -> throw IllegalStateException("GitHub API 返回 HTTP $code：${body.take(100)}")
                }
            }
            return selectRelease(listOf(app), JSONArray(body), abis)
        } finally {
            conn.disconnect()
        }
    }

    private fun httpText(url: String, timeoutMs: Int = 12_000): Pair<String, String> {
        val conn = open(url, timeoutMs)
        return try {
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android TV; CrystalADB)")
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            val code = conn.responseCode
            val st = if (code in 200..299) conn.inputStream else conn.errorStream
            val txt = st?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            txt to (conn.url?.toString() ?: url)
        } finally {
            conn.disconnect()
        }
    }

    /** 纯网页发布页解析：/releases/latest 跳转取 tag，再解析 expanded_assets 片段列出 APK。不消耗 GitHub API 配额。 */
    suspend fun fetchLatestReleaseViaWeb(repoInput: String, app: StoreApp, abis: List<String>): StoreResolved = withContext(Dispatchers.IO) {
        val repo = StoreLogic.normalizeRepo(repoInput.ifBlank { app.repo })
        if (repo.isBlank()) throw IllegalArgumentException("仓库名不合法")
        var tag: String? = null
        runCatching {
            val (_, finalUrl) = httpText("https://github.com/$repo/releases/latest")
            val idx = finalUrl.indexOf("/releases/tag/")
            if (idx >= 0) {
                tag = java.net.URLDecoder.decode(finalUrl.substring(idx + 13).substringBefore('?').substringBefore('#').trim('/'), "UTF-8")
            }
        }
        if (tag.isNullOrBlank()) {
            val (html, _) = httpText("https://github.com/$repo/releases")
            val rx = Regex("href=\"/" + Regex.escape(repo) + "/releases/tag/([^\"]+)\"")
            val tags = rx.findAll(html).map { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }.distinct().toList()
            if (app.stableOnly) {
                tag = tags.firstOrNull { t -> !t.contains("alpha", true) && !t.contains("beta", true) && !t.contains("rc", true) } ?: tags.firstOrNull()
            } else {
                tag = tags.firstOrNull()
            }
        }
        val t = tag?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("仓库 $repo 未找到已发布的 Release")
        val encTag = java.net.URLEncoder.encode(t, "UTF-8").replace("+", "%20").replace("%2F", "/")
        val (assetHtml, _) = httpText("https://github.com/$repo/releases/expanded_assets/$encTag")
        val list = StoreLogic.parseExpandedAssetsHtml(assetHtml)
        val picked = StoreLogic.pickApkAsset(list, app.assetRegex, abis)
            ?: throw IllegalStateException("Release $t 页面未匹配到可用 APK 资产（共 ${list.size} 个文件）")
        StoreResolved(tag = t, version = t.removePrefix("v").removePrefix("V"), assetName = picked.name, assetUrl = picked.url, sizeBytes = picked.sizeBytes)
    }

    /** 检查全部 GitHub 新版：优先走网页发布页解析（不吃 API 配额），网页不可达时再走 API。 */
    suspend fun checkAllUpdates(apps: List<StoreApp>, abis: List<String>, onProgress: (String) -> Unit): Pair<List<StoreApp>, String> = coroutineScope {
        val ghApps = apps.filter { it.sourceType == "github" && it.repo.isNotBlank() }.distinctBy { cacheKey(it) }
        if (ghApps.isEmpty()) return@coroutineScope Pair(apps, "当前目录只有官方直链项，无需检查 GitHub Release 更新")
        val results = java.util.Collections.synchronizedMap(mutableMapOf<String, Result<StoreResolved>>())
        val apiRateLimited = java.util.concurrent.atomic.AtomicBoolean(false)
        for ((idx, chunk) in ghApps.chunked(4).withIndex()) {
            onProgress("正在从原仓库拉取最新 Release（批次 ${idx + 1}/${(ghApps.size + 3) / 4}）…")
            val jobs = chunk.map { item ->
                async {
                    val pair = runCatching {
                        try {
                            fetchLatestReleaseViaWeb(item.repo, item, abis)
                        } catch (webErr: Throwable) {
                            if (apiRateLimited.get()) throw webErr
                            val res = runCatching { fetchLatestReleaseApi(StoreLogic.normalizeRepo(item.repo), item, abis) }
                            if (res.isFailure && (res.exceptionOrNull()?.message.orEmpty().contains("受限"))) apiRateLimited.set(true)
                            res.getOrThrow()
                        }
                    }.onSuccess { r ->
                        val m = loadResolvedCache()
                        m[cacheKey(item)] = r
                        saveResolvedCache(m)
                    }
                    item to pair
                }
            }
            jobs.forEach { deferred -> val pr = deferred.await(); results[cacheKey(pr.first)] = pr.second }
        }
        var changed = 0
        var failed = 0
        val updated = apps.map { app ->
            if (app.sourceType != "github") app
            else {
                val r = results[cacheKey(app)] ?: return@map app
                r.fold(
                    onSuccess = { newRel ->
                        if (StoreLogic.compareVersions(newRel.version, app.version) > 0) changed++
                        app.withResolved(newRel)
                    },
                    onFailure = { failed++; app }
                )
            }
        }
        Pair(updated, "检查完成：${ghApps.size - failed}/${ghApps.size} 个仓库已同步最新 Release" +
            (if (changed > 0) "，发现 $changed 个新版本" else "，当前快照均处于最新") +
            (if (failed > 0) "；$failed 个查询失败（网络受限或镜像超时，不影响用现有快照直链下载）" else ""))
    }

    fun clearResolvedCacheForApp(app: StoreApp) = clearResolvedCacheFor(app)

    suspend fun downloadApk(
        url: String,
        targetFileName: String,
        expectedSize: Long,
        expectedSha256: String,
        onProgress: (Float, String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val dir = File(context.filesDir, "store_apks").apply { mkdirs() }
            val safeName = targetFileName.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".apk")) it else "$it.apk" }
            val dest = File(dir, safeName)
            // APK 下载强制 HTTPS 或局域网明文，避免公网 http 明文被中间人篡改。
            val proto = runCatching { URL(url).protocol.lowercase() }.getOrDefault("")
            if (proto == "http") {
                val host = runCatching { URL(url).host.lowercase() }.getOrDefault("")
                val private = host == "localhost" || host.endsWith(".local") ||
                    (host.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")) && LocalNetworkUtils.isSiteLocalIpv4(host))
                if (!private) {
                    throw IllegalStateException("APK 下载仅允许 HTTPS 或局域网地址，检测到明文公网链接已拦截，请改用 https:// 链接")
                }
            }
            val expectedHash = if (expectedSha256.isBlank()) shaMap[safeName].orEmpty() else expectedSha256
            if (dest.exists() && expectedSize > 0 && dest.length() == expectedSize) {
                val sha = sha256Of(dest)
                if (expectedHash.isBlank() || sha.equals(expectedHash, true)) {
                    onProgress(1f, "已命中本机缓存（${StoreLogic.formatSize(dest.length())}），无需重复下载")
                    return@withLock dest
                }
            }
            val mirror = downloadMirror
            val isGitHub = url.startsWith("https://github.com/", true) || url.startsWith("http://github.com/", true)
            val channels = linkedSetOf<String>()
            if (mirror.isNotBlank()) channels.add(StoreLogic.wrapMirror(url, mirror))
            channels.add(url)
            if (isGitHub) {
                // 直连不通时自动尝试公共镜像兜底（只包 github.com 链接）
                channels.add(StoreLogic.wrapMirror(url, "https://gh-proxy.com"))
                channels.add(StoreLogic.wrapMirror(url, "https://ghproxy.net"))
            }
            val part = File(dir, "$safeName.part")
            var lastErr: Throwable? = null
            for ((idx, actualUrl) in channels.withIndex()) {
                runCatching { part.delete() }
                try {
                    downloadOnce(actualUrl, expectedSize, expectedSha256, part) { pct, msg ->
                        val prefix = if (idx > 0) "备用通道${idx + 1} · " else ""
                        onProgress(pct, prefix + msg)
                    }
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) {
                        part.copyTo(dest, overwrite = true)
                        part.delete()
                    }
                    if (expectedSha256.isBlank()) {
                        runCatching {
                            shaMap[safeName] = sha256Of(dest)
                            saveShaMap()
                        }
                    }
                    onProgress(1f, "下载完成（${StoreLogic.formatSize(dest.length())}）")
                    return@withLock dest
                } catch (e: Throwable) {
                    lastErr = e
                    runCatching { part.delete() }
                }
            }
            throw IllegalStateException("下载失败（已自动尝试 ${channels.size} 条通道）：${lastErr?.message ?: "网络超时或被重置"}")
        }
    }

    private suspend fun downloadOnce(
        actualUrl: String,
        expectedSize: Long,
        expectedSha256: String,
        part: File,
        onProgress: (Float, String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val conn = open(actualUrl, 15_000)
        conn.readTimeout = 20_000
        try {
            conn.instanceFollowRedirects = true
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val hdrLen = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: 0L
            val total = if (hdrLen > 0) hdrLen else expectedSize
            var downloaded = 0L
            var lastUi = 0L
            var windowStart = System.currentTimeMillis()
            var windowBytes = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        windowBytes += n
                        val now = System.currentTimeMillis()
                        // 低速看门狗：15 秒窗口平均速度低于 12KB/s 视为死链/极慢镜像，切下一通道
                        if (now - windowStart >= 15_000) {
                            if (windowBytes < 180_000) throw IllegalStateException("下载速度过慢（<12KB/s），切换备用下载通道")
                            windowStart = now
                            windowBytes = 0L
                        }
                        if (now - lastUi > 220 || (total > 0 && downloaded == total)) {
                            lastUi = now
                            val pct = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                            val msg = "正在下载 ${StoreLogic.formatSize(downloaded)} / ${if (total > 0) StoreLogic.formatSize(total) else "…"}"
                            withContext(Dispatchers.Main) { onProgress(pct, msg) }
                        }
                    }
                    out.flush()
                }
            }
            if (part.length() < 50_000) throw IllegalStateException("下载文件过小（${part.length()} B），非有效 APK")
            val magic = ByteArray(4)
            val mLen = part.inputStream().use { it.read(magic) }
            if (mLen < 2 || magic[0] != 'P'.code.toByte() || magic[1] != 'K'.code.toByte()) {
                throw IllegalStateException("返回内容不是 APK 安装包（可能被拦截页替换）")
            }
            if (expectedSha256.isNotBlank() && !sha256Of(part).equals(expectedSha256, true)) {
                throw IllegalStateException("SHA-256 校验不一致，已丢弃损坏文件")
            }
        } finally {
            conn.disconnect()
        }
    }

    data class GithubRepoHit(val fullName: String, val description: String, val stars: Int)

    /** 在线搜索 GitHub 上的电视开源项目（API 优先，失败时用网页搜索结果兜底）。 */
    suspend fun searchGithubRepos(keyword: String): List<GithubRepoHit> = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isBlank()) return@withContext emptyList()
        val qEnc = java.net.URLEncoder.encode(q, "UTF-8")
        val apiHits = runCatching {
            val (body, _) = httpText("https://api.github.com/search/repositories?q=$qEnc+in:name,description&sort=stars&order=desc&per_page=15", 12_000)
            val root = JSONObject(body)
            val arr = root.optJSONArray("items") ?: JSONArray()
            val out = mutableListOf<GithubRepoHit>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val fn = o.optString("full_name", "")
                if (StoreLogic.normalizeRepo(fn).isNotBlank()) {
                    out.add(GithubRepoHit(fn, o.optString("description", ""), o.optInt("stargazers_count", 0)))
                }
            }
            out
        }.getOrDefault(emptyList())
        if (apiHits.isNotEmpty()) return@withContext apiHits
        // API 配额耗尽时走 GitHub 网页搜索
        val (html, _) = httpText("https://github.com/search?q=$qEnc&type=repositories", 14_000)
        val rx = Regex("href=\"/([A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_.-]+)\"")
        val seen = linkedSetOf<String>()
        val out = mutableListOf<GithubRepoHit>()
        val skipWords = setOf("login", "signup", "features", "topics", "collections", "sponsors", "settings", "notifications", "marketplace", "pricing", "enterprise", "issues", "pulls", "search", "orgs", "apps")
        for (m in rx.findAll(html)) {
            val full = m.groupValues[1]
            val owner = full.substringBefore('/')
            val repo = full.substringAfter('/')
            if (owner.lowercase() in skipWords || repo.lowercase() in skipWords || repo.contains('.')) continue
            if (seen.add(full)) out.add(GithubRepoHit(full, "来自 GitHub 网页搜索（点加入后自动查 Release 包）", 0))
            if (out.size >= 15) break
        }
        out
    }

    fun cachedFiles(): List<File> {
        val dir = File(context.filesDir, "store_apks")
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".apk") }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    fun findCachedForAsset(assetName: String): File? {
        val safeName = assetName.replace(Regex("[^A-Za-z0-9._-]"), "_").let { if (it.endsWith(".apk")) it else "$it.apk" }
        val f = File(File(context.filesDir, "store_apks"), safeName)
        return if (f.exists() && f.length() > 50_000) f else null
    }

    suspend fun queryInstalledVersions(adb: AdbManager, packages: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        val pkgs = packages.filter { it.matches(Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")) }.distinct().take(400)
        if (pkgs.isEmpty() || !adb.state.value.connected) return@withContext emptyMap()
        val map = mutableMapOf<String, String>()
        for (batch in pkgs.chunked(30)) {
            val script = batch.joinToString("") { p -> "v=\$(dumpsys package $p 2>/dev/null | grep -m1 versionName= | cut -d= -f2 | tr -d ' \\r'); echo \"PKGVER:$p=\$v\";" }
            val out = adb.shell(script, timeoutMs = 30_000, record = false).getOrNull()?.output.orEmpty()
            out.lines().forEach { line ->
                val t = line.trim()
                if (t.startsWith("PKGVER:")) {
                    val pair = t.removePrefix("PKGVER:").split("=", limit = 2)
                    if (pair.size == 2 && pair[1].isNotBlank()) map[pair[0]] = pair[1]
                }
            }
        }
        map
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 读取本地 APK 的包名、版本名与是否已签名，供安装前校验。 */
    @SuppressLint("NewApi")
    fun readApkMeta(file: File): ApkMeta? {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val info = runCatching { pm.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull() ?: return null
        val signed = runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                val si = info.signingInfo
                si != null && si.signingCertificateHistory.isNotEmpty()
            } else {
                @Suppress("DEPRECATION")
                val sigs = info.signatures
                sigs != null && sigs.isNotEmpty()
            }
        }.getOrDefault(false)
        return ApkMeta(info.packageName.orEmpty(), info.versionName.orEmpty(), signed)
    }

    /** 查询 App 自身在 GitHub 上的最新版本 tag（走 releases/latest 跳转，不消耗 API 配额）。 */
    suspend fun fetchSelfLatest(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (_, finalUrl) = httpText("https://github.com/jk518/CrystalADB-TV/releases/latest")
            val idx = finalUrl.indexOf("/releases/tag/")
            if (idx >= 0) {
                java.net.URLDecoder.decode(finalUrl.substring(idx + 13).substringBefore('?').substringBefore('#').trim('/'), "UTF-8")
            } else {
                throw IllegalStateException("未解析到最新版本号")
            }
        }
    }
}

data class ApkMeta(val packageName: String, val versionName: String, val signed: Boolean)
