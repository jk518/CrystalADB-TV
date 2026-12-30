package com.crystaladb.tv.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.crystaladb.tv.adb.*
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvAppsPanel(adb: AdbManager, repo: Repository, onOpenAppStore: () -> Unit, notify: (String) -> Unit) {
    val ctx = LocalContext.current
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val runner = remember { AppProbeRunner(ctx, repo) }

    var allApps by remember { mutableStateOf<List<TvAppInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadedOnce by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var filterTab by remember { mutableStateOf(0) } // 0全部 1第三方 2系统 3疑似广告 4我的停用记录
    var includeSystem by remember { mutableStateOf(true) }
    var checked by remember { mutableStateOf(setOf<String>()) }
    val icons = remember { mutableStateMapOf<String, Bitmap?>() }
    val iconInFlight = remember { mutableSetOf<String>() }
    var busyText by remember { mutableStateOf<String?>(null) }

    // Debloat restore tracking
    var disabledPkgs by remember { mutableStateOf(repo.getDisabledPkgs()) }
    var confirmDisable by remember { mutableStateOf<List<TvAppInfo>?>(null) }
    var confirmClear by remember { mutableStateOf<TvAppInfo?>(null) }
    var confirmUninstall by remember { mutableStateOf<TvAppInfo?>(null) }

    fun refreshApps() {
        if (loading) return
        loading = true
        scope.launch {
            busyText = "正在读取应用列表与中文名称（首次约 3~10 秒）…"
            val list = runner.loadApps(adb, includeSystem).sortedBy { it.label.lowercase() }
            allApps = list
            loadedOnce = true
            loading = false
            busyText = null

        }
    }

    val adbSt by adb.state.collectAsState()
    LaunchedEffect(adbSt.connected, includeSystem) {
        if (adbSt.connected) refreshApps()
    }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            var ok = 0
            val fails = mutableListOf<String>()
            uris.forEachIndexed { idx, uri ->
                busyText = "正在批量安装 ${idx + 1}/${uris.size} …"
                try {
                    val tmp = File(ctx.cacheDir, "install_batch_${idx}_${System.currentTimeMillis()}.apk")
                    withContext(Dispatchers.IO) {
                        ctx.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    }
                    val res = adb.installApk(tmp)
                    if (res.isSuccess && res.getOrThrow().contains("Success", true)) ok++ else fails.add(tmp.name)
                    tmp.delete()
                } catch (e: Throwable) {
                    fails.add(e.message ?: "未知错误")
                }
            }
            busyText = null
            notify("批量安装完成：成功 $ok 个，失败 ${fails.size} 个")
            refreshApps()
        }
    }

    val visibleApps = remember(allApps, query, filterTab, disabledPkgs) {
        val q = query.trim().lowercase()
        allApps.filter { app ->
            val matchesQuery = q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q)
            val advice = TvDebloater.adviceFor(app.packageName, app.label, app.system)
            val matchesTab = when (filterTab) {
                1 -> !app.system
                2 -> app.system
                3 -> advice.level == DebloatLevel.SAFE_AD
                4 -> app.packageName in disabledPkgs || !app.enabled
                else -> true
            }
            matchesQuery && matchesTab
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GradientButton("🛍 打开电视应用仓库：从 GitHub 原仓一键装新 App →", onClick = onOpenAppStore, modifier = Modifier.fillMaxWidth())
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("电视应用管理 · 中文名与安全去广告", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { refreshApps() }, enabled = !loading) { Text("刷新") }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索中文名称或包名…", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                listOf("全部" to allApps.size, "第三方" to allApps.count { !it.system }, "系统" to allApps.count { it.system }, "疑似广告" to allApps.count { TvDebloater.adviceFor(it.packageName, it.label, it.system).level == DebloatLevel.SAFE_AD }, "已停用记录" to disabledPkgs.size).forEachIndexed { idx, (label, count) ->
                    FilterChip(
                        selected = filterTab == idx,
                        onClick = { filterTab = idx },
                        label = { Text("$label($count)", fontSize = 11.sp) },
                        modifier = Modifier.padding(end = 6.dp)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (allApps.firstOrNull()?.fromProbe == true) "已启用 AppProbe 读取真实中文名称与图标（不显示于桌面，随用随删）" else "部分电视限制了探针运行，已回退显示包名；可直接点击提取 APK 或搜索英文名操作。",
                fontSize = 11.sp, color = g.secondary
            )
            if (busyText != null) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(busyText ?: "", fontSize = 11.sp, color = g.secondary)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }, enabled = busyText == null, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp)); Text("批量装 APK", fontSize = 12.sp)
                }
                Button(
                    onClick = {
                        confirmDisable = allApps.filter { it.packageName in checked }
                    },
                    enabled = checked.isNotEmpty() && busyText == null,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = g.danger)
                ) { Text("停用勾选(${checked.size})", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(4.dp))
            Text("安全说明：停用采用 pm disable-user，不删除系统分区文件，随时可在「已停用记录」中恢复；桌面/设置/输入法/ADB 组件自动保护不可勾选。", fontSize = 11.sp, color = g.warning)
        }

        // Quick restore card when we have disabled packages
        if (disabledPkgs.isNotEmpty()) {
            GlassCard(contentPadding = PaddingValues(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("本助手停用的应用（${disabledPkgs.size}）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(disabledPkgs.joinToString("、") { pkg -> allApps.firstOrNull { it.packageName == pkg }?.label ?: pkg }.take(120), fontSize = 11.sp, color = g.secondary, maxLines = 3)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            busyText = "正在恢复全部已停用应用…"
                            val prevDisabled = disabledPkgs.toList()
                            val r = adb.shell(TvDebloater.enableCommand(prevDisabled) ?: "true", timeoutMs = 60_000)
                            val per = if (r.isSuccess) TvDebloater.parseCommandResults(r.getOrNull()?.output ?: "") else emptyMap()
                            val okPkgs = prevDisabled.filter { per[it] == 0 }
                            if (okPkgs.isNotEmpty()) repo.markDisabled(okPkgs.toSet(), false)
                            disabledPkgs = repo.getDisabledPkgs()
                            busyText = null
                            notify(if (okPkgs.size == prevDisabled.size) "已全部恢复启用（${okPkgs.size} 个）" else "恢复 ${okPkgs.size} 个，失败 ${prevDisabled.size - okPkgs.size} 个")
                            refreshApps()
                        }
                    }) { Text("全部恢复", fontSize = 12.sp) }
                }
            }
        }

        GlassCard(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)) {
            if (loading && !loadedOnce) {
                Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (visibleApps.isEmpty()) {
                Text("当前筛选条件下暂无应用", color = g.secondary, fontSize = 13.sp, modifier = Modifier.padding(20.dp))
            } else {
                // Render a bounded non-lazy list inside verticalScroll container or LazyColumn with fixed height
                LazyColumn(modifier = Modifier.fillMaxWidth().height(520.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(visibleApps, key = { it.packageName }) { app ->
                        val advice = TvDebloater.adviceFor(app.packageName, app.label, app.system)
                        val protectedComp = advice.level == DebloatLevel.PROTECTED
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                            color = if (app.packageName in checked) g.accent.copy(alpha = 0.10f) else Color.Transparent
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                            LaunchedEffect(app.packageName) {
                                if (!icons.containsKey(app.packageName)) {
                                    icons[app.packageName] = withContext(Dispatchers.IO) {
                                        runCatching { runner.loadIcon(adb, app.packageName) }.getOrNull()
                                    }
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = app.packageName in checked,
                                    onCheckedChange = { on ->
                                        checked = if (on) checked + app.packageName else checked - app.packageName
                                    },
                                    enabled = !protectedComp
                                )
                                val bmp = icons[app.packageName]
                                if (bmp != null) {
                                    Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.size(38.dp))
                                } else {
                                    Box(Modifier.size(38.dp).background(g.accent.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                                        Text(app.label.firstOrNull()?.toString() ?: "A", fontSize = 15.sp, color = g.accent, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, fontSize = 10.sp, color = g.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (filterTab == 3 || app.packageName in checked || !app.enabled) {
                                        Text(
                                            if (!app.enabled || app.packageName in disabledPkgs) "状态：已停用/不可用" else advice.reason,
                                            fontSize = 10.sp,
                                            color = if (!app.enabled || app.packageName in disabledPkgs) g.warning else g.secondary,
                                            maxLines = 2
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        val r = adb.shell("monkey -p ${AdbManager.shellQuote(app.packageName)} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${AdbManager.shellQuote(app.packageName)}", timeoutMs = 10_000)
                                        notify(if (r.isSuccess) "已尝试启动：${app.label}" else "启动失败：${r.exceptionOrNull()?.message}")
                                    }
                                }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Outlined.PlayArrow, contentDescription = "启动", tint = g.accent, modifier = Modifier.size(20.dp))
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        busyText = "正在提取 ${app.label} 的安装包…"
                                        val paths = runner.apkPaths(adb, app.packageName)
                                        val saved = mutableListOf<File>()
                                        paths.forEachIndexed { i, p ->
                                            val name = if (paths.size == 1) "${app.packageName}.apk" else "${app.packageName}_split$i.apk"
                                            val out = File(File(ctx.filesDir, "apk_backups").apply { mkdirs() }, name)
                                            val pr = adb.pull(p, out)
                                            if (pr.isSuccess) saved.add(out)
                                        }
                                        busyText = null
                                        if (saved.isNotEmpty()) {
                                            runCatching {
                                                val uris = saved.map { FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", it) }
                                                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                                    type = "application/vnd.android.package-archive"
                                                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                ctx.startActivity(Intent.createChooser(intent, "分享/导出已提取 APK").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                            }.onFailure { notify("APK 已提取保存（${saved.size} 个文件）") }
                                        } else notify("提取失败：该应用可能含受保护资源")
                                    }
                                }, modifier = Modifier.size(34.dp)) {
                                    Icon(Icons.Outlined.Share, contentDescription = "提取APK", tint = g.accent, modifier = Modifier.size(20.dp))
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth().padding(start = 52.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    scope.launch {
                                        adb.shell("am force-stop ${AdbManager.shellQuote(app.packageName)}", record = false)
                                        notify("已停止：${app.label}")
                                    }
                                }, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(28.dp)) { Text("强停", fontSize = 11.sp) }
                                TextButton(onClick = { confirmClear = app }, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(28.dp)) { Text("清数据", fontSize = 11.sp, color = g.warning) }
                                TextButton(onClick = { confirmUninstall = app }, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(28.dp)) { Text("卸载", fontSize = 11.sp, color = g.danger) }
                                if (app.packageName in disabledPkgs || !app.enabled) {
                                    TextButton(onClick = {
                                        scope.launch {
                                            val rr = adb.shell(TvDebloater.enableCommand(listOf(app.packageName)) ?: "true", timeoutMs = 20_000)
                                            if (rr.isSuccess && TvDebloater.parseCommandResults(rr.getOrNull()?.output ?: "")[app.packageName] == 0) {
                                                repo.markDisabled(setOf(app.packageName), false)
                                                disabledPkgs = repo.getDisabledPkgs()
                                                notify("已恢复：${app.label}")
                                                refreshApps()
                                            } else notify("恢复失败：${rr.exceptionOrNull()?.message}")
                                        }
                                    }, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(28.dp)) { Text("恢复", fontSize = 11.sp, color = g.accent) }
                                }
                            }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDisable != null) {
        val targets = confirmDisable.orEmpty()
        AlertDialog(
            onDismissRequest = { confirmDisable = null },
            title = { Text("确认停用 ${targets.size} 个应用？") },
            text = { Text(targets.joinToString("\n") { "• ${it.label}（${it.packageName}）" }.take(1500) + "\n\n仅停用用户配置，不删除系统文件，可在「已停用记录」一键恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    val list = targets
                    confirmDisable = null
                    scope.launch {
                        busyText = "正在停用 ${list.size} 个应用…"
                        val pkgs = list.map { it.packageName }.filter { p -> TvDebloater.adviceFor(p, p, true).level != DebloatLevel.PROTECTED }
                        val res = adb.shell(TvDebloater.disableCommand(pkgs) ?: "true", timeoutMs = 90_000)
                        val per = if (res.isSuccess) TvDebloater.parseCommandResults(res.getOrNull()?.output ?: "") else emptyMap()
                        val okPkgs = pkgs.filter { per[it] == 0 }
                        if (okPkgs.isNotEmpty()) repo.markDisabled(okPkgs.toSet(), true)
                        disabledPkgs = repo.getDisabledPkgs()
                        checked = checked - okPkgs.toSet()
                        busyText = null
                        val failCnt = pkgs.size - okPkgs.size
                        notify(if (failCnt == 0) "已停用 ${okPkgs.size} 个应用，可在卡片上方恢复" else "成功停用 ${okPkgs.size} 个，失败 $failCnt 个（失败项未计入停用记录）")
                        refreshApps()
                    }
                }) { Text("确认停用", color = g.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDisable = null }) { Text("取消") } }
        )
    }

    if (confirmClear != null) {
        val app = confirmClear!!
        AlertDialog(
            onDismissRequest = { confirmClear = null },
            title = { Text("清除应用数据？") },
            text = { Text("${app.label}\n清除后其登录状态、缓存和配置将被重置。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = null
                    scope.launch {
                        val r = adb.shell("pm clear ${AdbManager.shellQuote(app.packageName)}", timeoutMs = 20_000)
                        notify(if (r.getOrNull()?.output?.contains("Success") == true) "已清除 ${app.label} 数据" else "清除失败")
                    }
                }) { Text("确认清除", color = g.warning) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = null }) { Text("取消") } }
        )
    }

    if (confirmUninstall != null) {
        val app = confirmUninstall!!
        AlertDialog(
            onDismissRequest = { confirmUninstall = null },
            title = { Text("卸载第三方应用？") },
            text = { Text("${app.label}\n系统预装应用仅卸载当前用户更新（pm uninstall -k --user 0），可通过恢复按钮重新安装回系统版本。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUninstall = null
                    scope.launch {
                        val un = adb.uninstall(app.packageName, userOnly = app.system)
                        if (un.isFailure) {
                            val r = adb.shell("pm uninstall -k --user 0 ${AdbManager.shellQuote(app.packageName)}", timeoutMs = 30_000)
                            notify("处理结果：${r.getOrNull()?.output?.trim()?.take(120) ?: "完成"}")
                        } else notify("已卸载：${app.label}（${un.getOrNull()?.trim()?.take(60) ?: ""}）")
                        refreshApps()
                    }
                }) { Text("确认卸载", color = g.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmUninstall = null }) { Text("取消") } }
        )
    }
}
