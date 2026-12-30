package com.crystaladb.tv

import com.crystaladb.tv.data.ButtonSignal
import com.crystaladb.tv.data.IrCodec
import com.crystaladb.tv.data.IrKeys
import com.crystaladb.tv.data.IrProfile
import com.crystaladb.tv.data.IrSignalEnhancer
import com.crystaladb.tv.data.KeyRepair
import org.junit.Assert.*
import org.junit.Test

class IrCodecAndKeysTest {
    @Test
    fun rawFlipperImportKeepsMicrosecondsNotDividedBy10() {
        // Real raw lead 9000 4500 then bits and trailing repeats: first value must stay ~9000us, never ~900us.
        val rawInts = mutableListOf<Int>()
        rawInts.add(9000); rawInts.add(4500)
        repeat(32) { rawInts.add(560); rawInts.add(if (it % 2 == 0) 1690 else 560) }
        rawInts.add(560); rawInts.add(40000)
        // append second frame so trimToFirstFrame sees repeat boundary
        rawInts.add(9000); rawInts.add(4500)
        repeat(32) { rawInts.add(560); rawInts.add(if (it % 2 == 0) 1690 else 560) }
        rawInts.add(560); rawInts.add(40000)
        val text = buildString {
            appendLine("Filetype: Flipper IR File")
            appendLine("Version: 1")
            appendLine("#")
            appendLine("name: Power")
            appendLine("type: raw")
            appendLine("frequency: 38000")
            appendLine("duty_cycle: 0.33")
            appendLine("data: " + rawInts.joinToString(" "))
        }
        val res = IrCodec.importFlipperIr(text, "raw测试")
        assertNotNull(res.profile)
        val btn = res.profile!!.buttons.first { it.key == "POWER" }
        assertTrue("首段引导脉冲必须保留微秒量级(9000±50)，绝不能除以10，实际=${btn.pattern[0]}", kotlin.math.abs(btn.pattern[0] - 9000) <= 50)
        assertEquals("pattern 必须为偶数长度", 0, btn.pattern.size % 2)
        assertTrue(btn.pattern.sum() in 200..1_800_000)
    }

    @Test
    fun extendedProtocolsImportSupported() {
        val sircCmd = 0x12
        val text = """
            Filetype: Flipper IR File
            Version: 1
            #
            name: Volume+
            type: parsed
            protocol: Samsung32
            address: 07 00 00 00
            command: 01 00 00 00
            #
            name: PR+
            type: parsed
            protocol: SIRC
            address: 01 00 00 00
            command: 10 00 00 00
            #
            name: PR-
            type: parsed
            protocol: RCA
            address: 0F 00 00 00
            command: 74 00 00 00
            #
            name: Mute
            type: parsed
            protocol: NECext
            address: 00 DF 00 00
            command: 1C E3 00 00
        """.trimIndent()
        val res = IrCodec.importFlipperIr(text, "协议测试")
        assertNotNull(res.profile)
        val keys = res.profile!!.buttons.map { it.key }.toSet()
        assertTrue(keys.containsAll(setOf("VOL_UP", "CH_UP", "CH_DOWN", "MUTE")))
        res.profile!!.buttons.forEach { b ->
            assertEquals(0, b.pattern.size % 2)
            assertTrue(b.frequency in 20_000..80_000)
            assertTrue(b.pattern.all { it > 0 })
        }
        assertTrue(res.profile!!.protocols.contains("Samsung32"))
        assertEquals(sircCmd, 0x12)
    }

    @Test
    fun keyNormalizeNeverConfusesPlusAndMinus() {
        assertEquals("VOL_DOWN", IrKeys.normalize("Vol -"))
        assertEquals("VOL_DOWN", IrKeys.normalize("Volume -"))
        assertEquals("VOL_UP", IrKeys.normalize("Vol +"))
        assertEquals("VOL_UP", IrKeys.normalize("Volume+"))
        assertEquals("CH_UP", IrKeys.normalize("PR+"))
        assertEquals("CH_DOWN", IrKeys.normalize("PR-"))
        assertEquals("CH_UP", IrKeys.normalize("Ch_next"))
        assertEquals("CH_DOWN", IrKeys.normalize("ch prev"))
        assertNull(IrKeys.normalize("unknown_xyz_key"))
    }

    @Test
    fun toggleTrackerAlwaysOutputsEvenPatternsAndExpandsSonySirc() {
        val necOdd = IrCodec.encodeNec(0x5F, 0x59, false)
        assertEquals(67, necOdd.size)
        val p = IrSignalEnhancer.ToggleTracker().prepare(ButtonSignal("UP", 38_000, necOdd), 1000L)
        assertEquals(0, p.pattern.size % 2)
        assertEquals(40_000, p.pattern.last())

        val sirc = IrCodec.encodeSirc(0x01, 0x10, 12)
        assertEquals(26, sirc.size)
        assertTrue(IrSignalEnhancer.isSonySirc(sirc))
        val sp = IrSignalEnhancer.ToggleTracker().prepare(ButtonSignal("CH_UP", 40_000, sirc), 2000L)
        assertEquals(78, sp.pattern.size)
        assertEquals(0, sp.pattern.size % 2)

        // Already padded SIRC raw with big tail space should not be re-expanded
        val padded = sirc.dropLast(1) + 35_000
        assertFalse(IrSignalEnhancer.isSonySirc(padded))
    }

    @Test
    fun samsungAndRcaEncodersHaveExpectedStructure() {
        val sam = IrCodec.encodeSamsung32(0x07, 0x01)
        assertEquals(68, sam.size)
        assertEquals(4500, sam[0]); assertEquals(4500, sam[1])
        val rca = IrCodec.encodeRca(0x0F, 0x54)
        assertEquals(52, rca.size)
        assertEquals(4000, rca[0]); assertEquals(4000, rca[1])
    }

    @Test
    fun keyRepairReplacesOnlyOneKeyAndPreservesOthers() {
        val p1 = IrProfile("a", "skyworth", "组1", "test", listOf("NEC"), "",
            listOf(ButtonSignal("UP", 38000, listOf(9000, 4500, 560)), ButtonSignal("VOL_UP", 38000, listOf(9000, 4500, 560, 560))), false)
        val p2 = IrProfile("b", "skyworth", "组2", "test", listOf("NEC"), "",
            listOf(ButtonSignal("UP", 38000, listOf(9000, 4500, 560)), ButtonSignal("VOL_UP", 38000, listOf(8400, 4200, 600, 600))), false)
        val p3 = IrProfile("c", "skyworth", "组3重复候选", "test", listOf("NEC"), "",
            listOf(ButtonSignal("VOL_UP", 38000, listOf(8400, 4200, 600, 600))), false)
        val cands = KeyRepair.candidates(listOf(p1, p2, p3), "VOL_UP")
        assertEquals("相同 pattern 的候选应去重", 2, cands.size)

        val repaired = KeyRepair.applyCandidate(p1, "VOL_UP", cands[1])
        assertEquals(listOf(8400, 4200, 600, 600), repaired.buttons.first { it.key == "VOL_UP" }.pattern)
        assertEquals(listOf(9000, 4500, 560), repaired.buttons.first { it.key == "UP" }.pattern)
        assertTrue(repaired.isCustom)
        assertTrue(repaired.id.startsWith("custom_fix_"))
        assertEquals("skyworth", repaired.brandId)
    }
}
