package com.crystaladb.tv.ui

import com.crystaladb.tv.data.ButtonSignal
import com.crystaladb.tv.data.IrKeys
import com.crystaladb.tv.data.IrProfile
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ir.IrTransmitter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SequenceUiState(
    val running: Boolean = false,
    val label: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val message: String = ""
)

class GuideController {
    private val mutex = Mutex()
    private val jobsLock = Any()
    private val activeJobs = mutableListOf<Job>()
    private val singleLock = Any()
    private val pendingSingles = mutableListOf<Job>()
    private val lastLogAt = HashMap<String, Long>()
    private var job: Job? = null
    private val _state = MutableStateFlow(SequenceUiState())
    val state: StateFlow<SequenceUiState> = _state

    private fun track(j: Job) {
        synchronized(jobsLock) {
            activeJobs.removeAll { it.isCompleted }
            activeJobs.add(j)
        }
        j.invokeOnCompletion { synchronized(jobsLock) { activeJobs.remove(j) } }
    }

    /**
     * Single key send with bounded backlog:
     * Holding a volume button triggers repeat calls every ~115ms while an IR burst takes ~220ms.
     * If >= 2 single sends are already queued/running we drop the redundant press so the TV never
     * keeps changing volume seconds after the finger was lifted.
     */
    fun sendSingle(
        scope: CoroutineScope,
        ir: IrTransmitter,
        profile: IrProfile?,
        key: String,
        onResult: (String) -> Unit,
        logRepo: Repository? = null
    ) {
        if (profile == null) { onResult("请先选择一个红外码组"); return }
        val sig = profile.signal(key)
        if (sig == null) { onResult("当前码组未包含「${IrKeys.label(key)}」，可换码组或导入自定义码"); return }

        synchronized(singleLock) {
            pendingSingles.removeAll { it.isCompleted || it.isCancelled }
            if (pendingSingles.size >= 2) {
                // Drop excess rapid-fire repeat silently to avoid snackbar spam & IR queue pile-up
                return
            }
        }

        val j = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val res = mutex.withLock { ir.send(sig) }
                onResult(res.fold(onSuccess = { "已发送：${IrKeys.label(key)}（${profile.label.take(12)}）" }, onFailure = { it.message ?: "发送失败" }))
                logRepo?.let { r ->
                    val now = System.currentTimeMillis()
                    val logKey = "${profile.id}|$key|${res.isSuccess}"
                    val shouldLog = synchronized(singleLock) {
                        val last = lastLogAt[logKey] ?: 0L
                        if (now - last >= 700L) { lastLogAt[logKey] = now; true } else false
                    }
                    if (shouldLog) {
                        val msg = res.fold(
                            onSuccess = { "红外已发送「${IrKeys.label(key)}」· 码组「${profile.label}」(${sig.frequency}Hz)" },
                            onFailure = { "红外发送失败「${IrKeys.label(key)}」· ${it.message ?: "未知错误"}" }
                        )
                        r.logActivity(msg)
                    }
                }
            } catch (_: CancellationException) {
                // Cancelled or page closed: never report as a send failure.
            } finally {
                synchronized(singleLock) { pendingSingles.removeAll { it.isCompleted } }
            }
        }
        synchronized(singleLock) { pendingSingles.add(j) }
        j.invokeOnCompletion { synchronized(singleLock) { pendingSingles.remove(j) } }
        j.start()
        track(j)
    }

    /** Cancel pending single-key jobs (e.g. before switching code group or auto-test candidate). Does not touch runSequence jobs. */
    fun cancelPendingSingles() {
        val list = synchronized(singleLock) {
            val copy = pendingSingles.toList()
            pendingSingles.clear()
            copy
        }
        list.forEach { it.cancel() }
    }

    fun runSequence(
        scope: CoroutineScope,
        ir: IrTransmitter,
        profile: IrProfile?,
        keys: List<String>,
        delayMs: Long,
        label: String,
        onDone: (String) -> Unit = {}
    ) {
        stop(ir, silent = true)
        cancelPendingSingles()
        if (profile == null) { val m = "请先选择红外码组"; onDone(m); return }
        val unsafe = keys.firstOrNull { it !in IrKeys.autoAllowed }
        if (unsafe != null) { val m = "安全策略阻止自动发送「${IrKeys.label(unsafe)}」"; onDone(m); return }
        val missing = keys.distinct().filterNot { profile.has(it) }
        if (missing.isNotEmpty()) {
            val m = "当前码组缺少按键：${missing.joinToString("、") { IrKeys.label(it) }}。请切换码组或手动操作。"
            _state.value = SequenceUiState(message = m)
            onDone(m)
            return
        }
        val signals: List<ButtonSignal> = keys.mapNotNull { profile.signal(it) }
        if (signals.isEmpty()) return
        _state.value = SequenceUiState(running = true, label = label, total = signals.size)
        val j = scope.launch {
            var cancelled = false
            val res = try {
                mutex.withLock {
                    ir.sendSequence(signals, delayMs) { done, total, current ->
                        _state.value = SequenceUiState(running = true, label = "$label · 当前：${IrKeys.label(current.key)}", done = done, total = total)
                    }
                }
            } catch (ce: CancellationException) {
                cancelled = true
                Result.failure(ce)
            }
            if (cancelled || res.exceptionOrNull() is CancellationException) {
                _state.value = SequenceUiState(message = "已停止红外发送")
            } else {
                val msg = res.fold(onSuccess = { "已发送 ${signals.size} 个按键，请核对电视屏幕" }, onFailure = { it.message ?: "红外发送失败" })
                _state.value = SequenceUiState(message = msg)
                onDone(msg)
            }
        }
        job = j
        track(j)
    }

    fun stop(ir: IrTransmitter, silent: Boolean = false) {
        val all = synchronized(jobsLock) { activeJobs.toList() }
        all.forEach { it.cancel() }
        job?.cancel()
        job = null
        ir.cancel()
        cancelPendingSingles()
        if (!silent) _state.value = SequenceUiState(message = "已停止红外发送")
    }
}
