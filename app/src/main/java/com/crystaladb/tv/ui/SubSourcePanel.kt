package com.crystaladb.tv.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.store.CmsCategory
import com.crystaladb.tv.store.CmsVideo
import com.crystaladb.tv.store.SubSourceItem
import com.crystaladb.tv.store.SubSourceManager
import com.crystaladb.tv.store.SubSourceParser
import com.crystaladb.tv.ui.theme.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

private fun qrBitmap(text: String): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 420, 420)
    val bmp = Bitmap.createBitmap(420, 420, Bitmap.Config.ARGB_8888)
    for (x in 0 until 420) for (y in 0 until 420) {
        bmp.setPixel(x, y, if (matrix[x, y]) 0xFF16264C.toInt() else 0xFFFFFFFF.toInt())
    }
    bmp
}.getOrNull()

private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

private fun kindBadge(kind: String): String = when (kind) {
    "m3u" -> "📺 直播源"
    "tvbox" -> "🎬 点播接口"
    "cms" -> "🎬 苹果CMS点播"
    "multirepo" -> "📦 多仓线路"
    else -> "🔗 订阅源"
}

@Composable
fun SubSourcePanel(
    adb: AdbManager,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { SubSourceManager(ctx.applicationContext) }

    var items by remember { mutableStateOf(manager.load()) }
    var filterKey by remember { mutableStateOf("all") } // all / live / vod / multi
    var nameInput by remember { mutableStateOf("") }
    var urlInput by remember { mutableStateOf("") }
    var addMsg by remember { mutableStateOf("") }
    var busyBatch by remember { mutableStateOf(false) }
    var batchMsg by remember { mutableStateOf("") }
    var autoRefresh by remember { mutableStateOf(manager.autoRefresh) }
    var autoSyncTv by remember { mutableStateOf(manager.autoSyncToTv) }
    var qrForId by remember { mutableStateOf<String?>(null) }
    var cmsOpenId by remember { mutableStateOf<String?>(null) }
    val itemBusy = remember { mutableStateMapOf<String, Boolean>() }

    suspend fun refreshAllBatch(silent: Boolean = false) {
        if (busyBatch) return
        busyBatch = true
        if (!silent) batchMsg = "正在从上游实时拉取 ${items.count { it.enabled }} 个启用源的最新内容（禁用缓存、自动跟随跳转）…"
        val (newList, changed, pushNote) = manager.refreshEnabledBatch(items, adb, autoSyncTv)
        items = newList
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date())
        batchMsg = "已完成上游同步检查（$time）：${newList.count { it.enabled }} 个启用源，${changed} 个源检测到上游更新$pushNote"
        busyBatch = false
    }

    fun refreshOne(item: SubSourceItem) {
        if (itemBusy[item.id] == true) return
        itemBusy[item.id] = true
        items = items.map { if (it.id == item.id) it.copy(statusText = "正在从上游拉取最新内容…") else it }
        scope.launch {
            val (updated, _) = manager.refreshItem(item)
            items = items.map { if (it.id == item.id) updated else it }
            itemBusy[item.id] = false
        }
    }

    LaunchedEffect(Unit) {
        val now = System.currentTimeMillis()
        if (manager.autoRefresh && now - manager.lastAutoRefreshAt > 5 * 60_000L) {
            refreshAllBatch(silent = true)
        }
    }
    LaunchedEffect(autoRefresh) {
        while (true) {
            delay(30 * 60_000L)
            if (autoRefresh) refreshAllBatch(silent = true)
        }
    }

    val filteredItems = remember(items, filterKey) {
        items.filter {
            when (filterKey) {
                "live" -> it.kind == "m3u"
                "vod" -> it.kind == "tvbox" || it.kind == "cms"
                "multi" -> it.kind == "multirepo"
                else -> true
            }
        }
    }

    GlassCard(contentPadding = PaddingValues(16.dp)) {
        Text("🔗 直播与点播订阅源", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
        Spacer(Modifier.height(6.dp))
        Text(
            "内置国内 7 直播 + 18 点播源（肥猫/饭太硬等每日自动追源清洗成纯 JSON）。点播/多仓可推电视或一键展开；苹果CMS源可在本 App 直接搜片推电视。",
            color = g.secondary, fontSize = 11.sp, lineHeight = 17.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("自动更新（驻留时每 30 分钟拉上游最新）", color = g.ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
            Switch(checked = autoRefresh, onCheckedChange = { autoRefresh = it; manager.autoRefresh = it })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("直播源有更新时自动覆盖电视固定文件（需连 ADB）", color = g.ink, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Switch(checked = autoSyncTv, onCheckedChange = { autoSyncTv = it; manager.autoSyncToTv = it })
        }
        Text("电视固定路径：${SubSourceManager.TV_SYNC_REMOTE_PATH}", color = g.secondary, fontSize = 10.sp)
    }

    // 分类筛选栏（直播 / 点播 / 多仓 分开看更清晰）
    GlassCard(contentPadding = PaddingValues(14.dp)) {
        Text("分类查看（点播源与直播源分开展示）", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassPill("全部 (${items.size})", selected = filterKey == "all", onClick = { filterKey = "all" })
            GlassPill("📺 直播 (${items.count { it.kind == "m3u" }})", selected = filterKey == "live", onClick = { filterKey = "live" })
            GlassPill("🎬 点播 (${items.count { it.kind == "tvbox" || it.kind == "cms" }})", selected = filterKey == "vod", onClick = { filterKey = "vod" })
            GlassPill("📦 多仓 (${items.count { it.kind == "multirepo" }})", selected = filterKey == "multi", onClick = { filterKey = "multi" })
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassPill(if (busyBatch) "同步中…" else "🔄 立即从上游更新全部", selected = true, onClick = {
                if (!busyBatch) scope.launch { refreshAllBatch() }
            })
            GlassPill("📦 合并勾选直播到电视", onClick = {
                if (!adb.state.value.connected) { notify("请先在「连接」页连上电视 ADB，再推送文件"); return@GlassPill }
                if (busyBatch) return@GlassPill
                busyBatch = true
                batchMsg = "正在实时拉取勾选的直播源并合并去重（自动跳过多仓/点播接口）…"
                scope.launch {
                    try {
                        batchMsg = manager.mergeEnabledAndPushToTv(items, adb)
                        items = manager.load()
                    } catch (e: Throwable) {
                        batchMsg = "❌ 合并推送失败：${e.message}"
                    } finally {
                        busyBatch = false
                    }
                }
            })
            GlassPill("↩ 补回内置公共源", onClick = { items = manager.restoreBuiltins(); notify("已检查并补回内置公共订阅源") })
        }
        if (batchMsg.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(batchMsg, color = if (batchMsg.startsWith("❌")) g.danger else g.accent, fontSize = 11.sp, lineHeight = 16.sp)
        }
        var showAddForm by remember { mutableStateOf(false) }
        Spacer(Modifier.height(8.dp))
        GlassPill(if (showAddForm) "收起添加订阅源 ▲" else "➕ 添加自定义订阅源（直播 / 点播接口） ▼", selected = showAddForm, onClick = { showAddForm = !showAddForm })
        if (showAddForm) {
            Spacer(Modifier.height(10.dp))
            LabeledInput("新订阅源名称（可留空自动识别，如 我的点播接口 / 港澳台直播）", nameInput, { nameInput = it })
            LabeledInput("粘贴订阅源 URL（支持 M3U 链接或 TVBox/影视仓 JSON 接口地址）", urlInput, { urlInput = it })
            Spacer(Modifier.height(8.dp))
            GradientButton("➕ 添加订阅源并测活", onClick = {
                val norm = SubSourceParser.normalizeSourceUrl(urlInput)
                if (urlInput.trim().isBlank()) { addMsg = "⚠ 请先粘贴订阅源 URL"; return@GradientButton }
                if (!SubSourceParser.isValidHttpSourceUrl(norm)) { addMsg = "⚠ URL 格式不正确，需包含有效的域名或 IP（如 http://192.168.1.100/list.m3u）"; return@GradientButton }
                val id = "custom_sub_${System.currentTimeMillis()}"
                val label = nameInput.trim().ifBlank { "自定义订阅源" }
                val newItem = SubSourceItem(id = id, name = label, url = norm, kind = "other", builtin = false)
                manager.addOrUpdate(newItem)
                items = manager.load()
                urlInput = ""
                nameInput = ""
                addMsg = "已添加「$label」，正在拉取上游最新内容…"
                scope.launch {
                    val (updated, _) = manager.refreshItem(newItem)
                    items = items.map { if (it.url.equals(updated.url, true)) updated else it }
                    manager.updateItem(updated)
                    addMsg = updated.statusText
                }
            }, modifier = Modifier.fillMaxWidth())
        }
        if (addMsg.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(addMsg, color = if (addMsg.startsWith("⚠")) g.danger else g.secondary, fontSize = 11.sp)
        }
    }

    filteredItems.forEach { item ->
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.name, color = g.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        kindBadge(item.kind) + (if (item.builtin) " · 内置预置源" else " · 自定义源"),
                        color = if (item.kind == "m3u") g.accent else g.success, fontSize = 10.sp, fontWeight = FontWeight.SemiBold
                    )
                }
                Switch(checked = item.enabled, onCheckedChange = { on ->
                    manager.setEnabled(item.id, on)
                    items = items.map { if (it.id == item.id) it.copy(enabled = on) else it }
                })
            }
            Text(item.url, color = g.secondary, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            val stColor = when {
                item.statusText.startsWith("❌") -> g.danger
                item.statusText.startsWith("✅") || item.statusText.startsWith("🔄") -> g.success
                else -> g.accent
            }
            Text(item.statusText, color = stColor, fontSize = 11.sp, lineHeight = 16.sp)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassPill(if (itemBusy[item.id] == true) "拉取中" else "🔄 立即更新", selected = itemBusy[item.id] == true, onClick = { refreshOne(item) })
                if (item.kind == "cms") {
                    GlassPill(if (cmsOpenId == item.id) "收起在线选片 ▲" else "🎬 搜片点播", selected = cmsOpenId == item.id, onClick = {
                        cmsOpenId = if (cmsOpenId == item.id) null else item.id
                    })
                }
                GlassPill("📺 电视打开上游源", onClick = {
                    if (!adb.state.value.connected) { notify("请先连接电视 ADB（或直接让电视播放器订阅上方 URL）"); return@GlassPill }
                    scope.launch {
                        val q = shellQuote(item.url)
                        val cmd = if (item.kind == "m3u") {
                            "am start -a android.intent.action.VIEW -d $q -t application/x-mpegURL 2>&1 || am start -a android.intent.action.VIEW -d $q 2>&1"
                        } else {
                            "am start -a android.intent.action.VIEW -d $q 2>&1"
                        }
                        adb.shell(cmd, timeoutMs = 15_000).onSuccess {
                            notify("已指令电视打开该订阅源：TVBox/影视仓地址请在电视播放器「配置地址」里粘贴或扫码导入（点「复制链接」可发到手机剪贴板）")
                        }.onFailure { notify("电视打开失败：${it.message}") }
                    }
                })
                GlassPill("⬇ 推送最新文件到电视", onClick = {
                    if (!adb.state.value.connected) { notify("请先在「连接」页连上电视 ADB"); return@GlassPill }
                    if (itemBusy[item.id] == true) return@GlassPill
                    itemBusy[item.id] = true
                    scope.launch {
                        try {
                            val (body, _) = manager.fetchLatestRaw(item.url)
                            val parsed = SubSourceParser.parse(item.url, body)
                            val trimmed = body.trimStart()
                            val ext = when {
                                parsed.isM3u -> "m3u"
                                trimmed.startsWith("{") || trimmed.startsWith("[") -> "json"
                                else -> "txt"
                            }
                            val f = File(ctx.filesDir, "subs/push_${item.id}.$ext")
                            f.parentFile?.mkdirs()
                            f.writeText(body, Charsets.UTF_8)
                            val remote = "/sdcard/Download/${item.id}.$ext"
                            adb.push(f, remote).getOrThrow()
                            val updated = item.copy(statusText = "✅ 已实时拉上游最新并推送：$remote", lastChecked = System.currentTimeMillis())
                            manager.updateItem(updated)
                            items = items.map { if (it.id == item.id) updated else it }
                            notify("已推送最新内容到电视：$remote（点播 JSON 可在 TVBox/影视仓本地配置里导入）")
                        } catch (e: Throwable) {
                            notify("推送失败：${e.message}")
                        } finally {
                            itemBusy[item.id] = false
                        }
                    }
                })
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassPill("复制链接", onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("订阅源URL", item.url))
                    notify("订阅源链接已复制到手机剪贴板（粘贴到电视影视仓/TVBox 配置地址即可）")
                })
                GlassPill(if (qrForId == item.id) "收起二维码" else "二维码", onClick = {
                    qrForId = if (qrForId == item.id) null else item.id
                })
                if (item.kind == "multirepo") {
                    GlassPill(if (itemBusy[item.id] == true) "展开中…" else "📦 展开为独立点播源", onClick = {
                        if (itemBusy[item.id] == true) return@GlassPill
                        itemBusy[item.id] = true
                        scope.launch {
                            try {
                                val (body, _) = manager.fetchLatestRaw(item.url)
                                val parsed = SubSourceParser.parse(item.url, body)
                                val entries = parsed.repoEntries.take(40)
                                if (entries.isEmpty()) {
                                    notify("未在该多仓里解析到可展开的线路地址")
                                } else {
                                    val added = mutableListOf<SubSourceItem>()
                                    for ((idx, pair) in entries.withIndex()) {
                                        val (nm, u) = pair
                                        val normU = SubSourceParser.normalizeSourceUrl(u)
                                        if (manager.load().any { it.url.equals(normU, true) }) continue
                                        val sub = SubSourceItem(
                                            id = "sub_repo_${SubSourceParser.sha256Short(normU).take(10)}",
                                            name = "${item.name.take(8)}·${nm.ifBlank { "线路${idx + 1}" }}".take(24),
                                            url = normU, kind = "other", builtin = false
                                        )
                                        manager.addOrUpdate(sub)
                                    }
                                    items = manager.load()
                                    notify("已加入多仓展开线路，正在逐条测活识别类型…")
                                    val curLoaded = manager.load()
                                    val targetList = curLoaded.filter { i -> entries.any { pair -> SubSourceParser.normalizeSourceUrl(pair.second) == i.url } }
                                    val (refreshed, _, _) = manager.refreshEnabledBatch(targetList, null, false)
                                    val byId = refreshed.associateBy { it.id }
                                    items = manager.load().map { byId[it.id] ?: it }
                                    refreshed.forEach { manager.updateItem(it) }
                                    notify("✅ 多仓展开完成：共处理 ${refreshed.size} 条线路，已自动识别直播/点播类型并拉取最新状态")
                                }
                            } catch (e: Throwable) {
                                notify("展开失败：${e.message}")
                            } finally {
                                itemBusy[item.id] = false
                            }
                        }
                    })
                }
                if (item.kind == "tvbox") {
                    GlassPill("🎬 提取内嵌直播源", onClick = {
                        if (itemBusy[item.id] == true) return@GlassPill
                        itemBusy[item.id] = true
                        scope.launch {
                            try {
                                val (body, _) = manager.fetchLatestRaw(item.url)
                                val parsed = SubSourceParser.parse(item.url, body)
                                if (parsed.embeddedLiveUrls.isEmpty()) notify("该接口 lives 列表为空或未找到可提取的直播 URL")
                                else {
                                    parsed.embeddedLiveUrls.forEach { (nm, u) ->
                                        val sub = SubSourceItem(
                                            id = "live_from_${item.id}_${SubSourceParser.sha256Short(u).take(8)}",
                                            name = "${item.name.take(8)}·$nm".take(22), url = u, kind = "m3u", builtin = false
                                        )
                                        manager.addOrUpdate(sub)
                                    }
                                    items = manager.load()
                                    notify("已从点播接口中提取 ${parsed.embeddedLiveUrls.size} 个直播子源加入列表（均为上游实时链接）")
                                }
                            } catch (e: Throwable) {
                                notify("提取失败：${e.message}")
                            } finally {
                                itemBusy[item.id] = false
                            }
                        }
                    })
                    GlassPill(if (itemBusy[item.id] == true) "测活中…" else "🔍 提取CMS点播子源", onClick = {
                        if (itemBusy[item.id] == true) return@GlassPill
                        itemBusy[item.id] = true
                        scope.launch {
                            try {
                                val (body, _) = manager.fetchLatestRaw(item.url)
                                val parsed = SubSourceParser.parse(item.url, body)
                                if (parsed.embeddedCmsCandidates.isEmpty()) {
                                    notify("该接口没有 HTTP 直连的站点可提取（多为 jar 爬虫站点，需用影视仓播放）")
                                } else {
                                    notify("正在实测 ${parsed.embeddedCmsCandidates.take(36)} 个候选接口，筛出能直接搜片的…")
                                    val verified = manager.extractVerifiedCms(parsed.embeddedCmsCandidates)
                                    var addedN = 0
                                    for ((nm, u, _) in verified) {
                                        val sub = SubSourceItem(
                                            id = "cms_sub_${SubSourceParser.sha256Short(u).take(10)}",
                                            name = "CMS·$nm".take(20), url = u, kind = "cms", builtin = false
                                        )
                                        manager.addOrUpdate(sub)
                                        addedN++
                                    }
                                    items = manager.load()
                                    notify(if (addedN > 0) "✅ 提取并实测通过 $addedN 个苹果CMS点播源！卡片上点「🎬 搜片点播」即可直接选片" else "候选接口均未通过直连 CMS 验证（属于壳爬虫接口，请推送或电视打开到影视仓里用）")
                                }
                            } catch (e: Throwable) {
                                notify("提取失败：${e.message}")
                            } finally {
                                itemBusy[item.id] = false
                            }
                        }
                    })
                }
                GlassPill("删除", accentColor = g.danger, onClick = {
                    manager.remove(item.id)
                    items = manager.load()
                    if (cmsOpenId == item.id) cmsOpenId = null
                    notify("已删除订阅源：${item.name}")
                })
            }

            if (qrForId == item.id) {
                val bmp = remember(item.url) { qrBitmap(item.url) }
                if (bmp != null) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(bmp.asImageBitmap(), contentDescription = item.name, modifier = Modifier.size(170.dp).clip(RoundedCornerShape(12.dp)))
                    }
                    Text("电视用影视仓/TVBox「配置地址 → 扫码」扫这个码即可导入", color = g.secondary, fontSize = 11.sp, modifier = Modifier.fillMaxWidth())
                }
            }

        }
    }

    items.firstOrNull { it.id == cmsOpenId && it.kind == "cms" }?.let { curCms ->
        CmsVodBrowser(item = curCms, manager = manager, adb = adb, externalNotify = notify, onClose = { cmsOpenId = null })
    }
}

