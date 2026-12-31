package com.crystaladb.tv.adb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.crystaladb.tv.data.CommandLog
import com.crystaladb.tv.data.LocalNetworkUtils
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.data.SavedDevice
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class AdbState(
    val connected: Boolean = false,
    val host: String = "",
    val port: Int = 5555,
    val brand: String = "",
    val model: String = "",
    val androidRelease: String = "",
    val sdk: String = "",
    val abi: String = "",
    val busy: Boolean = false,
    val busyText: String = "",
    val banner: String = "",
    val bannerIsError: Boolean = false
)

data class ShellOutcome(val command: String, val output: String, val exitCode: Int, val durationMs: Long)

class AdbManager(private val context: Context, private val repo: Repository) {
    private val mutex = Mutex()
    private var client: Kadb? = null

    private val _state = MutableStateFlow(AdbState())
    val state: StateFlow<AdbState> = _state

    init {
        runCatching {
            val store = com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore(
                java.io.File(context.filesDir, "kadb_host_key.pem").absolutePath.toPath()
            )
            KadbCert.configure(store)
            KadbCert.ensureReady()
        }
    }

    fun hostFingerprint(): String = runCatching { KadbCert.ensureReady().fingerprintSha256 }.getOrDefault("尚未生成")

    suspend fun rotateIdentity(): Result<String> = withContext(Dispatchers.IO) {
        disconnect()
        runCatching {
            val fp = KadbCert.rotate().fingerprintSha256
            repo.logActivity("已更换 ADB 主机密钥")
            fp
        }
    }

    fun clearBanner() { _state.value = _state.value.copy(banner = "", bannerIsError = false) }
    fun showBanner(text: String, isError: Boolean = true) { banner(text, isError) }

    private fun setBusy(busy: Boolean, text: String = "") {
        _state.value = _state.value.copy(busy = busy, busyText = if (busy) text else "")
    }

    private fun banner(text: String, error: Boolean = false) {
        _state.value = _state.value.copy(banner = text, bannerIsError = error)
    }

    private fun normalizeHost(input: String): String {
        var h = input.trim()
        h = h.removePrefix("adb connect ").removePrefix("adb shell ").trim()
        h = h.removePrefix("http://").removePrefix("https://").trim().trimEnd('/')
        if (h.contains(":") && h.count { it == ':' } == 1) h = h.substringBefore(":")
        return h
    }

    suspend fun connect(hostInput: String, portInput: Int = 5555, silent: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        val host = normalizeHost(hostInput)
        val port = if (portInput !in 1..65535) 5555 else portInput
        if (host.isBlank()) return@withContext Result.failure(IllegalArgumentException("请输入电视 IP 地址"))
        if (LocalNetworkUtils.isSelfIp(context, host)) {
            val msg = "$host 是本手机自身的 IP 地址（手机开启无线调试后自己也在监听 ADB 端口），不是电视。已阻止误连本机，请扫描或填写电视在局域网的真实 IP。"
            repo.logActivity("已拦截连接本机 IP：$host:$port")
            if (!silent) banner(msg, true)
            return@withContext Result.failure(IllegalArgumentException(msg))
        }
        if (!silent) setBusy(true, "正在连接 $host:$port …")
        mutex.withLock {
            runCatching {
                client?.close()
                client = null
                val k = Kadb.create(host, port, 8_000, 20_000)
                val probe = k.shell("echo crystal_ok")
                if (!probe.allOutput.contains("crystal_ok")) {
                    k.close()
                    throw IllegalStateException("已连到端口但未完成 ADB 授权握手。请在电视上点「允许」，或先进行无线配对。")
                }
                client = k
                val info = k.shell("getprop ro.product.brand; getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.product.cpu.abi").output.lines()
                val brand = info.getOrNull(0)?.trim().orEmpty()
                val model = info.getOrNull(1)?.trim().orEmpty()
                val release = info.getOrNull(2)?.trim().orEmpty()
                val sdk = info.getOrNull(3)?.trim().orEmpty()
                val abi = info.getOrNull(4)?.trim().orEmpty()
                if (model.isNotBlank() && model == android.os.Build.MODEL) {
                    throw IllegalStateException("对方返回的型号为 $brand $model，与本手机完全相同（连到手机自身或其他同款手机），不是电视。已自动断开，避免误写入保活与安装操作。")
                }
                _state.value = AdbState(true, host, port, brand, model, release, sdk, abi)
                repo.saveDevice(SavedDevice(host, port, model))
                repo.logActivity("ADB 已连接 $model ($host:$port)")
                if (!silent) banner("已连接到 ${model.ifBlank { host }}")
            }.onFailure { e ->
                client?.let { runCatching { it.close() } }
                client = null
                _state.value = AdbState(connected = false)
                repo.logActivity("ADB 连接失败：${e.message}")
                if (!silent) banner("连接失败：${friendlyError(e)}", true)
            }.let { res -> if (!silent) setBusy(false); res }
        }
    }

