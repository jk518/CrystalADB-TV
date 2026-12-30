package com.crystaladb.tv.ui

import com.crystaladb.tv.data.ButtonSignal
import com.crystaladb.tv.data.IrKeys
import com.crystaladb.tv.data.IrProfile
import com.crystaladb.tv.ir.IrTransmitter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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

    fun sendSingle(
        scope: CoroutineScope,
        ir: IrTransmitter,
        profile: IrProfile?,
        key: String,
        onResult: (String) -> Unit
    ) {
        if (profile == null) { onResult("请先选择一个红外码组"); return }
        val sig = profile.signal(key)
        if (sig == null) { onResult("当前码组未包含「${IrKeys.label(key)}」，可换码组或导入自定义码"); return }
        val j = scope.launch {
            try {
                val res = mutex.withLock { ir.send(sig) }
                onResult(res.fold(onSuccess = { "已发送：${IrKeys.label(key)}" }, onFailure = { it.message ?: "发送失败" }))
            } catch (_: CancellationException) {
                // Cancelled or page closed: never report as a send failure.
            }
        }
        track(j)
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
        if (!silent) _state.value = SequenceUiState(message = "已停止红外发送")
    }
}
