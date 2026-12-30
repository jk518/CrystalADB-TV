package com.crystaladb.tv.adb

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.crystaladb.tv.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File

data class TvAppInfo(
    val packageName: String,
    val label: String,
    val versionName: String = "",
    val system: Boolean = false,
    val enabled: Boolean = true,
    val fromProbe: Boolean = false
)

class AppProbeRunner(private val context: android.content.Context, private val repo: Repository) {
    @Volatile private var pushedHosts = mutableSetOf<String>()

    private suspend fun ensurePushed(adb: AdbManager): Boolean {
        val st = adb.state.value
        if (!st.connected) return false
        val key = "${st.host}:${st.port}"
        val expectedSize = context.assets.open("tvprobe.apk").use { it.available().toLong() }
        val ls = adb.shell("stat -c %s /data/local/tmp/crystal_probe.apk 2>/dev/null || ls -l /data/local/tmp/crystal_probe.apk 2>/dev/null | awk '{print $5}'", timeoutMs = 8_000, record = false)
        val remoteSize = ls.getOrNull()?.output?.trim()?.toLongOrNull() ?: -1L
        if (remoteSize == expectedSize && key in pushedHosts) return true
        if (remoteSize == expectedSize) { synchronized(pushedHosts) { pushedHosts.add(key) }; return true }

        val tmp = withContext(Dispatchers.IO) {
            File(context.cacheDir, "tvprobe_push.apk").apply {
                outputStream().use { out -> context.assets.open("tvprobe.apk").use { it.copyTo(out) } }
            }
        }
        val r = adb.push(tmp, "/data/local/tmp/crystal_probe.apk")
        tmp.delete()
        if (r.isFailure) return false
        adb.shell("chmod 0644 /data/local/tmp/crystal_probe.apk", record = false)
        synchronized(pushedHosts) { pushedHosts.add(key) }
        return true
    }

    suspend fun loadApps(adb: AdbManager, includeSystem: Boolean): List<TvAppInfo> {
        val pushed = ensurePushed(adb)
        if (pushed) {
            val bytesRes = adb.execBytes("exec:CLASSPATH=/data/local/tmp/crystal_probe.apk app_process / com.crystaladb.probe.AppProbe list", timeoutMs = 45_000)
            val bytes = bytesRes.getOrNull()
            if (bytes != null && bytes.size >= 4) {
                val parsed = runCatching { parseList(bytes).filter { includeSystem || !it.system } }.getOrNull()
                if (!parsed.isNullOrEmpty()) return parsed
            }
        }
        // Fallback to pm list packages if app_process probe is blocked by TV firmware.
        val flag = if (includeSystem) "" else "-3"
        val r = adb.shell("pm list packages $flag | sed 's/^package://' | sort", timeoutMs = 30_000, record = false)
        val pkgs = r.getOrNull()?.output?.lines()?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
        return pkgs.map { TvAppInfo(packageName = it, label = it, fromProbe = false) }
    }

    suspend fun loadIcon(adb: AdbManager, pkg: String): Bitmap? {
        if (!ensurePushed(adb)) return null
        val bytes = adb.execBytes("exec:CLASSPATH=/data/local/tmp/crystal_probe.apk app_process / com.crystaladb.probe.AppProbe icon ${AdbManager.shellQuote(pkg)}", timeoutMs = 20_000).getOrNull() ?: return null
        if (bytes.size < 8) return null
        val len = DataInputStream(ByteArrayInputStream(bytes)).readInt()
        if (len <= 0 || len > bytes.size - 4) return null
        return BitmapFactory.decodeByteArray(bytes, 4, len)
    }

    suspend fun apkPaths(adb: AdbManager, pkg: String): List<String> {
        val r = adb.shell("pm path ${AdbManager.shellQuote(pkg)}", timeoutMs = 10_000, record = false)
        return r.getOrNull()?.output?.lines()?.map { it.trim().removePrefix("package:") }?.filter { it.startsWith("/") } ?: emptyList()
    }

    fun parseList(bytes: ByteArray): List<TvAppInfo> {
        val dis = DataInputStream(ByteArrayInputStream(bytes))
        val count = dis.readInt()
        require(count in 1..50_000) { "探针返回异常 count=$count" }
        val list = ArrayList<TvAppInfo>(count)
        repeat(count) {
            val pkg = dis.readUTF()
            val label = dis.readUTF()
            val ver = dis.readUTF()
            val sys = dis.readBoolean()
            val en = dis.readBoolean()
            list.add(TvAppInfo(pkg, label.ifBlank { pkg }, ver, sys, en, fromProbe = true))
        }
        return list
    }
}
