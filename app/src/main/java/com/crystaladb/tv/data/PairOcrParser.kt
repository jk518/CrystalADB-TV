package com.crystaladb.tv.data

data class PairParseResult(
    val ip: String = "",
    val pairPort: String = "",
    val pairCode: String = "",
    val connectPort: String = "",
    val confidence: String = ""
)

/**
 * Pure parser for Android 11+ "Wireless debugging / 无线调试" pairing dialog OCR lines.
 * Handles Chinese and English TV UIs, distinguishing pairing port from connection port.
 */
object PairOcrParser {
    private val endpointRegex = Regex("""(\d{1,3}(?:\.\d{1,3}){3})\s*[:：]\s*(\d{4,5})""")
    private val sixDigitRegex = Regex("""(?<!\d)(\d{6})(?!\d)""")
    private val ipOnlyRegex = Regex("""(?<!\d)((?:\d{1,3}\.){3}\d{1,3})(?!\d)""")

    private fun validIp(ip: String): Boolean {
        val parts = ip.split('.')
        return parts.size == 4 && parts.all { val n = it.toIntOrNull() ?: -1; n in 0..255 }
    }

    fun parseLines(lines: List<String>): PairParseResult {
        var ip = ""
        var pairPort = ""
        var connectPort = ""
        var pairCode = ""

        for (idx in lines.indices) {
            val line = lines[idx]
            val neighborCtx = lines.getOrNull(idx - 1).orEmpty() + " " + lines.getOrNull(idx + 1).orEmpty()
            val isPairContext = line.contains("配对") || line.contains("pair", true) ||
                ((neighborCtx.contains("配对码") || neighborCtx.contains("pairing code", true)) && !line.contains("连接端口"))
            val endpoints = endpointRegex.findAll(line).map { it.groupValues }.toList()
            for (ep in endpoints) {
                val host = ep[1]
                val port = ep[2].toIntOrNull() ?: 0
                if (!validIp(host) || port !in 1024..65535) continue
                if (ip.isBlank()) ip = host
                if (isPairContext || line.contains("code", true)) {
                    if (pairPort.isBlank()) pairPort = ep[2]
                } else {
                    if (connectPort.isBlank()) connectPort = ep[2]
                    if (pairPort.isBlank() && endpoints.size == 1 && lines.getOrNull(idx + 1).orEmpty().contains("配对码")) {
                        // Pair dialog often splits "IP:port" and "配对码" onto two lines.
                        pairPort = ep[2]
                    }
                }
            }

            val sixes = sixDigitRegex.findAll(line).map { it.value }.toList()
            if (pairCode.isBlank() && sixes.isNotEmpty()) {
                pairCode = sixes.first()
            }

            if (ip.isBlank()) {
                val ipMatch = ipOnlyRegex.find(line)?.value
                if (ipMatch != null && validIp(ipMatch)) ip = ipMatch
            }
            // Handle standalone "配对端口：37219" or "Pairing port: 37219"
            if (pairPort.isBlank() && (isPairContext) && line.contains("端口") || line.contains("Pairing port", true)) {
                val nums = Regex("""(?<!\d)(\d{4,5})(?!\d)""").findAll(line).map { it.value }.filter { (it.toIntOrNull() ?: 0) in 1024..65535 }.toList()
                if (nums.isNotEmpty() && nums.first() != pairCode) pairPort = nums.first()
            }
        }

        // If only one port was found and a 6-digit pairing code exists, prefer assigning it to pairPort too
        if (pairPort.isBlank() && connectPort.isNotBlank() && pairCode.isNotBlank()) pairPort = connectPort
        val filled = listOf(ip, pairPort, pairCode).count { it.isNotBlank() }
        val confidence = "$filled/3 项已识别" + if (connectPort.isNotBlank()) "，含连接端口 $connectPort" else ""
        return PairParseResult(ip, pairPort, pairCode, connectPort, confidence)
    }
}
