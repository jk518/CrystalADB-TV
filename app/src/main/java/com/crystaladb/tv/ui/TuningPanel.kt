package com.crystaladb.tv.ui

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.adb.DebloatLevel
import com.crystaladb.tv.adb.TvDebloater
import com.crystaladb.tv.adb.WolHelper
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TuningPanel(adb: AdbManager, repo: Repository, notify: (String) -> Unit) {
    val ctx = LocalContext.current
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()

    var aliasText by remember { mutableStateOf("") }
    var dpiText by remember { mutableStateOf("240") }
    var currentInfo by remember { mutableStateOf("点击「读取当前参数」查看 DPI/分辨率/动画/私人DNS") }
    var otaCandidates by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedOta by remember { mutableStateOf(setOf<String>()) }

    var recSeconds by remember { mutableStateOf("10") }
    var recording by remember { mutableStateOf(false) }

    var macInput by remember { mutableStateOf("") }

    var logKeyword by remember { mutableStateOf("") }
    var logFilterTag by remember { mutableStateOf("") }
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var logAutoRefresh by remember { mutableStateOf(false) }

    val adbSt by adb.state.collectAsState()
    LaunchedEffect(adbSt.host, adbSt.port) {
        aliasText = repo.savedDevices.value.firstOrNull { it.host == adbSt.host && it.port == adbSt.port }?.alias ?: ""
    }

    suspend fun fetchLogs() {
        val r = adb.shell("logcat -d -t 500 -v time", timeoutMs = 15_000, record = false)
        val raw = r.getOrNull()?.output?.lines().orEmpty()
        logLines = raw.filter { line ->
            (logKeyword.isBlank() || line.contains(logKeyword, true)) &&
                (logFilterTag.isBlank() || line.contains(logFilterTag, true))
        }.takeLast(300)
    }

    LaunchedEffect(logAutoRefresh, logKeyword, logFilterTag) {
        while (logAutoRefresh) {
            fetchLogs()
            delay(2_500)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Device alias + summary
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("本机别名与当前参数", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = aliasText, onValueChange = { aliasText = it },
                    label = { Text("给这台电视起个名字（如：客厅小米电视）", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f), singleLine = true
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val s = adb.state.value
                    repo.updateDeviceAlias(s.host, s.port, aliasText)
                    notify(if (aliasText.isBlank()) "已清除别名" else "已保存别名：$aliasText")
                }) { Text("保存") }
            }
            Spacer(Modifier.height(8.dp))
            Row {
                OutlinedButton(onClick = {
                    scope.launch {
                        val w = adb.shell("wm size", record = false).getOrNull()?.output?.trim()
                        val d = adb.shell("wm density", record = false).getOrNull()?.output?.trim()
                        val a = adb.shell("settings get global window_animation_scale; settings get global transition_animation_scale; settings get global animator_duration_scale", record = false).getOrNull()?.output?.lines()?.filter { it.isNotBlank() }?.joinToString("/") { it.trim() }
                        val dns = adb.shell("settings get global private_dns_mode; settings get global private_dns_specifier", record = false).getOrNull()?.output?.lines()?.filter { it.isNotBlank() }?.joinToString(" / ") { it.trim() }
                        currentInfo = "分辨率：$w\nDPI：$d\n动画比例(窗口/过渡/时长)：$a\n私人 DNS：$dns"
                    }
                }) { Text("读取当前参数", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Text(currentInfo, fontSize = 12.sp, color = g.secondary)
        }

        // Animation speed tuning
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("界面流畅度加速（安卓动画缩放）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("低配电视关闭或减半动画后，桌面切换与应用启动观感明显变快。", fontSize = 11.sp, color = g.secondary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("关闭动画(极速)" to 0.0, "0.5x 加速" to 0.5, "恢复默认 1x" to 1.0).forEach { (label, scale) ->
                    OutlinedButton(onClick = {
                        scope.launch {
                            val cmd = "settings put global window_animation_scale $scale; settings put global transition_animation_scale $scale; settings put global animator_duration_scale $scale"
                            val r = adb.shell(cmd, timeoutMs = 10_000)
                            notify(if (r.isSuccess && r.getOrNull()?.exitCode == 0) "已设置动画缩放为 $scale" else "设置失败")
                        }
                    }, modifier = Modifier.weight(1f)) { Text(label, fontSize = 11.sp) }
                }
            }
        }

        // DPI tuning
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("屏幕 DPI 微调（图标/文字大小）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("数值越小图标越小、同屏显示越多；设错可点「恢复默认」。", fontSize = 11.sp, color = g.secondary)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(160, 200, 213, 240, 280).forEach { d ->
                    FilterChip(selected = dpiText == d.toString(), onClick = { dpiText = d.toString() }, label = { Text("$d", fontSize = 11.sp) })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = dpiText, onValueChange = { dpiText = it.filter { c -> c.isDigit() }.take(3) }, modifier = Modifier.weight(1f), label = { Text("自定义 DPI") }, singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    val d = dpiText.toIntOrNull() ?: return@Button
                    if (d !in 72..640) { notify("DPI 建议在 72~640 之间"); return@Button }
                    scope.launch {
                        val r = adb.shell("wm density $d", timeoutMs = 10_000)
                        notify(if (r.isSuccess && r.getOrNull()?.exitCode == 0) "DPI 已设为 $d（若界面异常请点击恢复默认）" else "设置失败")
                    }
                }) { Text("应用") }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(onClick = {
                    scope.launch { adb.shell("wm density reset", timeoutMs = 10_000); notify("已恢复默认 DPI") }
                }) { Text("恢复") }
            }
        }

        // Private DNS tuning
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("DNS 加速（私人 DNS）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("减少运营商劫持与域名解析卡顿；部分旧版电视固件不支持私人 DNS，设置前会检测版本。", fontSize = 11.sp, color = g.secondary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val ver = adb.shell("getprop ro.build.version.sdk", record = false).getOrNull()?.output?.trim()?.toIntOrNull() ?: 0
                        if (ver < 26) { notify("私人 DNS 需 Android 8.0+，本电视 SDK=$ver"); return@launch }
                        val r = adb.shell("settings put global private_dns_mode hostname; settings put global private_dns_specifier dns.alidns.com", timeoutMs = 10_000)
                        notify(if (r.isSuccess && r.getOrNull()?.exitCode == 0) "私人 DNS 已设为阿里 DoT（dns.alidns.com）" else "设置失败")
                    }
                }, modifier = Modifier.weight(1f)) { Text("阿里 DNS", fontSize = 12.sp) }
                OutlinedButton(onClick = {
                    scope.launch {
                        val ver = adb.shell("getprop ro.build.version.sdk", record = false).getOrNull()?.output?.trim()?.toIntOrNull() ?: 0
                        if (ver < 26) { notify("私人 DNS 需 Android 8.0+，本电视 SDK=$ver"); return@launch }
                        val r = adb.shell("settings put global private_dns_mode hostname; settings put global private_dns_specifier dot.pub", timeoutMs = 10_000)
                        notify(if (r.isSuccess && r.getOrNull()?.exitCode == 0) "私人 DNS 已设为腾讯 DoT（dot.pub）" else "设置失败")
                    }
                }, modifier = Modifier.weight(1f)) { Text("腾讯 DNS", fontSize = 12.sp) }
                OutlinedButton(onClick = {
                    scope.launch { adb.shell("settings put global private_dns_mode off; settings delete global private_dns_specifier", timeoutMs = 10_000); notify("已关闭私人 DNS") }
                }, modifier = Modifier.weight(1f)) { Text("关闭", fontSize = 12.sp) }
            }
        }

        // OTA update management
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("系统 OTA 自动升级管理", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("关闭系统自动检查升级，避免后台下载占用带宽和自动升级改变老电视体验。", fontSize = 11.sp, color = g.secondary)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val r = adb.shell("settings put global ota_disable_automatic_update 1; settings put secure user_auto_update_enabled 0", timeoutMs = 10_000)
                        notify(if (r.isSuccess && r.getOrNull()?.exitCode == 0) "已写入关闭 OTA 自动更新开关" else "写入失败")
                    }
                }, modifier = Modifier.weight(1f)) { Text("关闭自动升级", fontSize = 12.sp) }
                OutlinedButton(onClick = {
                    scope.launch {
                        busyOtaScan(adb) { pkgs -> otaCandidates = pkgs; selectedOta = pkgs.toSet() }
                    }
                }, modifier = Modifier.weight(1f)) { Text("扫描 OTA 组件", fontSize = 12.sp) }
            }
            if (otaCandidates.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                otaCandidates.forEach { pkg ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = pkg in selectedOta, onCheckedChange = { on -> selectedOta = if (on) selectedOta + pkg else selectedOta - pkg })
                        Text(pkg, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            val pkgs = selectedOta.toList()
                            if (pkgs.isEmpty()) { notify("请先勾选要停用的 OTA 组件"); return@launch }
                        val r = adb.shell(TvDebloater.disableCommand(pkgs) ?: "true", timeoutMs = 30_000)
                            if (r.isSuccess && r.getOrNull()?.exitCode == 0) { repo.markDisabled(pkgs.toSet(), true); notify("已停用勾选的 OTA 组件（已记入应用面板停用记录）") } else notify("停用失败：" + (r.exceptionOrNull()?.message ?: "未知"))
                        }
                    }, modifier = Modifier.weight(1f)) { Text("停用勾选组件", fontSize = 12.sp) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val pkgs = otaCandidates
                            val r = adb.shell(TvDebloater.enableCommand(pkgs) ?: "true", timeoutMs = 30_000)
                            if (r.isSuccess && r.getOrNull()?.exitCode == 0) { repo.markDisabled(pkgs.toSet(), false); notify("已恢复 OTA 组件") } else notify("恢复失败：" + (r.exceptionOrNull()?.message ?: "未知"))
                        }
                    }, modifier = Modifier.weight(1f)) { Text("恢复组件", fontSize = 12.sp) }
                }
            }
        }

        // Screen recording pulled to phone
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("电视屏幕录制（拉回手机保存/分享）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("直接调用电视系统 screenrecord 录制，结束后自动传回手机并清理电视临时文件。", fontSize = 11.sp, color = g.secondary)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = recSeconds, onValueChange = { recSeconds = it.filter { c -> c.isDigit() }.take(3) }, label = { Text("秒数(5~180)") }, modifier = Modifier.weight(1f), singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(enabled = !recording, onClick = {
                    val secs = (recSeconds.toIntOrNull() ?: 10).coerceIn(5, 180)
                    recording = true
                    scope.launch {
                        val remote = "/sdcard/crystal_rec_${System.currentTimeMillis()}.mp4"
                        notify("开始录制 ${secs} 秒，录制期间请勿断开…")
                        val r = adb.shell("screenrecord --time-limit $secs $remote", timeoutMs = (secs + 25) * 1000L)
                        if (r.isFailure || r.getOrNull()?.exitCode != 0) {
                            recording = false
                            notify("录制启动失败：${r.exceptionOrNull()?.message}")
                            return@launch
                        }
                        val out = File(File(ctx.filesDir, "recordings").apply { mkdirs() }, "电视录屏_${System.currentTimeMillis()}.mp4")
                        val pr = withContext(Dispatchers.IO) { adb.pull(remote, out) }
                        adb.shell("rm -f $remote", record = false)
                        recording = false
                        if (pr.isSuccess && out.exists() && out.length() > 0) {
                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", out)
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "video/mp4"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(Intent.createChooser(send, "保存/分享电视录屏").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } else notify("录屏拉回失败（部分电视未内置 screenrecord）")
                    }
                }, modifier = Modifier.width(110.dp)) { Text(if (recording) "录制中…" else "开始录制", fontSize = 12.sp) }
            }
        }

        // Wake-on-LAN
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Text("局域网网络唤醒（WoL）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("电视需提前开启「网络唤醒/通电自启/WoL」。部分电视待机后网卡断电不支持 WoL，此时用红外电源键最可靠。", fontSize = 11.sp, color = g.secondary)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = macInput, onValueChange = { macInput = it }, label = { Text("电视有线网卡 MAC 地址", fontSize = 12.sp) }, modifier = Modifier.weight(1f), singleLine = true)
                Spacer(Modifier.width(8.dp))
                Button(onClick = {
                    scope.launch {
                        WolHelper.sendMagicPacket(macInput, adb.localIpv4()).fold({ notify(it) }, { notify(it.message ?: "发送失败") })
                    }
                }) { Text("唤醒") }
            }
        }

        // Filtered logcat
        GlassCard(contentPadding = PaddingValues(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("实时过滤日志（logcat）", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Switch(checked = logAutoRefresh, onCheckedChange = { logAutoRefresh = it })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = logKeyword, onValueChange = { logKeyword = it }, label = { Text("关键字过滤", fontSize = 12.sp) }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(value = logFilterTag, onValueChange = { logFilterTag = it }, label = { Text("Tag/进程", fontSize = 12.sp) }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedButton(onClick = { scope.launch { fetchLogs() } }, modifier = Modifier.align(Alignment.CenterVertically)) { Text("刷新") }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { logLines = emptyList() }) { Text("清空显示", fontSize = 12.sp) }
                OutlinedButton(onClick = {
                    if (logLines.isEmpty()) { notify("暂无日志可导出"); return@OutlinedButton }
                    scope.launch {
                        val f = File(ctx.cacheDir, "logs").apply { mkdirs() }.let { File(it, "tv_log_${System.currentTimeMillis()}.txt") }
                        withContext(Dispatchers.IO) { f.writeText(logLines.joinToString("\n")) }
                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                        ctx.startActivity(Intent.createChooser(send, "导出日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }) { Text("导出日志", fontSize = 12.sp) }
            }
            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                Text(
                    logLines.joinToString("\n"),
                    fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = g.secondary,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)
                )
            }
        }
    }
}

private suspend fun busyOtaScan(adb: AdbManager, onResult: (List<String>) -> Unit) {
    val r = adb.shell("pm list packages | sed 's/^package://' | grep -iE '(ota|systemupdate|softwareupdate|fota|updateengine|autoupdate)' || true", timeoutMs = 15_000, record = false)
    val pkgs = r.getOrNull()?.output?.lines()?.map { it.trim() }?.filter { pkg ->
        pkg.isNotBlank() && TvDebloater.adviceFor(pkg, pkg, true).level != DebloatLevel.PROTECTED
    } ?: emptyList()
    onResult(pkgs)
}
