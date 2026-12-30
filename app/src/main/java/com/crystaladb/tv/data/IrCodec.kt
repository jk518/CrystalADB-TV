package com.crystaladb.tv.data

import kotlin.math.roundToInt

object IrCodec {
    /** Single-frame standard NEC encoder. LSB first per byte, final 560us stop mark included. */
    fun encodeNec(address: Int, command: Int, extended: Boolean = false): List<Int> {
        val addr = address and 0xFFFF
        val cmd = command and 0xFF
        val bytes = if (extended) {
            listOf(addr and 0xFF, (addr shr 8) and 0xFF, cmd, cmd.inv() and 0xFF)
        } else {
            val a = addr and 0xFF
            listOf(a, a.inv() and 0xFF, cmd, cmd.inv() and 0xFF)
        }
        val out = ArrayList<Int>(67)
        out.add(9000)
        out.add(4500)
        bytes.forEach { byte ->
            for (bit in 0 until 8) {
                val one = (byte shr bit) and 1 == 1
                out.add(560)
                out.add(if (one) 1690 else 560)
            }
        }
        out.add(560)
        return out
    }

    fun parseHex(input: String): Int? {
        val clean = input.trim().replace("0x", "", ignoreCase = true).replace("#", "").replace(" ", "")
        if (clean.isEmpty()) return null
        return runCatching { clean.toInt(16) }.getOrNull()
    }

    /** Trims captured multi-repeat raw arrays down to the first repeating frame. */
    fun trimToFirstFrame(rawIn: List<Int>): List<Int> {
        var start = 0
        while (start < rawIn.size - 2 && rawIn[start] > 50_000) start++
        val raw = rawIn.drop(start).map { it.coerceAtLeast(20) }
        if (raw.size < 40) return raw.take(maxOf(2, raw.size / 2 * 2))
        val pref = raw.take(12)
        var bestI = -1
        var bestGap = -1
        var i = 24
        val limit = minOf(raw.size - 12, 700)
        while (i <= limit) {
            // Even indices are marks; i-1 is the preceding space. Prefer a true inter-frame gap.
            if (i % 2 == 0 && raw[i - 1] >= 1_500) {
                val gap = raw[i - 1]
                val err = (0 until 12).sumOf { k ->
                    kotlin.math.abs(raw[i + k] - pref[k]) / pref[k].coerceAtLeast(1).toDouble()
                } / 12.0
                if (err < 0.18 && gap > bestGap && raw.take(i).sumOf { it.toLong() } > 6_000) {
                    bestI = i
                    bestGap = gap
                }
            }
            i += 2
        }
        // Exclude the long inter-frame space right before the next frame, ending on the stop mark.
        if (bestI > 0) {
            val cut = raw.subList(0, bestI - 1)
            // Keep an explicit trailing inter-frame space so pattern has even mark/space pairs (strict HAL compatibility).
            return if (cut.size % 2 == 1) cut + 40_000 else cut
        }
        var acc = 0L
        var count = 0
        for (idx in raw.indices) {
            val v = raw[idx]
            if (idx >= 40 && idx % 2 == 1 && v > 25_000) break
            acc += v
            if (acc > 140_000) break
            count++
        }
        val n = (if (count % 2 == 1) count else count - 1).coerceAtLeast(2)
        return raw.take(minOf(n, 120))
    }

    /** Samsung32: 32-bit frame [a, a, cmd, ~cmd] LSB-first, header 4500/4500, mark 550, space 1650/550. */
    fun encodeSamsung32(address: Int, command: Int): List<Int> {
        val a = address and 0xFF
        val c = command and 0xFF
        val out = ArrayList<Int>(66)
        out.add(4500); out.add(4500)
        listOf(a, a, c, c.inv() and 0xFF).forEach { byte ->
            for (bit in 0 until 8) {
                out.add(550)
                out.add(if ((byte shr bit) and 1 == 1) 1650 else 550)
            }
        }
        out.add(550)
        out.add(45_000)
        return out
    }

    /** Single Sony SIRC frame with standard 600us trailing space (IrSignalEnhancer expands to 3 frames at send time). */
    fun encodeSirc(address: Int, command: Int, bits: Int): List<Int> {
        val mask = if (bits - 7 >= 0) (1 shl (bits - 7)) - 1 else 0
        val value = (command and 0x7F) or ((address and mask) shl 7)
        val out = ArrayList<Int>(2 + bits * 2)
        out.add(2400); out.add(600)
        for (i in 0 until bits) {
            out.add(if ((value shr i) and 1 == 1) 1200 else 600)
            out.add(600)
        }
        return out
    }

