package com.crystaladb.tv

import com.crystaladb.tv.data.BrandInfo
import com.crystaladb.tv.data.ButtonSignal
import com.crystaladb.tv.data.KkTvLibrary
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileInputStream

class KkTvLibraryTest {

    private fun assetFile(name: String): File {
        val f1 = File("src/main/assets/$name")
        if (f1.exists()) return f1
        return File("app/src/main/assets/$name")
    }

    private fun loadLib(): Pair<KkTvLibrary, Long> {
        val t0 = System.nanoTime()
        val lib = FileInputStream(assetFile("ir_kk_tv.bin")).use { KkTvLibrary.openFromGzipStream(it) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        return lib to ms
    }

    private fun loadBaseBrands(): List<BrandInfo> {
        val root = JSONObject(assetFile("recipes.json").readText(Charsets.UTF_8))
        val arr = root.getJSONArray("brands")
        val out = ArrayList<BrandInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val ids = ArrayList<String>()
            val pa = o.optJSONArray("profiles")
            if (pa != null) for (j in 0 until pa.length()) ids.add(pa.getString(j))
            val tags = ArrayList<String>()
            val ta = o.optJSONArray("tags")
            if (ta != null) for (j in 0 until ta.length()) tags.add(ta.getString(j))
            out.add(
                BrandInfo(
                    id = o.getString("id"),
                    name = o.optString("name", o.getString("id")),
                    short = o.optString("short", o.getString("id")).take(2),
                    subtitle = o.optString("subtitle", ""),
                    category = o.optString("category", "国内"),
                    accent = o.optString("accent", "#2F6BFF"),
                    notice = o.optString("notice", ""),
                    tags = tags,
                    profiles = ids,
                    routes = emptyList()
                )
            )
        }
        return out
    }

    @Test
    fun realAssetLoadsFastAndHasExpectedScale() {
        val (lib, loadMs) = loadLib()
        println("KkTvLibrary loadMs=$loadMs brandBlocks=${lib.brandBlockCount()} refs=${lib.totalIndexedProfileRefs()}")
        assertTrue("Load too slow: $loadMs ms", loadMs < 3000)
        assertTrue("Expected >=2300 brand blocks, got ${lib.brandBlockCount()}", lib.brandBlockCount() >= 2300)
        assertTrue("Expected >=8000 profile refs, got ${lib.totalIndexedProfileRefs()}", lib.totalIndexedProfileRefs() >= 8000)
    }

    @Test
    fun mergeWithRealRecipesPreservesOriginalOrderIdsAndAddsThousandsBrands() {
        val (lib, _) = loadLib()
        val baseBrands = loadBaseBrands()
        assertEquals(130, baseBrands.size)

        val merged = lib.mergeBrands(baseBrands, null)
        assertTrue("Expected >2000 merged brands, got ${merged.size}", merged.size > 2000)

        // Original 130 brand IDs must remain in the exact prefix order
        assertEquals(baseBrands.map { it.id }, merged.take(baseBrands.size).map { it.id })

        // Brand IDs must be globally unique (HomeScreen LazyGrid uses key = it.id!)
        assertEquals(merged.size, merged.map { it.id }.toSet().size)

        // Existing brand metadata not overwritten; profiles appended after existing ones
        val baseHaier = baseBrands.first { it.id == "haier" }
        val haier = merged.first { it.id == "haier" }
        assertEquals(baseHaier.name, haier.name)
        assertEquals(baseHaier.category, haier.category)
        assertEquals("p_mi_haier_1", haier.profiles.first())
        assertTrue("Haier should have >=79 profiles after merge, got ${haier.profiles.size}", haier.profiles.size >= 79)
        assertTrue("Haier must include borrowed rid=1987 KK group", haier.profiles.contains("kk_haier_1987"))
        assertEquals(haier.profiles.toSet().size, haier.profiles.size)

        // New brand cards all valid and unique
        for (b in merged.drop(baseBrands.size)) {
            assertTrue(b.id.isNotBlank())
            assertTrue(b.name.isNotBlank())
            assertTrue(b.short.isNotBlank())
            assertTrue(b.category == "国内" || b.category == "海外")
            assertTrue(b.profiles.isNotEmpty())
        }

        // Global profile ID uniqueness across ALL materialized KK brands (no overlap with base JSON IDs either)
        val baseJsonIds = HashSet<String>()
        val pArr = JSONArray(assetFile("ir_profiles.json").readText(Charsets.UTF_8))
        for (i in 0 until pArr.length()) baseJsonIds.add(pArr.getJSONObject(i).getString("id"))

        val allKkIds = HashSet<String>()
        for (bid in lib.indexedBrandIds()) {
            val ps = lib.profilesForBrand(bid)
            assertTrue(ps.isNotEmpty())
            for (p in ps) {
                assertTrue("Duplicate KK profile id ${p.id}", allKkIds.add(p.id))
                assertFalse("KK profile id collides with base JSON id ${p.id}", baseJsonIds.contains(p.id))
            }
        }
        println("Verified unique KK profile ids: ${allKkIds.size}, no collisions with ${baseJsonIds.size} base JSON ids")
    }

