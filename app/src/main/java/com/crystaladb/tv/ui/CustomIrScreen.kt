package com.crystaladb.tv.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.data.*
import com.crystaladb.tv.ir.IrTransmitter
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomIrScreen(
    repo: Repository,
    ir: IrTransmitter,
    controller: GuideController,
    initialBrandId: String?,
    onBack: () -> Unit,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val brands by repo.brands.collectAsState()
    val customProfiles by repo.customProfiles.collectAsState()

    var tab by remember { mutableStateOf(0) }
    var bindBrandId by remember { mutableStateOf(initialBrandId ?: "generic") }
    val bindBrand = brands.firstOrNull { it.id == bindBrandId } ?: brands.firstOrNull()

    // Import state
    var importLabel by remember { mutableStateOf("导入的电视码组") }
    var importResult by remember { mutableStateOf<IrCodec.ImportResult?>(null) }
    var rawText by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: throw IllegalStateException("空文件") } }
                .fold(onSuccess = { txt -> rawText = txt; importResult = IrCodec.importFlipperIr(txt, importLabel.trim().ifBlank { "导入码组" }) },
                    onFailure = { notify("文件读取失败：${it.message}") })
        }
    }

    // NEC builder state
    var necLabel by remember { mutableStateOf("我的手造 NEC 码组") }
    var addrHex by remember { mutableStateOf("5F") }
    var cmdHex by remember { mutableStateOf("55") }
    var extended by remember { mutableStateOf(false) }
    var chosenKey by remember { mutableStateOf("OK") }
    var targetCustomId by remember { mutableStateOf<String?>(null) }
    var confirmNecPower by remember { mutableStateOf(false) }

    fun buildTemp(): Pair<IrProfile, String>? {
        val a = IrCodec.parseHex(addrHex); val c = IrCodec.parseHex(cmdHex)
        if (a == null || a !in 0..65535 || c == null || c !in 0..255) { notify("地址或命令字格式错误（地址 0–FFFF，命令字 0–FF，十六进制）"); return null }
        val freq = 38000
        val pat = IrCodec.encodeNec(a, c, extended)
        return IrProfile("preview", "custom", necLabel, "手造 NEC", listOf("NEC"), buttons = listOf(ButtonSignal(chosenKey, freq, pat))) to chosenKey
    }

    if (confirmNecPower) {
        AlertDialog(onDismissRequest = { confirmNecPower = false }, title = { Text("确认发送手造电源键？") }, text = { Text("确认这串 NEC 码是你电视遥控器的电源码。") },
            confirmButton = { TextButton(onClick = { confirmNecPower = false; buildTemp()?.let { (p, k) -> controller.sendSingle(scope, ir, p, k, notify) } }) { Text("发送", color = g.danger) } },
            dismissButton = { TextButton(onClick = { confirmNecPower = false }) { Text("取消") } })
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassPill("‹ 返回", onClick = onBack)
            Text("红外码扩展工坊", color = g.ink, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        }
        Spacer(Modifier.height(12.dp))

        Text("保存后用于哪个品牌：${bindBrand?.name ?: "通用"}", color = g.secondary, fontSize = 12.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            items(brands.size + 1) { i ->
                val b = if (i == 0) null else brands[i - 1]
                val id = b?.id ?: "generic"
                GlassPill(b?.name?.substringBefore("/") ?: "其他/通用", selected = bindBrandId == id, onClick = { bindBrandId = id })
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GlassPill("导入 .ir", selected = tab == 0, onClick = { tab = 0 })
            GlassPill("手造 NEC", selected = tab == 1, onClick = { tab = 1 })
            GlassPill("自定义码组(${customProfiles.size})", selected = tab == 2, onClick = { tab = 2 })
        }
        Spacer(Modifier.height(12.dp))

        when (tab) {
            0 -> GlassCard {
                Column(Modifier.padding(18.dp)) {
                    Text("导入 Flipper 红外文件 (.ir)", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("自动识别方向键、OK、主页、返回、菜单、数字键等。支持 NEC / NECext 解析帧或 raw 原始脉冲采样；raw 会自动裁剪首帧并单帧发送，避免按键连跳。", color = g.secondary, fontSize = 12.sp, lineHeight = 19.sp)
                    Spacer(Modifier.height(8.dp))
                    LabeledInput("码组名称", importLabel, { importLabel = it }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    GradientButton("选择手机里的 .ir 文件", onClick = { filePicker.launch("*/*") }, modifier = Modifier.fillMaxWidth())
                    importResult?.let { res ->
                        Spacer(Modifier.height(12.dp))
                        if (res.profile == null) {
                            Text("未能导入可用按键（跳过 ${res.skippedCount} 个未识别名称的键块）。请确认是标准文本 .ir 格式，或改用 NEC 手造。", color = g.warning, fontSize = 13.sp)
                        } else {
                            Text("成功解析 ${res.importedCount} 个键，跳过 ${res.skippedCount} 个未识别名称键。", color = g.success, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("识别到：${res.profile.buttons.joinToString("、") { IrKeys.label(it.key) }}", color = g.ink, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                            Spacer(Modifier.height(8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                res.profile.buttons.take(8).forEach { b ->
                                    GlassPill("试 ${IrKeys.shortLabel(b.key)}", onClick = { controller.sendSingle(scope, ir, res.profile, b.key, notify) })
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            GradientButton("保存并用于「${bindBrand?.name ?: "通用"}」", onClick = {
                                val p = res.profile.copy(label = importLabel.trim().ifBlank { res.profile.label }, brandId = "custom", isCustom = true)
                                repo.saveCustomProfile(p, bindBrandId)
                                notify("码组已保存并设为当前品牌默认")
                            }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("没有 .ir 文件？也可以先用实体遥控器配合手造 NEC 码，或直接走手动开启配方（不需要红外匹配）。", color = g.secondary, fontSize = 11.sp)
                }
            }

            1 -> GlassCard {
                Column(Modifier.padding(18.dp)) {
                    Text("手造 NEC 协议按键", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("适合网上查到遥控器 NEC 地址码 + 键值的情况。例如康佳官方 A05F 表：地址填 5F、确认键命令字填 55（标准 8 位地址会自动取反生成反码；若只有 16 位完整地址码表请勾选扩展 NEC 并填 16 位地址）。", color = g.secondary, fontSize = 11.sp, lineHeight = 18.sp)
                    Spacer(Modifier.height(8.dp))
                    LabeledInput("码组名称", necLabel, { necLabel = it }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LabeledInput("地址 (Hex，如 5F)", addrHex, { addrHex = it.take(4) }, Modifier.weight(1f), KeyboardType.Ascii)
                        LabeledInput("命令字 (Hex，如 55)", cmdHex, { cmdHex = it.take(2) }, Modifier.weight(1f), KeyboardType.Ascii)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = extended, onCheckedChange = { extended = it })
                        Text("使用 16 位扩展 NEC 地址（不取反）", fontSize = 12.sp, color = g.ink)
                    }
                    Text("绑定到电视按键：${IrKeys.label(chosenKey)}", color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        IrKeys.labels.keys.forEach { k -> GlassPill(IrKeys.shortLabel(k), selected = k == chosenKey, onClick = { chosenKey = k }) }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GradientButton("单键测试", onClick = {
                            if (chosenKey == "POWER") confirmNecPower = true else buildTemp()?.let { (p, k) -> controller.sendSingle(scope, ir, p, k, notify) }
                        })
                        GradientButton("保存 / 追加此键", onClick = {
                            val pair = buildTemp() ?: return@GradientButton
                            val b = pair.first.buttons.first()
                            val existing = targetCustomId?.let { id -> customProfiles.firstOrNull { it.id == id } }
                            if (existing == null) {
                                val id = "custom_nec_${System.currentTimeMillis()}"
                                val p = IrProfile(id, "custom", necLabel.trim().ifBlank { "手造码组" }, "手动 NEC 编码", listOf("NEC"), buttons = listOf(b), isCustom = true)
                                repo.saveCustomProfile(p, bindBrandId)
                                targetCustomId = id
                            } else {
                                repo.updateCustomMapping(existing, b.key, b.frequency, b.pattern)
                                if (bindBrandId.isNotBlank()) repo.selectProfile(bindBrandId, existing.id)
                            }
                            notify("已将「${IrKeys.label(chosenKey)}」写入码组（继续选择其他键再点保存可组成一套）")
                        })
                    }
                    if (targetCustomId != null) Text("当前正在追加到同一码组；如需另建一套，请到「自定义码组」或点下方重置。", color = g.accent, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                    if (targetCustomId != null) TextButton(onClick = { targetCustomId = null }) { Text("另建全新 NEC 码组", fontSize = 12.sp) }
                }
            }

            2 -> {
                if (customProfiles.isEmpty()) {
                    GlassCard { Text("还没有自定义码组。可在「导入 .ir」或「手造 NEC」里创建。", color = g.secondary, modifier = Modifier.padding(18.dp), fontSize = 13.sp) }
                }
                customProfiles.forEach { p ->
                    GlassCard(Modifier.padding(bottom = 10.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(p.label, color = g.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("${p.buttons.size} 键 · ${p.source}", color = g.secondary, fontSize = 11.sp)
                            Spacer(Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlassPill("设为当前品牌默认", onClick = { repo.selectProfile(bindBrandId, p.id); notify("已为当前品牌选中「${p.label}」") })
                                GlassPill("试 OK", onClick = { controller.sendSingle(scope, ir, p, "OK", notify) })
                                GlassPill("删除码组", onClick = { repo.deleteCustomProfile(p.id) })
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
