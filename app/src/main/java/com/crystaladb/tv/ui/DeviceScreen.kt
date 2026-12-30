package com.crystaladb.tv.ui

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.adb.AdbSafety
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceScreen(
    adb: AdbManager,
    repo: Repository,
    onGoConnect: () -> Unit,
    onOpenAppStore: () -> Unit,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by adb.state.collectAsState()
    val history by repo.commandHistory.collectAsState()
    val confirmDanger by repo.confirmDangerous.collectAsState()

    var tab by remember { mutableStateOf(0) }
    val tabNames = listOf("概览", "截图遥控", "应用·去广告", "Shell", "文件·日志", "实时投屏", "调优工具")

    var pendingDanger by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    fun guard(title: String, detail: String, block: suspend () -> Unit) {
        if (confirmDanger) pendingDanger = title to block else scope.launch { block() }
    }

    // Overview state
    var overviewText by remember { mutableStateOf("") }
    var loadingOverview by remember { mutableStateOf(false) }

    // Screenshot state
    var shot by remember { mutableStateOf<Bitmap?>(null) }
    var shotLoading by remember { mutableStateOf(false) }
    var tapInfo by remember { mutableStateOf("点击电视画面可直接模拟遥控器点按（坐标按真实分辨率换算）") }

    // Apps state
    var apps by remember { mutableStateOf<List<String>>(emptyList()) }
    var loadingApps by remember { mutableStateOf(false) }
    var appFilter by remember { mutableStateOf("") }
    var includeSystem by remember { mutableStateOf(false) }
    var keepDataOnly by remember { mutableStateOf(false) }

    // Shell state
    var shellCmd by remember { mutableStateOf("getprop ro.product.model") }
    var shellOut by remember { mutableStateOf("准备就绪。避免运行死循环命令；超时后 App 会自动重置连接。") }
    var shellBusy by remember { mutableStateOf(false) }

    // File & Log state
    var remoteDir by remember { mutableStateOf("/sdcard/Download/") }
    var pullPath by remember { mutableStateOf("/sdcard/Download/example.txt") }
    var transferBusy by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    var logLevel by remember { mutableStateOf("I") }

    suspend fun loadOverview() {
        loadingOverview = true
        val cmd = "echo '== 基础 =='; getprop ro.product.brand; getprop ro.product.model; getprop ro.product.device; getprop ro.build.version.release; getprop ro.build.version.incremental; getprop ro.build.fingerprint; echo '== 内存 =='; head -n 3 /proc/meminfo; echo '== 存储 =='; df -h /data 2>/dev/null || df /data; echo '== 电量 =='; dumpsys battery 2>/dev/null | head -n 14; echo '== 网络 =='; ip -4 addr show 2>/dev/null | grep inet || ip addr 2>/dev/null | grep inet"
        val r = adb.shell(cmd, timeoutMs = 25_000, record = false)
        r.fold(onSuccess = { overviewText = it.output }, onFailure = { overviewText = "读取失败：${it.message}" })
        loadingOverview = false
    }

    suspend fun refreshShot() {
        shotLoading = true
        val r = adb.screenshot()
        shotLoading = false
        r.fold(onSuccess = { shot = it }, onFailure = { notify("截图失败：${it.message}") })
    }

    suspend fun loadApps() {
        loadingApps = true
        val flag = if (includeSystem) "" else "-3"
        val r = adb.shell("pm list packages $flag | sed 's/^package://' | sort", timeoutMs = 30_000, record = false)
        apps = r.getOrNull()?.output?.lines()?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
        loadingApps = false
        notify("共读取 ${apps.size} 个应用")
    }

    // SAF launchers
    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && st.connected) {
            scope.launch {
                transferBusy = true
                val tmp = withContext(Dispatchers.IO) { copyUriToCache(context, uri, "install_${System.currentTimeMillis()}.apk") }
                if (tmp != null) adb.installApk(tmp) else notify("无法读取所选 APK")
                tmp?.delete()
                transferBusy = false
            }
        }
    }
    val pushPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && st.connected) {
            scope.launch {
                transferBusy = true
                val name = queryDisplayName(context, uri) ?: "crystal_file_${System.currentTimeMillis()}"
                val tmp = withContext(Dispatchers.IO) { copyUriToCache(context, uri, name) }
                if (tmp != null) {
                    val dest = remoteDir.trimEnd('/') + "/" + name
                    adb.push(tmp, dest)
                    tmp.delete()
                } else notify("读取本地文件失败")
                transferBusy = false
            }
        }
    }
    var pullTargetPath by remember { mutableStateOf("") }
    val savePullLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        if (uri != null && pullTargetPath.isNotBlank()) {
            scope.launch {
                transferBusy = true
                val tmp = File(context.cacheDir, "pull_${System.currentTimeMillis()}.bin")
                val r = adb.pull(pullTargetPath, tmp)
                if (r.isSuccess) {
                    withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } } } }
                        .onSuccess { notify("文件已保存") }.onFailure { notify("写出失败：${it.message}") }
                } else notify("拉取失败：${r.exceptionOrNull()?.message}")
                tmp.delete()
                transferBusy = false
            }
        }
    }
    val saveShotLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri: Uri? ->
        val bmp = shot
        if (uri != null && bmp != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                    .fold(onSuccess = { launch(Dispatchers.Main) { notify("截图已保存") } }, onFailure = { launch(Dispatchers.Main) { notify("保存失败：${it.message}") } })
            }
        }
    }

    if (pendingDanger != null) {
        val pair = pendingDanger!!
        AlertDialog(
            onDismissRequest = { pendingDanger = null },
            title = { Text("确认执行：${pair.first}？") },
            text = { Text("此操作可能修改或清除电视上的数据/状态。请确认目标是当前连接的 ${st.model.ifBlank { st.host }}。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDanger = null
                    scope.launch { pair.second() }
                }) { Text("确认执行", color = g.danger, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { pendingDanger = null }) { Text("取消") } }
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("设备工具箱", color = g.ink, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold)
                Text(if (st.connected) "${st.brand} ${st.model} · ${st.host}:${st.port}" else "未连接 ADB 设备", color = if (st.connected) g.success else g.secondary, fontSize = 12.sp)
            }
            if (st.connected) GlassPill("断开", onClick = {
                scope.launch {
                    adb.disconnect()
                    if (repo.keepServiceEnabled.value) notify("已断开前台连接。注意：手机后台 ADB 守护仍在运行，30 秒内可能自动重连电视（如不需自动重连可在概览关闭守护开关）。")
                }
            })
        }
        Spacer(Modifier.height(10.dp))

        if (!st.connected) {
            GlassCard {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("先连接一台开启 ADB 的电视", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("还没有开启 ADB？回到「开启」页按红外配方一步步打开。", color = g.secondary, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    GradientButton("前往连接 ADB", onClick = onGoConnect)
                }
            }
            Spacer(Modifier.height(24.dp))
            return@Column
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tabNames.indices.toList()) { i -> GlassPill(tabNames[i], selected = tab == i, onClick = { tab = i }) }
        }
        Spacer(Modifier.height(12.dp))

        if (tab == 0) KeepAdbSection(adb, repo, notify)

        when (tab) {
            0 -> {
                GlassCard {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("系统与硬件概览", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            GlassPill(if (loadingOverview) "读取中" else "刷新", onClick = { if (!loadingOverview) scope.launch { loadOverview() } })
                        }
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer { Text(if (overviewText.isBlank()) "点「刷新」读取详细配置（也可先看上方连接信息）" else overviewText, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = g.ink, lineHeight = 17.sp) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                GlassCard {
                    Column(Modifier.padding(16.dp)) {
                        Text("常用控制", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            mapOf("HOME 主页" to "3", "返回" to "4", "方向↑" to "19", "方向↓" to "20", "方向←" to "21", "方向→" to "22", "确认" to "23", "音量+" to "24", "音量-" to "25", "菜单" to "82").forEach { (label, code) ->
                                GlassPill(label, onClick = { scope.launch { adb.shell("input keyevent $code", record = false) } })
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            GlassPill("重启电视", onClick = { guard("重启电视", "电视将立即重启", { adb.shell("reboot") }) })
                            GlassPill("恢复默认开机动画", onClick = { guard("恢复系统动画设置", "重置窗口/过渡动画缩放为系统默认", { adb.shell("settings put global window_animation_scale 1.0; settings put global transition_animation_scale 1.0", record = true) }) })
                            GlassPill("关闭动画（加速）", onClick = { scope.launch { adb.shell("settings put global window_animation_scale 0.0; settings put global transition_animation_scale 0.0") } })
                        }
                    }
                }
            }

            1 -> {
                GlassCard {
                    Column(Modifier.padding(14.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GradientButton(if (shotLoading) "截图中…" else "刷新截图", onClick = { if (!shotLoading) scope.launch { refreshShot() } })
                            GlassPill("保存截图", onClick = { saveShotLauncher.launch("TV_${System.currentTimeMillis()}.png") })
                        }
                        Spacer(Modifier.height(10.dp))
                        val bmp = shot
                        if (bmp == null) {
                            Box(Modifier.fillMaxWidth().height(200.dp).background(g.cardStrong, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                                Text("点「刷新截图」获取电视当前画面（非实时投屏）", color = g.secondary, fontSize = 12.sp)
                            }
                        } else {
                            Image(
                                bitmap = bmp.asImageBitmap(), contentDescription = "电视截图",
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height.toFloat()).clip(RoundedCornerShape(14.dp))
                                    .pointerInput(bmp) {
                                        detectTapGestures { offset ->
                                            val x = (offset.x / size.width * bmp.width).toInt()
                                            val y = (offset.y / size.height * bmp.height).toInt()
                                            tapInfo = "已发送点按 ($x, $y)"
                                            scope.launch {
                                                adb.shell("input tap $x $y", record = false)
                                                delay(600)
                                            }
                                        }
                                    }
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(tapInfo, color = g.secondary, fontSize = 11.sp)
                    }
                }
            }

            2 -> {
                TvAppsPanel(adb, repo, onOpenAppStore, notify)
            }

            3 -> {
                GlassCard {
                    Column(Modifier.padding(16.dp)) {
                        Text("交互式 Shell", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text("每条命令独立通过内置 ADB 协议执行，支持管道与多命令分号拼接", color = g.secondary, fontSize = 11.sp)
                        Spacer(Modifier.height(8.dp))
                        LabeledInput("Shell 命令", shellCmd, { shellCmd = it })
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("wm size", "wm density", "getprop", "dumpsys window displays", "ps -A", "df -h", "dumpsys meminfo | head -n 25", "cmd package list packages -3").forEach { q ->
                                GlassPill(q.take(16), onClick = { shellCmd = q })
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GradientButton(if (shellBusy) "执行中…" else "执行", onClick = {
                                val c = shellCmd.trim()
                                if (c.isEmpty() || shellBusy) return@GradientButton
                                val run: suspend () -> Unit = {
                                    shellBusy = true
                                    val r = adb.shell(c)
                                    shellOut = r.fold(onSuccess = { "[exit ${it.exitCode}] (${it.durationMs}ms)\n${it.output}" }, onFailure = { "[执行异常] ${it.message}" })
                                    shellBusy = false
                                }
                                if (AdbSafety.isDangerousShell(c)) guard(c.take(40), "命令包含高危操作", run) else scope.launch { run() }
                            }, enabled = !shellBusy)
                            GlassPill("清屏", onClick = { shellOut = "" })
                        }
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Box(Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 430.dp).background(Color(0xEE0E172A), RoundedCornerShape(14.dp)).verticalScroll(rememberScrollState()).padding(12.dp)) {
                                Text(shellOut, color = Color(0xFFD7F7EA), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            }
                        }
                    }
                }
                if (history.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    GlassCard {
                        Column(Modifier.padding(14.dp)) {
                            Text("最近命令（点击填入）", color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            history.take(8).forEach { h ->
                                Text(h.command, color = g.accent, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.fillMaxWidth().clickable { shellCmd = h.command }.padding(vertical = 6.dp), maxLines = 1)
                            }
                        }
                    }
                }
            }

            4 -> {
                GlassCard {
                    Column(Modifier.padding(16.dp)) {
                        Text("文件推拉", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        if (transferBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                        Spacer(Modifier.height(8.dp))
                        LabeledInput("推送到电视目录", remoteDir, { remoteDir = it }, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GradientButton("从手机选择文件推送", onClick = { pushPicker.launch("*/*") })
                            GradientButton("选择 APK 直接安装", onClick = { apkPicker.launch("application/vnd.android.package-archive") })
                        }
                        Spacer(Modifier.height(10.dp))
                        LabeledInput("从电视拉取文件完整路径", pullPath, { pullPath = it }, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        GlassPill("拉取并保存到手机", onClick = {
                            pullTargetPath = pullPath.trim()
                            savePullLauncher.launch(pullPath.trim().substringAfterLast('/').ifBlank { "pulled_file" })
                        })
                        Text("提示：部分目录受 Android 权限限制，优先使用 /sdcard/Download/。", color = g.secondary, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                GlassCard {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("系统日志 Logcat", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            GradientButton("抓取最近日志", onClick = {
                                scope.launch {
                                    val r = adb.shell("logcat -d -t 600 -v threadtime *:$logLevel", timeoutMs = 25_000, record = false)
                                    logText = r.fold(onSuccess = { it.output }, onFailure = { "读取失败：${it.message}" })
                                }
                            })
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("V", "D", "I", "W", "E").forEach { lv -> GlassPill(lv, selected = logLevel == lv, onClick = { logLevel = lv }) }
                        }
                        Spacer(Modifier.height(8.dp))
                        SelectionContainer {
                            Box(Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp).background(Color(0xEE0E172A), RoundedCornerShape(14.dp)).verticalScroll(rememberScrollState()).padding(10.dp)) {
                                Text(logText.ifBlank { "选择级别后点「抓取最近日志」（仅缓冲区内最近 600 行）" }, color = Color(0xFFD7F7EA), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                            }
                        }
                    }
                }
            }
            5 -> ScrcpyPanel(adb, notify)
            6 -> TuningPanel(adb, repo, notify)
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun copyUriToCache(context: android.content.Context, uri: Uri, name: String): File? = runCatching {
    val safe = name.replace("/", "_").replace("..", "_")
    val file = File(context.cacheDir, safe)
    context.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } } ?: return null
    file
}.getOrNull()

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
    }
}.getOrNull()
