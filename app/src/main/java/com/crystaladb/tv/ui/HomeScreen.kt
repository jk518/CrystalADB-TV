package com.crystaladb.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.adb.AdbState
import com.crystaladb.tv.data.BrandInfo
import com.crystaladb.tv.data.SavedDevice
import com.crystaladb.tv.ir.IrTransmitter
import com.crystaladb.tv.ui.theme.*

@Composable
fun HomeScreen(
    brands: List<BrandInfo>,
    genericBrand: BrandInfo?,
    ir: IrTransmitter,
    adbState: AdbState,
    savedDevices: List<SavedDevice>,
    onOpenBrand: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onGoConnect: () -> Unit,
    onGoToolbox: () -> Unit,
    onOpenCustomIr: () -> Unit,
    onOpenOneClick: () -> Unit,
    onOpenAppStore: () -> Unit
) {
    val g = LocalGlassColors.current
    var filter by remember { mutableStateOf("全部") }
    var query by remember { mutableStateOf("") }
    val filtered = remember(brands, filter, query) {
        brands.filter { b ->
            val okFilter = when (filter) {
                "全部" -> true
                "国内品牌" -> b.category == "国内"
                "海外品牌" -> b.category == "海外"
                "多码组品牌" -> b.profiles.size >= 5
                else -> true
            }
            val q = query.trim()
            val okQuery = q.isBlank() || b.name.contains(q, true) || b.subtitle.contains(q, true) || b.id.contains(q, true) || b.tags.any { it.contains(q, true) }
            okFilter && okQuery
        }
    }
    val withCodes = brands.count { it.profiles.isNotEmpty() }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("电视ADB开启助手", color = g.ink, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    Text("红外引导开启 · 实时投屏 · ADB 工具箱", color = g.secondary, fontSize = 12.sp)
                }
                GlassPill("⚙ 设置", onClick = onOpenSettings)
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            Box(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp))
                    .background(Brush.linearGradient(listOf(Color(0xE62F6BFF), Color(0xD900AFCB), Color(0xC97C6BFF))))
                    .padding(22.dp)
            ) {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SurfaceBadge(if (ir.hasEmitter) "● 红外可用" else "○ 无红外硬件")
                        SurfaceBadge(if (adbState.connected) "● ADB 已连接" else "○ ADB 未连接")
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("让手机红外带你开启电视 ADB", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text("先安全试码匹配遥控器，再按分步配方操作。每一步都由你确认屏幕，绝不盲闯工厂菜单。已开启 ADB 后可一键开启永久保持。", color = Color(0xE6FFFFFF), fontSize = 13.sp, lineHeight = 20.sp)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.24f))) {
                            Text("${brands.size} 个品牌入口", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                        Box(Modifier.clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.24f))) {
                            Text("离线码库 · 永久保活", color = Color.White, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                    }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            GlassCard(onClick = onOpenOneClick) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("⚡ 一键智能开启电视 ADB", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(g.accent)) {
                            Text("立即体验 →", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("自动搜同一 WiFi 下的电视并识别品牌 · 先试 0 红外直连 · 再自动连发开启宏 · 后台嗅探端口一通自动连接并永久保活", color = g.secondary, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            GlassCard(onClick = onOpenAppStore) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("🛍 电视应用仓库", color = g.ink, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(g.accent2)) {
                            Text("装电视 →", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("直播 / 点播 / 红果短剧 / 电视桌面 · 从原作者 Release 实时拉最新版 · 自动匹配电视 CPU 架构 · 一键安装、升级与拉起", color = g.secondary, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }

        if (adbState.connected) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                GlassCard(onClick = onGoToolbox) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("已连接：${adbState.model.ifBlank { adbState.host }}", color = g.ink, fontWeight = FontWeight.SemiBold)
                            Text("Android ${adbState.androidRelease} · 点这里进入工具箱/永久保活", color = g.secondary, fontSize = 12.sp)
                        }
                        Text("进入 →", color = g.accent, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton("直接连接 ADB", onClick = onGoConnect, modifier = Modifier.weight(1f))
                    GlassPill("导入 / 自定义红外码", onClick = onOpenCustomIr, modifier = Modifier.weight(1f).wrapContentHeight())
                }
                Spacer(Modifier.height(14.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("全部", "国内品牌", "海外品牌", "多码组品牌").forEach { f ->
                        item(key = f) { GlassPill(f, selected = filter == f, onClick = { filter = f }) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("搜索品牌中英文或型号，如 创维、三星、Hisense", fontSize = 13.sp) },
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = g.cardStrong, unfocusedContainerColor = g.card,
                        focusedBorderColor = g.accent.copy(alpha = 0.5f), unfocusedBorderColor = g.accent.copy(alpha = 0.32f),
                        focusedTextColor = g.ink, unfocusedTextColor = g.ink
                    )
                )
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("选择电视品牌", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    Text("内置码覆盖 $withCodes 个", color = g.secondary, fontSize = 12.sp)
                }
            }
        }

        items(filtered, key = { it.id }, span = { GridItemSpan(1) }) { b ->
            BrandCard(b) { onOpenBrand(b.id) }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                genericBrand?.let { gb ->
                    Spacer(Modifier.height(4.dp))
                    GlassCard(onClick = { onOpenBrand(gb.id) }) {
                        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            BrandBadge(gb.short.take(2), gb.accent)
                            Column(Modifier.weight(1f)) {
                                Text("未列出的安卓电视 / 杂牌盒子 · 通用兜底", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text("所有未收录机型都可以用这里的标准安卓路线，或导入 .ir 码组。", color = g.secondary, fontSize = 12.sp)
                            }
                            Text("›", color = g.accent, fontSize = 26.sp)
                        }
                    }
                }

                if (savedDevices.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    SectionHeader("最近连接过的设备", "仅在你主动点击后才会连接")
                    savedDevices.take(3).forEach { d ->
                        GlassCard(Modifier.padding(bottom = 8.dp), onClick = onGoConnect) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(if (d.alias.isBlank()) d.endpoint else "${d.alias}  ·  ${d.endpoint}", color = g.ink, fontSize = 14.sp)
                                Text("去连接", color = g.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("红外码数据来源：小米公开红外兼容码库、Flipper-IRDB (CC0 1.0) 社区型号实测码、T/CVIA 142-2024 国标通用兜底码与康佳官方码表；跨品牌同系参考码（如卡萨帝参考海尔、realme 参考一加/OPPO 协议）均已明确标注。三星 Tizen、LG webOS、Roku 及蓝牙遥控机型请配合手动/ADB 路线。请在可信 WiFi 下开启 ADB，用完后及时关闭。", color = g.secondary, fontSize = 11.sp, lineHeight = 17.sp)
                Spacer(Modifier.height(30.dp))
            }
        }
    }
}

@Composable
private fun SurfaceBadge(text: String) {
    Box(Modifier.background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(50))) {
        Text(text, color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
    }
}

@Composable
private fun BrandCard(b: BrandInfo, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val g = LocalGlassColors.current
    GlassCard(modifier = modifier.fillMaxWidth().height(148.dp), onClick = onClick) {
        Column(Modifier.padding(14.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                BrandBadge(b.short.take(2), b.accent, size = 40.dp)
                Text(if (b.profiles.isEmpty()) "手动" else "${b.profiles.size} 码组", color = if (b.profiles.isEmpty()) g.warning else g.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(9.dp))
            Text(b.name, color = g.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text(b.subtitle, color = g.secondary, fontSize = 10.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp)
        }
    }
}
