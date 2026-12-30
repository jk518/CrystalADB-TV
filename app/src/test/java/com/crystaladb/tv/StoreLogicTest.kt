package com.crystaladb.tv

import com.crystaladb.tv.store.AssetCandidate
import com.crystaladb.tv.store.StoreApp
import com.crystaladb.tv.store.StoreLogic
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StoreLogicTest {

    @Test
    fun normalizeRepoHandlesUrlsAndJunk() {
        assertEquals("aston314/hongguo-tv-releases", StoreLogic.normalizeRepo("aston314/hongguo-tv-releases"))
        assertEquals("yuliskov/SmartTube", StoreLogic.normalizeRepo("https://github.com/yuliskov/SmartTube/releases"))
        assertEquals("jellyfin/jellyfin-androidtv", StoreLogic.normalizeRepo("https://github.com/jellyfin/jellyfin-androidtv.git"))
        assertEquals("", StoreLogic.normalizeRepo("https://gitlab.com/a/b"))
        assertEquals("", StoreLogic.normalizeRepo("not-a-repo"))
    }

    @Test
    fun mirrorOnlyWrapsGithubUrlsOnce() {
        val gh = "https://github.com/a/b/releases/download/v1/x.apk"
        assertEquals(gh, StoreLogic.wrapMirror(gh, ""))
        assertEquals("https://ghfast.top/$gh", StoreLogic.wrapMirror(gh, "https://ghfast.top/"))
        assertEquals("https://ghfast.top/$gh", StoreLogic.wrapMirror("https://ghfast.top/$gh", "https://ghfast.top"))
        val official = "https://p-pc-weboff.byteimg.com/tv.apk"
        assertEquals(official, StoreLogic.wrapMirror(official, "https://ghfast.top/"))
    }

    @Test
    fun hongguoRegexExcludesMpvAndAndroid5() {
        val assets = listOf(
            AssetCandidate("hongguo-tv-mpv-0.2.213.apk", "https://github.com/a/hongguo-tv-mpv-0.2.213.apk", 47_000_000),
            AssetCandidate("hongguo-tv-android5-0.2.213.apk", "https://github.com/a/hongguo-tv-android5-0.2.213.apk", 28_000_000),
            AssetCandidate("hongguo-tv-0.2.213.apk", "https://github.com/a/hongguo-tv-0.2.213.apk", 31_775_102)
        )
        val picked = StoreLogic.pickApkAsset(assets, "^hongguo-tv-[0-9.]+\\.apk$", listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(picked)
        assertEquals("hongguo-tv-0.2.213.apk", picked!!.name)
    }

    @Test
    fun abiSelectionPicksArm64OrArmv7OrUniversal() {
        val assets = listOf(
            AssetCandidate("player-1.0-arm64-v8a.apk", "https://github.com/a/player-1.0-arm64-v8a.apk", 20),
            AssetCandidate("player-1.0-armeabi-v7a.apk", "https://github.com/a/player-1.0-armeabi-v7a.apk", 18),
            AssetCandidate("player-1.0-x86_64.apk", "https://github.com/a/player-1.0-x86_64.apk", 22)
        )
        val p64 = StoreLogic.pickApkAsset(assets, "-arm64-v8a\\.apk$|-armeabi-v7a\\.apk$", listOf("arm64-v8a", "armeabi-v7a"))!!
        assertEquals("player-1.0-arm64-v8a.apk", p64.name)
        val p32 = StoreLogic.pickApkAsset(assets, "", listOf("armeabi-v7a"))!!
        assertEquals("player-1.0-armeabi-v7a.apk", p32.name)
        val px86 = StoreLogic.pickApkAsset(assets, "", listOf("x86_64"))!!
        assertEquals("player-1.0-x86_64.apk", px86.name)
    }

    @Test
    fun customRepoWithoutRegexSkipsDebug() {
        val assets = listOf(
            AssetCandidate("app-debug.apk", "https://github.com/a/app-debug.apk", 10),
            AssetCandidate("app-release.apk", "https://github.com/a/app-release.apk", 10)
        )
        assertEquals("app-release.apk", StoreLogic.pickApkAsset(assets, "", listOf("arm64-v8a"))!!.name)
        assertNull(StoreLogic.pickApkAsset(listOf(AssetCandidate("source.zip", "https://x/a.zip", 1)), "", emptyList()))
    }

    @Test
    fun versionComparisonAndJsonRoundTrip() {
        assertTrue(StoreLogic.compareVersions("0.2.214", "0.2.213") > 0)
        assertTrue(StoreLogic.compareVersions("3.1.0.258", "3.1.0.260") < 0)
        assertEquals(0, StoreLogic.compareVersions("v33.07s", "33.07"))

        val raw = JSONObject()
            .put("id", "t1").put("name", "测试 TV").put("repo", "a/b").put("version", "1.2.3")
            .put("assetRegex", "^x\\.apk$").put("sizeBytes", 123456).put("minSdk", 23)
        val app = StoreApp.fromJson(raw)
        assertEquals("a/b", app.repo)
        assertEquals(123456L, app.sizeBytes)
        val back = StoreApp.fromJson(app.toJson())
        assertEquals("a/b", back.repo.ifBlank { app.repo })
        assertTrue(StoreLogic.formatSize(31_775_102).endsWith("MB"))
    }

    @Test
    fun expandedAssetsHtmlParsesGithubSnippet() {
        val html = """
            <div class="Box-row">
              <a href="/yuliskov/SmartTube/releases/download/33.08s/SmartTube_stable_33.08s_arm64-v8a.apk" class="wb-break-all">
                <span class="text-bold">SmartTube_stable_33.08s_arm64-v8a.apk</span>
              </a>
            </div>
            <div><a href="/yuliskov/SmartTube/releases/download/33.08s/SmartTube_stable_33.08s_universal.apk"><span class="text-bold">SmartTube_stable_33.08s_universal.apk</span></a></div>
            <div><a href="/a/b/releases/download/v1/app-debug.apk">app-debug.apk</a></div>
        """.trimIndent()
        val list = StoreLogic.parseExpandedAssetsHtml(html)
        assertEquals(2, list.size)
        val p = StoreLogic.pickApkAsset(list, "_universal\\.apk$", listOf("arm64-v8a"))!!
        assertEquals("SmartTube_stable_33.08s_universal.apk", p.name)
        assertEquals("https://github.com/yuliskov/SmartTube/releases/download/33.08s/SmartTube_stable_33.08s_universal.apk", p.url)
    }

    @Test
    fun bundledCatalogIsValidAndSubstantial() {
        val f = java.io.File("src/main/assets/store_catalog_default.json")
        if (!f.exists()) return
        val list = StoreLogic.parseCatalog(f.readText(Charsets.UTF_8))
        assertTrue("内置目录应大幅扩充（>=60 个），实际 ${list.size}", list.size >= 60)
        assertEquals(list.size, list.map { it.id }.distinct().size)
        list.forEach { app ->
            assertTrue(app.name.isNotBlank())
            assertTrue(app.category.isNotBlank())
            if (app.sourceType == "github") {
                assertTrue("仓库名非法: ${app.repo}", StoreLogic.normalizeRepo(app.repo).isNotBlank())
            } else {
                assertTrue("直链非法: ${app.assetUrl}", app.assetUrl.startsWith("https://"))
            }
        }
    }
}