    suspend fun pair(hostInput: String, port: Int, code: String, thenConnectHost: String? = null, connectPort: Int = 0): Result<String> = withContext(Dispatchers.IO) {
        val host = normalizeHost(hostInput)
        if (host.isBlank() || port !in 1..65535 || code.trim().length < 4) {
            return@withContext Result.failure(IllegalArgumentException("请完整填写电视 IP、配对端口和配对码"))
        }
        setBusy(true, "正在与 $host:$port 配对（SPAКE2 + TLS 1.3）…")
        mutex.withLock {
            runCatching {
                Kadb.pair(host, port, code.trim(), "CrystalADB")
            }.fold(
                onSuccess = {
                    repo.logActivity("无线调试配对成功 $host")
                    setBusy(false)
                    banner("配对成功！现在使用无线调试主页面的「连接端口」连接")
                    Result.success("配对成功")
                },
                onFailure = { e ->
                    setBusy(false)
                    banner("配对失败：${friendlyError(e)}", true)
                    Result.failure(e)
                }
            )
        }
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { client?.close() }
            client = null
            _state.value = _state.value.copy(connected = false, busy = false, model = "", brand = "", banner = "已断开 ADB 连接")
            repo.logActivity("ADB 连接已断开")
        }
    }

    suspend fun shell(command: String, timeoutMs: Long = 35_000, record: Boolean = true): Result<ShellOutcome> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("尚未连接 ADB 设备"))
        val start = System.currentTimeMillis()
        try {
            val out = mutex.withLock {
                withTimeout(timeoutMs) {
                    c.shell(command)
                }
            }
            val outcome = ShellOutcome(command, out.allOutput.take(240_000), out.exitCode, System.currentTimeMillis() - start)
            if (record) repo.addCommandLog(CommandLog(command, outcome.output, outcome.exitCode, outcome.durationMs))
            Result.success(outcome)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            mutex.withLock {
                if (client === c) runCatching { c.resetConnection() }
            }
            repo.logActivity("Shell 执行异常：$command -> ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun execBytes(service: String, timeoutMs: Long = 25_000): Result<ByteArray> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("尚未连接 ADB 设备"))
        mutex.withLock {
            runCatching {
                withTimeout(timeoutMs) {
                    c.open(service).use { stream -> stream.source.readByteArray() }
                }
            }
        }
    }

    suspend fun screenshot(): Result<Bitmap> = withContext(Dispatchers.IO) {
        execBytes("exec:screencap -p").mapCatching { bytes ->
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalStateException("截图解码失败，设备可能拒绝了 exec:screencap")
        }.onFailure { banner("截图失败：${it.message}", true) }
    }

    suspend fun push(localFile: File, remotePath: String): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("尚未连接 ADB 设备"))
        mutex.withLock {
            runCatching { c.push(localFile, remotePath) }
                .onSuccess { banner("已推送到 $remotePath") }
                .onFailure { banner("推送失败：${friendlyError(it)}", true) }
        }
    }

    suspend fun pull(remotePath: String, destFile: File): Result<Unit> = withContext(Dispatchers.IO) {
        val c = client ?: return@withContext Result.failure(IllegalStateException("尚未连接 ADB 设备"))
        mutex.withLock {
            runCatching { c.pull(destFile, remotePath) }
                .onSuccess { banner("已拉取到本机临时缓存，正在写出…") }
                .onFailure { banner("拉取失败：${friendlyError(it)}", true) }
        }
    }

    /**
     * 稳定安装：先 push 到电视 /data/local/tmp，再走标准 shell `pm install -r -t`。
     * 规避部分固件不支持 exec:cmd 流式安装或 KADB 流未半关闭导致卡死的问题；
     * 严格校验 pm 输出含 Success，失败时抛出真实错误信息，并在结束后清理临时 APK。
     */
    suspend fun installApk(localFile: File): Result<String> = withContext(Dispatchers.IO) {
        if (client == null) return@withContext Result.failure(IllegalStateException("尚未连接 ADB 设备"))
        val remoteTmp = "/data/local/tmp/cadb_inst_${System.currentTimeMillis()}.apk"
        runCatching {
            push(localFile, remoteTmp).getOrThrow()
            shell("chmod 644 $remoteTmp", timeoutMs = 10_000, record = false)
            val r = shell("pm install -r -t $remoteTmp 2>&1 || cmd package install -r -t $remoteTmp 2>&1", timeoutMs = 90_000, record = true).getOrThrow()
            val out = r.output.trim()
            if (!out.lines().any { it.trim().equals("Success", ignoreCase = true) } || out.contains("Failure", ignoreCase = true)) {
                throw IllegalStateException("pm 返回：${out.take(300).ifBlank { "无输出（exit=${r.exitCode}）" }}")
            }
            "Success"
        }.also {
            runCatching { shell("rm -f $remoteTmp", timeoutMs = 8_000, record = false) }
        }.onSuccess {
            banner("APK 安装成功")
            repo.logActivity("安装 APK 成功：${localFile.name}")
        }.onFailure {
            banner("安装失败：${friendlyError(it)}", true)
            repo.logActivity("安装 APK 失败：${it.message}")
        }
    }

    suspend fun uninstall(packageName: String, userOnly: Boolean = false): Result<String> {
        val res = if (userOnly) shell("pm uninstall -k --user 0 ${shellQuote(packageName)}", record = true)
        else shell("cmd package uninstall ${shellQuote(packageName)} || pm uninstall ${shellQuote(packageName)}")
        return res.mapCatching { if (it.output.contains("Success")) "Success" else throw IllegalStateException(it.output.ifBlank { "卸载返回码 ${it.exitCode}" }) }
            .onSuccess { banner("卸载成功：$packageName") }
            .onFailure { banner("卸载失败：${it.message}", true) }
    }

    suspend fun scanPort5555(): List<Pair<String, Int>> = scanOpenPorts(listOf(5555))

    /** Bounded coroutine scan (max 64 concurrent sockets, lightweight coroutines instead of 254 native threads). */
    suspend fun scanOpenPorts(ports: List<Int> = listOf(5555)): List<Pair<String, Int>> = withContext(Dispatchers.IO) {
        val localIp = localIpv4()
        val prefix = localIp?.substringBeforeLast('.', "") ?: ""
        if (prefix.isBlank()) return@withContext emptyList()
        val cleanPorts = ports.filter { it in 1..65535 }.distinct().take(8)
        if (cleanPorts.isEmpty()) return@withContext emptyList()
        val sem = kotlinx.coroutines.sync.Semaphore(64)
        val found = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        kotlinx.coroutines.coroutineScope {
            val deferred = (1..254).flatMap { i ->
                val addr = "$prefix.$i"
                cleanPorts.map { port ->
                    async {
                        sem.withPermit {
                            val ok = withTimeoutOrNull(650) {
                                runCatching {
                                    Socket().use { s -> s.connect(InetSocketAddress(addr, port), 550) }
                                }.isSuccess
                            } ?: false
                            if (ok) found.add(addr to port)
                        }
                    }
                }
            }
            deferred.awaitAll()
        }
        found.distinct().sortedWith(compareBy({ it.first.substringAfterLast('.').toIntOrNull() ?: 0 }, { it.second })).toList()
    }

    fun localIpv4(): String? = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = cm.getActiveNetwork() ?: return@runCatching null
        val lp = cm.getLinkProperties(network) ?: return@runCatching null
        lp.getLinkAddresses().firstOrNull { it.getAddress() is Inet4Address && !it.getAddress().isLoopbackAddress }?.getAddress()?.getHostAddress()
    }.getOrNull()

    companion object {
        fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

        fun friendlyError(t: Throwable): String {
            val m = t.message.orEmpty()
            return when {
                m.contains("ECONNREFUSED", true) || m.contains("Connection refused", true) -> "连接被拒绝：ADB 端口未开启或电视已关闭网络调试"
                m.contains("timeout", true) || t is java.net.SocketTimeoutException -> "连接或读取超时：请确认手机与电视在同一 WiFi，且 IP/端口正确"
                m.contains("unauthorized", true) || m.contains("auth", true) -> "未授权：请看电视屏幕上的「允许 USB 调试」弹窗，并勾选始终允许"
                m.isBlank() -> t.javaClass.simpleName
                else -> m.take(260)
            }
        }
    }
}
