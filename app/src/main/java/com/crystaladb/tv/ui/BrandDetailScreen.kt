package com.crystaladb.tv.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.data.*
import com.crystaladb.tv.ir.IrTransmitter
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BrandDetailScreen(
    brand: BrandInfo,
    repo: Repository,
    controller: GuideController,
    ir: IrTransmitter,
    notify: (String) -> Unit,
    onBack: () -> Unit,
    onGoConnect: () -> Unit,
    onOpenCustomIr: () -> Unit,
    onCreateCustomRoute: (String) -> Unit,
    onDeleteCustomRoute: (String, String) -> Unit
) {
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val customProfiles by repo.customProfiles.collectAsState()
    val selectedMap by repo.selectedProfileIds.collectAsState()
    val customRoutes by repo.customRoutes.collectAsState()

    val routes = remember(brand.id, customRoutes) { repo.routesFor(brand.id) }
    // 从配方编辑器保存返回时，通过一次性持久化标记直接以新方案初始化（兼容页面销毁后重新组合与进程重建）
    val pendingCustomRouteId = remember(brand.id) { repo.consumePendingCustomRoute(brand.id) }
    var selectedRouteId by remember(brand.id) {
        mutableStateOf(pendingCustomRouteId?.takeIf { id -> routes.any { it.id == id } } ?: routes.firstOrNull()?.id.orEmpty())
    }
    val route = routes.firstOrNull { it.id == selectedRouteId } ?: routes.firstOrNull()

    val profiles = remember(brand.id, brand.profiles, customProfiles) { repo.allProfilesFor(brand.id) }
    val selectedProfile = remember(brand.id, profiles, selectedMap) { repo.selectedProfileFor(brand.id) }

    var stage by remember(brand.id) { mutableStateOf(if (pendingCustomRouteId != null) 1 else 0) } // 0 匹配遥控器 / 1 分步开 ADB / 2 连接并保活
    var stepIndex by remember(brand.id, route?.id) { mutableIntStateOf(0) }
    var showAllSteps by remember(brand.id) { mutableStateOf(false) }
    var showRoutesDialog by remember { mutableStateOf(false) }
    var showAdvancedIr by remember { mutableStateOf(false) }

    var showProfilesDialog by remember { mutableStateOf(false) }
    var showAutoFind by remember { mutableStateOf(false) }
    var autoFindRunning by remember { mutableStateOf(false) }
    var autoFindIdx by remember { mutableStateOf(0) }
    var autoFindKey by remember { mutableStateOf("VOL_UP") }
    val autoFindCandidates = remember(profiles, autoFindKey) { profiles.filter { it.has(autoFindKey) }.ifEmpty { profiles } }
    val latestAutoFindCandidates by rememberUpdatedState(autoFindCandidates)
    LaunchedEffect(autoFindRunning, autoFindKey) {
        // Single persistent loop: never restarts LaunchedEffect from inside itself, and cancels previous burst before next group.
        if (autoFindRunning) {
            while (isActive) {
                val list = latestAutoFindCandidates
                if (list.isEmpty()) { autoFindRunning = false; break }
                val cur = ((autoFindIdx % list.size) + list.size) % list.size
                val target = list[cur]
                controller.cancelPendingSingles()
                controller.sendSingle(scope, ir, target, autoFindKey, { m -> notify("第 ${cur + 1}/${list.size} 组：$m") }, logRepo = repo)
                delay(2000L)
                if (autoFindRunning) autoFindIdx = (cur + 1) % list.size
            }
        }
    }

    var remoteOpen by remember { mutableStateOf(false) }
    val consents = remember { mutableStateMapOf<String, Boolean>() }
    val completed = remember(brand.id, route?.id) { mutableStateMapOf<Int, Boolean>() }
    val seq by controller.state.collectAsState()

    BackHandlerIfNeeded(onBack = onBack)

    Column(Modifier.fillMaxSize()) {
        // 顶栏
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassPill("‹ 返回", onClick = onBack)
            BrandBadge(brand.short, brand.accent, size = 36.dp)
            Column(Modifier.weight(1f)) {
                Text(brand.name, color = g.ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(brand.subtitle, color = g.secondary, fontSize = 11.sp, maxLines = 1)
            }
            GlassPill("🎮 遥控", onClick = { remoteOpen = true })
        }

        // 顶部三步阶段进度条
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val stageTitles = listOf("① 匹配遥控器", "② 开启 ADB", "③ 连接保活")
            stageTitles.forEachIndexed { idx, label ->
                val sel = stage == idx
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                        .background(if (sel) g.accent else g.cardStrong)
                        .clickable { stage = idx }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, color = if (sel) Color.White else g.ink, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }

        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            Spacer(Modifier.height(8.dp))

            when (stage) {
                // ==================== 阶段 1：匹配遥控器 ====================
                0 -> {
                    GlassCard {
                        Column(Modifier.padding(18.dp)) {
                            Text("先把手机变成电视的遥控器", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                            Spacer(Modifier.height(10.dp))
                            Text("1. 手机顶部红外发射口对准电视（距离 1~2 米内）\n2. 点下面的按钮发一次红外信号（默认推荐「音量+」，弹出音量条最直观）\n3. 只要电视弹出菜单或音量条，就是匹配成功！${if (brand.id == "haier") "海尔本机实测首选第 1 组（地址0x18）。" else ""}", color = g.ink, fontSize = 14.sp, lineHeight = 24.sp)
                            Spacer(Modifier.height(14.dp))

                            if (!ir.hasEmitter) {
                                Box(Modifier.fillMaxWidth().background(g.warning.copy(alpha = 0.14f), RoundedCornerShape(12.dp)).padding(12.dp)) {
                                    Text("⚠ 当前手机未检测到红外发射器，可直接拿电视原装遥控器去「② 开启 ADB」手动操作。", color = g.warning, fontSize = 13.sp, lineHeight = 20.sp)
                                }
                                Spacer(Modifier.height(10.dp))
                                GradientButton("我没有红外，直接用实体遥控器操作 →", onClick = { stage = 1 }, modifier = Modifier.fillMaxWidth())
                            } else {
                                GradientButton("🔍 帮我自动匹配遥控器（推荐，自动轮试码组）", onClick = {
                                    if (profiles.isNotEmpty()) { autoFindIdx = 0; showAutoFind = true }
                                    else notify("本品牌暂无内置码组，请点下方「换码组」或导入红外码")
                                }, modifier = Modifier.fillMaxWidth())

                                Spacer(Modifier.height(14.dp))
                                Text("或手动快速试一组（测试键：${IrKeys.label(autoFindKey)}）：", color = g.secondary, fontSize = 13.sp)
                                Spacer(Modifier.height(6.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf("VOL_UP" to "音量+", "MENU" to "菜单", "UP" to "方向↑", "OK" to "OK键").forEach { (k, lbl) ->
                                        FilterChip(selected = autoFindKey == k, onClick = { controller.cancelPendingSingles(); autoFindKey = k }, label = { Text(lbl, fontSize = 11.sp) })
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                if (selectedProfile == null) {
                                    Text("本品牌暂无内置码组，请导入红外码或用实体遥控器操作。", color = g.warning, fontSize = 13.sp)
                                } else {
                                    Text("当前码组：${selectedProfile.label}", color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(selectedProfile.source, color = g.secondary, fontSize = 11.sp)
                                    Spacer(Modifier.height(10.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GradientButton("📱 试发「${IrKeys.label(autoFindKey)}」", onClick = {
                                            controller.cancelPendingSingles()
                                            controller.sendSingle(scope, ir, selectedProfile, autoFindKey, { m -> notify("$m（看电视屏幕是否有响应）") }, logRepo = repo)
                                        }, modifier = Modifier.weight(1f), enabled = !seq.running)
                                        GradientButton("手动选码组（${profiles.size}）", onClick = { controller.cancelPendingSingles(); showProfilesDialog = true }, modifier = Modifier.weight(1f))
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    Text("电视刚才有没有音量条/菜单/光标反应？", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Spacer(Modifier.height(8.dp))
                                    GradientButton("✅ 有反应！进入下一步开 ADB →", onClick = { controller.cancelPendingSingles(); stage = 1 }, modifier = Modifier.fillMaxWidth())
                                    Spacer(Modifier.height(8.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GlassPill("❌ 没反应，换下一组", modifier = Modifier.weight(1f), onClick = {
                                            if (profiles.isNotEmpty()) {
                                                controller.cancelPendingSingles()
                                                val curIdx = profiles.indexOfFirst { it.id == selectedProfile.id }.coerceAtLeast(0)
                                                val next = profiles[(curIdx + 1) % profiles.size]
                                                repo.selectProfile(brand.id, next.id)
                                                notify("已换到下一组：${next.label}，正在发「${IrKeys.label(autoFindKey)}」…")
                                                controller.sendSingle(scope, ir, next, autoFindKey, { m ->
                                                    notify("$m（若电视仍无反应可再点换下一组）")
                                                }, logRepo = repo)
                                            } else notify("没有其他码组可换，请导入红外码")
                                        })
                                    }
                                }
                            }

                            Spacer(Modifier.height(14.dp))
                            TextButton(onClick = { showAdvancedIr = !showAdvancedIr }) {
                                Text(if (showAdvancedIr) "收起更多选项 ▲" else "更多选项（手动选码组 / 导入码） ▼", color = g.secondary, fontSize = 12.sp)
                            }
                            if (showAdvancedIr) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    GlassPill("手动选码组 (${profiles.size}套)", onClick = { showProfilesDialog = true })
                                    GlassPill("＋ 导入 / 手造红外码", onClick = onOpenCustomIr)
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(brand.notice, color = g.secondary, fontSize = 11.sp, lineHeight = 17.sp)
                            }
                        }
                    }
                }

                // ==================== 阶段 2：一步步开 ADB ====================
                1 -> {
                    val r = route
                    if (r == null) {
                        GlassCard {
                            Column(Modifier.padding(18.dp)) {
                                Text("本品牌暂无内置开启路线，可直接打开遥控面板按通用路线操作，或去连接页直接试 5555 端口。", color = g.ink, fontSize = 14.sp, lineHeight = 22.sp)
                                Spacer(Modifier.height(12.dp))
                                GradientButton("打开遥控面板", onClick = { remoteOpen = true }, modifier = Modifier.fillMaxWidth())
                                Spacer(Modifier.height(8.dp))
                                GlassPill("去连接电视 ADB →", selected = true, onClick = onGoConnect)
                            }
                        }
                    } else {
                        // 当前方案摘要 + 切换方案
                        GlassCard {
                            Column(Modifier.padding(14.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("当前开启方案", color = g.secondary, fontSize = 11.sp)
                                        Text(r.title, color = g.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    }
                                    GlassPill("切换方案", onClick = { showRoutesDialog = true })
                                }
                                Text(r.subtitle, color = g.secondary, fontSize = 12.sp)
                                if (r.riskNotice.isNotBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(r.riskNotice, color = if (r.riskLevel == "FACTORY") g.danger else g.warning, fontSize = 12.sp, lineHeight = 19.sp)
                                }
                                if (r.needConsent) {
                                    Row(Modifier.fillMaxWidth().clickable { consents[r.id] = !(consents[r.id] ?: false) }.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = consents[r.id] == true, onCheckedChange = { consents[r.id] = it })
                                        Text("我已知悉风险：只改 ADB/调试选项，不碰恢复出厂与屏幕参数", color = g.ink, fontSize = 12.sp)
                                    }
                                }
                                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    GlassPill("遥控器：${selectedProfile?.label?.take(12) ?: "未匹配"}", onClick = { stage = 0 })
                                    GlassPill("＋ 自定义方案", onClick = { onCreateCustomRoute(brand.id) })
                                }
                            }
                        }

                        Spacer(Modifier.height(10.dp))

                        // 序列执行状态条（醒目且始终在最上面）
                        if (seq.running || seq.message.isNotBlank()) {
                            GlassCard(Modifier.padding(bottom = 10.dp)) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(if (seq.running) seq.label else "📱 本次手机红外执行结果", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    if (seq.running && seq.total > 0) {
                                        Spacer(Modifier.height(8.dp))
                                        LinearProgressIndicator(progress = { seq.done.toFloat() / seq.total.toFloat() }, modifier = Modifier.fillMaxWidth())
                                        Text("已发送 ${seq.done} / ${seq.total} 键（请把红外口对准电视）", color = g.secondary, fontSize = 11.sp)
                                    }
                                    if (seq.message.isNotBlank() && !seq.running) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(seq.message, color = if (seq.message.contains("已发送")) g.success else g.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    if (seq.running) {
                                        Spacer(Modifier.height(8.dp))
                                        GradientButton("■ 立即停止发送", onClick = { controller.stop(ir) }, danger = true, modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }
                        }

                        val totalSteps = r.steps.size
                        if (totalSteps > 0) {
                            val idx = stepIndex.coerceIn(0, totalSteps - 1)
                            val curStep = r.steps[idx]
                            val isLast = idx == totalSteps - 1
                            val canRun = !r.needConsent || consents[r.id] == true

                            // 单步聚焦大卡片
                            GlassCard {
                                Column(Modifier.padding(18.dp)) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Text("第 ${idx + 1} 步 / 共 $totalSteps 步", color = g.accent, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                        GlassPill(if (completed[idx] == true) "✓ 本步已标记完成" else "未完成")
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    LinearProgressIndicator(progress = { (idx + 1).toFloat() / totalSteps.toFloat() }, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)))
                                    Spacer(Modifier.height(14.dp))

                                    Text(curStep.title, color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)

                                    Spacer(Modifier.height(10.dp))
                                    val isAuto = curStep.mode == "AUTO_KEYS"
                                    Box(
                                        Modifier.fillMaxWidth().background((if (isAuto) g.accent else g.warning).copy(alpha = 0.12f), RoundedCornerShape(12.dp)).padding(12.dp)
                                    ) {
                                        Text(
                                            if (isAuto) "📱 这一步手机自动做：手机红外口对准电视，点下方蓝色大按钮即可，不用自己数按键。"
                                            else "🖐 这一步需要你用电视原装遥控器按：按下面的说明在电视上操作（也可点「遥控面板代按」用手机模拟）。",
                                            color = if (isAuto) g.accent else g.warning, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp
                                        )
                                    }

                                    Spacer(Modifier.height(14.dp))
                                    Text("具体怎么操作：", color = g.secondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(4.dp))
                                    Text(curStep.detail, color = g.ink, fontSize = 15.sp, lineHeight = 24.sp)

                                    if (isAuto) {
                                        Spacer(Modifier.height(10.dp))
                                        Text("手机将依次发送：", color = g.secondary, fontSize = 11.sp)
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            curStep.keys.take(18).map { IrKeys.shortLabel(it) }.joinToString(" → ") + (if (curStep.keys.size > 18) " …共${curStep.keys.size}键" else "") + "（间隔${curStep.delayMs}ms）",
                                            color = g.ink, fontSize = 13.sp, lineHeight = 20.sp
                                        )
                                    }

                                    if (curStep.expected.isNotBlank()) {
                                        Spacer(Modifier.height(12.dp))
                                        Box(Modifier.fillMaxWidth().background(g.success.copy(alpha = 0.11f), RoundedCornerShape(12.dp)).padding(12.dp)) {
                                            Column {
                                                Text("👁 做完后看电视屏幕：", color = g.success, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                Spacer(Modifier.height(2.dp))
                                                Text(curStep.expected, color = g.ink, fontSize = 14.sp, lineHeight = 21.sp)
                                            }
                                        }
                                    }

                                    val missing = if (curStep.mode == "AUTO_KEYS") curStep.keys.distinct().filterNot { selectedProfile?.has(it) == true } else emptyList()
                                    if (missing.isNotEmpty()) {
                                        Spacer(Modifier.height(10.dp))
                                        Text("⚠ 当前红外码组缺少「${missing.joinToString("、") { IrKeys.label(it) }}」，无法自动发送本步。请点右上角「遥控」手动按，或回第①步换码组。", color = g.danger, fontSize = 12.sp, lineHeight = 19.sp)
                                    }

                                    Spacer(Modifier.height(16.dp))
                                    if (curStep.mode == "AUTO_KEYS") {
                                        GradientButton(
                                            text = if (seq.running) "正在发送，请稍候…" else "📱 手机自动执行这一步（${curStep.keys.size} 个键）",
                                            onClick = {
                                                controller.runSequence(scope, ir, selectedProfile, curStep.keys, curStep.delayMs, curStep.title) { msg ->
                                                    if (msg.startsWith("已发送")) completed[idx] = true
                                                    notify(msg + "，核对屏幕后点「下一步」")
                                                }
                                            },
                                            enabled = canRun && selectedProfile != null && missing.isEmpty() && !seq.running,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        GlassPill("🖐 这一步我自己拿遥控器按 / 遥控面板代按", onClick = { remoteOpen = true })
                                    } else {
                                        GradientButton(
                                            text = if (isLast) "✅ 全部步骤已完成，去连接电视 ADB ▶" else "🖐 我已完成这步，进入下一步 ▶",
                                            onClick = {
                                                completed[idx] = true
                                                if (!isLast) stepIndex = idx + 1 else stage = 2
                                            },
                                            enabled = canRun,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        if (!canRun) {
                                            Spacer(Modifier.height(4.dp))
                                            Text("请先勾选上方风险确认复选框", color = g.danger, fontSize = 11.sp)
                                        }
                                    }

                                    Spacer(Modifier.height(14.dp))
                                    if (curStep.mode == "AUTO_KEYS") {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            GradientButton("◀ 上一步", onClick = { if (idx > 0) stepIndex = idx - 1 }, enabled = idx > 0, modifier = Modifier.weight(1f))
                                            GradientButton(
                                                text = if (isLast) "去连接电视 ADB ▶" else "核对无误，下一步 ▶",
                                                onClick = {
                                                    completed[idx] = true
                                                    if (!isLast) stepIndex = idx + 1 else stage = 2
                                                },
                                                enabled = canRun,
                                                modifier = Modifier.weight(1.4f)
                                            )
                                        }
                                    } else {
                                        GradientButton("◀ 上一步", onClick = { if (idx > 0) stepIndex = idx - 1 }, enabled = idx > 0, modifier = Modifier.fillMaxWidth())
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))
                            TextButton(onClick = { showAllSteps = !showAllSteps }) {
                                Text(if (showAllSteps) "收起全部步骤清单 ▲" else "查看全部 $totalSteps 步清单（可点任意步跳转） ▼", color = g.secondary, fontSize = 12.sp)
                            }
                            if (showAllSteps) {
                                GlassCard {
                                    Column(Modifier.padding(10.dp)) {
                                        r.steps.forEachIndexed { i, s ->
                                            Row(
                                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                                    .background(if (i == idx) g.accent.copy(alpha = 0.12f) else Color.Transparent)
                                                    .clickable { stepIndex = i; showAllSteps = false }
                                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(if (completed[i] == true) "✓" else "${i + 1}", color = if (completed[i] == true) g.success else g.accent, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                                                Text(s.title, color = g.ink, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                                Text(if (s.mode == "AUTO_KEYS") "手机发" else "手动按", color = g.secondary, fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (r.isCustom) {
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { onDeleteCustomRoute(brand.id, r.id); selectedRouteId = routes.firstOrNull { !it.isCustom }?.id ?: routes.firstOrNull()?.id.orEmpty() }) { Text("删除此自定义方案", color = g.danger, fontSize = 12.sp) }
                        }
                    }
                }

                // ==================== 阶段 3：连接并永久保活 ====================
                2 -> {
                    GlassCard {
                        Column(Modifier.padding(18.dp)) {
                            Text("电视 ADB 已开启，最后一步连上它", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 19.sp)
                            Spacer(Modifier.height(12.dp))
                            Text("1. 确认手机和电视连在同一个 WiFi 下\n2. 在电视的「设置 → 关于本机 / 网络信息」里查到电视 IP（例如 192.168.1.50）\n3. 点下方按钮跳到「连接」页，填入 IP（端口一般填 5555）\n\n连上后想以后重启不掉 ADB，可去底部「设备」页开启「保持 ADB 永久开启」。", color = g.ink, fontSize = 14.sp, lineHeight = 24.sp)
                            Spacer(Modifier.height(16.dp))
                            GradientButton("⇄ 去连接电视 ADB", onClick = onGoConnect, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(8.dp))
                            GlassPill("◀ 返回第 ② 步再检查一下", onClick = { stage = 1 })
                        }
                    }
                }
            }

            Spacer(Modifier.height(40.dp))
        }
    }

    // 切换方案弹窗（替代原来一排胶囊，选择更清楚）
    if (showRoutesDialog) {
        AlertDialog(
            onDismissRequest = { showRoutesDialog = false },
            title = { Text("选择开启方案（优先选普通设置路线）") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    routes.forEach { r ->
                        val isSel = r.id == route?.id
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSel) g.accent.copy(alpha = 0.12f) else g.cardStrong,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable {
                                selectedRouteId = r.id; stepIndex = 0; showRoutesDialog = false
                            }
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text((if (isSel) "✓ " else "") + r.title, color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    val (tag, col) = when (r.riskLevel) {
                                        "FACTORY" -> "高风险" to g.danger
                                        "CAUTION" -> "需谨慎" to g.warning
                                        else -> "推荐" to g.success
                                    }
                                    Text(tag, color = col, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                Text(r.subtitle, color = g.secondary, fontSize = 11.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRoutesDialog = false }) { Text("关闭") } }
        )
    }

    if (showProfilesDialog) {
        var profileQuery by remember { mutableStateOf("") }
        val filteredProfiles = remember(profiles, profileQuery) {
            val q = profileQuery.trim()
            if (q.isEmpty()) profiles else profiles.filter {
                it.label.contains(q, true) || it.id.contains(q, true) || it.source.contains(q, true)
            }
        }
        AlertDialog(
            onDismissRequest = { showProfilesDialog = false },
            title = { Text("手动选择红外码组") },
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
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        item(key = "dialog_tip") {
                            Text("提示：点「试↑」只发一次方向键测试，不乱改电视设置。当前显示 ${filteredProfiles.size} / ${profiles.size} 组。", color = g.secondary, fontSize = 11.sp)
                        }
                        items(filteredProfiles, key = { it.id }) { p ->
                            val isSel = p.id == selectedProfile?.id
                            Surface(
                                shape = RoundedCornerShape(16.dp), color = if (isSel) g.accent.copy(alpha = 0.13f) else g.cardStrong,
                                modifier = Modifier.fillMaxWidth().clickable { controller.cancelPendingSingles(); repo.selectProfile(brand.id, p.id); showProfilesDialog = false }
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text((if (isSel) "✓ " else "") + p.label, color = g.ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text("${p.buttons.size} 键 · ${p.protocols.joinToString("/")} · ${p.source}", color = g.secondary, fontSize = 11.sp)
                                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(onClick = { controller.cancelPendingSingles(); controller.sendSingle(scope, ir, p, "UP", notify, logRepo = repo) }) { Text("试 ↑", fontSize = 12.sp) }
                                        TextButton(onClick = { controller.cancelPendingSingles(); controller.sendSingle(scope, ir, p, "OK", notify, logRepo = repo) }) { Text("试 OK", fontSize = 12.sp) }
                                    }
                                }
                            }
                        }
                        if (filteredProfiles.isEmpty()) {
                            item(key = "empty_tip") { Text("没有匹配「$profileQuery」的码组，换个关键词试试。", color = g.secondary, fontSize = 12.sp) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showProfilesDialog = false }) { Text("完成") } }
        )
    }

    if (showAutoFind && profiles.isNotEmpty()) {
        val cur = autoFindCandidates.getOrNull(if (autoFindCandidates.isEmpty()) 0 else autoFindIdx % autoFindCandidates.size)
        AlertDialog(
            onDismissRequest = { autoFindRunning = false; controller.cancelPendingSingles(); showAutoFind = false },
            title = { Text("自动帮你试遥控器（安全，不试电源键）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("手机对准电视。开启「自动逐组试」后，每 2 秒换一套码组发一次测试键（已默认「音量+」，看音量条即可）。一旦电视有反应，立刻点「暂停自动轮试」再按「电视有反应！」锁定。", fontSize = 13.sp, lineHeight = 20.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("VOL_UP" to "音量+", "UP" to "方向↑", "OK" to "OK键", "MENU" to "菜单键").forEach { (k, lbl) ->
                            FilterChip(selected = autoFindKey == k, onClick = { controller.cancelPendingSingles(); autoFindKey = k; autoFindIdx = 0 }, label = { Text(lbl, fontSize = 11.sp) })
                        }
                    }
                    if (cur == null) {
                        Text("当前没有包含该测试键的码组，请换一个测试键。", color = g.warning, fontSize = 12.sp)
                    } else {
                        Text("正在试第 ${(autoFindIdx % autoFindCandidates.size) + 1} 组 / 共 ${autoFindCandidates.size} 组", color = g.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(cur.label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { autoFindRunning = false; controller.cancelPendingSingles(); autoFindIdx = (autoFindIdx - 1 + autoFindCandidates.size) % autoFindCandidates.size }, modifier = Modifier.weight(1f)) { Text("上一组") }
                            OutlinedButton(onClick = { controller.cancelPendingSingles(); autoFindIdx = (autoFindIdx + 1) % autoFindCandidates.size }, modifier = Modifier.weight(1f)) { Text("手动下一组") }
                        }
                        Spacer(Modifier.height(4.dp))
                        GradientButton(if (autoFindRunning) "⏸ 暂停自动轮试（看完这组效果）" else "▶ 开始自动逐组试", onClick = {
                            if (!autoFindRunning) controller.cancelPendingSingles()
                            autoFindRunning = !autoFindRunning
                        }, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                if (cur != null) {
                    TextButton(onClick = {
                        autoFindRunning = false
                        controller.cancelPendingSingles()
                        repo.selectProfile(brand.id, cur.id)
                        showAutoFind = false
                        stage = 1
                        notify("已锁定码组：${cur.label}，直接开始第 ② 步")
                    }) { Text("✅ 电视有反应！锁定并进入开 ADB", fontWeight = FontWeight.Bold) }
                }
            },
            dismissButton = { TextButton(onClick = { autoFindRunning = false; controller.cancelPendingSingles(); showAutoFind = false }) { Text("关闭") } }
        )
    }

    if (remoteOpen) {
        ModalBottomSheet(onDismissRequest = { remoteOpen = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
                RemotePanel(profiles, selectedProfile, onSelectProfile = { repo.selectProfile(brand.id, it) }, controller = controller, ir = ir, notify = notify, brandId = brand.id, repo = repo)
            }
        }
    }
}
