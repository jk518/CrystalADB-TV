package com.crystaladb.tv.keep

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.crystaladb.tv.MainActivity
import com.crystaladb.tv.R
import com.crystaladb.tv.adb.AdbManager
import com.crystaladb.tv.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Multi-target ADB keep-alive daemon.
 * Uses dedicated AdbManager instances per target so it NEVER steals or resets the user's interactive ADB session.
 */
class KeepAdbService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // 独立于主 scope：onDestroy 时主 scope 会被 cancel，清理工作用此 scope 异步完成，避免 runBlocking 阻塞主线程。
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private val channelId = "crystal_keep_adb"
    private val targetManagers = mutableMapOf<String, AdbManager>()

    companion object {
        val isRunning = MutableStateFlow(false)
        val statusLines = MutableStateFlow<List<String>>(emptyList())
        private const val ALERT_CHANNEL = "crystal_keep_alert"

        fun start(context: Context) {
            startInternal(context, fromBoot = false)
        }

        fun startInternal(context: Context, fromBoot: Boolean) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, KeepAdbService::class.java))
            }.onFailure {
                // Android 12+ FGS-from-BOOT_COMPLETED restrictions or battery saver: notify user to tap to restore.
                notifyManualStartNeeded(context, it.message ?: "系统限制了后台自启")
            }
        }

        fun notifyManualStartNeeded(context: Context, reason: String) {
            runCatching {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "ADB 守护恢复提醒", NotificationManager.IMPORTANCE_HIGH))
                }
                val pi = PendingIntent.getActivity(
                    context, 99, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val n = NotificationCompat.Builder(context, ALERT_CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_notify)
                    .setContentTitle("电视ADB开启助手：守护待恢复")
                    .setContentText("后台守护被系统限制启动（$reason）。点我打开 App 即可自动恢复守护。")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .build()
                nm.notify(2050, n)
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(channelId, "ADB 保持开启守护", NotificationManager.IMPORTANCE_LOW)
            ch.description = "显示后台定时重连与 ADB 状态巡检状态"
            (getSystemService(NotificationManager::class.java))?.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle("电视ADB开启助手 · 保持开启中")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun show(text: String) {
        runCatching {
            val n = buildNotification(text)
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceCompat.startForeground(this, 2048, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(2048, n)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        show("正在初始化 ADB 守护…")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning.value = true
        val prefs = applicationContext.getSharedPreferences("crystal_adb_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("keep_service_enabled", false)) {
            isRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        show("正在守护目标电视的 ADB…")
        if (loopJob?.isActive != true) {
            loopJob = scope.launch {
                val repo = Repository(applicationContext)
                while (isActive) {
                    if (!prefs.getBoolean("keep_service_enabled", false)) {
                        isRunning.value = false
                        stopSelf()
                        break
                    }
                    val targets = repo.getKeepTargets()
                    val lines = mutableListOf<String>()
                    val activeKeys = targets.map { "${it.first}:${it.second}" }.toSet()
                    val staleManagers = synchronized(targetManagers) {
                        val stale = targetManagers.keys.filterNot { it in activeKeys }
                        stale.mapNotNull { targetManagers.remove(it) }
                    }
                    staleManagers.forEach { m -> runCatching { m.disconnect() } }
                    for (t in targets) {
                        if (!isActive) break
                        val key = "${t.first}:${t.second}"
                        val mgr = synchronized(targetManagers) {
                            targetManagers.getOrPut(key) { AdbManager(applicationContext, repo) }
                        }
                        val portOpen = isTcpPortOpen(t.first, t.second, 1200)
                        if (!portOpen) {
                            lines.add("${t.first}:${t.second} 端口未响应（电视关机/休眠或网络ADB端口已关）")
                        } else {
                            val r = if (!mgr.state.value.connected) mgr.connect(t.first, t.second, silent = true)
                            else Result.success(Unit)
                            if (r.isSuccess) {
                                val w = mgr.shell("settings put global adb_enabled 1; settings put global adb_wifi_enabled 1", timeoutMs = 8_000, record = false)
                                lines.add(if (w.isSuccess) "${t.first}:${t.second} 已连接并写入保活 ✓" else "${t.first}:${t.second} 连接已建立，设置写入待下次重试")
                            } else {
                                lines.add("${t.first}:${t.second} 端口在线但握手未完成（需电视点允许或重新配对）")
                            }
                        }
                    }
                    if (targets.isEmpty()) lines.add("尚未添加守护目标（连接电视后点「开启手机守护」）")
                    statusLines.value = lines
                    show(lines.firstOrNull()?.take(42) ?: "ADB 守护运行中")
                    delay(30_000)
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val prefs = applicationContext.getSharedPreferences("crystal_adb_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("keep_service_enabled", false)) {
            // Attempt to schedule service restart; if OEM blocks it, post a one-tap restore notification.
            runCatching { ContextCompat.startForegroundService(this, Intent(this, KeepAdbService::class.java)) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning.value = false
        loopJob?.cancel()
        val toClose = synchronized(targetManagers) {
            val list = targetManagers.values.toList()
            targetManagers.clear()
            list
        }
        toClose.forEach { m ->
            cleanupScope.launch { runCatching { m.disconnect() } }
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun isTcpPortOpen(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
        Socket().use { s -> s.connect(InetSocketAddress(host, port), timeoutMs); true }
    }.getOrDefault(false)
}

class KeepBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val enabled = context.getSharedPreferences("crystal_adb_prefs", Context.MODE_PRIVATE)
            .getBoolean("keep_service_enabled", false)
        if (enabled) KeepAdbService.startInternal(context, fromBoot = true)
    }
}
