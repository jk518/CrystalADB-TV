package com.crystaladb.tv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.data.*
import com.crystaladb.tv.ui.theme.*

private class StepDraft(
    initTitle: String, initDetail: String, initExpected: String, initMode: String,
    initKeys: List<String>, initDelay: Long, initAction: String
) {
    var title by mutableStateOf(initTitle)
    var detail by mutableStateOf(initDetail)
    var expected by mutableStateOf(initExpected)
    var mode by mutableStateOf(initMode)
    val keys = mutableStateListOf<String>().apply { addAll(initKeys) }
    var delayText by mutableStateOf(initDelay.toString())
    var action by mutableStateOf(initAction)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecipeEditorScreen(
    brand: BrandInfo,
    repo: Repository,
    onBack: () -> Unit,
    notify: (String) -> Unit
) {
    val g = LocalGlassColors.current
    var routeTitle by remember { mutableStateOf("我的自定义开启路线") }
    var routeSubtitle by remember { mutableStateOf("按我这台电视的实测菜单顺序整理") }
    var riskLevel by remember { mutableStateOf("CAUTION") }
    var riskNotice by remember { mutableStateOf("不同固件菜单名称可能略有差异，请核对电视屏幕后再继续。") }
    var autoConsent by remember { mutableStateOf(true) }

    val steps = remember {
        mutableStateListOf(
            StepDraft("打开设置", "按电视实体遥控器的「设置」键进入系统设置。", "屏幕顶部或侧边弹出设置菜单", "MANUAL", emptyList(), 500, ""),
            StepDraft("进入关于页面", "用方向键移到「关于本机」并确认，高亮「版本号 / 内部版本号」。", "出现版本号或 Build 号一栏", "MANUAL", listOf("DOWN", "DOWN", "OK"), 450, "")
        )
    }
    var editIndex by remember { mutableIntStateOf(0) }
    val current: StepDraft? = steps.getOrNull(editIndex)

    BackHandlerIfNeeded(onBack)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassPill("‹ 返回", onClick = onBack)
            Column {
                Text("自定义开启配方", color = g.ink, fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
                Text("品牌：${brand.name}", color = g.secondary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(12.dp))

        GlassCard {
            Column(Modifier.padding(16.dp)) {
                Text("方案信息", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(Modifier.height(8.dp))
                LabeledInput("方案名称", routeTitle, { routeTitle = it }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                LabeledInput("一句话说明", routeSubtitle, { routeSubtitle = it }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text("风险级别", color = g.ink, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    GlassPill("SAFE 安全", selected = riskLevel == "SAFE", onClick = { riskLevel = "SAFE"; autoConsent = false })
                    GlassPill("CAUTION 核对", selected = riskLevel == "CAUTION", onClick = { riskLevel = "CAUTION" })
                    GlassPill("FACTORY 工程", selected = riskLevel == "FACTORY", onClick = { riskLevel = "FACTORY" })
                }
                if (riskLevel != "SAFE") {
                    Spacer(Modifier.height(6.dp))
                    LabeledInput("风险提示文字", riskNotice, { riskNotice = it }, Modifier.fillMaxWidth())
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = autoConsent || riskLevel == "FACTORY", onCheckedChange = { autoConsent = it }, enabled = riskLevel != "FACTORY")
                    Text("执行自动按键前必须勾选同意风险说明", fontSize = 12.sp, color = g.ink)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("步骤列表（点卡片编辑）", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        steps.forEachIndexed { i, s ->
            GlassCard(Modifier.padding(top = 8.dp), onClick = { editIndex = i }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("${i + 1}. ${s.title.ifBlank { "未命名步骤" }}", color = if (editIndex == i) g.accent else g.ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("${if (s.mode == "AUTO_KEYS") "自动 ${s.keys.size} 键" else "人工核对"}${if (s.action.isNotEmpty()) " · 含跳转" else ""}", color = g.secondary, fontSize = 11.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        GlassPill("↑", onClick = { if (i > 0) { steps.removeAt(i); steps.add(i - 1, s); editIndex = i - 1 } })
                        GlassPill("↓", onClick = { if (i < steps.size - 1) { steps.removeAt(i); steps.add(i + 1, s); editIndex = i + 1 } })
                    }
                }
            }
        }

        if (current != null) {
            Spacer(Modifier.height(10.dp))
            GlassCard {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("正在编辑第 ${editIndex + 1} 步", color = g.accent, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        GlassPill("删除本步", onClick = { if (steps.size > 1) { steps.removeAt(editIndex); editIndex = editIndex.coerceAtMost(steps.size - 1) } })
                    }
                    Spacer(Modifier.height(8.dp))
                    LabeledInput("步骤标题", current.title, { current.title = it }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    LabeledInput("具体操作说明", current.detail, { current.detail = it }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    LabeledInput("屏幕预期画面（给用户的确认依据）", current.expected, { current.expected = it }, Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlassPill("人工确认（手动）", selected = current.mode == "MANUAL", onClick = { current.mode = "MANUAL" })
                        GlassPill("自动发送按键序列", selected = current.mode == "AUTO_KEYS", onClick = { current.mode = "AUTO_KEYS" })
                    }
                    if (current.mode == "AUTO_KEYS") {
                        Spacer(Modifier.height(8.dp))
                        Text("点击下面按键追加到序列；点上方已选按键可从序列移除该位置：", color = g.secondary, fontSize = 11.sp)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            current.keys.forEachIndexed { idx, k ->
                                GlassPill("${idx + 1}.${IrKeys.shortLabel(k)} ✕", selected = true, onClick = { current.keys.removeAt(idx) })
                            }
                        }
                        if (current.keys.isEmpty()) Text("（尚未加入按键）", color = g.warning, fontSize = 11.sp)
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            IrKeys.labels.keys.filter { it != "POWER" }.forEach { k ->
                                GlassPill("+${IrKeys.shortLabel(k)}", onClick = { if (current.keys.size < 40) current.keys.add(k) })
                            }
                        }
                        Text("注：电源键受安全策略保护，不能加入自动序列。", color = g.secondary, fontSize = 11.sp)
                        Spacer(Modifier.height(6.dp))
                        LabeledInput("按键间隔毫秒（方向连发建议 140–350）", current.delayText, { current.delayText = it.filter { ch -> ch.isDigit() }.take(5) }, Modifier.fillMaxWidth(), KeyboardType.Number)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("步骤完成后的额外跳转按钮：", color = g.secondary, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                        GlassPill("无", selected = current.action == "", onClick = { current.action = "" })
                        GlassPill("打开遥控面板", selected = current.action == "OPEN_REMOTE", onClick = { current.action = "OPEN_REMOTE" })
                        GlassPill("去 ADB 连接", selected = current.action == "GO_CONNECT", onClick = { current.action = "GO_CONNECT" })
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        GlassPill("＋ 在末尾添加新步骤", onClick = {
            steps.add(StepDraft("新步骤", "描述需要按遥控器上的哪个键…", "描述电视屏幕应出现的变化", "MANUAL", emptyList(), 450, ""))
            editIndex = steps.lastIndex
        })
        Spacer(Modifier.height(14.dp))
        GradientButton("保存这条自定义配方", onClick = {
            if (routeTitle.isBlank() || steps.isEmpty() || steps.any { it.title.isBlank() || it.detail.isBlank() } ||
                steps.any { it.mode == "AUTO_KEYS" && it.keys.isEmpty() }) {
                notify("请填完整方案名、每步标题/说明；自动按键步骤至少要有 1 个按键")
                return@GradientButton
            }
            val route = RecipeRoute(
                id = "custom_route_${System.currentTimeMillis()}", title = routeTitle.trim(), subtitle = routeSubtitle.trim(),
                riskLevel = riskLevel, riskNotice = riskNotice.trim(),
                needConsent = riskLevel == "FACTORY" || autoConsent,
                steps = steps.map { s ->
                    RecipeStep(s.title.trim(), s.detail.trim(), s.expected.trim(), s.mode, s.keys.toList(), s.delayText.toLongOrNull()?.coerceIn(80, 3000) ?: 450, s.action)
                }, isCustom = true
            )
            repo.saveCustomRoute(brand.id, route)
            notify("自定义配方已保存，已为你打开该方案")
            onBack()
        }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(30.dp))
    }
}
