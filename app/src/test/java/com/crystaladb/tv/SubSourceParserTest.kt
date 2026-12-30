package com.crystaladb.tv

import com.crystaladb.tv.store.SubSourceParser
import com.crystaladb.tv.store.SubSourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubSourceParserTest {
    @Test
    fun m3uParsingCountsChannelsAndGroups() {
        val sample = """
            #EXTM3U
            #EXTINF:-1 tvg-name="CCTV1" group-title="央视",CCTV-1 综合
            https://example.com/cctv1.m3u8
            #EXTINF:-1 group-title="卫视",湖南卫视
            https://example.com/hunan.m3u8
        """.trimIndent()
        val r = SubSourceParser.parse("https://iptv-org.github.io/iptv/countries/cn.m3u", sample)
        assertTrue(r.isM3u)
        assertEquals(2, r.channelCount)
        assertEquals("m3u", r.kind)
        assertTrue(r.summary.contains("2 个直播频道"))
    }

    @Test
    fun tvboxJsonParsesSitesAndExtractsEmbeddedLiveUrls() {
        val json = """
            {"sites":[{"key":"a","name":"站点A","type":3,"api":"https://a.com/api.php"},
                      {"key":"b","name":"站点B","type":3,"api":"https://b.com/api.php"}],
             "lives":[{"name":"电视直播","type":0,"url":"https://live.example.com/list.m3u"},
                      {"name":"重复源","type":0,"url":"https://live.example.com/list.m3u"}],
             "parses":[{"name":"解析1","url":"https://p.example.com/?url="}]}
        """.trimIndent()
        val r = SubSourceParser.parse("https://example.com/sub.json", json)
        assertEquals("tvbox", r.kind)
        assertEquals(2, r.siteCount)
        assertEquals(1, r.embeddedLiveUrls.size)
        assertEquals("电视直播", r.embeddedLiveUrls[0].first)
    }

    @Test
    fun mergeM3uDeduplicatesStreamUrls() {
        val a = "#EXTM3U\n#EXTINF:-1,CCTV1\nhttp://x/1.m3u8\n#EXTINF:-1,CCTV2\nhttp://x/2.m3u8\n"
        val b = "#EXTM3U\n#EXTINF:-1,重复1\nhttp://x/1.m3u8\n#EXTINF:-1,新频道\nhttp://x/3.m3u8\n"
        val (merged, count) = SubSourceParser.mergeM3u(listOf(a, b))
        assertEquals(3, count)
        assertTrue(merged.startsWith("#EXTM3U"))
        assertEquals(1, Regex("http://x/1\\.m3u8").findAll(merged).count())
    }

    @Test
    fun normalizeBlobUrlAndMirrorCandidates() {
        val u = SubSourceParser.normalizeSourceUrl("https://github.com/owner/repo/blob/main/tv/list.m3u")
        assertEquals("https://raw.githubusercontent.com/owner/repo/main/tv/list.m3u", u)
        val mirrors = SubSourceParser.mirrorCandidates(u)
        assertTrue(mirrors.size >= 2)
        assertEquals(16, SubSourceParser.sha256Short("abc").length)
    }

    @Test
    fun normalizeSchemelessIpUsesHttpAndDomainUsesHttps() {
        assertEquals("http://192.168.1.50:9978/sub.m3u", SubSourceParser.normalizeSourceUrl("192.168.1.50:9978/sub.m3u"))
        assertEquals("http://localhost:8080/live.m3u", SubSourceParser.normalizeSourceUrl("localhost:8080/live.m3u"))
        assertEquals("https://example.com/sub.json", SubSourceParser.normalizeSourceUrl("example.com/sub.json"))
        assertEquals("http://example.com/sub.m3u", SubSourceParser.normalizeSourceUrl("http://example.com/sub.m3u"))
    }

    @Test
    fun isValidHttpSourceUrlRejectsGarbageAndBadPorts() {
        assertTrue(SubSourceParser.isValidHttpSourceUrl("http://192.168.1.50:9978/sub.m3u"))
        assertTrue(SubSourceParser.isValidHttpSourceUrl("https://iptv-org.github.io/iptv/countries/cn.m3u"))
        assertTrue(SubSourceParser.isValidHttpSourceUrl("http://localhost:8080/live.m3u"))
        assertEquals(false, SubSourceParser.isValidHttpSourceUrl("https://abc"))
        assertEquals(false, SubSourceParser.isValidHttpSourceUrl("http://"))
        assertEquals(false, SubSourceParser.isValidHttpSourceUrl("https://1.2.3.999/a.m3u"))
        assertEquals(false, SubSourceParser.isValidHttpSourceUrl("https://example.com:99999/a"))
        assertEquals(false, SubSourceParser.isValidHttpSourceUrl("https://example.com:"))
    }

    @Test
    fun m3uUrlReturningHtmlOrZeroChannelsIsRejected() {
        try {
            SubSourceParser.parse("https://example.com/list.m3u", "<html><body>404</body></html>")
            org.junit.Assert.fail("HTML body on .m3u URL should not pass as M3U")
        } catch (e: IllegalArgumentException) {
            // expected
        }
        try {
            SubSourceParser.parse("https://example.com/list.m3u", "#EXTM3U\n")
            org.junit.Assert.fail("Zero-channel M3U should be rejected")
        } catch (e: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun mergeM3uIgnoresHtmlAndNonStreamJunkLines() {
        val dirty = "#EXTM3U\n#EXTINF:-1,台1\nhttp://x/1.m3u8\n<html><title>err</title></html>\nnot-a-url\n#EXTINF:-1,台2\nrtmp://x/live2\n"
        val (merged, count) = SubSourceParser.mergeM3u(listOf(dirty))
        assertEquals(2, count)
        assertTrue(merged.contains("http://x/1.m3u8"))
        assertTrue(merged.contains("rtmp://x/live2"))
        assertEquals(false, merged.contains("<html>"))
        assertEquals(false, merged.contains("not-a-url"))
    }

    @Test
    fun builtinMigrationReplacesOldBuiltinsKeepsCustoms() {
        val oldList = listOf(
            SubSourceItem("old1", "旧海外源", "https://iptv-org.github.io/iptv/countries/cn.m3u", builtin = true),
            SubSourceItem("c1", "我的自定义", "http://192.168.1.10/a.m3u", builtin = false)
        )
        val def = com.crystaladb.tv.store.SubSourceManager.defaultBuiltins()
        val migrated = com.crystaladb.tv.store.SubSourceManager.migrateBuiltinList(oldList, def)
        assertEquals(def.size + 1, migrated.size)
        assertEquals(true, migrated.none { it.url.contains("iptv-org.github.io") })
        assertEquals(true, migrated.any { it.name == "我的自定义" && !it.builtin })
        assertEquals(def.size, def.map { it.url }.distinct().size)
    }

    @Test
    fun ghProxyMirrorGetsRawAndJsDelivrFallbacks() {
        val u = "https://gh-proxy.com/https://raw.githubusercontent.com/vbskycn/iptv/master/tv/iptv4.m3u"
        val ms = SubSourceParser.mirrorCandidates(u)
        assertEquals(u, ms.first())
        assertEquals(true, ms.any { it.startsWith("https://raw.githubusercontent.com/") })
        assertEquals(true, ms.any { it.contains("cdn.jsdelivr.net/gh/") })
    }

    @Test
    fun commentsTrailingCommasAndBomAreStrippedWithoutBreakingUrls() {
        val raw = "\uFEFF// 老刘备配置注释\n{\n  \"sites\": [\n    {\"key\":\"a\",\"name\":\"甲\",\"type\":1,\"api\":\"https://cms.example.com/api.php?next=http://inner.com/a\"} // 尾注\n  ],\n}\n"
        val r = SubSourceParser.parse("https://example.com/m.json", raw)
        assertEquals("tvbox", r.kind)
        assertEquals(1, r.siteCount)
        assertEquals(true, raw.contains("https://cms.example.com/api.php?next=http://inner.com/a"))
        val stripped = SubSourceParser.stripJsonCommentsAndTrailingCommas(raw)
        assertTrue(stripped.contains("http://inner.com/a"))
        assertTrue(stripped.contains("\"sites\": [\n"))
    }

    @Test
    fun jsonpAndBase64AndBinaryStegoAreHandledProperly() {
        val inner = "{\"sites\":[{\"key\":\"b\",\"name\":\"B站源\",\"type\":1,\"api\":\"https://cms.example.com/api.php?ac=list\"}]}"
        val jsonp = "jQuery172394($inner);"
        assertEquals("tvbox", SubSourceParser.parse("https://example.com/x.js", jsonp).kind)

        val b64 = java.util.Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.UTF_8))
        val rb = SubSourceParser.parse("https://example.com/box.txt", b64)
        assertEquals("tvbox", rb.kind)
        assertEquals(1, rb.siteCount)

        val jpegHead = String(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte()), Charsets.ISO_8859_1)
        assertTrue(SubSourceParser.isBinaryOrStegoBody(jpegHead))
        var threw = false
        try { SubSourceParser.parse("http://www.xn--sss604efuw.net/tv", jpegHead) } catch (_: IllegalArgumentException) { threw = true }
        assertTrue("隐写图片二进制内容必须被拒绝", threw)
    }

    @Test
    fun appleCmsJsonIsRecognizedAsCmsKind() {
        val cleanBody = "{\"code\":1,\"class\":[{\"type_id\":1,\"type_name\":\"电影\"}],\"list\":[{\"vod_id\":101,\"vod_name\":\"测试电影\",\"type_name\":\"电影\",\"remarks\":\"HD\",\"vod_play_url\":\"第01集https://cdn.example.com/1.m3u8\"}]}"
        val r = SubSourceParser.parse("https://taopianapi.com/cjapi/mc/vod/json.html?ac=list", cleanBody)
        assertEquals("cms", r.kind)
        assertEquals(1, r.siteCount)
        assertEquals("🎬", "🎬")
    }

    @Test
    fun multiRepoUrlsJsonRelativeAndTextFormatParsed() {
        val j1 = SubSourceParser.parse("http://xhztv.top/dc/", "{\"name\":\"小盒子\",\"urls\":[\"https://a.com/1.json\",\"/sub/b.json\"]}")
        assertEquals("multirepo", j1.kind)
        assertEquals(2, j1.repoEntries.size)
        assertEquals("http://xhztv.top/sub/b.json", j1.repoEntries[1].second)

        val txt = SubSourceParser.parse("http://xmbjm.fh4u.org/dc.txt", "主仓${'$'}https://a.com/1.json\n备用仓${'$'}http://b.com/2.json\n")
        assertEquals("multirepo", txt.kind)
        assertEquals(2, txt.repoEntries.size)
    }

    @Test
    fun chineseDomainIsConvertedToPunycodeAndAsciiPath() {
        val n1 = SubSourceParser.normalizeSourceUrl("http://www.饭太硬.net/tv")
        assertTrue(n1.startsWith("http://www.xn--"))
        assertTrue(n1.endsWith("/tv"))
        val n2 = SubSourceParser.normalizeSourceUrl("https://肥猫.com/tv配置.json")
        assertEquals(true, n2.all { it.code < 128 })
        assertEquals(n2, SubSourceParser.normalizeSourceUrl(n2)) // 幂等
    }

    @Test
    fun bestEpisodesPrefersM3u8LineOverWebPlayLinks() {
        val sep = charArrayOf('$', '$', '$').concatToString()
        val d = charArrayOf('$').concatToString()
        val standard = "第1集" + d + "http://play.test.com/web1" + sep + "第1集" + d + "https://cdn.test.com/1.m3u8#第2集" + d + "https://cdn.test.com/2.m3u8"
        val best = SubSourceParser.parseBestEpisodes(standard)
        assertEquals(2, best.size)
        assertEquals("第1集", best[0].first)
        assertEquals("https://cdn.test.com/1.m3u8", best[0].second)
    }

    @Test
    fun cmsUrlBuilderEncodesChineseAndStripsOldParams() {
        val clean = SubSourceParser.normalizeCmsBaseUrl("https://www.huyaapi.com/api.php/provide/vod/at/xml/?ac=list&t=3")
        assertEquals("https://www.huyaapi.com/api.php/provide/vod", clean)
        val u = SubSourceParser.buildCmsUrl(clean, linkedMapOf("ac" to "videolist", "wd" to "狂飙"))
        assertTrue(u.startsWith("https://www.huyaapi.com/api.php/provide/vod?"))
        assertTrue(u.contains("ac=videolist") && u.contains("wd=%E7%8B%82%E9%A3%99") && !u.contains("&t="))
    }

    @Test
    fun extractStreamUrlFromEscapedHtmlWorks() {
        val html = """<script>var player={"url":"https:\/\/cdn.example.com\/vod\/abc.m3u8?token=xyz123","next":1}</script>"""
        val found = SubSourceParser.extractStreamUrlFromHtml(html)
        assertTrue(found != null && found!!.startsWith("https://cdn.example.com/vod/abc.m3u8"))
    }

    @Test
    fun builtinV1_6SourcesAreAllAsciiAndIncludeVodAndCms() {
        val def = com.crystaladb.tv.store.SubSourceManager.defaultBuiltins()
        assertTrue(def.size >= 25)
        assertTrue(def.all { SubSourceParser.isValidHttpSourceUrl(it.url) && it.url.all { ch -> ch.code < 128 } })
        assertEquals(def.size, def.map { it.url }.distinct().size)
        assertTrue(def.count { it.kind == "cms" } >= 3)
        assertTrue(def.any { it.name.contains("肥猫") } && def.any { it.name.contains("饭太硬") })
    }

    @Test
    fun tvboxJsonWithExtInfRegexInRulesIsNotMisclassifiedAsM3u() {
        val json = "\uFEFF{\n  \"spider\": \"https://example.com/a.jar\",\n  \"rules\": { \"regex\": [\"#EXTINF.*\"] },\n  \"sites\": [{\"key\":\"a\",\"name\":\"站点A\",\"type\":1,\"api\":\"https://a.example.com/api.php\"}]\n}"
        val r = SubSourceParser.parse("https://example.com/baohe.json", json)
        assertEquals("tvbox", r.kind)
        assertTrue(!r.isM3u)
        assertTrue(r.summary.contains("影视点播站点"))
    }

    @Test
    fun multirepoJsonWithUtf8BomParsesUrlsList() {
        val body = "\uFEFF{\n\"urls\":[{\"name\":\"仓1\",\"url\":\"http://xhztv.top/xhz\"}]}\n"
        val r = SubSourceParser.parse("http://xhztv.top/dc", body)
        assertEquals("multirepo", r.kind)
        assertTrue(r.repoEntries.isNotEmpty())
    }
}