    /** RCA 24-bit frame: 4-bit address + 8-bit command + complements, header 4000/4000, mark 500, space 2000/1000. */
    fun encodeRca(address: Int, command: Int): List<Int> {
        val a = address and 0xF
        val c = command and 0xFF
        val data = (a or (c shl 4) or ((a.inv() and 0xF) shl 12) or ((c.inv() and 0xFF) shl 16)) and 0xFFFFFF
        val out = ArrayList<Int>(52)
        out.add(4000); out.add(4000)
        for (i in 0 until 24) {
            out.add(500)
            out.add(if ((data shr i) and 1 == 1) 2000 else 1000)
        }
        out.add(500)
        out.add(40_000)
        return out
    }

    data class ImportResult(val profile: IrProfile?, val importedCount: Int, val skippedCount: Int)

    fun importFlipperIr(text: String, label: String, targetBrand: String = "custom"): ImportResult {
        val blocks = mutableListOf<Map<String, String>>()
        var current = linkedMapOf<String, String>()
        text.lines().forEach { line0 ->
            val line = line0.trim()
            when {
                line.isEmpty() || line.startsWith("Filetype:") || line.startsWith("Version:") -> Unit
                line.startsWith("#") -> {
                    if (line == "#" && current.isNotEmpty()) {
                        blocks.add(current)
                        current = linkedMapOf()
                    }
                }
                line.contains(":") -> {
                    val idx = line.indexOf(':')
                    current[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
                }
            }
        }
        if (current.isNotEmpty()) blocks.add(current)

        val signals = linkedMapOf<String, ButtonSignal>()
        val foundProtocols = linkedSetOf<String>()
        var skipped = 0
        blocks.forEach { b ->
            val key = b["name"]?.let { IrKeys.normalize(it) }
            if (key == null) { skipped++; return@forEach }
            val defaultFreq = if (b["protocol"]?.startsWith("SIRC") == true) 40_000 else 38_000
            val freq = b["frequency"]?.toIntOrNull() ?: defaultFreq
            val pattern: List<Int>? = when {
                b["type"] == "raw" -> b["data"]?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull() }
                    ?.filter { v -> v > 0 }
                    ?.let { rawUs ->
                        // Flipper .ir raw values are ALREADY microseconds — do NOT divide by 10. Round to nearest 10us for noise cleanup only.
                        val rounded = rawUs.map { v -> ((v / 10.0).roundToInt() * 10).coerceAtLeast(20) }
                        val trimmed = trimToFirstFrame(rounded)
                        val even = if (trimmed.size % 2 == 1) trimmed + 40_000 else trimmed
                        even.takeIf { e -> e.size in 4..600 && e.sumOf { x -> x.toLong() } in 200L..1_800_000L }
                    }
                b["type"] == "parsed" -> {
                    val aBytes = b["address"]?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull(16) } ?: emptyList()
                    val cBytes = b["command"]?.split(Regex("\\s+"))?.mapNotNull { it.toIntOrNull(16) } ?: emptyList()
                    if (aBytes.isNotEmpty() && cBytes.isNotEmpty()) {
                        val addr = aBytes.take(4).foldIndexed(0) { idx, acc, v -> acc or ((v and 0xFF) shl (idx * 8)) }
                        val cmd = cBytes.first() and 0xFF
                        when (b["protocol"]) {
                            "NEC" -> encodeNec(addr, cmd, false)
                            "NECext" -> encodeNec(addr, cmd, true)
                            "Samsung32" -> encodeSamsung32(addr, cmd)
                            "SIRC" -> encodeSirc(addr, cmd, 12)
                            "SIRC15" -> encodeSirc(addr, cmd, 15)
                            "SIRC20" -> encodeSirc(addr, cmd, 20)
                            "RCA" -> encodeRca(addr, cmd)
                            else -> null
                        }?.let { p -> if (p.size in 4..600 && p.sumOf { x -> x.toLong() } in 200L..1_800_000L) p else null }
                    } else null
                }
                else -> null
            }
            val normalizedPattern = pattern?.let { p -> if (p.size % 2 == 1) p + 40_000 else p }
            if (normalizedPattern != null && !signals.containsKey(key)) {
                signals[key] = ButtonSignal(key, freq.coerceIn(20_000, 80_000), normalizedPattern)
                foundProtocols.add(if (b["type"] == "raw") "RAW" else (b["protocol"] ?: "NEC"))
            } else skipped++
        }
        val list = signals.values.toList()
        val profile = if (list.isEmpty()) null else IrProfile(
            id = "import_${System.currentTimeMillis()}",
            brandId = targetBrand,
            label = label.ifBlank { "导入的码组" },
            source = "用户本地导入",
            protocols = foundProtocols.toList().ifEmpty { listOf("RAW") },
            note = "本地导入解析；首次使用请先用方向键测试。",
            buttons = list,
            isCustom = true
        )
        return ImportResult(profile, list.size, skipped)
    }
}
