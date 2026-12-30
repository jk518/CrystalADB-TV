package com.crystaladb.tv.data

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Handles protocol nuances that a single static raw pattern cannot express:
 * - Philips RC5 Manchester toggle bit (bit T, half-bit positions 4 & 5) must flip between separate presses,
 *   but stay constant during a continuous button hold.
 * - Sony SIRC frames are commonly ignored by Bravia receivers unless repeated 3 times with ~45ms frame period.
 */
object IrSignalEnhancer {
    val rc5ToggleHalfBitIndex = 4

    fun isSonySirc(pattern: List<Int>): Boolean {
        if (pattern.size < 20 || pattern.size > 46 || pattern.size % 2 != 0) return false
        // Skip patterns that already carry a long trailing inter-frame gap (already padded to a full frame period).
        if (pattern.last() >= 15_000) return false
        val lead = pattern[0]
        if (lead !in 1_800..2_900) return false
        val spaces = pattern.filterIndexed { idx, _ -> idx % 2 == 1 }.take(18)
        if (spaces.isEmpty()) return false
        val shortSpaces = spaces.count { it in 350..900 }
        return shortSpaces >= spaces.size * 0.55
    }

    fun isRc5Like(pattern: List<Int>): Boolean {
        if (pattern.size < 24 || pattern.size > 56 || pattern.size % 2 != 0) return false
        if (pattern[0] !in 650..1_100) return false
        val total = pattern.sumOf { it.toLong() }
        if (total !in 18_000L..34_000L) return false
        val inManchesterRange = pattern.drop(2).count { it in 500..2_100 }
        return inManchesterRange >= (pattern.size - 2) * 0.9
    }

    /** Expand a single Sony SIRC frame into 3 repeats spaced to a ~45ms frame period. */
    fun expandSonySirc(frame: List<Int>): List<Int> {
        if (frame.isEmpty()) return frame
        val frameUs = frame.sumOf { it.toLong() }
        val targetPeriod = 45_000L
        val gapUs = (targetPeriod - frameUs).coerceIn(3_000L, 30_000L).toInt()
        val out = ArrayList<Int>(frame.size * 3 + 4)
        repeat(3) { rep ->
            if (rep > 0) {
                // out list: index 0 = mark, index 1 = space. Even size -> ends with space, merge into it.
                if (out.size % 2 == 0) {
                    out[out.lastIndex] = out.last() + gapUs
                } else {
                    out.add(gapUs)
                }
            }
            out.addAll(frame)
        }
        // ConsumerIrManager accepts even or odd count; if ending with space keep as-is.
        return out.filter { it > 0 }
    }

    /**
     * Toggle RC5 Manchester bit T (third bit: S1[0..1], S2[2..3], T[4..5]).
     * Expands pattern into half-bit polarities, inverts half-bits 4 and 5, re-encodes into mark/space runs.
     */
    fun toggleRc5(pattern: List<Int>): List<Int> {
        if (pattern.size < 8) return pattern
        val shortDurations = pattern.filter { it in 500..1_200 }.sorted()
        val unit = if (shortDurations.isNotEmpty()) shortDurations[shortDurations.size / 2] else 889
        val halves = ArrayList<Boolean>(64)
        pattern.forEachIndexed { idx, dur ->
            val isMark = idx % 2 == 0
            val n = (dur.toDouble() / unit).roundToInt().coerceAtLeast(1)
            repeat(n) { halves.add(isMark) }
        }
        if (halves.size <= rc5ToggleHalfBitIndex + 1) return pattern
        val frame = if (halves.size > 28) halves.subList(0, 28).toMutableList() else halves.toMutableList()
        frame[rc5ToggleHalfBitIndex] = !frame[rc5ToggleHalfBitIndex]
        frame[rc5ToggleHalfBitIndex + 1] = !frame[rc5ToggleHalfBitIndex + 1]
        return encodeHalfBits(frame, unit)
    }

    private fun encodeHalfBits(halves: List<Boolean>, unit: Int): List<Int> {
        if (halves.isEmpty()) return emptyList()
        val list = if (halves.first()) halves else listOf(true) + halves
        val runs = ArrayList<Int>()
        var curVal = list[0]
        var runCount = 0
        for (b in list) {
            if (b == curVal) runCount++
            else {
                runs.add((runCount * unit).coerceAtLeast(20))
                curVal = b
                runCount = 1
            }
        }
        if (runCount > 0) runs.add((runCount * unit).coerceAtLeast(20))
        if (runs.size % 2 == 1) runs.add(unit * 20)
        return runs
    }

    /** Stateful helper: tracks toggle flips based on key identity and release gap (>400ms = new press). */
    class ToggleTracker {
        private var lastKey: String = ""
        private var lastTime: Long = 0L
        private var toggleBit: Boolean = false

        @Synchronized
        fun prepare(signal: ButtonSignal, nowMs: Long = System.currentTimeMillis()): ButtonSignal {
            val prepared = when {
                isSonySirc(signal.pattern) -> signal.copy(pattern = expandSonySirc(signal.pattern))
                isRc5Like(signal.pattern) -> {
                    val isNewPress = signal.key != lastKey || (nowMs - lastTime) > 400L
                    if (isNewPress) toggleBit = !toggleBit
                    lastKey = signal.key
                    lastTime = nowMs
                    if (toggleBit) signal.copy(pattern = toggleRc5(signal.pattern)) else signal
                }
                else -> {
                    lastKey = signal.key
                    lastTime = nowMs
                    signal
                }
            }
            val p = prepared.pattern
            // Ensure strict mark/space pair alignment (even length) for ConsumerIrManager HAL implementations.
            return if (p.isNotEmpty() && p.size % 2 == 1) prepared.copy(pattern = p + 40_000) else prepared
        }

        @Synchronized
        fun reset() { lastKey = ""; lastTime = 0L; toggleBit = false }
    }
}
