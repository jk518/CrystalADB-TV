package com.crystaladb.tv.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.crystaladb.tv.data.QrShareCodec
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ui.theme.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun CodeBundleCard(repo: Repository, notify: (String) -> Unit) {
    val g = LocalGlassColors.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val customProfiles by repo.customProfiles.collectAsState()
    var urlText by remember { mutableStateOf("") }
    var selectedProfileId by remember { mutableStateOf("") }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var qrPayloadLen by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }

    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull() }
            if (text.isNullOrBlank()) notify("未能读取所选文件")
            else runCatching { repo.importCodeBundleJson(text) }.fold({ notify("已从文件导入 $it 组码") }, { notify("码库解析失败：${it.message}") })
        }
    }

    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(repo.exportCodeBundleJson().toByteArray(Charsets.UTF_8)) } ?: error("无法写入")
                }
            }.fold({ notify("自定义码库 JSON 已导出") }, { notify("导出失败：${it.message}") })
        }
    }

    val scanFromGallery = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                runCatching {
                    val stream = ctx.contentResolver.openInputStream(uri) ?: error("无法读取图片")
                    val raw = BitmapFactory.decodeStream(stream) ?: error("图片解码失败")
                    val w = raw.width; val h = raw.height
                    val pixels = IntArray(w * h)
                    raw.getPixels(pixels, 0, w, 0, 0, w, h)
                    val source = RGBLuminanceSource(w, h, pixels)
                    val reader = MultiFormatReader()
                    val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
                    val result = runCatching { reader.decode(BinaryBitmap(HybridBinarizer(source)), hints) }.getOrElse {
                        reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), hints)
                    }
                    result.text
                }
            }
            decoded.fold(
                onSuccess = { text ->
                    runCatching {
                        val json = QrShareCodec.decompressText(text)
                        repo.importCodeBundleJson(json)
                    }.fold({ n -> notify("扫码成功！已导入 $n 组红外码") }, { notify("二维码不是有效的本助手码库：${it.message}") })
                },
                onFailure = { notify("未从该图片中识别到二维码") }
            )
        }
    }

    GlassCard {
        Column(Modifier.padding(18.dp)) {
            Text("码库热更新与二维码分享", color = g.ink, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("可把电视遥控器码组分享给同样有机顶盒/电视的朋友；或从自建链接批量更新自定义码库。", color = g.secondary, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = urlText, onValueChange = { urlText = it },
                    label = { Text("码库 JSON 下载链接（https://…）", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f), singleLine = true
                )
                Spacer(Modifier.width(6.dp))
                Button(enabled = !busy && urlText.startsWith("http"), onClick = {
                    busy = true
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                val conn = URL(urlText.trim()).openConnection() as HttpURLConnection
                                conn.connectTimeout = 10_000; conn.readTimeout = 15_000
                                conn.setRequestProperty("User-Agent", "TV-ADB-Helper/1.1")
                                conn.inputStream.use { it.bufferedReader(Charsets.UTF_8).readText() }.also { conn.disconnect() }
                            }
                        }
                        busy = false
                        res.fold(
                            onSuccess = { txt -> runCatching { repo.importCodeBundleJson(txt) }.fold({ notify("热更新成功：合并 $it 组码") }, { notify("下载内容不是有效码库：${it.message}") }) },
                            onFailure = { notify("下载失败：${it.message}") }
                        )
                    }
                }) { Text("更新", fontSize = 12.sp) }
            }

            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassPill("从文件导入码库", onClick = { importFile.launch("application/json") })
                GlassPill("导出自定义码库", onClick = { exportFile.launch("crystal_ir_bundle.json") })
                GlassPill("相册识别码组二维码", onClick = { scanFromGallery.launch("image/*") })
            }

            Spacer(Modifier.height(10.dp))
            if (customProfiles.isEmpty()) {
                Text("当前还没有自定义码组。在品牌页导入 .ir 或「手造 NEC 码」保存后，即可在这里生成二维码分享给朋友。", color = g.secondary, fontSize = 11.sp)
            } else {
                Text("选择要分享的自定义码组（只编码脉冲数据，离线生成）：", color = g.ink, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    customProfiles.take(20).forEach { p ->
                        GlassPill(p.label.take(14), selected = selectedProfileId == p.id, onClick = { selectedProfileId = p.id })
                    }
                }
                Spacer(Modifier.height(6.dp))
                Button(onClick = {
                    val p = customProfiles.firstOrNull { it.id == selectedProfileId } ?: customProfiles.first()
                    selectedProfileId = p.id
                    val exported = runCatching { JSONObject(repo.exportCodeBundleJson()) }.getOrNull()
                    val arr: JSONArray = exported?.optJSONArray("profiles") ?: JSONArray()
                    var target: JSONObject? = null
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i)
                        if (o != null && o.optString("id") == p.id) { target = o; break }
                    }
                    if (target == null) { notify("码组序列化失败"); return@Button }
                    target.put("brandId", p.brandId)
                    val single = JSONObject().put("format", "crystal-ir-bundle").put("version", 1).put("profiles", JSONArray().put(target)).toString()
                    val compressed = QrShareCodec.compressText(single)
                    qrPayloadLen = compressed.toByteArray(Charsets.UTF_8).size
                    if (qrPayloadLen > 2850) {
                        notify("该码组按键过多，压缩后仍超出单张二维码容量，请改用「导出自定义码库」文件分享")
                        return@Button
                    }
                    runCatching {
                        val hints = mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 1)
                        val matrix = QRCodeWriter().encode(compressed, BarcodeFormat.QR_CODE, 640, 640, hints)
                        val bmp = Bitmap.createBitmap(640, 640, Bitmap.Config.RGB_565)
                        for (y in 0 until 640) for (x in 0 until 640) {
                            bmp.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                        }
                        qrBitmap = bmp
                    }.onFailure { notify("二维码绘制失败：${it.message}") }
                }) { Text("生成选中码组二维码", fontSize = 13.sp) }

                qrBitmap?.let { bmp ->
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(bmp.asImageBitmap(), contentDescription = "红外码组二维码", modifier = Modifier.size(230.dp))
                    }
                    Text("把此图发给朋友保存后，让对方在本页点「相册识别码组二维码」选中此图即可一键导入（压缩码长 $qrPayloadLen B）", color = g.secondary, fontSize = 11.sp)
                    Spacer(Modifier.height(6.dp))
                    GlassPill("保存二维码图片到相册/分享", onClick = {
                        scope.launch {
                            runCatching {
                                val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
                                val f = File(dir, "ir_code_${System.currentTimeMillis()}.png")
                                withContext(Dispatchers.IO) { f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "image/png"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                ctx.startActivity(Intent.createChooser(intent, "分享码组二维码").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        }
                    })
                }
            }
        }
    }
}