private suspend fun pushVideoToTvPlay(adb: AdbManager, playUrl: String): String {
    if (!adb.state.value.connected) return "❌ 请先在「连接」页连上电视 ADB（也可点「本机播」直接在手机播放）"
    val direct = try { playUrl } catch (_: Throwable) { playUrl }
    val q = shellQuote(direct)
    val mime = if (direct.lowercase(Locale.ROOT).contains(".mp4")) "video/mp4" else "application/x-mpegURL"
    fun isFail(code: Int?, out: String): Boolean =
        code != 0 || "ActivityNotFoundException" in out || "No Activity found" in out || "unable to resolve Intent" in out || "Exception occurred" in out || "Error: Activity not started" in out
    val r1 = adb.shell("am start -a android.intent.action.VIEW -d $q -t $mime 2>&1", timeoutMs = 15_000).getOrNull()
    if (r1 != null && !isFail(r1.exitCode, r1.output)) {
        return "✅ 已推送到电视播放（若电视弹出选择器请选择已装的影视播放器）"
    }
    val r2 = adb.shell("am start -a android.intent.action.VIEW -d $q 2>&1", timeoutMs = 15_000).getOrNull()
    if (r2 != null && !isFail(r2.exitCode, r2.output)) {
        return "✅ 已推送到电视播放"
    }
    val errTxt = (r2?.output ?: r1?.output ?: "无响应").replace("\n", " ").take(90)
    return "⚠ 电视上没找到能播直链的播放器（$errTxt）。请到「应用仓库」安装 FongMi 影视 / TVBox 后再试，或点「本机播」"
}

