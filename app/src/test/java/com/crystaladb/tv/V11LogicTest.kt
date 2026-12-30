package com.crystaladb.tv

import com.crystaladb.tv.adb.TvDebloater
import com.crystaladb.tv.adb.WolHelper
import com.crystaladb.tv.data.ButtonSignal
import com.crystaladb.tv.data.IrSignalEnhancer
import com.crystaladb.tv.data.PairOcrParser
import com.crystaladb.tv.data.QrShareCodec
import org.junit.Assert.*
import org.junit.Test

class V11LogicTest {
    private fun encodeHalfBits(halves: List<Boolean>, unit: Int = 889): List<Int> {
        val runs = ArrayList<Int>()
        var cur = halves[0]; var n = 0
        for (h in halves) {
            if (h == cur) n++ else { runs.add(n * unit); cur = h; n = 1 }
        }
        if (n > 0) runs.add(n * unit)
        if (runs.size % 2 == 1) runs.add(unit * 20)
        return runs
    }

    private fun rc5Sample(): List<Int> {
        val bits = listOf(1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        val halves = bits.flatMap { if (it == 1) listOf(true, false) else listOf(false, true) }
        return encodeHalfBits(halves)
    }

    @Test
    fun rc5ToggleFlipsAndTrackerHoldsSteady() {
        val base = rc5Sample()
        assertTrue(IrSignalEnhancer.isRc5Like(base))
        val toggled = IrSignalEnhancer.toggleRc5(base)
        assertNotEquals(base, toggled)
        assertTrue(IrSignalEnhancer.isRc5Like(toggled))

        val tracker = IrSignalEnhancer.ToggleTracker()
        val sig = ButtonSignal("VOL_UP", 36_000, base)
        val first = tracker.prepare(sig, 1_000L)
        val holdRepeat = tracker.prepare(sig, 1_120L)
        assertEquals("长按连发期间应保持相同翻转位", first.pattern, holdRepeat.pattern)
        val nextPress = tracker.prepare(sig, 2_000L)
        assertNotEquals("松手再按一次应翻转 RC5 toggle 位", first.pattern, nextPress.pattern)
    }

    @Test
    fun sonySircExpandsThreeFramesAndKeepsAlternation() {
        val frame = listOf(2400, 600, 1200, 600, 600, 600, 1200, 600, 600, 600, 1200, 600, 600, 600, 1200, 600, 600, 600, 1200, 600)
        assertTrue(IrSignalEnhancer.isSonySirc(frame))
        val expanded = IrSignalEnhancer.expandSonySirc(frame)
        assertEquals(60, expanded.size)
        assertEquals((frame.sum() * 3 + 2 * (45_000L - frame.sum()).coerceIn(3_000L, 30_000L)).toInt(), expanded.sum())
        // Odd ending mark frame should not merge gap into a mark
        val oddFrame = frame.dropLast(1)
        val oddExp = IrSignalEnhancer.expandSonySirc(oddFrame)
        assertEquals(59, oddExp.size)
        assertTrue(oddExp.size % 2 == 1)
        for (i in 0 until 3) {
            val headerPos = if (i == 0) 0 else i * 20
            assertEquals(oddFrame[0], oddExp[headerPos])
        }
    }

    @Test
    fun qrShareRoundTripsUnicodeJson() {
        val raw = """{"format":"crystal-ir-bundle","version":1,"profiles":[{"label":"小米电视客厅版 码组","buttons":[{"key":"MENU","frequency":38000,"pattern":[8800,4400,560,560]}]}]}"""
        val packed = QrShareCodec.compressText(raw)
        assertTrue(packed.startsWith("CADB1:"))
        assertEquals(raw, QrShareCodec.decompressText(packed))
        assertEquals(raw, QrShareCodec.decompressText(raw))
    }

    @Test
    fun debloaterProtectsCoreComponents() {
        assertNull(TvDebloater.disableCommand(listOf("com.android.settings", "com.android.systemui", "com.mitv.tv.launcher", "com.crystaladb.keeper")))
        val cmd = TvDebloater.disableCommand(listOf("com.android.settings", "com.miui.systemAdSolution")) ?: ""
        assertFalse(cmd.contains("com.android.settings"))
        assertTrue(cmd.contains("com.miui.systemAdSolution"))
        assertTrue(TvDebloater.enableCommand(listOf("com.example.a"))!!.contains("pm enable"))
    }

    @Test
    fun ocrParserExtractsPairingParameters() {
        val r1 = PairOcrParser.parseLines(listOf("使用配对码配对设备", "WLAN 配对码", "839201", "IP 地址和端口", "192.168.1.66:37219"))
        assertEquals("192.168.1.66", r1.ip)
        assertEquals("839201", r1.pairCode)
        assertEquals("37219", r1.pairPort)

        val r2 = PairOcrParser.parseLines(listOf("Pair with QR code or pairing code", "Pairing code: 482910", "IP address & Port", "192.168.1.88:37099"))
        assertEquals("192.168.1.88", r2.ip)
        assertEquals("482910", r2.pairCode)
        assertEquals("37099", r2.pairPort)
    }

    @Test
    fun wolMagicPacketFormatCorrect() {
        val mac = WolHelper.parseMac("a8-5e-45:12-34-56")
        assertNotNull(mac)
        val pkt = WolHelper.buildMagicPacket(mac!!)
        assertEquals(102, pkt.size)
        assertEquals(0xFF.toByte(), pkt[0])
        assertEquals(mac[1], pkt[13])
        assertNull(WolHelper.parseMac("12:34:ZZ"))
    }

    @Test
    fun debloaterParsesPerPackageExitCodes() {
        val out = "com.a.ad:0\ncom.b.push:1\nnoise line\npkg.with.dot:0"
        val m = TvDebloater.parseCommandResults(out)
        assertEquals(0, m["com.a.ad"])
        assertEquals(1, m["com.b.push"])
        assertEquals(0, m["pkg.with.dot"])
        assertEquals(3, m.size)
    }

    @Test
    fun qrShareBoundaryLengthsAndPadding() {
        for (n in listOf(1, 2, 3, 4, 5, 6, 7, 31, 32, 33, 1023)) {
            val raw = String(CharArray(n) { 'a' }) + "中文🎉tv" + n
            val packed = QrShareCodec.compressText(raw)
            assertFalse(packed.contains("+"))
            assertFalse(packed.contains("/"))
            assertFalse(packed.contains("="))
            assertEquals(raw, QrShareCodec.decompressText(packed))
        }
        // Standard java.util.Base64 cross-check: generated old-style payload must decode identically
        val bytes = byteArrayOf(0x00.toByte(), 0x7F, 0xFF.toByte(), 0x10, 0xFE.toByte(), 0x3C)
        val std = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertEquals(std, QrShareCodec.encodeUrlSafeNoPad(bytes))
        assertArrayEquals(bytes, QrShareCodec.decodeUrlSafe(std + "=="))
    }}

