package com.crystaladb.tv.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ir.IrTransmitter
import com.crystaladb.tv.store.StoreLogic
import com.crystaladb.tv.store.StoreManager
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    repo: Repository,
    ir: IrTransmitter,
    adb: AdbManager,
    onBack: () -> Unit,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val dark by repo.darkTheme.collectAsState()
    val confirm by repo.confirmDangerous.collectAsState()
    val customProfiles by repo.customProfiles.collectAsState()
    val logs by repo.activityLogs.collectAsState()
    val adbSt by adb.state.collectAsState()
    var showLogs by remember { mutableStateOf(false) }
    var confirmRotate by remember { mutableStateOf(false) }

    BackHandlerIfNeeded(onBack)

    // Use context from LocalContext for clean IO
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val storeManager = remember { StoreManager(ctx) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateMsg by remember { mutableStateOf("") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)?.use { it.write(repo.exportUserDataJson().toByteArray(Charsets.UTF_8)) } } }
                .fold(onSuccess = { notify("备份文件已导出") }, onFailure = { notify("导出失败：${it.message}") })
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: throw IllegalStateException("空文件") } }
                .fold(onSuccess = { text ->
                    runCatching { repo.importUserDataJson(text) }.fold(onSuccess = { n -> notify("已导入合并 $n 项自定义数据") }, onFailure = { notify("导入失败：${it.message}") })
                }, onFailure = { notify("读取失败：${it.message}") })
        }
    }

    if (confirmRotate) {
        AlertDialog(
            onDismissRequest = { confirmRotate = false },
            title = { Text("轮换 ADB 主机密钥？") },
            text = { Text("会生成全新 RSA 密钥并断开当前连接。所有已授权过的电视都需要重新允许调试或重新配对。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRotate = false
                    scope.launch { adb.rotateIdentity().fold(onSuccess = { notify("已更换密钥，新指纹：${it.take(24)}…") }, onFailure = { notify("轮换失败：${it.message}") }) }
                }) { Text("确认轮换", color = g.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRotate = false }) { Text("取消") } }
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassPill("‹ 返回", onClick = onBack)
            Text("设置与扩展", color = g.ink, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
        }
        Spacer(Modifier.height(14.dp))

        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("外观与安全", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column { Text("暗夜流光主题", color = g.ink); Text("默认是晨光白液态玻璃", color = g.secondary, fontSize = 11.sp) }
                    Switch(checked = dark, onCheckedChange = { repo.setDarkTheme(it) })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("危险操作二次确认", color = g.ink); Text("拦截卸载、清数据、工厂菜单自动序列与高危 Shell", color = g.secondary, fontSize = 11.sp) }
                    Switch(checked = confirm, onCheckedChange = { repo.setConfirmDangerous(it) })
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("红外与自定义能力", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("本机 ConsumerIrManager：${if (ir.hasEmitter) "支持" else "不支持"} · 载波范围 ${ir.carrierRange?.first ?: "?"}–${ir.carrierRange?.last ?: "?"} Hz · 自定义码组 ${customProfiles.size} 个", color = g.secondary, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Text("• 支持导入 Flipper .ir（原始 raw 或 NEC/NECext parsed 信号）\n• 支持按 NEC 地址/命令字手造按键、保存自定义码组\n• 支持给任意品牌新建自定义开启步骤（手动或自动序列）\n• 自动序列永远不发送电源键，也不替你乱改工厂菜单参数", color = g.secondary, fontSize = 12.sp, lineHeight = 20.sp)
            }
        }

        Spacer(Modifier.height(12.dp))
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("ADB 主机身份", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(adb.hostFingerprint(), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = g.secondary, modifier = Modifier.padding(vertical = 6.dp))
                GlassPill("断开并轮换 RSA 密钥", onClick = { confirmRotate = true })
            }
        }

        Spacer(Modifier.height(12.dp))
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("关于与更新", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("当前版本 v${com.crystaladb.tv.BuildConfig.VERSION_NAME}", color = g.secondary, fontSize = 12.sp, modifier = Modifier.padding(vertical = 6.dp))
                GlassPill(if (checkingUpdate) "正在检查更新…" else "检查新版本", onClick = {
                    if (checkingUpdate) return@GlassPill
                    checkingUpdate = true
                    updateMsg = ""
                    scope.launch {
                        storeManager.fetchSelfLatest().fold(
                            onSuccess = { tag ->
                                val latest = tag.removePrefix("v").removePrefix("V")
                                val cur = com.crystaladb.tv.BuildConfig.VERSION_NAME
                                updateMsg = if (StoreLogic.compareVersions(latest, cur) > 0)
                                    "发现新版本 $tag（当前 v$cur），可前往 GitHub Releases 下载"
                                else "当前已是最新版本（$tag）"
                            },
                            onFailure = { e -> updateMsg = "检查失败：${e.message}" }
                        )
                        checkingUpdate = false
                    }
                })
                if (updateMsg.isNotBlank()) {
                    Text(updateMsg, color = if (updateMsg.startsWith("发现")) g.warning else g.secondary, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        CodeBundleCard(repo, notify)
        Spacer(Modifier.height(12.dp))
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("数据备份与日志", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassPill("导出配置备份 (.json)", onClick = { export.launch("CrystalADB_backup.json") })
                    GlassPill("导入配置备份", onClick = { import.launch("application/json") })
                    GlassPill(if (showLogs) "收起运行记录" else "查看运行记录", onClick = { showLogs = !showLogs })
                }
                if (showLogs) {
                    Spacer(Modifier.height(8.dp))
                    Text("已持久化保存最近 ${logs.size} 条（关掉后台也不会丢）：包含红外按键/码组、ADB 连接与拦截记录。", color = g.secondary, fontSize = 11.sp)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassPill("📋 复制全部日志", onClick = {
                            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            val text = logs.joinToString("\n").ifBlank { "暂无运行日志" }
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("CrystalADB运行日志", text))
                            notify("已复制全部 ${logs.size} 条运行日志，可直接粘贴发送")
                        })
                        GlassPill("📤 导出 .txt 文件", onClick = {
                            scope.launch {
                                runCatching {
                                    val f = withContext(Dispatchers.IO) {
                                        val dir = java.io.File(ctx.cacheDir, "logs").apply { mkdirs() }
                                        val file = java.io.File(dir, "crystaladb_activity_${System.currentTimeMillis()}.txt")
                                        file.writeText("电视ADB开启助手 运行日志导出（版本 v${com.crystaladb.tv.BuildConfig.VERSION_NAME}）\n\n" + logs.joinToString("\n"))
                                        file
                                    }
                                    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(android.content.Intent.EXTRA_SUBJECT, "电视ADB开启助手运行日志")
                                        putExtra(android.content.Intent.EXTRA_TEXT, logs.take(30).joinToString("\n"))
                                        putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    ctx.startActivity(android.content.Intent.createChooser(send, "发送运行日志").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                                }.fold(onSuccess = { }, onFailure = { notify("导出失败：${it.message}") })
                            }
                        })
                        GlassPill("清空日志", onClick = { repo.clearActivityLogs(); notify("运行日志已清空") })
                    }
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            logs.forEach { Text(it, color = g.secondary, fontSize = 11.sp, modifier = Modifier.padding(vertical = 3.dp)) }
                            if (logs.isEmpty()) Text("暂无运行日志。使用试码、遥控器或 ADB 连接后会自动记录在这里。", color = g.secondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("开源与资料来源", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("本 App 与甲壳虫 ADB 助手无隶属或关联关系。红外开启采用三步向导与安全引导，不对任何电视承诺 100% 开启成功率；开启 ADB 后请在可信局域网使用，用毕及时关闭 ADB。", color = g.secondary, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(vertical = 6.dp))
                listOf(
                    "Kadb（ADB 协议库，Apache 2.0）" to "https://github.com/DWorkS/Kadb",
                    "Flipper-IRDB（红外码，CC0）" to "https://github.com/Lucaslhm/Flipper-IRDB",
                    "康佳官方 RM-C3329 遥控码表" to "https://konka-usa.com/Uploads/20200804040252_359845.pdf",
                    "Aerial 品牌开启文档参考" to "https://github.com/pengchujin/aerial-tv",
                    "Quiet TV 开启路径参考" to "https://beatsad.github.io/quiet-tv/",
                    "安卓官方无线调试说明" to "https://developer.android.google.cn/tools/adb?hl=zh-cn",
                    "scrcpy v5.2 实时画面服务端（Genymobile，Apache-2.0）" to "https://github.com/Genymobile/scrcpy",
                    "ZXing 二维码生成与识别（Apache-2.0）" to "https://github.com/zxing/zxing",
                    "ML Kit 文字识别（配对弹窗本地 OCR）" to "https://developers.google.com/ml-kit/vision/text-recognition"
                ).forEach { (t, u) ->
                    Text("↗ $t", color = g.accent, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().clickable { runCatching { uriHandler.openUri(u) } }.padding(vertical = 7.dp))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("电视ADB开启助手 v${com.crystaladb.tv.BuildConfig.VERSION_NAME} · 红外码与 ADB 密钥仅保存在本机", color = g.secondary, fontSize = 11.sp, modifier = Modifier.padding(bottom = 26.dp))
    }
}

