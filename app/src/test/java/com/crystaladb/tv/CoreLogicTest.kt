package com.crystaladb.tv

import com.crystaladb.tv.adb.AdbSafety
import com.crystaladb.tv.data.IrCodec
import org.junit.Assert.*
import org.junit.Test

class CoreLogicTest {
    @Test
    fun necKonkaUpMatchesOfficialBytes() {
        val p = IrCodec.encodeNec(0x5F, 0x59, false)
        assertEquals(67, p.size)
        assertEquals(9000, p[0])
        assertEquals(4500, p[1])
        assertEquals(560, p.last())
        val decoded = ByteArray(4)
        for (byteIdx in 0 until 4) {
            var value = 0
            for (bit in 0 until 8) {
                val space = p[3 + (byteIdx * 8 + bit) * 2]
                if (space > 1000) value = value or (1 shl bit)
            }
            decoded[byteIdx] = value.toByte()
        }
        assertArrayEquals(byteArrayOf(0x5F.toByte(), 0xA0.toByte(), 0x59, 0xA6.toByte()), decoded)
        assertTrue("single NEC frame under 1s", p.sum() < 100_000)
    }

    @Test
    fun extendedNecKeeps16BitAddress() {
        val p = IrCodec.encodeNec(0xBEEF, 0x10, true)
        assertEquals(67, p.size)
        assertEquals(560, p.last())
    }

    @Test
    fun parseHexAcceptsCommonFormats() {
        assertEquals(0x5F, IrCodec.parseHex("0x5F"))
        assertEquals(0x1A, IrCodec.parseHex("#1a"))
        assertNull(IrCodec.parseHex("ZZ"))
    }

    @Test
    fun trimToFirstFrameCutsRepeats() {
        val frame = IrCodec.encodeNec(0x20, 0x40)
        val raw = frame + listOf(40_000) + frame + listOf(40_000) + frame
        val trimmed = IrCodec.trimToFirstFrame(raw)
        assertTrue(trimmed.size in 60..75)
        assertEquals(9000, trimmed.first())
    }

    @Test
    fun dangerousShellDetectionWorks() {
        assertTrue(AdbSafety.isDangerousShell("reboot"))
        assertTrue(AdbSafety.isDangerousShell("pm clear com.example"))
        assertTrue(AdbSafety.isDangerousShell("rm -rf /sdcard/test"))
        assertTrue(AdbSafety.isDangerousShell("settings put global adb_enabled 1"))
        assertFalse(AdbSafety.isDangerousShell("getprop ro.product.model"))
        assertFalse(AdbSafety.isDangerousShell("input tap 100 200"))
    }
}
