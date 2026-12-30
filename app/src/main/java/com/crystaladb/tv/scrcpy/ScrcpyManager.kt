package com.crystaladb.tv.scrcpy

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.stream.AdbStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Minimal scrcpy v5.2 client speaking directly over Kadb's multiplexed ADB streams.
 * Uses synchronous MediaCodec on two dedicated threads (input feeder + output drainer)
 * to avoid mixing async callbacks with dequeueInputBuffer.
 */
class ScrcpyManager(private val context: Context) {
    data class SessionInfo(val host: String, val port: Int)

    val running = MutableStateFlow(false)
    val starting = MutableStateFlow(false)
    val statusText = MutableStateFlow("未启动实时投屏")
    val fps = MutableStateFlow(0)
    val videoSize = MutableStateFlow(0 to 0)
    val surfaceReady = MutableStateFlow(false)

    private var surface: Surface? = null
    private val surfaceDeferred = AtomicReference<CompletableDeferred<Surface>?>(null)

    fun onSurfaceAvailable(s: Surface) {
        surface = s
        surfaceReady.value = s.isValid
        if (s.isValid) surfaceDeferred.getAndSet(null)?.complete(s)
    }

    fun onSurfaceDestroyed(s: Surface) {
        if (surface === s) surface = null
        surfaceReady.value = false
    }

    private val sessionGen = AtomicLong(0)
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var scope: CoroutineScope? = null
    private var kadb: Kadb? = null
    private var videoKadb: Kadb? = null
    private var controlKadb: Kadb? = null
    private var serverStream: AdbStream? = null
    private var videoStream: AdbStream? = null
    private var controlStream: AdbStream? = null
    private var codec: MediaCodec? = null
    private var codecDone = AtomicBoolean(false)
    private val ctrlLock = Any()

    // Physical display size from `wm size`; video frame size is tracked separately for touch mapping.
    @Volatile private var devWidth: Int = 1080
    @Volatile private var devHeight: Int = 1920
    @Volatile private var frameW: Int = 0
    @Volatile private var frameH: Int = 0
    @Volatile private var headerSet: Boolean = false
    @Volatile private var intentionalStop = false

    suspend fun start(host: String, port: Int, maxSize: Int = 1280, bitRateMbps: Int = 8, fpsLimit: Int = 60) = withContext(Dispatchers.IO) {
        val gen = sessionGen.incrementAndGet()
        intentionalStop = false
        starting.value = true
        running.value = false
        fps.value = 0
        frameW = 0; frameH = 0; headerSet = false
        stopResources()
        codecDone.set(false)

        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch { runSession(gen, sc, host, port, maxSize, bitRateMbps, fpsLimit) }
        Unit
    }

    fun stop() {
        intentionalStop = true
        sessionGen.incrementAndGet()
        starting.value = false
        running.value = false
        fps.value = 0
        statusText.value = "已停止"
        cleanupScope.launch { stopResources() }
    }

    /** Must only be called from Dispatchers.IO. Stops shared resource references atomically. */
    private fun stopResources() {
        val v: AdbStream?; val c: AdbStream?; val s: AdbStream?; val k: Kadb?; val vk: Kadb?; val ck: Kadb?; val mc: MediaCodec?; val sc: CoroutineScope?
        synchronized(this) {
            v = videoStream; videoStream = null
            c = controlStream; controlStream = null
            s = serverStream; serverStream = null
            k = kadb; kadb = null
            vk = videoKadb; videoKadb = null
            ck = controlKadb; controlKadb = null
            mc = codec; codec = null
            sc = scope; scope = null
        }
        codecDone.set(true)
        runCatching { v?.close() }
        runCatching { c?.close() }
        runCatching { s?.close() }
        runCatching { mc?.stop() }
        runCatching { mc?.release() }
        runCatching { vk?.close() }
        runCatching { ck?.close() }
        runCatching { k?.close() }
        sc?.cancel()
        surfaceReady.value = false
    }

    private fun isAlive(gen: Long, sc: CoroutineScope): Boolean =
        running.value && sessionGen.get() == gen && !intentionalStop && sc.isActive && !codecDone.get()

