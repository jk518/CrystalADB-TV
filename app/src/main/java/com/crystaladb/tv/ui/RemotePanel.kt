package com.crystaladb.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.data.*
import com.crystaladb.tv.ir.IrTransmitter
import com.crystaladb.tv.ui.theme.GlassCard
import com.crystaladb.tv.ui.theme.GlassPill
import com.crystaladb.tv.ui.theme.LocalGlassColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemotePanel(
    profiles: List<IrProfile>,
    profile: IrProfile?,
    onSelectProfile: (String) -> Unit,
    controller: GuideController,
    ir: IrTransmitter,
    notify: (String) -> Unit,
    modifier: Modifier = Modifier,
    brandId: String = profile?.brandId.orEmpty(),
    repo: Repository? = null
) {
    val g = LocalGlassColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var showDigits by remember { mutableStateOf(true) }
    var touchMode by remember { mutableStateOf(false) }
    var confirmPower by remember { mutableStateOf(false) }
    var showKeyFix by remember { mutableStateOf(false) }
    var fixKey by remember { mutableStateOf("VOL_UP") }
    var fixCandIdx by remember { mutableStateOf(0) }
    var digitOkJob by remember { mutableStateOf<Job?>(null) }

    val repoHaptic by repo?.remoteHapticEnabled?.collectAsState(initial = true) ?: remember { mutableStateOf(true) }
    val repoDigitOk by repo?.digitAutoOk?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
    val hapticOn = repo?.let { repoHaptic } ?: true
    val digitOk = repo?.let { repoDigitOk } ?: false

    fun press(key: String) {
        if (hapticOn) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        controller.sendSingle(scope, ir, profile, key, notify, logRepo = repo)
    }

    fun pressDigit(key: String) {
        press(key)
        digitOkJob?.cancel()
        if (digitOk && profile?.has("OK") == true) {
            digitOkJob = scope.launch {
                delay(1050L)
                press("OK")
            }
        }
    }

    if (confirmPower) {
        AlertDialog(
            onDismissRequest = { confirmPower = false },
            title = { Text("确认发送电源键？") },
            text = { Text("电源键可能关闭正在播放的电视，也可能唤醒待机电视。自动流程永远不会替你发送电源键。") },
            confirmButton = {
                TextButton(onClick = { confirmPower = false; press("POWER") }) { Text("发送一次", color = g.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmPower = false }) { Text("取消") } }
        )
    }

    if (showKeyFix && repo != null) {
        val candidates = remember(profiles, fixKey) { KeyRepair.candidates(profiles, fixKey) }
        val safeIdx = if (candidates.isEmpty()) 0 else fixCandIdx % candidates.size
        val curCand = candidates.getOrNull(safeIdx)
        val fixKeys = listOf("VOL_UP", "VOL_DOWN", "CH_UP", "CH_DOWN", "MUTE", "MENU", "HOME", "BACK", "EXIT", "OK", "UP", "DOWN", "LEFT", "RIGHT", "SOURCE", "SETTINGS", "POWER") + (0..9).map { "DIGIT_$it" }
        AlertDialog(
            onDismissRequest = { showKeyFix = false },
            title = { Text("单键修复 / 补齐按键") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("整套遥控器大部分好用、只有个别按键不灵时：选一个键，从本品牌所有码组里找该键的候选信号逐个试发，有反应后只替换这一个键并保存新码组（其余键不动）。", fontSize = 11.sp, color = g.secondary)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        fixKeys.forEach { k ->
                            GlassPill(IrKeys.shortLabel(k).take(5), selected = fixKey == k, onClick = { fixKey = k; fixCandIdx = 0 })
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    if (curCand == null) {
                        Text("当前所有码组里都没有「${IrKeys.label(fixKey)}」的脉冲。可先「换码组」看看，或用导入 .ir / 手造 NEC 码。", fontSize = 12.sp, color = g.warning)
                    } else {
                        Text("当前候选：第 ${safeIdx + 1} / ${candidates.size} 种信号", color = g.accent, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text("${curCand.frequency / 1000}kHz · ${curCand.pattern.size} 段脉冲 · 总长 ${curCand.pattern.sum()}µs", color = g.secondary, fontSize = 11.sp)
                        val donors = profiles.count { p -> p.buttons.any { it.key == fixKey && it.pattern == curCand.pattern } }
                        Text("该信号出现在 $donors 个码组中", color = g.secondary, fontSize = 11.sp)
                        Button(onClick = {
                            val probe = (profile ?: profiles.first()).copy(id = "probe_fix", label = "试键", buttons = listOf(curCand), isCustom = true)
                            controller.sendSingle(scope, ir, probe, fixKey, notify)
                        }, modifier = Modifier.fillMaxWidth()) { Text("▶ 对着电视发射这个「${IrKeys.shortLabel(fixKey)}」试试") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(onClick = { fixCandIdx = (safeIdx - 1 + candidates.size) % candidates.size }, modifier = Modifier.weight(1f), enabled = candidates.size > 1) { Text("上一候选", fontSize = 12.sp) }
                            OutlinedButton(onClick = { fixCandIdx = (safeIdx + 1) % candidates.size }, modifier = Modifier.weight(1f), enabled = candidates.size > 1) { Text("下一候选", fontSize = 12.sp) }
                        }
                        Text("提示：对准电视反复试不同候选；方向/音量键最安全，电源键候选请确认不是误触关机。", color = g.warning, fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                if (curCand != null) {
                    TextButton(onClick = {
                        val base = profile ?: profiles.firstOrNull()
                        if (base != null) {
                            val updated = KeyRepair.applyCandidate(base, fixKey, curCand)
                            repo.saveCustomProfile(updated, if (brandId.isNotBlank()) brandId else base.brandId)
                            notify("已保存修复后的码组并自动切换：${updated.label}")
                        }
                        showKeyFix = false
                    }) { Text("有反应！保存并切换", fontWeight = FontWeight.Bold, color = g.accent) }
                }
            },
            dismissButton = { TextButton(onClick = { showKeyFix = false }) { Text("关闭") } }
        )
    }

    GlassCard(modifier = modifier, radius = 28.dp) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("智能红外遥控器", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(profile?.label ?: "暂无可用码组", color = g.secondary, fontSize = 12.sp, maxLines = 1)
                }
                Spacer(Modifier.width(6.dp))
                GlassPill(if (touchMode) "切到键盘" else "触控模式", selected = touchMode, onClick = { touchMode = !touchMode })
            }

            // Settings strip borrowed from Mi Remote (按键震动 / 数字键后自动确认)
            if (repo != null) {
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlassPill("按键震动 ${if (hapticOn) "开" else "关"}", selected = hapticOn, onClick = { repo.setRemoteHapticEnabled(!repoHaptic) })
                    GlassPill("数字后补OK ${if (digitOk) "开" else "关"}", selected = digitOk, onClick = {
                        digitOkJob?.cancel()
                        repo.setDigitAutoOk(!repoDigitOk)
                    })
                    if (profiles.size > 1) {
                        GlassPill("🔧 单键修复/补键", onClick = { fixKey = "VOL_UP"; fixCandIdx = 0; showKeyFix = true })
                    }
                }
            }

            if (profiles.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    items(profiles, key = { it.id }) { p ->
                        val tag = when {
                            p.id.startsWith("cvia_") -> "国标兜底"
                            p.id.startsWith("p_mi_") -> "多键组"
                            p.id.startsWith("p_fl_") -> "实测组"
                            else -> "${p.buttons.size}键"
                        }
                        val cleanL = p.label.replace(Regex("（\\d+\\s*键.*）"), "").trim()
                        val shortL = if (cleanL.length > 15) cleanL.take(14) + "…" else cleanL
                        GlassPill(if (p.id == profile?.id) "✓ $tag｜$shortL" else "$tag｜$shortL", selected = p.id == profile?.id, onClick = {
                            controller.cancelPendingSingles()
                            onSelectProfile(p.id)
                        })
                    }
                }
            }
            if (!ir.hasEmitter) {
                Spacer(Modifier.height(8.dp))
                Text("本机未检测到红外发射硬件（模拟器/无红外面板正常显示），按钮可测试交互但不会发射红外。", color = g.warning, fontSize = 11.sp)
            }

            Spacer(Modifier.height(14.dp))
            if (touchMode) {
                // 小米式触控面板：点按确定、滑动方向、长按菜单
                TouchPadSurface(profile, controller, ir, scope, hapticOn, notify)
                Spacer(Modifier.height(14.dp))
                VolumeWheel(profile, controller, ir, scope, hapticOn, notify)
            } else {
                // 实体遥控器布局：顶部电源 / 静音 / 信源
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CircleBtn("电源", available = profile?.has("POWER") != false, size = 56.dp, danger = true, hapticOn = hapticOn, modifier = Modifier.weight(1f)) { confirmPower = true }
                    CircleBtn("静音", available = profile?.has("MUTE") != false, size = 56.dp, hapticOn = hapticOn, modifier = Modifier.weight(1f)) { press("MUTE") }
                    CircleBtn("信源", available = profile?.has("SOURCE") != false, size = 56.dp, hapticOn = hapticOn, modifier = Modifier.weight(1f)) { press("SOURCE") }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallRemoteKey("HOME", profile?.has("HOME") != false, hapticOn, Modifier.weight(1f)) { press("HOME") }
                    SmallRemoteKey("BACK", profile?.has("BACK") != false, hapticOn, Modifier.weight(1f)) { press("BACK") }
                    SmallRemoteKey("MENU", profile?.has("MENU") != false, hapticOn, Modifier.weight(1f)) { press("MENU") }
                    SmallRemoteKey("SETTINGS", profile?.has("SETTINGS") != false, hapticOn, Modifier.weight(1f)) { press("SETTINGS") }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallRemoteKey("EXIT", profile?.has("EXIT") != false, hapticOn, Modifier.weight(1f)) { press("EXIT") }
                    // Extra slot: settings/exit row with quick mute/vol hint
                    Box(Modifier.weight(2f), contentAlignment = Alignment.Center) {
                        Text(if (digitOk) "数字换台停顿 1 秒后自动补 OK" else "方向与音量支持长按连发", color = g.secondary, fontSize = 10.sp)
                    }
                }

                Spacer(Modifier.height(10.dp))
                // Rocker + circular D-pad cluster (Xiaomi style: left volume rocker, center ring, right channel rocker)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RockerBar("音量", "VOL_UP", "VOL_DOWN", profile, hapticOn, Modifier.weight(0.78f)) { k -> press(k) }
                    GlassRingDpad(profile, hapticOn, Modifier.weight(2.2f)) { k -> press(k) }
                    RockerBar("频道", "CH_UP", "CH_DOWN", profile, hapticOn, Modifier.weight(0.78f)) { k -> press(k) }
                }

                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("数字键换台（3×4 实体布局）", color = g.secondary, fontSize = 11.sp)
                    GlassPill(if (showDigits) "收起数字" else "展开数字", selected = showDigits, onClick = { showDigits = !showDigits })
                }
                if (showDigits) {
                    Spacer(Modifier.height(4.dp))
                    listOf(listOf("DIGIT_1", "DIGIT_2", "DIGIT_3"), listOf("DIGIT_4", "DIGIT_5", "DIGIT_6"), listOf("DIGIT_7", "DIGIT_8", "DIGIT_9")).forEach { row ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { key -> SmallRemoteKey(key, profile?.has(key) != false, hapticOn, Modifier.weight(1f)) { pressDigit(key) } }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallRemoteKey("MUTE", profile?.has("MUTE") != false, hapticOn, Modifier.weight(1f)) { press("MUTE") }
                        SmallRemoteKey("DIGIT_0", profile?.has("DIGIT_0") != false, hapticOn, Modifier.weight(1f)) { pressDigit("DIGIT_0") }
                        SmallRemoteKey("OK", profile?.has("OK") != false, hapticOn, Modifier.weight(1f), text = "确认 OK") { press("OK") }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("置灰键为当前码组未收录的按键，绝不乱发替代键。修复不灵的单个按键请点击上方「单键修复/补键」。", color = g.secondary, fontSize = 10.sp)
        }
    }
}

