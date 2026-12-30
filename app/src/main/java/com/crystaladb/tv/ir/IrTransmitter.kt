package com.crystaladb.tv.ir

import android.content.Context
import android.hardware.ConsumerIrManager
import com.crystaladb.tv.data.ButtonSignal
import com.crystaladb.tv.data.IrSignalEnhancer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class IrTransmitter(context: Context) {
    private val manager = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
    private val enhancer = IrSignalEnhancer.ToggleTracker()
    val hasEmitter: Boolean get() = manager?.hasIrEmitter() == true
    val carrierRange: IntRange? get() = runCatching { manager?.carrierFrequencies?.maxByOrNull { it.maxFrequency - it.minFrequency } }.getOrNull()?.let {
        if (it.maxFrequency >= it.minFrequency) it.minFrequency..it.maxFrequency else null
    }

    fun validate(signal: ButtonSignal): String? {
        if (!hasEmitter) return "此手机未检测到红外发射器。可用手动步骤配合实体遥控器，或用无线 ADB 功能。"
        if (signal.frequency !in 20_000..80_000) return "不支持的载波频率：${signal.frequency} Hz"
        if (signal.pattern.size < 2) return "脉冲数组为空"
        val total = signal.pattern.sumOf { it.toLong() }
        if (total < 200 || total > 2_000_000) return "红外脉冲总时长超出安全范围（${total}us）"
        if (signal.pattern.any { it <= 0 }) return "红外脉冲包含非正时长"
        carrierRange?.let { range -> if (signal.frequency !in range) return "频率 ${signal.frequency}Hz 不在本机支持范围 $range 内" }
        return null
    }

    suspend fun send(signal: ButtonSignal): Result<Unit> = withContext(Dispatchers.IO) {
        val prepared = enhancer.prepare(signal)
        validate(prepared)?.let { return@withContext Result.failure(IllegalStateException(it)) }
        runCatching {
            manager!!.transmit(prepared.frequency, prepared.pattern.toIntArray())
        }
    }

    suspend fun sendSequence(
        signals: List<ButtonSignal>,
        delayMs: Long,
        onProgress: (done: Int, total: Int, current: ButtonSignal) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (!hasEmitter) return@withContext Result.failure(IllegalStateException("本机没有可用红外发射器"))
        try {
            signals.forEachIndexed { index, sig ->
                coroutineContext.ensureActive()
                val prepared = enhancer.prepare(sig)
                validate(prepared)?.let { throw IllegalStateException(sig.key + "：" + it) }
                onProgress(index, signals.size, sig)
                manager!!.transmit(prepared.frequency, prepared.pattern.toIntArray())
                onProgress(index + 1, signals.size, sig)
                if (index < signals.lastIndex && delayMs > 0) delay(delayMs.coerceIn(50, 5_000))
            }
            Result.success(Unit)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun cancel() { /* ConsumerIrManager cannot interrupt a frame mid-transmission; cancellation stops remaining keys between frames. */ }
}