    private suspend fun runSession(gen: Long, sc: CoroutineScope, host: String, port: Int, maxSize: Int, bitRateMbps: Int, fpsLimit: Int) {
        val serverLog = StringBuffer()
        try {
            statusText.value = "正在建立 ADB 连接 $host:$port …"
            val k = Kadb.create(host, port, 8_000, 20_000)
            synchronized(this) { kadb = k }
            val echo = k.shell("echo scrcpy_probe")
            if (!echo.allOutput.contains("scrcpy_probe")) throw IllegalStateException("ADB 握手未通过，请允许调试授权")

            statusText.value = "正在推送 scrcpy v5.2 服务端到设备…"
            val jarFile = File(context.cacheDir, "scrcpy-server-v5.2.jar")
            if (!jarFile.exists() || jarFile.length() != 734678L) {
                context.assets.open("scrcpy-server").use { input -> jarFile.outputStream().use { input.copyTo(it) } }
            }
            val remoteJar = "/data/local/tmp/crystal_scrcpy_server.jar"
            k.shell("pkill -f com.genymobile.scrcpy.Server 2>/dev/null; true")
            k.push(jarFile, remoteJar)
            k.shell("chmod 0644 $remoteJar")

            val wmOut = k.shell("wm size").allOutput
            val matches = Regex("""(\d+)x(\d+)""").findAll(wmOut).toList()
            val chosen = matches.lastOrNull()?.groupValues
            if (chosen != null) {
                devWidth = chosen[1].toInt()
                devHeight = chosen[2].toInt()
            }

            val scid = (System.currentTimeMillis() % 0x7FFFFFF0L).toInt()
            val socketName = "scrcpy_" + scid.toString(16).padStart(8, '0')
            val args = listOf(
                "5.2",
                "scid=${Integer.toHexString(scid)}",
                "log_level=info",
                "video=true",
                "audio=false",
                "control=true",
                "tunnel_forward=true",
                "send_dummy_byte=false",
                "send_device_meta=false",
                "video_codec=h264",
                "max_size=$maxSize",
                "video_bit_rate=${bitRateMbps * 1_000_000}",
                "max_fps=$fpsLimit",
                "cleanup=false",
                "power_on=true",
                "clipboard_autosync=false"
            )
            val cmd = "CLASSPATH=$remoteJar exec app_process / com.genymobile.scrcpy.Server " + args.joinToString(" ")
            statusText.value = "正在启动投屏编码器…"
            val sStream = k.open("shell:$cmd")
            Log.i("CrystalScrcpy", "server shell stream opened on serverKadb")
            synchronized(this) { serverStream = sStream }
            Thread {
                try {
                    val buf = ByteArray(4096)
                    val input = sStream.source.inputStream()
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) {
                            Log.i("CrystalScrcpy", "server shell stdout EOF, totalLogLen=${serverLog.length}")
                            break
                        }
                        synchronized(serverLog) {
                            if (serverLog.length < 16_000) serverLog.append(String(buf, 0, n, Charsets.UTF_8))
                        }
                    }
                } catch (e: Throwable) {
                    Log.w("CrystalScrcpy", "server stdout reader ended: ${e.message}, logLen=${serverLog.length}")
                }
            }.apply { isDaemon = true; name = "scrcpy-stderr"; start() }