@Composable
private fun CmsVodBrowser(
    item: SubSourceItem,
    manager: SubSourceManager,
    adb: AdbManager,
    externalNotify: (String) -> Unit,
    onClose: () -> Unit
) {
    val g = LocalGlassColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var kw by remember(item.id) { mutableStateOf("") }
    var cats by remember(item.id) { mutableStateOf<List<CmsCategory>>(emptyList()) }
    var videos by remember(item.id) { mutableStateOf<List<CmsVideo>>(emptyList()) }
    var selectedCatId by remember(item.id) { mutableStateOf<Int?>(null) }
    var loading by remember(item.id) { mutableStateOf(false) }
    var statusMsg by remember(item.id) { mutableStateOf("点开即为你拉取最新片单…") }
    var selectedVideo by remember(item.id) { mutableStateOf<CmsVideo?>(null) }
    var episodes by remember(item.id) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var epsLoading by remember(item.id) { mutableStateOf(false) }
    val epBusy = remember { mutableStateMapOf<String, Boolean>() }
    // Dialog runs in its own window on top of MainActivity; global Scaffold snackbar would be hidden behind it.
    // Show feedback in a pinned banner inside this Dialog so users always see push/local-play status immediately.
    var cmsToast by remember { mutableStateOf("") }
    val notify: (String) -> Unit = { msg -> cmsToast = msg }
    LaunchedEffect(cmsToast) {
        if (cmsToast.isNotBlank()) {
            delay(5500)
            cmsToast = ""
        }
    }

    fun loadCategory(typeId: Int?, label: String) {
        if (loading) return
        loading = true
        selectedCatId = typeId
        selectedVideo = null
        episodes = emptyList()
        statusMsg = "正在加载「$label」片单…"
        scope.launch {
            try {
                val pd = manager.cmsList(item.url, typeId, 1, label)
                if (typeId == null) cats = pd.categories
                val usable = if (pd.videos.isEmpty() && typeId != null) {
                    manager.cmsList(item.url, null, 1).videos
                } else pd.videos
                videos = usable
                statusMsg = if (usable.isNotEmpty()) "「$label」共展示 ${usable.size} 部影片，点任意一部选集播放" else "该分类暂时未返回影片，试试上方搜索或「最新推荐」"
            } catch (e: Throwable) {
                statusMsg = "❌ 拉取失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    fun doSearch() {
        val q = kw.trim()
        if (q.isEmpty()) { notify("请先输入想看的电影或电视剧名称"); return }
        if (loading) return
        loading = true
        selectedCatId = null
        selectedVideo = null
        episodes = emptyList()
        statusMsg = "正在搜索「$q」…"
        scope.launch {
            try {
                val list = manager.cmsSearch(item.url, q)
                videos = list
                statusMsg = if (list.isNotEmpty()) "搜索「$q」找到 ${list.size} 部相关影片，点一部选集" else "未搜到「$q」，可换个关键词或点「最新推荐」"
            } catch (e: Throwable) {
                statusMsg = "❌ 搜索失败：${e.message}"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(item.id) {
        loadCategory(null, "最新推荐")
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF3F6FC)).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("🎬 在线搜片与点播（${item.name.substringBefore("·")}）", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                GlassPill("✕ 关闭", accentColor = g.danger, onClick = onClose)
            }
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).navigationBarsPadding()) {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(g.card).padding(12.dp)) {
                    Column {
            Spacer(Modifier.height(4.dp))
                        Spacer(Modifier.height(6.dp))
                        LabeledInput("输入电影或电视剧名（如 狂飙 / 流浪地球）", kw, { kw = it })
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassPill(if (loading) "查询中…" else "🔍 搜索片库", selected = true, onClick = { doSearch() })
                            GlassPill("🏠 最新推荐", selected = selectedCatId == null && kw.isBlank(), onClick = { kw = ""; loadCategory(null, "最新推荐") })
                        }
                        if (cats.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text("热门分类：", color = g.secondary, fontSize = 11.sp)
                            Spacer(Modifier.height(4.dp))
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                cats.take(30).forEach { c ->
                                    val shortN = c.name.replace(Regex("\\s*\\d+\\s*$"), "").take(8)
                                    if (shortN.isNotBlank() && shortN != "全部") {
                                        GlassPill(shortN, selected = selectedCatId == c.id, onClick = { kw = ""; loadCategory(c.id, shortN) })
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(statusMsg, color = if (statusMsg.startsWith("❌")) g.danger else g.accent, fontSize = 12.sp, lineHeight = 17.sp)

                        if (videos.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(RoundedCornerShape(12.dp)).background(g.cardStrong)) {
                                items(videos.take(45), key = { v -> "${v.id}_${v.name}" }) { v ->
                                    val isSel = selectedVideo?.id == v.id
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .background(if (isSel) g.accent.copy(alpha = 0.12f) else androidx.compose.ui.graphics.Color.Transparent)
                                            .clickable {
                                                selectedVideo = v
                                                val immediate = SubSourceParser.parseBestEpisodes(v.playUrl)
                                                if (immediate.isNotEmpty()) {
                                                    episodes = immediate
                                                    epsLoading = false
                                                } else {
                                                    episodes = emptyList()
                                                    epsLoading = true
                                                }
                                                scope.launch {
                                                    val fresh = try { manager.cmsEpisodes(item.url, v.id) } catch (_: Throwable) { emptyList() }
                                                    val finalList = if (fresh.isNotEmpty()) fresh else SubSourceParser.parseBestEpisodes(v.playUrl)
                                                    if (selectedVideo?.id == v.id) {
                                                        episodes = finalList
                                                        epsLoading = false
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(v.name, color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            if (v.remarks.isNotBlank()) Text(v.remarks.take(14), color = g.warning, fontSize = 11.sp)
                                        }
                                        val subLine = v.typeName.trim()
                                        if (subLine.isNotBlank()) Text(subLine, color = g.secondary, fontSize = 10.sp)
                                    }
                                }
                            }
                        }

                        val sv = selectedVideo
                        if (sv != null) {
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("选集播放：${sv.name}", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                GlassPill("收起选集", onClick = { selectedVideo = null; episodes = emptyList() })
                            }
                            if (epsLoading) {
                                Text("正在获取最新播放地址…", color = g.accent, fontSize = 11.sp)
                            } else if (episodes.isEmpty()) {
                                Text("未提取到直链（该片源可能需要专用爬虫壳解析），可点影片或返回搜索其它影片。", color = g.warning, fontSize = 11.sp)
                            } else {
                                Text("已优选含直链最多的线路，共 ${episodes.size} 集（点「推电视播」需已连电视 ADB）", color = g.secondary, fontSize = 10.sp)
                                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                                    items(episodes.take(60), key = { ep -> "${sv.id}_${ep.first}" }) { ep ->
                                        val (epName, rawEpUrl) = ep
                                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text(epName.take(12), color = g.ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                            if (epBusy[rawEpUrl] == true) {
                                                Text("解析中…", color = g.accent, fontSize = 11.sp)
                                            } else {
                                                GlassPill("📺 推电视播", selected = true, onClick = {
                                                    if (!adb.state.value.connected) {
                                                        notify("❌ 请先在「连接」页连上电视 ADB（也可点「本机播」直接在手机播放）")
                                                        return@GlassPill
                                                    }
                                                    if (epBusy[rawEpUrl] == true) return@GlassPill
                                                    epBusy[rawEpUrl] = true
                                                    scope.launch {
                                                        try {
                                                            val resolved = manager.resolveDirectStreamIfNeeded(rawEpUrl)
                                                            val res = pushVideoToTvPlay(adb, resolved)
                                                            notify("$epName：$res")
                                                        } catch (e: Throwable) {
                                                            notify("推电视播失败：${e.message}")
                                                        } finally {
                                                            epBusy[rawEpUrl] = false
                                                        }
                                                    }
                                                })
                                                Spacer(Modifier.width(4.dp))
                                                GlassPill("📱 本机播", onClick = {
                                                    scope.launch {
                                                        val resolved = manager.resolveDirectStreamIfNeeded(rawEpUrl)
                                                        val ok = runCatching {
                                                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                                                setDataAndType(Uri.parse(resolved), if (resolved.lowercase(Locale.ROOT).contains(".mp4")) "video/mp4" else "video/*")
                                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                            }
                                                            ctx.startActivity(Intent.createChooser(intent, "选择手机播放器播放 $epName").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                                        }.isSuccess
                                                        notify(if (ok) "已调起手机播放器播放 $epName" else "手机上没有可播放该格式的视频播放器")
                                                    }
                                                })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (cmsToast.isNotBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .navigationBarsPadding()
                        .clip(RoundedCornerShape(14.dp))
                        .background(androidx.compose.ui.graphics.Color(0xFF1F2E4A))
                        .clickable { cmsToast = "" }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(cmsToast, color = androidx.compose.ui.graphics.Color.White, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text("知道了", color = androidx.compose.ui.graphics.Color(0xFF9FD8FF), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
