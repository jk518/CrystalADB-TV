package com.crystaladb.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.store.StoreApp
import com.crystaladb.tv.store.StoreLogic
import com.crystaladb.tv.store.StoreManager
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun sdkToAndroidLabel(sdk: Int): String = when (sdk) {
    35 -> "15"; 34 -> "14"; 33 -> "13"; 32 -> "12L"; 31 -> "12"
    30 -> "11"; 29 -> "10"; 28 -> "9.0"; 27 -> "8.1"; 26 -> "8.0"
    25 -> "7.1"; 24 -> "7.0"; 23 -> "6.0"; 22 -> "5.1"; 21 -> "5.0"
    19 -> "4.4"; 17 -> "4.2"; 16 -> "4.1"
    else -> if (sdk >= 26) "8.0+" else "4.x"
}

@Composable
fun AppStoreScreen(
    adb: AdbManager,
    repo: Repository,
    onBack: () -> Unit,
    onGoConnect: () -> Unit,
    notify: (String) -> Unit
) {
    BackHandlerIfNeeded(onBack)
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { StoreManager(ctx) }
    val g = LocalGlassColors.current

    val adbSt by adb.state.collectAsState()
    var apps by remember { mutableStateOf(manager.applyResolvedCache(manager.loadLocalCatalog())) }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("全部") }
    var showLimit by remember { mutableStateOf(40) }
    LaunchedEffect(category, query) { showLimit = 40 }
    var mainTab by remember { mutableStateOf(0) } // 0 应用目录 1 已下载缓存
    var globalMsg by remember { mutableStateOf("内置目录已收录 ${apps.size} 款电视相关应用（GitHub 原仓实时拉新版，不转存）；点「拉取最新目录」同步云端更多推荐。") }
    var busyGlobal by remember { mutableStateOf(false) }
    var installedMap by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var abis by remember { mutableStateOf(listOf("arm64-v8a", "armeabi-v7a")) }
    var sdkInt by remember { mutableStateOf(adbSt.sdk.toIntOrNull() ?: 35) }

    val itemProgress = remember { mutableStateMapOf<String, Float>() }
    val itemProgressText = remember { mutableStateMapOf<String, String>() }
    val itemResult = remember { mutableStateMapOf<String, String>() }
    val itemRunning = remember { mutableStateMapOf<String, Boolean>() }

    var showAddPanel by remember { mutableStateOf(false) }
    var addMode by remember { mutableStateOf(0) } // 0 GitHub 仓库 1 APK 直链
    var repoInput by remember { mutableStateOf("") }
    var regexInput by remember { mutableStateOf("") }
    var pkgInput by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }
    var urlNameInput by remember { mutableStateOf("") }
    var urlPkgInput by remember { mutableStateOf("") }
    var urlTaskMessage by remember { mutableStateOf("") }

    var searchKwInput by remember { mutableStateOf("") }
    var ghSearchResults by remember { mutableStateOf<List<com.crystaladb.tv.store.StoreManager.GithubRepoHit>>(emptyList()) }
    var ghSearchBusy by remember { mutableStateOf(false) }
    var ghSearchMsg by remember { mutableStateOf("") }

    var customCatalogInput by remember { mutableStateOf(manager.customCatalogUrl) }
    var mirrorInput by remember { mutableStateOf(manager.downloadMirror) }
    var autoLaunch by remember { mutableStateOf(manager.autoLaunch) }
    var cachedFiles by remember { mutableStateOf(manager.cachedFiles()) }

    fun refreshInstalled() {
        if (!adb.state.value.connected) { installedMap = emptyMap(); return }
        scope.launch {
            installedMap = manager.queryInstalledVersions(adb, apps.map { it.packageName })
        }
    }

    LaunchedEffect(Unit) {
        if (adbSt.connected) {
            withContext(Dispatchers.IO) {
                adb.shell("getprop ro.product.cpu.abilist; getprop ro.build.version.sdk", timeoutMs = 8_000, record = false).getOrNull()?.output
            }?.let { out ->
                out.lines().map { it.trim() }.filter { it.isNotBlank() }.let { ls ->
                    ls.getOrNull(0)?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { abis = it }
                    ls.getOrNull(1)?.toIntOrNull()?.let { sdkInt = it }
                }
            }
            refreshInstalled()
        }
    }
    LaunchedEffect(adbSt.connected) {
        refreshInstalled()
    }

    val categories = remember(apps) {
        val pref = listOf("纯直播TV", "直播点播", "电视直播", "点播影视", "短剧视频", "番剧动漫", "音乐K歌", "YouTube与海外", "电视桌面", "工具神器")
        val present = apps.map { if (it.customAdded) "我的仓库" else it.category }.distinct()
        listOf("全部") + pref.filter { it in present } + (present - pref.toSet() - setOf("我的仓库")) +
            if ("我的仓库" in present) listOf("我的仓库") else emptyList()
    }
    val visibleApps = remember(apps, category, query) {
        apps.filter { app ->
            val c = if (app.customAdded) "我的仓库" else app.category
            val okC = category == "全部" || c == category
            val q = query.trim()
            val okQ = q.isBlank() || app.name.contains(q, true) || app.packageName.contains(q, true) || app.repo.contains(q, true) || app.description.contains(q, true) || app.note.contains(q, true)
            okC && okQ
        }
    }

    suspend fun installToTv(file: File, appName: String, pkg: String, launch: Boolean, launcherActivity: String = ""): String {
        if (!adb.state.value.connected) throw IllegalStateException("尚未连接电视 ADB，请先去「连接」页配对电视（或先点「仅下载」）")
        withContext(Dispatchers.Main) {
            globalMsg = "正在向电视安装「$appName」（${StoreLogic.formatSize(file.length())}）…"
        }
        adb.installApk(file).getOrThrow()
        var verified = true
        if (pkg.isNotBlank()) {
            val pmOut = adb.shell("pm path $pkg", timeoutMs = 12_000, record = false).getOrNull()?.output.orEmpty()
            verified = pmOut.contains("package:")
            refreshInstalled()
            if (launch) {
                val directStart = if (launcherActivity.isNotBlank()) "am start -n $pkg/$launcherActivity >/dev/null 2>&1 || " else ""
                adb.shell("${directStart}monkey -p $pkg -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || monkey -p $pkg 1 >/dev/null 2>&1", timeoutMs = 10_000, record = false)
            }
        }
        return if (verified) "✅ 安装成功${if (pkg.isNotBlank() && launch) "，已拉起电视应用" else ""}"
        else "⚠️ 安装器返回成功，未检测到指定包名 $pkg，请到电视桌面确认图标"
    }

    fun runItem(item: StoreApp, block: suspend (StoreApp) -> Unit) {
        if (itemRunning[item.id] == true) return
        itemRunning[item.id] = true
        itemResult.remove(item.id)
        itemProgress.remove(item.id)
        scope.launch {
            try {
                val cur = apps.firstOrNull { it.id == item.id } ?: item
                block(cur)
            } catch (e: Throwable) {
                itemResult[item.id] = "❌ ${e.message ?: "操作失败"}"
            } finally {
                itemRunning[item.id] = false
                cachedFiles = manager.cachedFiles()
            }
        }
    }

    fun downloadAndMaybeInstall(item: StoreApp, install: Boolean) {
        runItem(item) { cur ->
            if (install && !adb.state.value.connected) {
                throw IllegalStateException("尚未连接电视 ADB（可点卡片内「去连接电视」或先「仅下载」）")
            }
            manager.downloadMirror = mirrorInput.trim()
            var target = cur
            // GitHub 项优先实时拉上游最新 Release（自动更新），失败时回退目录快照直链保证可用
            if (target.repo.isNotBlank() && target.sourceType == "github") {
                itemProgressText[cur.id] = "正在查询 ${target.repo} 最新 Release…"
                val fresh = runCatching { manager.fetchLatestRelease(target, abis) }.getOrNull()
                if (fresh != null) {
                    target = target.withResolved(fresh)
                    apps = apps.map { if (it.id == target.id) target else it }
                    if (target.customAdded) manager.addOrUpdateCustomRepo(target)
                } else if (target.assetUrl.isBlank()) {
                    throw IllegalStateException("未能从 ${target.repo} 获取最新 Release（GitHub 连接超时/受限），请稍后重试或开启镜像")
                } else {
                    itemProgressText[cur.id] = "实时查最新失败，改用当前目录快照版本 ${target.version} 下载…"
                }
            } else if (target.assetUrl.isBlank()) {
                throw IllegalStateException("该项没有直链也没有仓库地址")
            }
            val fileName = target.assetName.ifBlank { "${target.id}_${target.version}.apk" }
            val file = manager.downloadApk(target.assetUrl, fileName, target.sizeBytes, target.sha256) { pct, msg ->
                itemProgress[target.id] = pct
                itemProgressText[target.id] = msg
            }
            if (!install) {
                itemResult[target.id] = "✅ 已下载到本机缓存：${file.name}（${StoreLogic.formatSize(file.length())}）"
            } else {
                val meta = manager.readApkMeta(file)
                if (meta == null) throw IllegalStateException("APK 元信息解析失败，文件可能损坏或非有效安装包")
                if (target.packageName.isNotBlank() && meta.packageName.isNotBlank() && meta.packageName != target.packageName) {
                    throw IllegalStateException("包名校验失败：目录预期 ${target.packageName}，实际为 ${meta.packageName}，已停止安装")
                }
                if (!meta.signed) throw IllegalStateException("APK 未签名，已拒绝安装")
                itemProgressText[target.id] = "正在通过 ADB 推送到电视安装…"
                val msg = installToTv(file, target.name, target.packageName, manager.autoLaunch, target.launcherActivity)
                itemResult[target.id] = msg
                itemProgress.remove(target.id)
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlassPill("← 返回", onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("电视应用仓库", color = g.ink, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                Text("原仓库 Release 直拉 · 自动匹配架构 · 一键装电视", color = g.secondary, fontSize = 11.sp)
            }
        }

        // 连接与状态总览卡
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (adbSt.connected) {
                        Text("● 已连接：${adbSt.model.ifBlank { adbSt.host }}", color = g.success, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("Android ${sdkToAndroidLabel(sdkInt)} (SDK $sdkInt) · ${abis.joinToString("/")}", color = g.secondary, fontSize = 11.sp)
                    } else {
                        Text("○ 未连接电视 ADB", color = g.warning, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("当前可浏览目录与下载 APK；安装到电视需先连上电视", color = g.secondary, fontSize = 11.sp)
                    }
                }
                if (!adbSt.connected) GlassPill("去连接电视", selected = true, onClick = onGoConnect)
                else GlassPill("刷新已装版本", onClick = { refreshInstalled() })
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassPill(if (busyGlobal) "处理中…" else "↻ 拉取最新目录", selected = true, onClick = {
                    if (busyGlobal) return@GlassPill
                    busyGlobal = true
                    manager.customCatalogUrl = customCatalogInput.trim()
                    scope.launch {
                        manager.fetchRemoteCatalog(customCatalogInput.trim()).fold(
                            onSuccess = { (list, src) ->
                                apps = manager.applyResolvedCache(list)
                                globalMsg = "已同步在线目录（${list.size} 项）· 来源：$src"
                            },
                            onFailure = { e -> globalMsg = "⚠ ${e.message}" }
                        )
                        busyGlobal = false
                    }
                })
                GlassPill("⬆ 检查全部 GitHub 新版", onClick = {
                    if (busyGlobal) return@GlassPill
                    busyGlobal = true
                    scope.launch {
                        val (newList, summary) = manager.checkAllUpdates(apps, abis) { globalMsg = it }
                        apps = manager.applyResolvedCache(newList)
                        globalMsg = summary
                        busyGlobal = false
                    }
                })
            }
            Spacer(Modifier.height(8.dp))
            Text(globalMsg, color = if (globalMsg.startsWith("⚠")) g.warning else g.secondary, fontSize = 11.sp, lineHeight = 16.sp)
        }

        // 主切换与搜索
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassPill("🛍 应用目录（${apps.size}）", selected = mainTab == 0, onClick = { mainTab = 0 })
            GlassPill("🔗 订阅源", selected = mainTab == 2, onClick = { mainTab = 2; showAddPanel = false })
            GlassPill("📦 已下载 APK（${cachedFiles.size}）", selected = mainTab == 1, onClick = { mainTab = 1; showAddPanel = false; cachedFiles = manager.cachedFiles() })
            GlassPill("➕ 自定义源/仓库", selected = showAddPanel, onClick = { if (mainTab != 0) mainTab = 0; showAddPanel = !showAddPanel })
        }

        if (mainTab == 0) {
            LabeledInput("搜索应用名、包名或仓库（如 直播 / 红果 / SmartTube）", query, { query = it })
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                categories.forEach { c ->
                    GlassPill(c, selected = category == c, onClick = { category = c })
                }
            }

            if (showAddPanel) {
                GlassCard(contentPadding = PaddingValues(14.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassPill("GitHub 仓库直拉", selected = addMode == 0, onClick = { addMode = 0 })
                        GlassPill("任意 APK 直链", selected = addMode == 1, onClick = { addMode = 1 })
                        GlassPill("🔍 搜GitHub", selected = addMode == 2, onClick = { addMode = 2 })
                    }
                    Spacer(Modifier.height(8.dp))
                    if (addMode == 0) {
                        Text("直接填入别人的 GitHub 仓库，实时读取其 Release 最新 APK，自动跟随上游更新（不存进你自己的仓库）。", color = g.secondary, fontSize = 11.sp)
                        LabeledInput("仓库地址或 owner/repo（如 jellyfin/jellyfin-androidtv）", repoInput, { repoInput = it })
                        LabeledInput("APK 文件名匹配正则（可选，如 _universal\\.apk$）", regexInput, { regexInput = it })
                        LabeledInput("APK 包名（可选，用于安装后校验与自动拉起）", pkgInput, { pkgInput = it })
                        Spacer(Modifier.height(8.dp))
                        GradientButton("拉取该仓库并加入「我的仓库」", onClick = {
                            val norm = StoreLogic.normalizeRepo(repoInput)
                            if (norm.isBlank()) { notify("仓库格式不对，请填 owner/repo 或 github.com 链接"); return@GradientButton }
                            manager.downloadMirror = mirrorInput.trim()
                            val probe = StoreApp(
                                id = "custom_${norm.replace('/', '_')}", name = norm.substringAfter('/'), emoji = "⭐",
                                category = "我的仓库", sourceType = "github", repo = norm,
                                assetRegex = regexInput.trim(), stableOnly = false, packageName = pkgInput.trim(), customAdded = true
                            )
                            scope.launch {
                                globalMsg = "正在查询 $norm 的最新 Release…"
                                runCatching { manager.fetchLatestRelease(probe, abis) }.fold(
                                    onSuccess = { res ->
                                        val full = probe.withResolved(res)
                                        manager.addOrUpdateCustomRepo(full)
                                        apps = (apps.filterNot { it.id == full.id } + full)
                                        itemResult[full.id] = "✅ 已拉取最新 ${res.tag} · ${StoreLogic.formatSize(res.sizeBytes)}"
                                        repoInput = ""; regexInput = ""; pkgInput = ""
                                        category = "我的仓库"
                                        notify("已加入「我的仓库」：${res.tag}")
                                    },
                                    onFailure = { e -> globalMsg = "⚠ 拉取失败：${e.message}" }
                                )
                            }
                        }, modifier = Modifier.fillMaxWidth())
                    } else if (addMode == 1) {
                        Text("粘贴任意 APK 官方/镜像直链即可下载并推送到电视安装。抖音手机版官方直链（非 TV 专版，竖屏需触屏/鼠标）：https://lf-douyin-pc-web.douyinstatic.com/obj/douyin-pc-web/android-32.2.6/douyin.apk", color = g.secondary, fontSize = 11.sp, lineHeight = 16.sp)
                        LabeledInput("APK 直链 https://…", urlInput, { urlInput = it })
                        LabeledInput("名称备注（如 抖音手机版）", urlNameInput, { urlNameInput = it })
                        LabeledInput("包名（可选，填了可自动拉起）", urlPkgInput, { urlPkgInput = it })
                        Spacer(Modifier.height(8.dp))
                        val submitUrl: (Boolean) -> Unit = { install ->
                            val u = urlInput.trim()
                            if (!u.startsWith("http")) {
                                notify("请输入 http(s) 开头的直链")
                            } else {
                                manager.downloadMirror = mirrorInput.trim()
                                val name = urlNameInput.trim().ifBlank { u.substringAfterLast('/').substringBefore('?').take(24).ifBlank { "直链应用" } }
                                val pkg = urlPkgInput.trim()
                                val item = StoreApp(
                                    id = "url_${u.hashCode()}", name = name, emoji = "🔗", category = "直链下载",
                                    sourceType = "official", packageName = pkg, version = "直链最新", assetUrl = u,
                                    assetName = u.substringAfterLast('/').substringBefore('?').let { if (it.endsWith(".apk")) it else "$it.apk" }
                                )
                                runItem(item) { cur ->
                                    val file = manager.downloadApk(cur.assetUrl, cur.assetName, 0L, "") { pct, msg ->
                                        itemProgress[cur.id] = pct
                                        itemProgressText[cur.id] = msg
                                    }
                                itemResult[cur.id] = if (install) {
                                    val meta = manager.readApkMeta(file)
                                    if (meta == null) throw IllegalStateException("APK 元信息解析失败，文件可能损坏")
                                    if (pkg.isNotBlank() && meta.packageName.isNotBlank() && meta.packageName != pkg) {
                                        throw IllegalStateException("包名校验失败：预期 $pkg，实际为 ${meta.packageName}，已停止安装")
                                    }
                                    if (!meta.signed) throw IllegalStateException("APK 未签名，已拒绝安装")
                                    installToTv(file, cur.name, pkg, manager.autoLaunch)
                                } else {
                                    "✅ 已下载到本机：${file.name}，可到「已下载 APK」标签安装"
                                }
                                    itemProgress.remove(cur.id)
                                    urlTaskMessage = itemResult[cur.id].orEmpty()
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GradientButton("下载到缓存", onClick = { submitUrl(false) }, modifier = Modifier.weight(1f))
                            GradientButton("下载并装电视", onClick = { submitUrl(true) }, enabled = adbSt.connected, modifier = Modifier.weight(1f))
                        }
                    } else {
                        Text("直接搜索 GitHub 上的开源电视项目（输入中文「电视直播」「TVBox」「红果」，或英文 SmartTube / iptv / leanback），搜到后点「加入」即可一键装电视。", color = g.secondary, fontSize = 11.sp, lineHeight = 16.sp)
                        LabeledInput("输入搜索关键词（如 TVBox / iptv / 短剧）", searchKwInput, { searchKwInput = it })
                        Spacer(Modifier.height(6.dp))
                        GradientButton(if (ghSearchBusy) "正在搜索 GitHub…" else "🔍 搜索 GitHub 电视应用", enabled = !ghSearchBusy, onClick = {
                            if (ghSearchBusy) return@GradientButton
                            ghSearchBusy = true
                            ghSearchMsg = ""
                            scope.launch {
                                val hits = runCatching { manager.searchGithubRepos(searchKwInput) }.getOrDefault(emptyList())
                                ghSearchResults = hits
                                ghSearchMsg = if (hits.isEmpty()) "未搜到结果或搜索接口暂时受限（可改用旁边「GitHub 仓库直拉」直接填仓库名）" else "共搜到 ${hits.size} 个仓库，点下方「加入」实时拉取其 APK"
                                ghSearchBusy = false
                            }
                        }, modifier = Modifier.fillMaxWidth())
                        if (ghSearchMsg.isNotBlank()) {
                            Text(ghSearchMsg, color = g.secondary, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                        ghSearchResults.forEach { hit ->
                            Spacer(Modifier.height(8.dp))
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(g.softFill).padding(10.dp)) {
                                Text(hit.fullName + (if (hit.stars > 0) "  ★${hit.stars}" else ""), color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                if (hit.description.isNotBlank()) {
                                    Text(hit.description.take(110), color = g.secondary, fontSize = 10.sp, lineHeight = 14.sp)
                                }
                                Spacer(Modifier.height(6.dp))
                                GlassPill("➕ 加入我的仓库", selected = true, onClick = {
                                    val norm = StoreLogic.normalizeRepo(hit.fullName)
                                    val probe = StoreApp(
                                        id = "custom_${norm.replace('/', '_')}", name = norm.substringAfter('/'), emoji = "⭐",
                                        category = "我的仓库", sourceType = "github", repo = norm, stableOnly = false,
                                        description = hit.description.take(80), customAdded = true
                                    )
                                    manager.addOrUpdateCustomRepo(probe)
                                    apps = apps.filterNot { it.id == probe.id } + probe
                                    category = "我的仓库"
                                    showAddPanel = false
                                    notify("已加入「我的仓库」，点「查原仓库最新」或「一键安装」拉包")
                                })
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("自定义在线目录与 GitHub 下载加速镜像", fontWeight = FontWeight.Bold, color = g.ink, fontSize = 13.sp)
                    Text("在线目录默认读取 jsDelivr 上的 appstore/tv_apps.json，留空使用默认；镜像前缀如 https://ghfast.top（留空为 GitHub 官方直连，加速域名可能变动可自换）。", color = g.secondary, fontSize = 10.sp, lineHeight = 15.sp)
                    LabeledInput("自定义目录 JSON 地址（留空默认官方源）", customCatalogInput, { customCatalogInput = it })
                    LabeledInput("GitHub 加速镜像前缀（留空直连 github.com）", mirrorInput, { mirrorInput = it })
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("安装后自动在电视上拉起应用", color = g.ink, fontSize = 12.sp)
                        Switch(checked = autoLaunch, onCheckedChange = { autoLaunch = it; manager.autoLaunch = it })
                    }
                    GradientButton("保存上述源与镜像设置", onClick = {
                        manager.customCatalogUrl = customCatalogInput
                        manager.downloadMirror = mirrorInput
                        manager.autoLaunch = autoLaunch
                        notify("已保存目录与镜像设置")
                    }, modifier = Modifier.fillMaxWidth())
                }
            }

            if (urlTaskMessage.isNotBlank()) {
                GlassCard(contentPadding = PaddingValues(12.dp)) {
                    Text(urlTaskMessage, color = if (urlTaskMessage.startsWith("❌")) g.danger else g.success, fontSize = 11.sp)
                }
            }

            Text("共 ${visibleApps.size} 个应用 · 版本与下载链接来自各原作者 GitHub 发布页或官方页面，软件版权归属原作者", color = g.secondary, fontSize = 10.sp)

            visibleApps.take(showLimit).forEach { app ->
                StoreAppCard(
                    app = app,
                    installedVer = if (app.packageName.isNotBlank()) installedMap[app.packageName] else null,
                    connected = adbSt.connected,
                    deviceSdk = sdkInt,
                    running = itemRunning[app.id] == true,
                    progress = itemProgress[app.id],
                    progressText = itemProgressText[app.id].orEmpty(),
                    result = itemResult[app.id].orEmpty(),
                    onCheckLatest = {
                        runItem(app) { cur ->
                            val res = manager.fetchLatestRelease(cur, abis)
                            val updated = cur.withResolved(res)
                            apps = apps.map { if (it.id == cur.id) updated else it }
                            if (cur.customAdded) manager.addOrUpdateCustomRepo(updated)
                            itemResult[cur.id] = "✅ 原仓库最新版：${res.tag} · ${res.assetName}（${StoreLogic.formatSize(res.sizeBytes)}）"
                        }
                    },
                    onDownloadInstall = { downloadAndMaybeInstall(app, install = true) },
                    onDownloadOnly = { downloadAndMaybeInstall(app, install = false) },
                    onLaunch = {
                        runItem(app) { cur ->
                            if (!adb.state.value.connected) throw IllegalStateException("尚未连接电视 ADB")
                            val directStart = if (cur.launcherActivity.isNotBlank()) "am start -n ${cur.packageName}/${cur.launcherActivity} >/dev/null 2>&1 || " else ""
                            val r = adb.shell("${directStart}monkey -p ${cur.packageName} -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1 || monkey -p ${cur.packageName} 1 >/dev/null 2>&1", timeoutMs = 10_000, record = false).getOrThrow()
                            itemResult[cur.id] = "🚀 已向电视发送拉起指令（exit=${r.exitCode}）"
                        }
                    },
                    onUninstall = {
                        runItem(app) { cur ->
                            if (!adb.state.value.connected) throw IllegalStateException("尚未连接电视 ADB")
                            adb.shell("pm uninstall ${cur.packageName}", timeoutMs = 30_000, record = true).getOrThrow()
                            itemResult[cur.id] = "🗑 已从电视卸载（安装包缓存仍保留）"
                            refreshInstalled()
                        }
                    },
                    onRemoveCustom = if (app.customAdded) ({
                        manager.removeCustomRepo(app.id)
                        apps = apps.filterNot { it.id == app.id }
                        notify("已从「我的仓库」移除（不影响已安装到电视的应用）")
                    }) else null,
                    onGoConnect = onGoConnect
                )
            }
            if (visibleApps.size > showLimit) {
                GlassCard(contentPadding = PaddingValues(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已显示 $showLimit / ${visibleApps.size} 个（分批加载，滑动更流畅）", color = g.secondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = { showLimit += 40 }) { Text("显示更多") }
                    }
                }
            }
        } else if (mainTab == 1) {
            if (cachedFiles.isEmpty()) {
                GlassCard(contentPadding = PaddingValues(20.dp)) {
                    Text("本机缓存暂无 APK 文件", color = g.ink, fontWeight = FontWeight.Bold)
                    Text("在应用目录点「仅下载」或下载安装后，APK 会保存在本机私有目录，断网也可再次推送到电视安装。", color = g.secondary, fontSize = 12.sp)
                }
            } else {
                cachedFiles.forEach { f ->
                    GlassCard(contentPadding = PaddingValues(14.dp)) {
                        Text(f.name, color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("${StoreLogic.formatSize(f.length())} · ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(f.lastModified()))}", color = g.secondary, fontSize = 11.sp)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GradientButton("安装到电视", onClick = {
                                scope.launch {
                                    try {
                                        globalMsg = installToTv(f, f.name, "", launch = false)
                                        notify(globalMsg)
                                    } catch (e: Throwable) {
                                        globalMsg = "❌ 安装失败：${e.message}"
                                        notify(globalMsg)
                                    }
                                }
                            }, enabled = !f.absolutePath.isBlank(), modifier = Modifier.weight(1f))
                            GlassPill("删除缓存", onClick = { f.delete(); cachedFiles = manager.cachedFiles() })
                        }
                    }
                }
            }
        } else {
            SubSourcePanel(adb = adb, notify = notify)
        }

        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun StoreAppCard(
    app: StoreApp,
    installedVer: String?,
    connected: Boolean,
    deviceSdk: Int,
    running: Boolean,
    progress: Float?,
    progressText: String,
    result: String,
    onCheckLatest: () -> Unit,
    onDownloadInstall: () -> Unit,
    onDownloadOnly: () -> Unit,
    onLaunch: () -> Unit,
    onUninstall: () -> Unit,
    onRemoveCustom: (() -> Unit)?,
    onGoConnect: () -> Unit
) {
    val g = LocalGlassColors.current
    val sdkTooLow = deviceSdk < app.minSdk
    val hasUpdate = installedVer != null && app.cleanVersion.isNotBlank() &&
        app.version !in listOf("直链最新", "(待查询)") &&
        StoreLogic.compareVersions(app.cleanVersion, installedVer) > 0
    val installedSame = installedVer != null && !hasUpdate && app.version !in listOf("直链最新", "(待查询)") &&
        StoreLogic.compareVersions(app.cleanVersion, installedVer) == 0

    GlassCard(contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(g.softFill),
                contentAlignment = Alignment.Center
            ) { Text(app.emoji, fontSize = 23.sp) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(app.name, color = g.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text(
                    buildString {
                        append("版本 ").append(if (app.version.isBlank()) "未知" else app.version)
                        if (app.sizeBytes > 0) append(" · ").append(StoreLogic.formatSize(app.sizeBytes))
                        if (installedVer != null) append(" · 电视已装 ").append(installedVer)
                    },
                    color = g.secondary, fontSize = 11.sp
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassPill(if (app.sourceType == "official") "官方/直链包" else "原仓库直拉", accentColor = if (app.sourceType == "official") g.success else g.accent)
            GlassPill(if (app.leanback) "电视原生适配" else "通用安卓", accentColor = if (app.leanback) g.accent2 else g.warning)
            if (installedVer != null) {
                GlassPill(if (hasUpdate) "可升级 → ${app.cleanVersion}" else "已安装到电视", accentColor = if (hasUpdate) g.warning else g.success)
            }
            if (sdkTooLow) GlassPill("需 Android ${sdkToAndroidLabel(app.minSdk)}+", accentColor = g.danger)
        }
        Spacer(Modifier.height(6.dp))
        Text(app.description, color = g.secondary, fontSize = 11.sp, lineHeight = 16.sp)
        if (app.note.isNotBlank()) {
            Text("提示：${app.note}", color = g.warning, fontSize = 10.sp, lineHeight = 14.sp, modifier = Modifier.padding(top = 3.dp))
        }
        if (app.license.isNotBlank() || app.repo.isNotBlank()) {
            Text(
                (if (app.repo.isNotBlank()) "来源：${app.repo}" else "") + (if (app.license.isNotBlank()) " · ${app.license}" else ""),
                color = g.secondary, fontSize = 9.sp, modifier = Modifier.padding(top = 3.dp)
            )
        }
        if (sdkTooLow) {
            Text("当前连接的电视系统（SDK $deviceSdk）低于该应用最低要求（SDK ${app.minSdk}），已禁用安装", color = g.danger, fontSize = 10.sp)
        }

        if (progress != null) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(g.softFill)) {
                Box(Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f)).fillMaxHeight().background(g.accent))
            }
            Spacer(Modifier.height(4.dp))
            Text(progressText, color = g.accent, fontSize = 11.sp)
        } else if (progressText.isNotBlank() && result.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(progressText, color = g.accent, fontSize = 11.sp)
        }

        if (result.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(result, color = when { result.startsWith("✅") || result.startsWith("🚀") -> g.success; result.startsWith("⚠") -> g.warning; result.startsWith("❌") -> g.danger; else -> g.accent }, fontSize = 11.sp, lineHeight = 16.sp)
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val mainLabel = when {
                running -> "处理中…"
                !connected -> "先下载/安装需连电视"
                sdkTooLow -> "系统版本过低不可装"
                hasUpdate -> "⬆ 升级安装到电视"
                installedSame -> "覆盖重装到电视"
                else -> "⚡ 一键安装到电视"
            }
            GradientButton(mainLabel, onClick = onDownloadInstall, enabled = !running && connected && !sdkTooLow, modifier = Modifier.weight(1f))
            if (!connected) {
                GlassPill("去连接", selected = true, onClick = onGoConnect)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassPill(if (running) "进行中" else "仅下载", onClick = onDownloadOnly)
            if (app.sourceType == "github" && app.repo.isNotBlank()) {
                GlassPill("查原仓库最新", onClick = onCheckLatest)
            }
            if (installedVer != null && app.packageName.isNotBlank()) {
                GlassPill("在电视启动", accentColor = g.success, onClick = onLaunch)
                GlassPill("卸载电视端", accentColor = g.danger, onClick = onUninstall)
            }
            if (onRemoveCustom != null) {
                GlassPill("移出我的仓库", accentColor = g.danger, onClick = onRemoveCustom)
            }
        }
    }
}
