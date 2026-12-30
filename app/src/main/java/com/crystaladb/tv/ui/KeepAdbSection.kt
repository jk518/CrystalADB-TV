package com.crystaladb.tv.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.keep.KeepAdbService
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun KeepAdbSection(adb: AdbManager, repo: Repository, notify: (String) -> Unit) {
    val g = LocalGlassColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by adb.state.collectAsState()
    val keepEnabled by repo.keepServiceEnabled.collectAsState()
    val keepRunning by KeepAdbService.isRunning.collectAsState()
    val keepStatusLines by KeepAdbService.statusLines.collectAsState()
    var targetTick by remember { mutableStateOf(0) }

    var busyStep by remember { mutableStateOf("") }
    var resultLog by remember { mutableStateOf("尚未在本台电视上执行过保活安装。以下三步互不冲突，可同时开启。") }
    var includeWireless by remember { mutableStateOf(true) }
    var confirmInstall by remember { mutableStateOf(false) }
    var confirmReboot by remember { mutableStateOf(false) }
    var confirmUninstall by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) notify("通知权限未允许：后台守护仍尽量运行，但状态栏可能只显示任务管理入口；建议在系统设置允许通知并关闭本 App 电池优化")
        val cur = adb.state.value
        if (cur.connected) {
            repo.setKeepServiceEnabled(true, cur.host, cur.port)
            KeepAdbService.start(context)
            notify("已开启手机后台 ADB 守护（目标 ${cur.host}:${cur.port}）")
        }
    }

    fun startKeepSwitch() {
        val cur = adb.state.value
        if (!cur.connected) {
            notify("请先连接一次目标电视 ADB，守护才知道要守哪台电视")
            return
        }
        if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        else {
            repo.setKeepServiceEnabled(true, cur.host, cur.port)
            KeepAdbService.start(context)
            notify("已开启手机后台 ADB 守护（目标 ${cur.host}:${cur.port}）")
        }
    }

    if (confirmInstall) {
        AlertDialog(
            onDismissRequest = { confirmInstall = false },
            title = { Text("安装电视端保活小助手？") },
            text = { Text("将通过当前 ADB 连接给这台电视（${st.model.ifBlank { st.host }}）安装内置的「电视ADB保活助手」（独立离线小工具，中文名称、写入持久设置并实测 TCP 端口监听状态），自动授予系统安全设置写入权限并启动一次。它会在电视开机、解锁和周期闹钟触发时把 ADB 开关写回。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmInstall = false
                    scope.launch {
                        busyStep = "安装与授权中"
                        resultLog = "正在安装内置电视保活助手…"
                        val tmp = withContext(Dispatchers.IO) {
                            runCatching {
                                File(context.cacheDir, "tvkeeper.apk").apply { outputStream().use { out -> context.assets.open("tvkeeper.apk").use { it.copyTo(out) } } }
                            }.getOrNull()
                        }
                        if (tmp == null || !tmp.exists() || tmp.length() < 5000) {
                            busyStep = ""; resultLog = "内置助手文件缺失（tvkeeper.apk 未打包），请改用下方手动命令或稍后重下完整安装包。"; return@launch
                        }
                        val inst = adb.installApk(tmp)
                        tmp.delete()
                        if (inst.isFailure) {
                            busyStep = ""; resultLog = "电视端安装失败：${inst.exceptionOrNull()?.message}\n请检查电视存储空间或是否限制了未知来源安装。"; return@launch
                        }
                        val g1 = adb.shell("pm grant com.crystaladb.keeper android.permission.WRITE_SECURE_SETTINGS", record = false)
                        adb.shell("appops set com.crystaladb.keeper android:write_secure_settings allow 2>/dev/null; true", record = false)
                        val launch = adb.shell("monkey -p com.crystaladb.keeper -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1", record = false)
                        delay(1800)
                        val check = adb.shell("pm list packages com.crystaladb.keeper; echo adb_enabled=$(settings get global adb_enabled); echo adb_wifi_enabled=$(settings get global adb_wifi_enabled)", record = false)
                        busyStep = ""
                        val checkText = check.getOrNull()?.output.orEmpty()
                        resultLog = buildString {
                            appendLine("安装：成功")
                            appendLine("安全设置权限授予：${if (g1.getOrNull()?.exitCode == 0) "命令已执行" else (g1.exceptionOrNull()?.message ?: "请核对下方输出")}")
                            appendLine("拉起助手界面：${if (launch.isSuccess) "已发送启动指令" else "已安装（部分电视禁止后台拉起，可手动在应用列表打开一次）"}")
                            appendLine("电视回读验证：\n${checkText.ifBlank { check.exceptionOrNull()?.message ?: "无返回" }}")
                        }
                        notify("电视保活助手安装流程已结束，请查看结果回读")
                    }
                }) { Text("安装并授权", color = g.accent, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmInstall = false }) { Text("取消") } }
        )
    }

    if (confirmReboot) {
        AlertDialog(
            onDismissRequest = { confirmReboot = false },
            title = { Text("重启电视实测开机自启？") },
            text = { Text("电视会立即重启。开机后等约 1 分钟不要手动开任何菜单，回本页点「重新连接验证」看 ADB 是否自动回来——只有自动回连成功才证明这台电视永久保活真正生效。") },
            confirmButton = { TextButton(onClick = {
                confirmReboot = false
                scope.launch {
                    adb.shell("reboot", record = true)
                    notify("重启指令已发送。等电视完全进入桌面约 1 分钟后回来重连验证。")
                }
            }) { Text("立即重启", color = g.danger) } },
            dismissButton = { TextButton(onClick = { confirmReboot = false }) { Text("取消") } }
        )
    }

    if (confirmUninstall) {
        AlertDialog(
            onDismissRequest = { confirmUninstall = false },
            title = { Text("卸载电视端保活助手？") },
            text = { Text("将移除电视上的电视ADB保活小助手。注意：此前已写入系统的 ADB 开关不会自动复位，如需关闭请在电视开发者选项里手动关闭调试。") },
            confirmButton = { TextButton(onClick = {
                confirmUninstall = false
                scope.launch {
                    val r = adb.uninstall("com.crystaladb.keeper")
                    resultLog = if (r.isSuccess) "电视端保活助手已卸载。" else "卸载失败：${r.exceptionOrNull()?.message}"
                }
            }) { Text("卸载", color = g.danger) } },
            dismissButton = { TextButton(onClick = { confirmUninstall = false }) { Text("取消") } }
        )
    }

    GlassCard {
        Column(Modifier.padding(18.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("保持 ADB 永久开启", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                Box(Modifier.clip(RoundedCornerShape(50)).background(if (keepRunning) g.success.copy(alpha = 0.16f) else g.accent.copy(alpha = 0.14f))) {
                    Text(if (keepRunning) "守护真实运行中" else if (keepEnabled) "守护未在运行" else "双保险方案", color = if (keepRunning) g.success else g.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text("只靠改一次系统设置，不少电视重启后仍会关掉调试。建议「电视端开机自启助手」和「手机后台重连守护」一起开，互相当备份。", color = g.secondary, fontSize = 12.sp, lineHeight = 18.sp)

            Spacer(Modifier.height(14.dp))
            Text("① 电视端开机自启保活助手（最核心，手机关机也生效）", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text("装在电视上的轻量小工具，零第三方依赖。开机时自动写回 adb_enabled 和无线调试开关，并每分钟自检补写。无需 root。", color = g.secondary, fontSize = 11.sp, lineHeight = 17.sp)
            Spacer(Modifier.height(8.dp))
            GradientButton(if (busyStep.isNotBlank()) busyStep else "一键安装电视保活助手并自动授权", onClick = { confirmInstall = true }, enabled = busyStep.isBlank())
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassPill("重启电视实测自启", modifier = Modifier.weight(1f), onClick = { if (busyStep.isBlank()) confirmReboot = true })
                GlassPill("卸载小助手", modifier = Modifier.weight(1f), onClick = { if (busyStep.isBlank()) confirmUninstall = true })
            }

            Spacer(Modifier.height(14.dp))
            Text("② 手机端后台自动重连守护（支持多台目标、独立连接不抢前台）", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text("每 30 秒巡检一次；锁屏/后台需关闭本 App 电池优化", color = g.secondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("开启手机后台重连守护", color = g.ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(checked = keepEnabled, onCheckedChange = { on ->
                    if (on) startKeepSwitch() else {
                        repo.setKeepServiceEnabled(false)
                        context.stopService(Intent(context, KeepAdbService::class.java))
                        notify("手机后台 ADB 守护已关闭")
                    }
                }, colors = SwitchDefaults.colors(checkedThumbColor = g.card, checkedTrackColor = g.accent))
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassPill("关闭电池优化限制", onClick = {
                    runCatching {
                        val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = android.net.Uri.parse("package:${context.packageName}")
                        }
                        context.startActivity(intent)
                    }.onFailure { notify("无法直接跳转电池优化页，请到系统应用详情里手动设为「不限制」") }
                })
                GlassPill("立即拉活一次", onClick = {
                    val cur = adb.state.value
                    if (cur.connected) repo.setKeepServiceEnabled(true, cur.host, cur.port)
                    KeepAdbService.start(context)
                    targetTick++
                    notify("已尝试拉起守护服务（若系统拦截请点「关闭电池优化限制」或点通知恢复）")
                }, selected = !keepRunning && keepEnabled)
            }
            Spacer(Modifier.height(8.dp))
            val targets = remember(keepEnabled, targetTick) { repo.getKeepTargets() }
            if (targets.isNotEmpty()) {
                Text("当前守护目标（${targets.size} 台）：", color = g.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                targets.forEach { (h, p) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$h:$p", color = g.secondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            repo.removeKeepTarget(h, p)
                            targetTick++
                            notify("已移除守护目标 $h:$p")
                        }) { Text("移除", fontSize = 11.sp, color = g.danger) }
                    }
                }
            }
            if (keepStatusLines.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(keepStatusLines.take(5).joinToString("\n"), color = if (keepRunning) g.success else g.warning, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }

            Spacer(Modifier.height(8.dp))
            Text("③ 立即写入一次系统持久设置（不装小助手时用）", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
            GlassPill(if (busyStep.isBlank()) "执行立即写入设置" else "处理中…", selected = true, onClick = {
                if (busyStep.isNotBlank()) return@GlassPill
                scope.launch {
                    busyStep = "正在写入系统设置…"
                    val wifiCmd = if (includeWireless) "settings put global adb_wifi_enabled 1;" else ""
                    val r = adb.shell("settings put global adb_enabled 1; $wifiCmd (setprop service.adb.tcp.port 5555 2>/dev/null || true); sleep 1; echo adb_enabled=$(settings get global adb_enabled); echo adb_wifi_enabled=$(settings get global adb_wifi_enabled); (netstat -lnt 2>/dev/null || cat /proc/net/tcp) | grep -E '(:15B3|:1[a-fA-F0-9]{3})' | head -n 5 || true", record = true)
                    busyStep = ""
                    resultLog = r.fold(onSuccess = { "命令执行完成，电视回读：\n${it.output}\n注：SELinux 拦截 persist.adb.tcp.port 属正常现象；若上一步netstat未见监听端口，可在本机点「立即拉活一次」触发重连激活。" }, onFailure = { "写入失败：${it.message}" })
                }
            })

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("同时保持无线调试开关开启", color = g.ink, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Switch(checked = includeWireless, onCheckedChange = { includeWireless = it }, colors = SwitchDefaults.colors(checkedThumbColor = g.card, checkedTrackColor = g.accent))
            }

            Spacer(Modifier.height(10.dp))
            Text(resultLog, color = g.ink, fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp)

            Spacer(Modifier.height(10.dp))
            Text("诚实说明：手机守护只能在电视 ADB 端口仍可连上时重连，无法隔空打开已被系统彻底关闭的 adbd 端口；部分厂商深度定制固件每次重启会重置端口或拒绝普通签名权限写系统属性。请务必用「重启电视实测自启」验证你的机型实际效果。", color = g.secondary, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
    Spacer(Modifier.height(12.dp))
}
