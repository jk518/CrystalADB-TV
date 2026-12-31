package com.crystaladb.tv.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.adb.LanTvCandidate
import com.crystaladb.tv.adb.LanTvDiscovery
import com.crystaladb.tv.data.BrandInfo
import com.crystaladb.tv.data.IrKeys
import com.crystaladb.tv.data.OneClickMacros
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ir.IrTransmitter
import com.crystaladb.tv.keep.KeepAdbService
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun OneClickScreen(
    repo: Repository,
    controller: GuideController,
    ir: IrTransmitter,
    adb: AdbManager,
    onBack: () -> Unit,
    onGoConnect: () -> Unit,
    onGoToolbox: () -> Unit,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val discovery = remember { LanTvDiscovery(context.applicationContext) }

    val brands by repo.brands.collectAsState()
    val customProfiles by repo.customProfiles.collectAsState()
    val customRoutes by repo.customRoutes.collectAsState()
    val adbState by adb.state.collectAsState()

    var ipText by remember { mutableStateOf(repo.savedDevices.value.firstOrNull()?.host.orEmpty()) }
    var portText by remember { mutableStateOf("5555") }

    var selectedBrandId by remember { mutableStateOf("xiaomi") }
    var userPickedBrand by remember { mutableStateOf(false) }
    var selProfileId by remember { mutableStateOf("") }

    // Sync selected profile from repo when brand changes (and whenever user explicitly chooses one)
    LaunchedEffect(selectedBrandId, customProfiles) {
        val list = repo.allProfilesFor(selectedBrandId)
        val repoSel = repo.selectedProfileFor(selectedBrandId)?.id
        if (selProfileId.isBlank() || list.none { it.id == selProfileId }) {
            selProfileId = repoSel ?: list.firstOrNull()?.id.orEmpty()
        }
    }
    val profiles = remember(selectedBrandId, customProfiles, selProfileId) { repo.allProfilesFor(selectedBrandId) }
    val selectedProfile = profiles.firstOrNull { it.id == selProfileId } ?: profiles.firstOrNull()

    val routes = remember(selectedBrandId, customRoutes) { repo.routesFor(selectedBrandId).filter { it.riskLevel != "FACTORY" } }
    var selRouteId by remember(selectedBrandId) { mutableStateOf(OneClickMacros.pickDefaultRoute(repo.routesFor(selectedBrandId))?.id.orEmpty()) }
    LaunchedEffect(routes) {
        if (routes.isNotEmpty() && routes.none { it.id == selRouteId }) {
            selRouteId = (OneClickMacros.pickDefaultRoute(routes) ?: routes.first()).id
        }
    }
    val selectedRoute = routes.firstOrNull { it.id == selRouteId } ?: routes.firstOrNull()
    val segments = remember(selectedBrandId, selRouteId, selectedRoute) { OneClickMacros.segmentsFor(selectedBrandId, selectedRoute) }

    var scanning by remember { mutableStateOf(false) }
    var scanSummary by remember { mutableStateOf("打开本页后自动搜索同一 WiFi 下的电视，并优先直连已开放 ADB 的设备…") }
    var candidates by remember { mutableStateOf<List<LanTvCandidate>>(emptyList()) }

    var directBusy by remember { mutableStateOf(false) }
    var directLog by remember { mutableStateOf("") }

    var macroRunning by remember { mutableStateOf(false) }
    var macroPaused by remember { mutableStateOf(false) }
    var nextSegIndex by remember { mutableStateOf(0) }
    var macroSegLabel by remember { mutableStateOf("") }
    var macroStatus by remember { mutableStateOf("") }
    var macroJob by remember { mutableStateOf<Job?>(null) }

    var snifferActive by remember { mutableStateOf(false) }
    var snifferStatus by remember { mutableStateOf("端口嗅探未启动（开启巡航或点击「立即嗅探连接」后自动每 2 秒探测）") }
    var snifferJob by remember { mutableStateOf<Job?>(null) }

    var autoPersistKeep by remember { mutableStateOf(true) }
    var installKeeperApk by remember { mutableStateOf(false) }
    var keepReport by remember { mutableStateOf("") }
    var keepBusy by remember { mutableStateOf(false) }
    var keepDoneFor by remember { mutableStateOf("") }

    var showBrandPicker by remember { mutableStateOf(false) }
    var showProfilePicker by remember { mutableStateOf(false) }

    val irSendMutex = remember { Mutex() }
    val connectMutex = remember { Mutex() }

    val currentBrand = brands.firstOrNull { it.id == selectedBrandId }
        ?: BrandInfo(
            id = selectedBrandId, name = "已选品牌（$selectedBrandId）", short = selectedBrandId.take(2).uppercase(),
            subtitle = "", category = "", accent = "#2F6BFF", notice = "", tags = emptyList(), profiles = emptyList(), routes = emptyList()
        )

    suspend fun sendOneKey(key: String, silentSuccess: Boolean = true): Result<Unit> = irSendMutex.withLock {
        val p = selectedProfile
        if (p == null) {
            val msg = "当前品牌暂无可用红外码组"
            withContext(Dispatchers.Main) { notify(msg) }
            Result.failure(IllegalStateException(msg))
        } else {
            val sig = p.signal(key)
            if (sig == null) {
                val msg = "当前码组未收录「${IrKeys.label(key)}」键，请换码组"
                withContext(Dispatchers.Main) { notify(msg) }
                Result.failure(IllegalStateException(msg))
            } else {
                val res = ir.send(sig)
                if (!silentSuccess) {
                    withContext(Dispatchers.Main) {
                        notify(res.fold(onSuccess = { "已发送 ${IrKeys.shortLabel(key)}" }, onFailure = { it.message ?: "红外发送失败" }))
                    }
                }
                res
            }
        }
    }

    suspend fun runKeepOnConnected(host: String, targetPort: Int) {
        snifferActive = false
        snifferStatus = "✅ 已连接电视 ADB（$host:$targetPort）"
        if (keepDoneFor == "$host:$targetPort") return
        keepDoneFor = "$host:$targetPort"
        keepBusy = true
        keepReport = "正在写入持久设置并配置保活…"
        val report = withContext(Dispatchers.IO) {
            val r1 = adb.shell(
                "settings put global adb_enabled 1; settings put global adb_wifi_enabled 1; (setprop service.adb.tcp.port 5555 2>/dev/null || true); echo adb_enabled=$(settings get global adb_enabled); echo adb_wifi_enabled=$(settings get global adb_wifi_enabled)",
                record = true
            )
            val sb = StringBuilder()
            sb.append(r1.fold(
                onSuccess = { "✓ 系统 ADB 持久设置已写入\n${it.output.trim()}" },
                onFailure = { "✗ 系统设置写入失败：${it.message}" }
            ))
            if (autoPersistKeep) {
                runCatching {
                    repo.setKeepServiceEnabled(true, host, targetPort)
                    KeepAdbService.start(context)
                }.onSuccess { sb.append("\n✓ 手机后台 ADB 守护服务已开启（守护目标 $host:$targetPort）") }
                    .onFailure { sb.append("\n! 后台守护启动受限：${it.message}") }
            }
            if (installKeeperApk) {
                sb.append("\n" + installKeeperApkOnce(context, adb))
            }
            sb.toString()
        }
        keepReport = report
        keepBusy = false
        notify("ADB 已自动连接并配置保活！")
    }

    fun startSniffer(targetHost: String, targetPort: Int) {
        val host = targetHost.trim()
        if (!OneClickMacros.isPrivateLanHost(host)) {
            snifferStatus = "请先填写正确的电视局域网 IP（例如 192.168.1.20）再开始嗅探"
            return
        }
        if (com.crystaladb.tv.data.LocalNetworkUtils.isSelfIp(context, host)) {
            snifferStatus = "填写的 $host 是本手机自身的 IP，不是电视，已停止嗅探。请扫描或填写电视真实 IP。"
            return
        }
        snifferJob?.cancel()
        snifferActive = true
        snifferJob = scope.launch {
            val totalRounds = 60 // about 2 minutes
            for (round in 1..totalRounds) {
                if (!isActive) break
                if (adb.state.value.connected) {
                    if (adb.state.value.host == host) runKeepOnConnected(host, targetPort)
                    else snifferActive = false
                    break
                }
                val open = discovery.isPortOpen(host, targetPort, 520)
                if (open) {
                    snifferStatus = "ADB 端口 $host:$targetPort 已开放！正在尝试握手连接（第 $round 轮）…"
                    val connRes = connectMutex.withLock { adb.connect(host, targetPort, silent = true) }
                    if (connRes.isSuccess) {
                        runKeepOnConnected(host, targetPort)
                        break
                    } else {
                        val err = connRes.exceptionOrNull()?.message.orEmpty()
                        val hint = when {
                            err.contains("unauthorized", true) || err.contains("授权", true) -> "电视屏幕若弹出「允许 USB 调试 / 无线调试」授权框，请勾选「始终允许」并点允许或确定（也可点下方「📡 发遥控 OK」帮点）"
                            else -> "端口已开但暂未握手成功（${AdbManager.friendlyError(connRes.exceptionOrNull() ?: Exception(err)).take(36)}），持续重试中"
                        }
                        snifferStatus = "端口已开放，待授权后自动连接：$hint"
                        // 未授权期间放宽到 6 秒重试，避免不断重连把电视上的授权弹窗顶掉导致用户来不及点「允许」
                        val authLike = err.contains("unauthorized", true) || err.contains("授权", true) || err.contains("auth", true) || err.contains("debugging", true)
                        delay(if (authLike) 6000 else 3000)
                    }
                } else {
                    snifferStatus = "自动嗅探中：$host:$targetPort 暂未开放（每 2 秒检测一次，电视一开 ADB 开关立即自动连接）"
                    delay(2000)
                }
            }
            if (isActive && snifferActive && !adb.state.value.connected) {
                snifferActive = false
                snifferStatus = "已嗅探约 2 分钟仍未连上（如需继续可再点「立即嗅探连接」）。可换码组重发开启宏或手动核对电视 ADB 开关。"
            }
        }
    }

    fun startMacro(fullAuto: Boolean, fromIndex: Int) {
        macroJob?.cancel()
        controller.stop(ir, silent = true)
        if (selectedProfile == null) {
            notify("请先选择一个红外码组")
            return
        }
        if (!ir.hasEmitter) {
            macroStatus = "⚠ 本机没有红外发射硬件（如模拟器）：未发送红外指令，也未自动开启后台连接。可在真机带红外手机上使用一键巡航；如需测试网络嗅探/直连，请手动点下方「立即嗅探连接」。"
            notify("本机未检测到红外发射器，不能真实发射")
            return
        }
        val errs = OneClickMacros.validateSegments(segments)
        if (errs.isNotEmpty()) {
            macroStatus = "宏安全检查未通过：${errs.first()}"
            return
        }
        val port = portText.toIntOrNull() ?: 5555
        if (OneClickMacros.isPrivateLanHost(ipText) && !snifferActive && !adbState.connected) startSniffer(ipText, port)

        macroRunning = true
        macroPaused = false
        macroJob = scope.launch {
            try {
                val list = segments
                for (idx in fromIndex until list.size) {
                    if (!isActive) return@launch
                    val seg = list[idx]
                    val usableKeys = seg.keys.filter { selectedProfile.has(it) }
                    val dropped = seg.keys.distinct().filterNot { selectedProfile.has(it) }
                    macroStatus = buildString {
                        append("第 ${idx + 1} / ${list.size} 段：${seg.label}")
                        if (dropped.isNotEmpty()) append("（当前码组缺 ${dropped.joinToString(",")} 已跳过）")
                    }
                    macroSegLabel = seg.label

                    for ((kIdx, k) in usableKeys.withIndex()) {
                        if (!isActive) return@launch
                        val res = sendOneKey(k)
                        if (res.isFailure) {
                            macroRunning = false
                            macroPaused = false
                            macroStatus = "第 ${idx + 1} 段发送中止：${res.exceptionOrNull()?.message ?: "红外发送失败"}"
                            return@launch
                        }
                        if (kIdx < usableKeys.lastIndex) delay(seg.keyDelayMs)
                    }
                    if (seg.keys.isEmpty()) {
                        // Pure checkpoint segment
                    }
                    if (idx < list.lastIndex) {
                        if (!fullAuto && seg.checkpointPrompt.isNotBlank()) {
                            delay(600)
                            macroRunning = false
                            macroPaused = true
                            nextSegIndex = idx + 1
                            macroStatus = "⏸ 已停在第 ${idx + 1} 段「${seg.label}」确认点，请看一眼电视屏幕：到位就点下方「继续」，没到位用内嵌遥控微调"
                            return@launch
                        } else {
                            delay(seg.afterDelayMs.coerceIn(200, 20_000))
                        }
                    }
                }
                macroRunning = false
                macroPaused = false
                nextSegIndex = list.size
                macroStatus = "✅ 本路线宏已执行完毕！后台端口嗅探持续运行中：ADB 一打开就会自动连接，无需手动填 IP。"
                notify("开启宏已执行完毕，正在自动嗅探 ADB 端口…")
            } catch (ce: CancellationException) {
                macroRunning = false
                throw ce
            }
        }
    }

    fun startDiscovery(autoTryDirect: Boolean) {
        if (scanning) return
        scanning = true
        scanSummary = "正在通过 UPnP/SSDP 与局域网端口扫描搜索电视（约 6～10 秒）…"
        scope.launch {
            val res = runCatching { discovery.discover(portText.toIntOrNull() ?: 5555) }
            scanning = false
            res.fold(
                onSuccess = { (list, summary) ->
                    candidates = list
                    scanSummary = summary
                    // Auto-pick brand & IP only if user hasn't manually chosen them
                    if (!userPickedBrand) {
                        val withBrand = list.firstOrNull { it.guess.brandId != null && it.guess.brandId != "lg" && it.guess.brandId != "samsung" }
                        if (withBrand != null) {
                            selectedBrandId = withBrand.guess.brandId!!
                            selProfileId = repo.selectedProfileFor(selectedBrandId)?.id.orEmpty()
                        }
                    }
                    if (ipText.isBlank() && list.isNotEmpty()) {
                        ipText = list.first().host
                    }
                    // Automatically try direct ADB connect on UPnP-identified TV candidates that already have ADB port open.
                    if (autoTryDirect && !adb.state.value.connected) {
                        val target = list.firstOrNull { it.adbPortOpen && (it.guess.brandId != null || list.size == 1) }
                        if (target != null && !directBusy) {
                            directBusy = true
                            directLog = "检测到 ${target.host} 的 ADB 端口已开放，正在自动直连（0 红外）…"
                            ipText = target.host
                            val r = connectMutex.withLock { adb.connect(target.host, target.port, silent = true) }
                            directBusy = false
                            if (r.isSuccess) {
                                directLog = "✅ 免红外直连成功！电视 ADB 原本就已开启（${target.host}:${target.port}）。正在自动写入保活…"
                                runKeepOnConnected(target.host, target.port)
                            } else {
                                directLog = "端口已开但首次直连未完成（${AdbManager.friendlyError(r.exceptionOrNull() ?: Exception("失败")).take(60)}）。已自动开启后台持续嗅探：电视上点「允许」后自动连上。"
                                startSniffer(target.host, target.port)
                            }
                        }
                    }
                },
                onFailure = {
                    scanSummary = "局域网搜索出错：${it.message ?: "未知错误"}（可手动在上方填写电视 IP）"
                }
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            macroJob?.cancel()
            snifferJob?.cancel()
            controller.stop(ir, silent = true)
        }
    }
    LaunchedEffect(Unit) {
        startDiscovery(autoTryDirect = true)
    }
    LaunchedEffect(adbState.connected, adbState.host) {
        // Once connected to ANY TV, stop background sniffer so it never steals or resets the active ADB session.
        if (adbState.connected && snifferActive) {
            snifferJob?.cancel()
            snifferActive = false
        }
    }

    // Brand picker dialog (searchable)
    if (showBrandPicker) {
        var q by remember { mutableStateOf("") }
        val filtered = remember(q, brands) {
            val s = q.trim()
            if (s.isEmpty()) brands else brands.filter { it.name.contains(s, true) || it.id.contains(s, true) || it.subtitle.contains(s, true) || it.tags.any { tag -> tag.contains(s, true) } }
        }
        AlertDialog(
            onDismissRequest = { showBrandPicker = false },
            title = { Text("选择电视品牌（${brands.size} 个入口）") },
            text = {
                Column {
                    OutlinedTextField(
                        value = q, onValueChange = { q = it },
                        placeholder = { Text("搜索中英文品牌，如 小米 / 海信 / Panasonic", fontSize = 12.sp) },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = g.accent, unfocusedBorderColor = g.accent.copy(alpha = 0.32f))
                    )
                    Spacer(Modifier.height(8.dp))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                        items(filtered, key = { it.id }) { b ->
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                    .background(if (b.id == selectedBrandId) g.accent.copy(alpha = 0.14f) else Color.Transparent)
                                    .clickable {
                                        userPickedBrand = true
                                        selectedBrandId = b.id
                                        selProfileId = repo.selectedProfileFor(b.id)?.id.orEmpty()
                                        showBrandPicker = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${b.name}（${b.profiles.size} 套码）",
                                    fontSize = 13.sp, color = g.ink, modifier = Modifier.weight(1f),
                                    maxLines = 1
                                )
                                Text(
                                    if (b.id == selectedBrandId) "✓ 当前" else "›",
                                    fontSize = 13.sp,
                                    color = if (b.id == selectedBrandId) g.accent else g.secondary,
                                    fontWeight = if (b.id == selectedBrandId) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showBrandPicker = false }) { Text("关闭") } }
        )
    }

    if (showProfilePicker) {
        var profileQuery by remember { mutableStateOf("") }
        val filteredProfiles = remember(profiles, profileQuery) {
            val q = profileQuery.trim()
            if (q.isEmpty()) profiles else profiles.filter {
                it.label.contains(q, true) || it.id.contains(q, true) || it.source.contains(q, true)
            }
        }
        AlertDialog(
            onDismissRequest = { showProfilePicker = false },
            title = { Text("切换 ${currentBrand.name} 红外码组") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    if (profiles.size > 12) {
                        OutlinedTextField(
                            value = profileQuery, onValueChange = { profileQuery = it },
                            placeholder = { Text("搜索码组（如 2057 / 1987 / 地址），共 ${profiles.size} 组", fontSize = 12.sp) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = g.accent, unfocusedBorderColor = g.accent.copy(alpha = 0.32f))
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filteredProfiles, key = { it.id }) { p ->
                            GlassCard(modifier = Modifier.fillMaxWidth(), onClick = {
                                selProfileId = p.id
                                repo.selectProfile(selectedBrandId, p.id)
                                showProfilePicker = false
                            }) {
                                Column(Modifier.padding(12.dp)) {
                                    Text((if (p.id == selectedProfile?.id) "✓ " else "") + p.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = g.ink)
                                    Text("${p.buttons.size} 键 · ${p.protocols.joinToString("/")} · ${p.source}", fontSize = 11.sp, color = g.secondary)
                                }
                            }
                        }
                        if (filteredProfiles.isEmpty()) {
                            item(key = "no_match_profile") {
                                Text("没有匹配「$profileQuery」的码组，换个关键词试试。", color = g.secondary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showProfilePicker = false }) { Text("完成") } }
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlassPill("‹ 返回", onClick = onBack)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("一键智能开启电视 ADB", color = g.ink, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                Text("自动搜电视 · 先试 0 红外直连 · 再自动连发宏并自动连接保活", color = g.secondary, fontSize = 11.sp)
            }
        }

        Spacer(Modifier.height(12.dp))
        if (adbState.connected) {
            GlassCard(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Text("✅ 当前已连接电视：${adbState.model.ifBlank { adbState.host }}（${adbState.host}:${adbState.port}）", color = g.success, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GradientButton("进入实时投屏与工具箱 →", onClick = onGoToolbox)
                        GlassPill("手动连接页", onClick = onGoConnect)
                    }
                }
            }
        }

        // Target & brand config card
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("目标电视与品牌", color = g.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                val fieldBg = if (g.dark) Color(0xFF1B2942) else Color.White
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1.6f)) {
                        Text("电视 IP", fontSize = 12.sp, color = g.secondary, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = ipText, onValueChange = { ipText = it.trim() },
                            placeholder = { Text(if (scanning) "正在搜索，可手填…" else "如 192.168.1.20", fontSize = 12.sp) },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = g.accent, unfocusedBorderColor = g.accent.copy(alpha = 0.32f), focusedContainerColor = fieldBg, unfocusedContainerColor = fieldBg)
                        )
                    }
                    Column(Modifier.weight(0.8f)) {
                        Text("ADB 端口", fontSize = 12.sp, color = g.secondary, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        OutlinedTextField(
                            value = portText, onValueChange = { v -> portText = v.filter { it.isDigit() }.take(5) },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = g.accent, unfocusedBorderColor = g.accent.copy(alpha = 0.32f), focusedContainerColor = fieldBg, unfocusedContainerColor = fieldBg)
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassPill("品牌：${currentBrand.name.take(12)}（点选）", selected = true, onClick = { showBrandPicker = true })
                    GlassPill("换码组（共 ${profiles.size} 套）", onClick = { showProfilePicker = true })
                }
                Text("当前码组：${selectedProfile?.label ?: "暂无"} · ${selectedProfile?.buttons?.size ?: 0} 键", color = g.secondary, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                if (!ir.hasEmitter) {
                    Text("本机无红外硬件：一键红外连发不可真实发射；局域网直连与端口自动嗅探可正常使用。", color = g.warning, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }

        // Step 1: LAN discovery & direct connect
        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("① 网络秒探 · 能直连就不碰红外", color = g.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(scanSummary, color = g.secondary, fontSize = 12.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GradientButton(if (scanning) "搜索中…" else "🔍 重新搜索局域网", onClick = { startDiscovery(autoTryDirect = true) }, enabled = !scanning)
                    GlassPill(if (directBusy) "直连中…" else "⚡ 立即直连 IP", selected = true, onClick = {
                        if (directBusy) return@GlassPill
                        val host = ipText.trim()
                        if (!OneClickMacros.isPrivateLanHost(host)) { notify("请先填写正确的局域网电视 IP"); return@GlassPill }
                        val port = portText.toIntOrNull() ?: 5555
                        directBusy = true
                        scope.launch {
                            directLog = "正在直连 $host:$port …"
                            val r = connectMutex.withLock { adb.connect(host, port, silent = true) }
                            directBusy = false
                            directLog = r.fold(
                                onSuccess = { "✅ 免红外直连成功！已连接 $host:$port，正在自动写入保活…" },
                                onFailure = { "未直接连上：${AdbManager.friendlyError(it)}" }
                            )
                            if (r.isSuccess) {
                                runKeepOnConnected(host, port)
                            } else {
                                notify(directLog)
                                startSniffer(host, port)
                            }
                        }
                    })
                }
                if (directLog.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(directLog, color = if (directLog.startsWith("✅")) g.success else g.accent, fontSize = 12.sp, lineHeight = 18.sp)
                }
                if (candidates.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("点选下面的候选设备一键填入（同时自动切换识别出的品牌）：", color = g.secondary, fontSize = 11.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        items(candidates.take(30), key = { "${it.host}:${it.port}" }) { c ->
                            val label = "${c.title.take(14)}｜${c.host}${if (c.adbPortOpen) "（ADB已开）" else ""}"
                            GlassPill(label, selected = c.host == ipText, onClick = {
                                ipText = c.host
                                portText = c.port.toString()
                                c.guess.brandId?.let { bid ->
                                    userPickedBrand = true
                                    selectedBrandId = bid
                                    selProfileId = repo.selectedProfileFor(bid)?.id.orEmpty()
                                }
                                notify("已选中 ${c.host}" + (c.guess.brandId?.let { "，匹配品牌 $it" } ?: ""))
                            })
                        }
                    }
                }
            }
        }

        // Step 2: IR macro runner + embedded remote
        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("② 红外一键开启路线宏（对准电视）", color = g.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                if (routes.isEmpty()) {
                    Text("本品牌暂无非工厂菜单路线，可在下方用遥控手动开启，或直接看 ③ 自动连接保活。", color = g.secondary, fontSize = 12.sp)
                } else {
                    Text("选择开启方案（到手动步骤会暂停并提示你操作机身按键，确认后再继续）：", color = g.secondary, fontSize = 11.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                        items(routes, key = { it.id }) { r ->
                            val shortR = when (r.id) {
                                "haier_factory" -> "阿里YunOS·左左上右"
                                "haier_native" -> "原生安卓·版本号"
                                else -> r.title.substringBefore("（").take(14)
                            }
                            GlassPill(shortR, selected = r.id == selectedRoute?.id, onClick = { selRouteId = r.id })
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                segments.forEachIndexed { i, seg ->
                    val isCur = (macroRunning || macroPaused) && (if (macroPaused) nextSegIndex == i + 1 else macroSegLabel == seg.label)
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (nextSegIndex > i && !macroRunning) "✓" else "${i + 1}.", color = g.accent, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(22.dp))
                        Text(seg.label, color = if (isCur) g.accent else g.ink, fontSize = 12.sp, fontWeight = if (isCur) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                        Text(if (seg.keys.isEmpty()) "手动就位" else "${seg.keys.size}键", color = g.secondary, fontSize = 10.sp)
                    }
                }

                Spacer(Modifier.height(10.dp))
                GradientButton(
                    if (macroRunning) "正在连发红外中（下方可停止）" else "🚀 一键巡航（关键节点停下给你看屏幕，推荐）",
                    onClick = { nextSegIndex = 0; startMacro(fullAuto = false, fromIndex = 0) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !macroRunning && segments.isNotEmpty()
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassPill("⚡ 全自动连发到底", onClick = { nextSegIndex = 0; startMacro(fullAuto = true, fromIndex = 0) })
                    GlassPill("⏹ 停止发送", onClick = {
                        macroJob?.cancel()
                        controller.stop(ir, silent = true)
                        macroRunning = false
                        macroPaused = false
                        macroStatus = "⏹ 用户手动停止发送"
                    }, selected = macroRunning)
                }

                if (macroStatus.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(macroStatus, color = g.accent, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                }

                // Checkpoint card with embedded remote for fine adjustment
                val curPrompt = when {
                    macroPaused -> segments.getOrNull(nextSegIndex - 1)?.checkpointPrompt.orEmpty()
                    macroRunning -> segments.firstOrNull { it.label == macroSegLabel }?.checkpointPrompt.orEmpty()
                    else -> segments.firstOrNull()?.checkpointPrompt.orEmpty()
                }
                if (macroPaused || macroRunning) {
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().background(g.accent.copy(alpha = 0.08f), RoundedCornerShape(14.dp)).padding(12.dp)) {
                        Column {
                            Text("👁 电视屏幕核对提示：", color = g.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Text(curPrompt, color = g.ink, fontSize = 12.sp, lineHeight = 18.sp)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("内嵌微调遥控（不用切到别的页面，方向就位后直接点上面「继续」）：", color = g.secondary, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("UP" to "↑", "LEFT" to "←", "OK" to "OK", "RIGHT" to "→", "DOWN" to "↓").forEach { (k, lbl) ->
                        val has = selectedProfile?.has(k) != false
                        GlassPill(lbl, selected = k == "OK" && has, accentColor = if (has) null else g.secondary.copy(alpha = 0.6f), onClick = {
                            if (!has) { notify("当前码组未收录「$lbl」键，可点上方「换码组」换一套码组"); return@GlassPill }
                            scope.launch { sendOneKey(k, silentSuccess = false) }
                        })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    listOf("BACK" to "返回", "HOME" to "主页", "MENU" to "菜单", "SETTINGS" to "设置", "VOL_UP" to "音量+").forEach { (k, lbl) ->
                        val has = selectedProfile?.has(k) != false
                        GlassPill(lbl, accentColor = if (has) null else g.secondary.copy(alpha = 0.6f), onClick = {
                            if (!has) { notify("当前码组未收录「${IrKeys.label(k)}」键，可点上方「换码组」换一套码组"); return@GlassPill }
                            scope.launch { sendOneKey(k, silentSuccess = false) }
                        })
                    }
                }

                if (macroPaused) {
                    Spacer(Modifier.height(10.dp))
                    GradientButton("✅ 电视已到这一步，继续下一段（共 ${segments.size - nextSegIndex} 段剩余）", onClick = {
                        startMacro(fullAuto = false, fromIndex = nextSegIndex)
                    }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassPill("⚡ 剩余全自动连完", selected = true, onClick = { startMacro(fullAuto = true, fromIndex = nextSegIndex) })
                        val prevIdx = (nextSegIndex - 1).coerceAtLeast(0)
                        if (segments.getOrNull(prevIdx)?.keys?.isNotEmpty() == true) {
                            GlassPill("↻ 重发上一段动作", onClick = { startMacro(fullAuto = false, fromIndex = prevIdx) })
                        }
                    }
                }
            }
        }

        // Step 3: Port sniffer & permanent keep-alive
        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("③ 自动嗅探 ADB 端口 → 自动连接 → 永久保活", color = g.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(snifferStatus, color = if (snifferActive) g.accent else g.secondary, fontSize = 12.sp, lineHeight = 18.sp)

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                    Checkbox(checked = autoPersistKeep, onCheckedChange = { autoPersistKeep = it }, colors = CheckboxDefaults.colors(checkedColor = g.accent))
                    Text("连上后自动写入 ADB 持久设置并开启手机后台守护", fontSize = 12.sp, color = g.ink)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = installKeeperApk, onCheckedChange = { installKeeperApk = it }, colors = CheckboxDefaults.colors(checkedColor = g.accent))
                    Text("同时安装电视端「保活小助手」APK（重启自恢复更强）", fontSize = 12.sp, color = g.ink)
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    GlassPill(if (snifferActive) "停止自动嗅探" else "📡 立即嗅探并自动连接", selected = !snifferActive, onClick = {
                        if (snifferActive) {
                            snifferJob?.cancel()
                            snifferActive = false
                            snifferStatus = "已手动停止端口嗅探"
                        } else {
                            startSniffer(ipText, portText.toIntOrNull() ?: 5555)
                        }
                    })
                    GlassPill("📡 发遥控 OK（帮电视点「允许」）", onClick = {
                        scope.launch { sendOneKey("OK", silentSuccess = false) }
                    })
                }

                if (keepReport.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().background(g.success.copy(alpha = 0.08f), RoundedCornerShape(12.dp)).padding(10.dp)) {
                        Text(if (keepBusy) "正在写入保活设置…\n$keepReport" else keepReport, color = g.ink, fontSize = 11.sp, lineHeight = 17.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("为什么有的电视不能「闭眼一键到底」？", color = g.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "• 若电视 ADB 本来就开着（或刚在工程模式开过）：第①步直接自动连上，真正零操作一键完成。\n" +
                        "• 若 ADB 完全关闭：菜单顺序随固件版本会变，且安卓安全机制首次连接强制要求人在电视上点「允许调试」，所以本页把能自动的全自动（搜 IP、识品牌、连发导航宏、每 2 秒嗅探端口、自动重连、自动写保活），把必须人眼看的收敛为 1～2 次确认。\n" +
                        "• 联想/索尼/飞利浦等谷歌原生 Android TV 若只有「无线调试」没有 5555 网络 ADB，首次需安卓 11+ 配对码配对（可在「连接」页用配对码或拍屏 OCR 配对一次）。",
                    color = g.secondary, fontSize = 11.sp, lineHeight = 17.sp
                )
            }
        }
        Spacer(Modifier.height(36.dp))
    }
}

private suspend fun installKeeperApkOnce(context: Context, adb: AdbManager): String = withContext(Dispatchers.IO) {
    runCatching {
        val tmp = File(context.cacheDir, "oneclick_tvkeeper.apk")
        context.assets.open("tvkeeper.apk").use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
        if (!tmp.exists() || tmp.length() < 5000) {
            tmp.delete()
            return@withContext "• 电视端保活小助手安装包缺失，已跳过（系统设置与手机守护仍生效）"
        }
        val inst = adb.installApk(tmp)
        tmp.delete()
        if (inst.isFailure) {
            return@withContext "• 电视端保活小助手安装未完成：${inst.exceptionOrNull()?.message ?: "需在电视允许未知来源安装"}（基础设置与手机守护已生效）"
        }
        adb.shell("pm grant com.crystaladb.keeper android.permission.WRITE_SECURE_SETTINGS", record = false)
        adb.shell("appops set com.crystaladb.keeper android:write_secure_settings allow 2>/dev/null; true", record = false)
        adb.shell("monkey -p com.crystaladb.keeper -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1", record = false)
        "✓ 电视端保活小助手已安装、授权并启动"
    }.getOrElse { "• 安装电视端保活小助手出现异常：${it.message}（不影响已建立的 ADB 连接）" }
}
