package com.crystaladb.tv

import com.crystaladb.tv.adb.LanTvParsers
import com.crystaladb.tv.data.IrKeys
import com.crystaladb.tv.data.OneClickMacros
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneClickLogicTest {

    @Test
    fun ssdpHeadersAndXmlParsedCorrectly() {
        val raw = "HTTP/1.1 200 OK\r\nLocation: http://192.168.1.66:8060/\r\nST: upnp:rootdevice\r\nContent-Length: 123\r\n\r\n"
        val headers = LanTvParsers.parseSsdpHeaders(raw)
        assertEquals("http://192.168.1.66:8060/", headers["location"])
        assertEquals("upnp:rootdevice", headers["st"])

        val xml = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><friendlyName>客厅海信电视</friendlyName><manufacturer>Hisense</manufacturer><modelName>65E5N-PRO</modelName></device></root>"""
        val (mfg, model, friendly) = LanTvParsers.parseDeviceDescriptionXml(xml)
        assertEquals("Hisense", mfg)
        assertEquals("65E5N-PRO", model)
        assertEquals("客厅海信电视", friendly)
    }

    @Test
    fun brandGuessingOrderAndNonAndroidFlags() {
        assertEquals("hisense", LanTvParsers.guessBrand("Hisense", "65E5N", "客厅电视").brandId)
        assertEquals("ffalcon", LanTvParsers.guessBrand("TCL", "FFALCON 雷鸟", "").brandId)
        assertEquals("tcl", LanTvParsers.guessBrand("TCL", "75Q10K", "").brandId)
        assertEquals("coocaa", LanTvParsers.guessBrand("coocaa", "酷开电视", "").brandId)
        assertEquals("skyworth", LanTvParsers.guessBrand("Skyworth", "55A5D", "").brandId)
        assertEquals("xiaomi", LanTvParsers.guessBrand("小米科技", "Mi TV", "").brandId)
        assertEquals("casarte_tv", LanTvParsers.guessBrand("Haier", "Casarte TV", "").brandId)

        val samsung = LanTvParsers.guessBrand("Samsung Electronics", "Samsung Tizen TV", "")
        assertEquals("samsung", samsung.brandId)
        assertTrue(samsung.nonAndroidSuspect)

        val lg = LanTvParsers.guessBrand("LG Electronics", "webOS TV OLED65", "")
        assertEquals("lg", lg.brandId)
        assertTrue(lg.nonAndroidSuspect)
    }

    @Test
    fun allBrandMacrosNeverContainPowerAndValidateClean() {
        val brandIds = listOf("xiaomi", "tcl", "ffalcon", "hisense", "skyworth", "panasonic", "huawei_tv", "android")
        for (bid in brandIds) {
            val segs = OneClickMacros.segmentsFor(bid, null)
            val errs = OneClickMacros.validateSegments(segs)
            assertTrue("$bid should validate clean: $errs", errs.isEmpty())
            val allKeys = segs.flatMap { it.keys }
            assertFalse("$bid must never blind-send POWER", allKeys.contains("POWER"))
            assertTrue("$bid all keys must be known in IrKeys", allKeys.all { it in IrKeys.autoAllowed })
        }
        // Explicit power attempt must be rejected by validator
        val bad = listOf(com.crystaladb.tv.data.MacroSegment("bad", listOf("POWER"), 400, 500, ""))
        assertTrue(OneClickMacros.validateSegments(bad).isNotEmpty())
    }

    @Test
    fun privateLanHostValidation() {
        assertTrue(OneClickMacros.isPrivateLanHost("192.168.1.20"))
        assertTrue(OneClickMacros.isPrivateLanHost("10.0.0.15"))
        assertFalse(OneClickMacros.isPrivateLanHost("8.8.8.8"))
        assertFalse(OneClickMacros.isPrivateLanHost("192.168.999.1"))
    }
}