            statusText.value = "等待视频编码通道…"
            var vStream: AdbStream? = null
            var lastErr: Throwable? = null
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline && sc.isActive && !intentionalStop && videoStream == null) {
                var vkLocal: Kadb? = null
                try {
                    vkLocal = Kadb.create(host, port, 5_000, 30_000)
                    val vs = vkLocal.open("localabstract:$socketName")
                    synchronized(this) { videoKadb = vkLocal; videoStream = vs }
                    vStream = vs
                    Log.i("CrystalScrcpy", "video socket connected on dedicated videoKadb")
                    break
                } catch (e: Throwable) {
                    lastErr = e
                    runCatching { vkLocal?.close() }
                    delay(250)
                }
            }
            if (vStream == null) throw IllegalStateException(buildServerFailMsg("无法连接视频套接字", serverLog, lastErr))

            statusText.value = "连接触控回传通道…"
            var cStream: AdbStream? = null
            val cDeadline = System.currentTimeMillis() + 6_000
            while (System.currentTimeMillis() < cDeadline && sc.isActive && !intentionalStop && controlStream == null) {
                var ckLocal: Kadb? = null
                try {
                    ckLocal = Kadb.create(host, port, 5_000, 30_000)
                    val cs = ckLocal.open("localabstract:$socketName")
                    synchronized(this) { controlKadb = ckLocal; controlStream = cs }
                    cStream = cs
                    Log.i("CrystalScrcpy", "control socket connected on dedicated controlKadb")
                    break
                } catch (e: Throwable) {
                    runCatching { ckLocal?.close() }
                    delay(200)
                }
            }
            if (cStream == null) throw IllegalStateException(buildServerFailMsg("无法建立触控通道", serverLog, null))
            Thread {
                try {
                    val b = ByteArray(1024)
                    val input = cStream.source.inputStream()
                    while (input.read(b) > 0) { /* drain device->client messages */ }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true; name = "scrcpy-ctrl-drain"; start() }

            var surf = surface
            if (surf == null || !surf.isValid) {
                val def = CompletableDeferred<Surface>()
                surfaceDeferred.getAndSet(def)?.cancel()
                surf = try {
                    withTimeout(8_000) { def.await() }
                } catch (e: Throwable) {
                    throw IllegalStateException("视频画面视图未就绪，请重新点击开启")
                }
            }

            statusText.value = "正在配置 H.264 硬解器…"
            streamVideoWithCodec(gen, sc, vStream, surf, maxSize)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            Log.w("CrystalScrcpy", "runSession coroutine cancelled gen=$gen intentional=$intentionalStop curGen=${sessionGen.get()}", ce)
            if (sessionGen.get() == gen && !intentionalStop) {
                statusText.value = "投屏任务被取消（可重试开启）"
            }
            throw ce
        } catch (t: Throwable) {
            if (!intentionalStop && sessionGen.get() == gen && sc.isActive) {
                Log.e("CrystalScrcpy", "runSession failed gen=$gen", t)
                val msg = (t.message ?: t.javaClass.simpleName).replace('\n', ' ').take(200)
                statusText.value = "投屏失败：$msg"
            } else if (sessionGen.get() == gen) {
                statusText.value = "已停止"
            }
        } finally {
            Log.i("CrystalScrcpy", "runSession finally gen=$gen curGen=${sessionGen.get()} intentional=$intentionalStop serverLog=[" + synchronized(serverLog) { serverLog.takeLast(1200) } + "]")
            if (sessionGen.get() == gen) {
                starting.value = false
                running.value = false
                fps.value = 0
                stopResources()
                if (intentionalStop) {
                    statusText.value = "已停止"
                } else if (!statusText.value.startsWith("投屏失败") && !statusText.value.contains("被取消")) {
                    statusText.value = "投屏已结束（如需观看请重新开启）"
                }
            }
        }
    }

    private fun buildServerFailMsg(prefix: String, log: StringBuffer, cause: Throwable?): String {
        val tail = synchronized(log) {
            log.toString().lines().filter { it.isNotBlank() && !it.contains("DEBUG") }.takeLast(3).joinToString(" | ")
        }.take(220)
        return if (tail.isNotBlank()) "$prefix（服务端：$tail）" else "$prefix：${cause?.message ?: "设备不支持或超时"}"
    }

    private fun streamVideoWithCodec(gen: Long, sc: CoroutineScope, video: AdbStream, surface: Surface, maxSize: Int) {
        val src = video.source
        val codecId = src.readInt()
        if (codecId != 0x68323634) {
            throw IllegalStateException("设备未返回 h264 编码标识（0x${codecId.toString(16)}），请换 720p 重试")
        }

        val initW = if (devWidth >= devHeight) maxSize else (maxSize * devWidth / devHeight).let { if (it % 2 == 1) it - 1 else it }
        val initH = if (devHeight >= devWidth) maxSize else (maxSize * devHeight / devWidth).let { if (it % 2 == 1) it - 1 else it }
        videoSize.value = initW to initH

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, initW, initH)
        if (Build.VERSION.SDK_INT >= 30) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)

        val frames = AtomicLong(0)
        val decodeError = AtomicReference<String?>(null)
        val mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        synchronized(this) { codec = mc }
        mc.configure(format, surface, null, 0)
        mc.start()
        running.value = true
        starting.value = false
        Log.i("CrystalScrcpy", "MediaCodec started on surface=${surface.isValid} size=${videoSize.value}")
        surfaceReady.value = true
        statusText.value = "实时投屏运行中 · 点按/拖动即可触控电视"

        val outThread = Thread {
            val info = MediaCodec.BufferInfo()
            while (isAlive(gen, sc)) {
                try {
                    val idx = mc.dequeueOutputBuffer(info, 15_000)
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!headerSet) {
                            val w = try { mc.outputFormat.getInteger(MediaFormat.KEY_WIDTH) } catch (_: Throwable) { 0 }
                            val h = try { mc.outputFormat.getInteger(MediaFormat.KEY_HEIGHT) } catch (_: Throwable) { 0 }
                            if (w > 0 && h > 0) {
                                frameW = w; frameH = h
                                videoSize.value = w to h
                            }
                        }
                    } else if (idx >= 0) {
                        val render = info.size > 0 &&
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0
                        mc.releaseOutputBuffer(idx, render)
                        if (render) frames.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    if (isAlive(gen, sc)) decodeError.set(t.message ?: t.javaClass.simpleName)
                    break
                }
            }
        }.apply { isDaemon = true; name = "scrcpy-video-out"; start() }

        val statsJob = sc.launch {
            while (isActive && running.value && sessionGen.get() == gen) {
                delay(1_000)
                fps.value = frames.getAndSet(0).toInt()
                decodeError.get()?.let { throw IllegalStateException("解码中断：$it") }
            }
        }

        val headerBytes = ByteArray(12)
        var packetBuf = ByteArray(512 * 1024)
        try {
            while (isAlive(gen, sc)) {
                decodeError.get()?.let { throw IllegalStateException("解码器错误：$it") }
                readFully(src, headerBytes, 12)
                val h0 = ((headerBytes[0].toLong() and 0xFF) shl 24) or ((headerBytes[1].toLong() and 0xFF) shl 16) or
                    ((headerBytes[2].toLong() and 0xFF) shl 8) or (headerBytes[3].toLong() and 0xFF)
                if ((h0 and 0x80000000L) != 0L) {
                    val w = (((headerBytes[4].toInt() and 0xFF) shl 24) or ((headerBytes[5].toInt() and 0xFF) shl 16) or
                        ((headerBytes[6].toInt() and 0xFF) shl 8) or (headerBytes[7].toInt() and 0xFF))
                    val h = (((headerBytes[8].toInt() and 0xFF) shl 24) or ((headerBytes[9].toInt() and 0xFF) shl 16) or
                        ((headerBytes[10].toInt() and 0xFF) shl 8) or (headerBytes[11].toInt() and 0xFF))
                    if (w > 0 && h > 0) {
                        frameW = w; frameH = h; headerSet = true
                        videoSize.value = w to h
                    }
                    continue
                }
                val ptsAndFlags = (h0 shl 32) or (((headerBytes[4].toLong() and 0xFF) shl 24) or
                    ((headerBytes[5].toLong() and 0xFF) shl 16) or ((headerBytes[6].toLong() and 0xFF) shl 8) or (headerBytes[7].toLong() and 0xFF))
                val size = (((headerBytes[8].toInt() and 0xFF) shl 24) or ((headerBytes[9].toInt() and 0xFF) shl 16) or
                    ((headerBytes[10].toInt() and 0xFF) shl 8) or (headerBytes[11].toInt() and 0xFF))
                if (size <= 0 || size > 16 * 1024 * 1024) throw IllegalStateException("视频帧大小异常：$size")

                if (packetBuf.size < size) packetBuf = ByteArray(size)
                readFully(src, packetBuf, size)
                if (!isAlive(gen, sc)) break

                val isConfig = (ptsAndFlags and (1L shl 62)) != 0L
                val pts = ptsAndFlags and ((1L shl 61) - 1)
                // Keep retrying the SAME packet until a codec input buffer is available (never drop reference frames).
                while (isAlive(gen, sc)) {
                    val inputIndex = mc.dequeueInputBuffer(20_000)
                    if (inputIndex < 0) continue
                    val inputBuf: ByteBuffer = mc.getInputBuffer(inputIndex)
                        ?: throw IllegalStateException("解码器输入缓冲不可用")
                    if (inputBuf.capacity() < size) {
                        mc.queueInputBuffer(inputIndex, 0, 0, pts, 0)
                        throw IllegalStateException("帧超出解码缓冲容量，请降低画质档位")
                    }
                    inputBuf.clear()
                    inputBuf.put(packetBuf, 0, size)
                    val flags = if (isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                    mc.queueInputBuffer(inputIndex, 0, size, pts, flags)
                    break
                }
            }
        } finally {
            Log.w("CrystalScrcpy", "codec loop exited gen=$gen running=${running.value} curGen=${sessionGen.get()} intentional=$intentionalStop scActive=${sc.isActive} codecDone=${codecDone.get()}")
            statsJob.cancel()
            codecDone.set(true)
            runCatching { outThread.join(400) }
        }
    }

    private fun readFully(src: okio.BufferedSource, dest: ByteArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val n = src.read(dest, offset, count - offset)
            if (n < 0) throw java.io.EOFException("视频流已断开")
            offset += n
        }
    }

    private fun sendBytes(bytes: ByteArray) {
        val c = controlStream ?: return
        synchronized(ctrlLock) {
            runCatching {
                c.sink.write(bytes)
                c.sink.flush()
            }
        }
    }

    fun injectKey(keyCode: Int) {
        val buf = ByteBuffer.allocate(14)
        buf.put(0); buf.put(0); buf.putInt(keyCode); buf.putInt(0); buf.putInt(0)
        sendBytes(buf.array())
        val up = ByteBuffer.allocate(14)
        up.put(0); up.put(1); up.putInt(keyCode); up.putInt(0); up.putInt(0)
        sendBytes(up.array())
    }

    /** normX/normY in [0,1] of the displayed video frame. Uses video frame size to satisfy scrcpy PositionMapper. */
    fun injectTouch(action: Int, normX: Float, normY: Float, pointerId: Long = 0) {
        val vw = (if (frameW > 0) frameW else videoSize.value.first).coerceAtLeast(2)
        val vh = (if (frameH > 0) frameH else videoSize.value.second).coerceAtLeast(2)
        val x = (normX.coerceIn(0f, 1f) * (vw - 1)).roundToInt()
        val y = (normY.coerceIn(0f, 1f) * (vh - 1)).roundToInt()
        val pressure = if (action == 1) 0 else 0xFFFF
        val actionButton = 1
        val buttons = if (action == 1) 0 else 1
        val buf = ByteBuffer.allocate(32)
        buf.put(2); buf.put(action.toByte()); buf.putLong(pointerId)
        buf.putInt(x); buf.putInt(y); buf.putShort(vw.toShort()); buf.putShort(vh.toShort())
        buf.putShort(pressure.toShort()); buf.putInt(actionButton); buf.putInt(buttons)
        sendBytes(buf.array())
    }

    fun injectText(text: String) {
        var i = 0
        val sb = StringBuilder()
        var byteLen = 0
        fun flushChunk() {
            if (sb.isEmpty()) return
            val part = sb.toString().toByteArray(Charsets.UTF_8)
            sb.setLength(0); byteLen = 0
            val buf = ByteBuffer.allocate(5 + part.size)
            buf.put(1); buf.putInt(part.size); buf.put(part)
            sendBytes(buf.array())
        }
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val cb = ch.toByteArray(Charsets.UTF_8).size
            if (byteLen + cb > 300) flushChunk()
            sb.append(ch)
            byteLen += cb
            i += Character.charCount(cp)
        }
        flushChunk()
    }

    fun pasteClipboard(text: String) {
        val b = text.toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(14 + b.size)
        buf.put(9); buf.putLong(0L); buf.put(1); buf.putInt(b.size); buf.put(b)
        sendBytes(buf.array())
    }

    fun sendEmptyCommand(type: Byte) { sendBytes(byteArrayOf(type)) }
}
