package com.crystaladb.tv.ui

import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.scrcpy.ScrcpyManager
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.launch
import kotlin.math.max

@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ScrcpyPanel(adb: AdbManager, notify: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val g = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val mgr = remember { ScrcpyManager(ctx) }
    val running by mgr.running.collectAsState()
    val starting by mgr.starting.collectAsState()
    val status by mgr.statusText.collectAsState()
    val fps by mgr.fps.collectAsState()
    val videoSize by mgr.videoSize.collectAsState()

    var quality by remember { mutableStateOf(1) } // 0=流畅 1=均衡 2=高清
    var fpsLimit by remember { mutableStateOf(60) }
    var textInput by remember { mutableStateOf("") }
    val clipboard = remember { ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager }

    DisposableEffect(Unit) {
        onDispose { mgr.stop() }
    }

    GlassCard(contentPadding = PaddingValues(14.dp)) {
        Text("低延迟实时画面（scrcpy v5.2 硬解直投）", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Text(
            "直接点按画面即可触控电视；按住不动是长按；拖动即滑动。支持在下方直接打字输入中文/英文。",
            fontSize = 12.sp, color = g.secondary
        )
        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            val labels = listOf("流畅 720p", "均衡 960p", "高清 1280p")
            labels.forEachIndexed { idx, label ->
                FilterChip(
                    selected = quality == idx,
                    onClick = { quality = idx },
                    label = { Text(label, fontSize = 11.sp) },
                    enabled = !(running || starting),
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(30, 60).forEach { f ->
                FilterChip(
                    selected = fpsLimit == f,
                    onClick = { fpsLimit = f },
                    label = { Text("${f} 帧上限", fontSize = 11.sp) },
                    enabled = !(running || starting),
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            if (running) {
                AssistChip(onClick = {}, label = { Text("${fps} FPS", fontSize = 11.sp) })
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    if (running || starting) mgr.stop()
                    else {
                        scope.launch {
                            val (maxS, br) = when (quality) {
                                0 -> 720 to 4
                                1 -> 960 to 8
                                else -> 1280 to 12
                            }
                            mgr.start(adb.state.value.host, adb.state.value.port, maxS, br, fpsLimit)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = if (running || starting) g.danger else g.accent),
                modifier = Modifier.height(42.dp)
            ) {
                Icon(if (running || starting) Icons.Outlined.Close else Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (running) "停止投屏" else if (starting) "取消启动" else "开启实时投屏")
            }
            Spacer(Modifier.width(10.dp))
            Text(status, fontSize = 12.sp, color = g.secondary, modifier = Modifier.weight(1f))
        }

        Spacer(Modifier.height(12.dp))
        // Touchable video viewport preserving stream aspect ratio
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 180.dp, max = 320.dp)
                .background(Color.Black, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            val ratio = if (videoSize.second > 0) {
                val raw = videoSize.first.toFloat() / videoSize.second.toFloat()
                raw.coerceIn(0.3f, 4f)
            } else 1.5f

            Box(
                modifier = Modifier
                    .aspectRatio(ratio)
                    .align(Alignment.Center)
            ) {
                AndroidView(
                    factory = { context ->
                        SurfaceView(context).apply {
                            contentDescription = "scrcpy_video_view"
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    mgr.onSurfaceAvailable(holder.surface)
                                }
                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                    mgr.onSurfaceAvailable(holder.surface)
                                }
                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    mgr.onSurfaceDestroyed(holder.surface)
                                }
                            })
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val w = size.width.coerceAtLeast(1).toFloat()
                                val h = size.height.coerceAtLeast(1).toFloat()
                                var lastX = down.position.x / w
                                var lastY = down.position.y / h
                                mgr.injectTouch(0, lastX, lastY, 0L)
                                down.consume()
                                var isDown = true
                                try {
                                    while (isDown) {
                                        val event = awaitPointerEvent()
                                        val active = event.changes.firstOrNull { it.id == down.id && it.pressed }
                                            ?: event.changes.firstOrNull { it.pressed }
                                        if (active == null) {
                                            val last = event.changes.firstOrNull { it.id == down.id } ?: down
                                            lastX = last.position.x / w; lastY = last.position.y / h
                                            mgr.injectTouch(1, lastX, lastY, 0L)
                                            isDown = false
                                        } else {
                                            lastX = active.position.x / w; lastY = active.position.y / h
                                            mgr.injectTouch(2, lastX, lastY, 0L)
                                            active.consume()
                                        }
                                    }
                                } finally {
                                    if (isDown) mgr.injectTouch(1, lastX, lastY, 0L)
                                }
                            }
                        }
                )
            }
            if (!running) {
                Text("点击上方「开启实时投屏」\n支持 Android 5.0+ 所有电视/盒子（无需 root）", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }

        Spacer(Modifier.height(10.dp))
        FlowRowLite {
            OutlinedButton(onClick = { mgr.injectKey(android.view.KeyEvent.KEYCODE_HOME) }) { Text("主页") }
            OutlinedButton(onClick = { mgr.injectKey(android.view.KeyEvent.KEYCODE_BACK) }) { Text("返回") }
            OutlinedButton(onClick = { mgr.injectKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER) }) { Text("确认") }
            OutlinedButton(onClick = { mgr.injectKey(android.view.KeyEvent.KEYCODE_MENU) }) { Text("菜单") }
            OutlinedButton(onClick = { mgr.sendEmptyCommand(5) }) { Text("通知栏") }
            OutlinedButton(onClick = { mgr.sendEmptyCommand(7) }) { Text("收起面板") }
            OutlinedButton(onClick = { mgr.sendEmptyCommand(11) }) { Text("旋转") }
            OutlinedButton(onClick = { mgr.injectKey(android.view.KeyEvent.KEYCODE_POWER) }) { Text("电源") }
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = textInput,
                onValueChange = { textInput = it },
                modifier = Modifier.weight(1f),
                label = { Text("向电视输入文字（英文/数字直接注入）", fontSize = 12.sp) },
                singleLine = true
            )
            Spacer(Modifier.width(6.dp))
            Button(onClick = {
                if (textInput.isNotBlank()) {
                    mgr.injectText(textInput)
                    textInput = ""
                }
            }) { Text("输入") }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = {
            val clip = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
            if (!clip.isNullOrBlank()) {
                mgr.pasteClipboard(clip)
                notify("已把剪贴板文本推送到电视当前输入框")
            } else notify("手机剪贴板为空")
        }, modifier = Modifier.fillMaxWidth()) { Text("粘贴手机剪贴板到电视输入框") }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FlowRowLite(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content
    )
}