@Composable
private fun CircleBtn(text: String, available: Boolean, size: Dp, hapticOn: Boolean, modifier: Modifier = Modifier, danger: Boolean = false, onClick: () -> Unit) {
    val g = LocalGlassColors.current
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier.size(size).clip(CircleShape)
                .background(if (danger) g.danger.copy(alpha = 0.16f) else g.cardStrong)
                .alpha(if (available) 1f else 0.38f)
                .then(repeatPressModifier(available, false, hapticOn, onClick)),
            contentAlignment = Alignment.Center
        ) {
            Text(text, color = if (danger) g.danger else g.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun RockerBar(title: String, upKey: String, downKey: String, profile: IrProfile?, hapticOn: Boolean, modifier: Modifier, onPress: (String) -> Unit) {
    val g = LocalGlassColors.current
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(36.dp)).background(g.cardStrong),
        ) {
            Column {
                Box(
                    Modifier.fillMaxWidth().height(52.dp).alpha(if (profile?.has(upKey) != false) 1f else 0.35f).then(repeatPressModifier(profile?.has(upKey) != false, true, hapticOn) { onPress(upKey) }),
                    contentAlignment = Alignment.Center
                ) { Text("＋", color = g.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
                Box(Modifier.fillMaxWidth().height(1.dp).background(g.secondary.copy(alpha = 0.2f)))
                Box(
                    Modifier.fillMaxWidth().height(52.dp).alpha(if (profile?.has(downKey) != false) 1f else 0.35f).then(repeatPressModifier(profile?.has(downKey) != false, true, hapticOn) { onPress(downKey) }),
                    contentAlignment = Alignment.Center
                ) { Text("－", color = g.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(title, color = g.secondary, fontSize = 10.sp)
    }
}

@Composable
private fun GlassRingDpad(profile: IrProfile?, hapticOn: Boolean, modifier: Modifier, onPress: (String) -> Unit) {
    val g = LocalGlassColors.current
    Box(
        modifier = modifier.aspectRatio(1f).clip(CircleShape)
            .background(Brush.linearGradient(listOf(g.cardStrong, g.accent.copy(alpha = 0.14f), g.cardStrong))),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            RemoteDisc("↑", profile?.has("UP") != false, 46.dp, hapticOn) { onPress("UP") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RemoteDisc("←", profile?.has("LEFT") != false, 46.dp, hapticOn) { onPress("LEFT") }
                Box(
                    modifier = Modifier.size(60.dp).clip(CircleShape)
                        .background(Brush.linearGradient(listOf(g.accent, g.accent2)))
                        .alpha(if (profile?.has("OK") != false) 1f else 0.35f)
                        .then(repeatPressModifier(profile?.has("OK") != false, false, hapticOn) { onPress("OK") }),
                    contentAlignment = Alignment.Center
                ) { Text("OK", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp) }
                RemoteDisc("→", profile?.has("RIGHT") != false, 46.dp, hapticOn) { onPress("RIGHT") }
            }
            RemoteDisc("↓", profile?.has("DOWN") != false, 46.dp, hapticOn) { onPress("DOWN") }
        }
    }
}

@Composable
private fun TouchPadSurface(profile: IrProfile?, controller: GuideController, ir: IrTransmitter, scope: kotlinx.coroutines.CoroutineScope, hapticOn: Boolean, notify: (String) -> Unit) {
    val g = LocalGlassColors.current
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = Modifier.fillMaxWidth().height(210.dp).clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(listOf(g.accent.copy(alpha = 0.12f), g.cardStrong, g.accent2.copy(alpha = 0.10f))))
            .pointerInput(profile?.id, hapticOn) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var swiped = false
                    var longFired = false
                    val startPos: Offset = down.position
                    var lastTrigger = startPos
                    val lpJob = scope.launch {
                        delay(680L)
                        if (!swiped) {
                            longFired = true
                            if (hapticOn) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            controller.sendSingle(scope, ir, profile, "MENU", notify)
                        }
                    }
                    while (true) {
                        val ev = awaitPointerEvent()
                        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val cur = change.position
                        val dx = cur.x - startPos.x
                        val dy = cur.y - startPos.y
                        if (!swiped && (abs(dx) > 48f || abs(dy) > 48f)) {
                            swiped = true
                            lpJob.cancel()
                            if (hapticOn) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val k = if (abs(dx) > abs(dy)) (if (dx > 0) "RIGHT" else "LEFT") else (if (dy > 0) "DOWN" else "UP")
                            controller.sendSingle(scope, ir, profile, k, notify)
                            lastTrigger = cur
                        } else if (swiped) {
                            val dx2 = cur.x - lastTrigger.x
                            val dy2 = cur.y - lastTrigger.y
                            if (abs(dx2) > 110f || abs(dy2) > 110f) {
                                val k = if (abs(dx2) > abs(dy2)) (if (dx2 > 0) "RIGHT" else "LEFT") else (if (dy2 > 0) "DOWN" else "UP")
                                controller.sendSingle(scope, ir, profile, k, notify)
                                lastTrigger = cur
                            }
                        }
                    }
                    lpJob.cancel()
                    if (!swiped && !longFired) {
                        if (hapticOn) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        controller.sendSingle(scope, ir, profile, "OK", notify)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("触控模式", color = g.accent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Text("点按＝OK · 上下左右滑动＝方向 · 长按＝菜单", color = g.secondary, fontSize = 12.sp)
        }
    }
}

private fun ringAngleDegrees(pos: Offset, cx: Float, cy: Float): Float =
    Math.toDegrees(atan2((pos.y - cy).toDouble(), (pos.x - cx).toDouble())).toFloat()

@Composable
private fun VolumeWheel(profile: IrProfile?, controller: GuideController, ir: IrTransmitter, scope: kotlinx.coroutines.CoroutineScope, hapticOn: Boolean, notify: (String) -> Unit) {
    val g = LocalGlassColors.current
    val haptic = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(14.dp)).background(g.cardStrong)
                .then(repeatPressModifier(profile?.has("VOL_DOWN") != false, true, hapticOn) {
                    controller.sendSingle(scope, ir, profile, "VOL_DOWN", notify)
                }),
            contentAlignment = Alignment.Center
        ) { Text("音量 -", color = g.ink, fontSize = 13.sp) }
        Box(
            modifier = Modifier.size(112.dp).clip(CircleShape)
                .background(Brush.sweepGradient(listOf(g.accent, g.accent2, g.accent)))
                .pointerInput(profile?.id, hapticOn) {
                    var prevAngle = Float.NaN
                    var accum = 0f
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        prevAngle = ringAngleDegrees(down.position, size.width / 2f, size.height / 2f)
                        accum = 0f
                        while (true) {
                            val ev = awaitPointerEvent()
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val curA = ringAngleDegrees(change.position, size.width / 2f, size.height / 2f)
                            val delta = ((curA - prevAngle + 540f) % 360f) - 180f
                            prevAngle = curA
                            accum += delta
                            while (accum >= 28f) {
                                accum -= 28f
                                if (hapticOn) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                controller.sendSingle(scope, ir, profile, "VOL_UP", notify)
                            }
                            while (accum <= -28f) {
                                accum += 28f
                                if (hapticOn) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                controller.sendSingle(scope, ir, profile, "VOL_DOWN", notify)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.size(80.dp).clip(CircleShape).background(g.cardStrong), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("转圈调音量", color = g.ink, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text("顺+ / 逆-", color = g.secondary, fontSize = 9.sp)
                }
            }
        }
        Box(
            Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(14.dp)).background(g.cardStrong)
                .then(repeatPressModifier(profile?.has("VOL_UP") != false, true, hapticOn) {
                    controller.sendSingle(scope, ir, profile, "VOL_UP", notify)
                }),
            contentAlignment = Alignment.Center
        ) { Text("音量 +", color = g.ink, fontSize = 13.sp) }
    }
}

@Composable
private fun repeatPressModifier(available: Boolean, repeatEnabled: Boolean, hapticOn: Boolean, onPressKey: () -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val currentOnPress by rememberUpdatedState(onPressKey)
    return if (!available || !repeatEnabled) {
        Modifier.clickable(enabled = available) { currentOnPress() }
    } else {
        Modifier.pointerInput(available) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                currentOnPress()
                val repeatJob: Job = scope.launch {
                    delay(420)
                    while (true) {
                        currentOnPress()
                        delay(115)
                    }
                }
                var released = false
                while (!released) {
                    val ev = awaitPointerEvent()
                    val stillPressed = ev.changes.any { it.pressed }
                    if (!stillPressed) {
                        released = true
                        down.consume()
                    }
                }
                repeatJob.cancel()
            }
        }
    }
}

