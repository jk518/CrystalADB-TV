package com.crystaladb.tv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.adb.DiscoveredAdbService
import com.crystaladb.tv.adb.NsdDiscovery
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.crystaladb.tv.data.PairOcrRecognizer
import com.crystaladb.tv.data.Repository
import java.io.File
import com.crystaladb.tv.data.SavedDevice
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun ConnectionScreen(
    adb: AdbManager,
    nsd: NsdDiscovery,
    repo: Repository,
    onGoToolbox: () -> Unit,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val st by adb.state.collectAsState()
    val saved by repo.savedDevices.collectAsState()
    val nsdResults by nsd.results.collectAsState()

    var ip by remember { mutableStateOf(saved.firstOrNull()?.host.orEmpty()) }
    var portText by remember { mutableStateOf("5555") }
    var pairPort by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var scanResults by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var showPairHelp by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var ocrBusy by remember { mutableStateOf(false) }
    var ocrHint by remember { mutableStateOf("") }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }
    var customScanPort by remember { mutableStateOf("5555") }

    fun handlePairUri(uri: Uri?) {
        if (uri == null || ocrBusy) return
        ocrBusy = true
        scope.launch {
            try {
                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PairOcrRecognizer.recognize(context, uri) }
                if (res.ip.isNotBlank()) ip = res.ip
                if (res.pairPort.isNotBlank()) pairPort = res.pairPort
                if (res.pairCode.isNotBlank()) pairCode = res.pairCode
                if (res.connectPort.isNotBlank() && res.connectPort != res.pairPort) portText = res.connectPort
                ocrHint = if (res.ip.isNotBlank() || res.pairCode.isNotBlank()) {
                    "已自动填入：IP ${res.ip} · 配对端口 ${res.pairPort} · 配对码 ${res.pairCode}（${res.confidence}），请核对后点下方开始配对"
                } else "识别完成但未提取到完整参数，请对准弹窗重拍或手动输入。"
            } catch (e: Throwable) {
                ocrHint = "OCR 识别失败：${e.message ?: "请换清晰照片"}"
            } finally {
                ocrBusy = false
            }
        }
    }

    val ocrTakePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) handlePairUri(cameraUri) }
    val ocrPickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> handlePairUri(uri) }

    DisposableEffect(Unit) {
        nsd.start()
        onDispose { nsd.stop() }
    }

    fun tryConnect(target: String, p: Int? = null) {
        var host = target.trim()
        var inferredPort = p
        if (inferredPort == null && host.count { it == ':' } == 1 && host.contains(":")) {
            inferredPort = host.substringAfter(":").toIntOrNull()
            host = host.substringBefore(":")
        }
        if (host.isBlank() || host == "IP 或 IP:端口") {
            adb.showBanner("⚠ 请先输入电视的局域网 IP（如 192.168.1.100），或点击下方「局域网发现的设备」自动填入", true)
            return
        }
        val usePort = inferredPort ?: portText.toIntOrNull() ?: 5555
        ip = host; portText = usePort.toString()
        scope.launch { adb.connect(host, usePort) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(8.dp))
        Text("连接电视 ADB", color = g.ink, fontSize = 27.sp, fontWeight = FontWeight.ExtraBold)
        Text("无需电脑或 ADB 线，配对、密钥和授权全部在手机内完成", color = g.secondary, fontSize = 13.sp)

        Spacer(Modifier.height(14.dp))
        if (st.banner.isNotBlank()) {
            GlassCard(Modifier.padding(bottom = 10.dp)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(st.banner, color = if (st.bannerIsError) g.danger else g.success, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { adb.clearBanner() }) { Text("×", fontSize = 18.sp) }
                }
            }
        }
        if (st.busy) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp))
            Text(st.busyText, color = g.accent, fontSize = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
        }

        // Status card
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (st.connected) "● 已连接电视" else "○ 未连接设备", color = if (st.connected) g.success else g.secondary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        if (st.connected) {
                            Text("${st.brand} ${st.model}".trim(), color = g.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text("${st.host}:${st.port} · Android ${st.androidRelease} (SDK ${st.sdk}) · ${st.abi}", color = g.secondary, fontSize = 12.sp)
                        } else {
                            Text("本机局域网 IP：${adb.localIpv4() ?: "未获取到（请确认已连 WiFi）"}", color = g.secondary, fontSize = 12.sp)
                        }
                    }
                }
                if (st.connected) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GradientButton("进入工具箱 →", onClick = onGoToolbox)
                        GlassPill("断开连接", onClick = { scope.launch { adb.disconnect() } })
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        // Connect card
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Text("方式一 · 直连 ADB 端口", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("适用于已开启网络 ADB（默认 5555）或已配对后填连接端口的电视", color = g.secondary, fontSize = 12.sp)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabeledInput("IP 或 IP:端口", ip, { v ->
                        if (v.count { it == ':' } == 1 && v.substringAfter(":").all { it.isDigit() }) {
                            ip = v.substringBefore(":"); portText = v.substringAfter(":")
                        } else ip = v
                    }, Modifier.weight(1.8f))
                    LabeledInput("端口", portText, { portText = it.filter { ch -> ch.isDigit() }.take(5) }, Modifier.weight(1f), KeyboardType.Number)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton("连接 ADB", onClick = { tryConnect(ip) }, enabled = !st.busy && !st.connected)
                    if (st.connected) GradientButton("重连当前设备", onClick = { scope.launch { adb.connect(ip, portText.toIntOrNull() ?: 5555) } })
                }
                if (saved.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("已保存设备（点击填入）：", color = g.secondary, fontSize = 11.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(saved, key = { it.endpoint }) { d ->
                            GlassPill(d.alias.ifBlank { d.endpoint }, onClick = { tryConnect(d.host, d.port) })
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        // Pairing card
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("方式二 · 无线调试配对", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    TextButton(onClick = { showPairHelp = !showPairHelp }) { Text(if (showPairHelp) "收起说明" else "在哪找配对码？", color = g.accent, fontSize = 12.sp) }
                }
                if (showPairHelp) {
                    Text("电视「设置 → 系统 / 设备偏好设置 → 开发者选项 → 无线调试」（Google/Android TV 多为 Android 13+；部分国产深度定制系统没有此入口，只能先用设置菜单开启网络 ADB 或临时接 USB）。点「使用配对码配对设备」后弹窗显示：IP 地址、配对端口、6 位配对码。\n注意：配对端口 ≠ 连接端口！配对成功后回到无线调试主页面查看连接端口，再填到上方「直连」里连接。", color = g.secondary, fontSize = 12.sp, lineHeight = 20.sp)
                    Spacer(Modifier.height(6.dp))
                }
                Text("拍屏识别电视「使用配对码配对设备」弹窗，免手抄 IP / 端口 / 6 位码：", color = g.secondary, fontSize = 11.sp)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        if (!ocrBusy) {
                            val dir = File(context.cacheDir, "ocr").apply { mkdirs() }
                            val f = File(dir, "pair_${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                            cameraUri = uri
                            runCatching { ocrTakePicture.launch(uri) }.onFailure { notify("无法打开相机：${it.message}") }
                        }
                    }, modifier = Modifier.weight(1f)) { Text("拍照识别配对", fontSize = 12.sp) }
                    OutlinedButton(onClick = { if (!ocrBusy) ocrPickImage.launch("image/*") }, modifier = Modifier.weight(1f)) { Text("相册识别配对", fontSize = 12.sp) }
                }
                if (ocrBusy) { Spacer(Modifier.height(6.dp)); LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                if (ocrHint.isNotBlank()) { Spacer(Modifier.height(6.dp)); Text(ocrHint, color = g.accent, fontSize = 11.sp, lineHeight = 16.sp) }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabeledInput("电视 IP", ip, { ip = it }, Modifier.weight(1.4f))
                    LabeledInput("配对端口", pairPort, { pairPort = it.filter { c -> c.isDigit() }.take(5) }, Modifier.weight(1f), KeyboardType.Number)
                }
                Spacer(Modifier.height(8.dp))
                LabeledInput("6 位配对码", pairCode, { pairCode = it.filter { c -> c.isDigit() }.take(8) }, Modifier.fillMaxWidth(), KeyboardType.NumberPassword)
                Spacer(Modifier.height(10.dp))
                GradientButton("开始配对（加密 SPAKE2 + TLS 1.3）", onClick = {
                    scope.launch {
                        val r = adb.pair(ip, pairPort.toIntOrNull() ?: 0, pairCode)
                        r.fold(onSuccess = { pairCode = ""; notify("配对成功！请看无线调试主页面的连接端口，填入上方后点连接") },
                            onFailure = { notify("配对失败：${it.message}") })
                    }
                }, enabled = !st.busy, modifier = Modifier.fillMaxWidth())
            }
        }

        Spacer(Modifier.height(12.dp))
        // Discovery card
        GlassCard {
            Column(Modifier.padding(18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("局域网自动发现", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    GlassPill(if (scanning) "扫描中…" else "扫描 5555 端口", onClick = {
                        if (!scanning) {
                            scanning = true
                            scope.launch {
                                scanResults = adb.scanPort5555()
                                scanning = false
                                notify("扫描完成：发现 ${scanResults.size} 个开放 5555 的设备")
                            }
                        }
                    })
                }
                Text("mDNS 搜索到 ${nsdResults.size} 条 ADB 广播；扫描需手机与电视在同一局域网，并允许系统定位（仅用于 WiFi 信息，不上传）。", color = g.secondary, fontSize = 11.sp)
                nsdResults.forEach { s: DiscoveredAdbService ->
                    DiscoveredRow("${s.name} · ${if (s.isTls) "无线调试TLS" else if (s.serviceType.contains("pairing")) "配对服务" else "网络ADB"}", "${s.host}:${s.port}",
                        canConnect = !s.serviceType.contains("pairing", true)) {
                        if (s.serviceType.contains("pairing", true)) { pairPort = s.port.toString(); ip = s.host; notify("已填入配对端口，请输入弹窗中的配对码") }
                        else tryConnect(s.host, s.port)
                    }
                }
                                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabeledInput("扫描自定义端口(如 5555)", customScanPort, { customScanPort = it.filter { c -> c.isDigit() }.take(5) }, Modifier.weight(1f), KeyboardType.Number)
                    GlassPill(if (scanning) "扫描中" else "扫此端口", onClick = {
                        if (!scanning) {
                            val p = customScanPort.toIntOrNull() ?: 5555
                            scanning = true
                            scope.launch {
                                val r = adb.scanOpenPorts(listOf(p))
                                scanResults = r
                                scanning = false
                                notify("端口 $p 扫描完成：发现 ${r.size} 台设备")
                            }
                        }
                    })
                }
                scanResults.forEach { (h, p) -> DiscoveredRow("开放端口 $p 的设备", "$h:$p", canConnect = true) { tryConnect(h, p) } }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun LabeledInput(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), keyboardType: KeyboardType = KeyboardType.Text) {
    val g = LocalGlassColors.current
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }, singleLine = true,
        modifier = modifier, shape = RoundedCornerShape(14.dp),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = if (g.dark) Color(0xFF1B2942) else Color(0xFFFFFFFF), unfocusedContainerColor = if (g.dark) Color(0xFF162238) else Color(0xFFFFFFFF),
            focusedBorderColor = g.accent, unfocusedBorderColor = g.accent.copy(alpha = 0.32f),
            focusedTextColor = g.ink, unfocusedTextColor = g.ink, cursorColor = g.accent,
            focusedLabelColor = g.accent, unfocusedLabelColor = g.secondary
        )
    )
}

@Composable
private fun DiscoveredRow(title: String, endpoint: String, canConnect: Boolean, onClick: () -> Unit) {
    val g = LocalGlassColors.current
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).background(g.cardStrong, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = g.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(endpoint, color = g.secondary, fontSize = 11.sp)
        }
        GlassPill(if (canConnect) "连接" else "填配对端口", onClick = onClick)
    }
}