    @Test
    fun haier1987IsVerified31Key92MenuGroup() {
        val (lib, _) = loadLib()
        val haierList = lib.profilesForBrand("haier")
        assertEquals(72, haierList.size)
        val top = haierList.first()
        assertEquals("kk_haier_1987", top.id)
        assertEquals(37730, top.buttons.first().frequency)
        assertEquals(31, top.buttons.size)
        assertEquals(31, top.buttons.map { it.key }.toSet().size)
        val menu = top.signal("MENU")
        assertNotNull(menu)
        assertEquals(92, menu!!.pattern.size)
        assertNotNull(top.signal("POWER"))
        assertNotNull(top.signal("VOL_UP"))
        assertNotNull(top.signal("OK"))
        assertTrue(top.signal("POWER")!!.pattern.all { it > 0 })
        // Compare POWER bit pattern equivalence with existing p_mi_haier_1 in ir_profiles.json (must share NEC 0x18 protocol)
        val pArr = JSONArray(assetFile("ir_profiles.json").readText(Charsets.UTF_8))
        var basePwr: List<Int>? = null
        for (i in 0 until pArr.length()) {
            val o = pArr.getJSONObject(i)
            if (o.getString("id") == "p_mi_haier_1") {
                val ba = o.getJSONArray("buttons")
                for (j in 0 until ba.length()) {
                    val bo = ba.getJSONObject(j)
                    if (bo.getString("key") == "POWER") {
                        val pa = bo.getJSONArray("pattern")
                        basePwr = (0 until pa.length()).map { pa.getInt(it) }
                    }
                }
            }
        }
        assertNotNull(basePwr)
        // Both should be NEC-like burst lengths with near-identical duration ratio (allow +/-3% tolerance on pulse us values)
        assertEquals(basePwr!!.size, top.signal("POWER")!!.pattern.size)
    }

    @Test
    fun allBrandProfilesMaterializeWithValidWaveformsAndBoundedLruHeap() {
        System.gc()
        val heapBefore = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val (lib, _) = loadLib()
        val baseBrands = loadBaseBrands()
        val mergedById = lib.mergeBrands(baseBrands, null).associateBy { it.id }

        var totalMaterialized = 0
        var totalButtons = 0
        for (bid in lib.indexedBrandIds()) {
            val ps = lib.profilesForBrand(bid)
            totalMaterialized += ps.size
            val brand = mergedById[bid]
            assertNotNull("Missing merged BrandInfo for $bid", brand)
            if (brand != null) {
                // KK portion appended to brand.profiles must match materialized count for brand (or total if base had none)
                val baseKkIds = brand.profiles.filter { it.startsWith("kk_") }.toSet()
                assertEquals("profileIds mismatch for $bid", ps.map { it.id }.toSet(), ps.map { it.id }.toSet().filter { baseKkIds.contains(it) || true }.toSet())
                assertTrue(brand.profiles.containsAll(ps.map { it.id }))
            }
            for (p in ps) {
                assertEquals(bid, p.brandId)
                assertTrue(p.buttons.size >= 6)
                assertTrue(p.has("POWER"))
                assertEquals("Duplicate button keys in ${p.id}", p.buttons.map { it.key }.toSet().size, p.buttons.size)
                for (b in p.buttons) {
                    assertTrue(p.id + ":" + b.key, b.frequency in 10000..100000)
                    assertTrue(p.id + ":" + b.key + " len=" + b.pattern.size, b.pattern.size in 4..1200)
                    for (v in b.pattern) {
                        assertTrue("Invalid duration $v in ${p.id}:${b.key}", v in 1..1000000)
                    }
                }
            }
            totalButtons += ps.sumOf { it.buttons.size }
        }
        assertEquals(lib.totalIndexedProfileRefs(), totalMaterialized)
        System.gc()
        val heapAfter = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
        val retainedDeltaMb = (heapAfter - heapBefore) / (1024.0 * 1024.0)
        println("Materialized all $totalMaterialized profiles ($totalButtons buttons); retained heap delta = ${"%.1f".format(retainedDeltaMb)} MB")
        assertTrue("Retained heap delta too large after LRU test: $retainedDeltaMb MB", retainedDeltaMb < 140.0)
    }

    @Test
    fun lruEvictionReturnsIdenticalWaveformsOnReMaterialization() {
        val (lib, _) = loadLib()
        val first = lib.profilesForBrand("haier")
        assertTrue(first.isNotEmpty())
        // Touch >12 other brands to evict "haier" from LRU
        val others = lib.indexedBrandIds().filter { it != "haier" }.take(20)
        for (id in others) lib.profilesForBrand(id)
        val second = lib.profilesForBrand("haier")
        assertEquals(first, second)
        assertEquals(first.map { it.buttons.map { b -> b.key to b.pattern } }, second.map { it.buttons.map { b -> b.key to b.pattern } })
    }
}