@Composable
private fun RemoteDisc(text: String, available: Boolean, size: Dp, hapticOn: Boolean, onClick: () -> Unit) {
    val g = LocalGlassColors.current
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(g.cardStrong)
            .alpha(if (available) 1f else 0.4f)
            .then(repeatPressModifier(available, true, hapticOn, onClick)),
        contentAlignment = Alignment.Center
    ) { Text(text, color = g.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun SmallRemoteKey(key: String, available: Boolean, hapticOn: Boolean, modifier: Modifier, danger: Boolean = false, text: String? = null, onClick: () -> Unit) {
    val g = LocalGlassColors.current
    val label = text ?: when (key) {
        "HOME" -> "主页"; "BACK" -> "返回"; "MENU" -> "菜单"; "SETTINGS" -> "设置"; "SOURCE" -> "信源"; "EXIT" -> "退出"
        "VOL_UP" -> "音量+"; "VOL_DOWN" -> "音量-"; "CH_UP" -> "频道+"; "CH_DOWN" -> "频道-"; "MUTE" -> "静音"; "POWER" -> "电源"
        "OK" -> "确认 OK"
        else -> IrKeys.label(key).replace("数字 ", "")
    }
    val repeatEnabled = key in setOf("VOL_UP", "VOL_DOWN", "CH_UP", "CH_DOWN")
    Box(
        modifier = modifier.height(42.dp).clip(RoundedCornerShape(14.dp))
            .background(if (danger) g.danger.copy(alpha = 0.14f) else g.cardStrong)
            .alpha(if (available) 1f else 0.4f)
            .then(repeatPressModifier(available, repeatEnabled, hapticOn, onClick)),
        contentAlignment = Alignment.Center
    ) { Text(label, color = if (danger) g.danger else g.ink, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}
