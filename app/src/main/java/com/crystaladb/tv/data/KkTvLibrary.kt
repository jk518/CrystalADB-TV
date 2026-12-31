package com.crystaladb.tv.data

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.LinkedHashMap
import java.util.zip.GZIPInputStream

/**
 * 扩充全品牌电视离线码库读取器（紧凑 gzip 二进制 + 原生 ByteArray 偏移索引 + 按品牌惰性物化 + 有界 LRU 缓存）。
 *
 * 设计目标：
 * 1. 启动时不把上千万个微秒整数装箱成 List<Int>，避免低配安卓 8 手机 OOM / 启动卡顿。
 * 2. 二进制资产只有约 2MB，解压后约 33MB 连续 ByteArray 常驻，每个品牌记录好各码组的精确字节偏移。
 * 3. 只有真正进入某品牌试码 / 一键开启时才把该品牌几十组码物化成 IrProfile，并用最多 12 个品牌的 LRU 限制内存。
 * 4. 纯 JVM 实现（不依赖 org.json / android.util.Log），方便本地 JVM 单元测试直接跑真实资产做往返校验。
 */
class KkTvLibrary private constructor(private val data: ByteArray) {

    private class IndexedBrand(
        val brandId: String,
        val isNewBrand: Boolean,
        val isDomestic: Boolean,
        val nameZh: String,
        val nameEn: String,
        val tagText: String,
        val profileOffsets: IntArray,
        val profileIds: List<String>
    )

    private class ByteCursor(val buf: ByteArray) {
        var pos: Int = 0
        fun readU8(): Int = buf[pos++].toInt() and 0xFF
        fun readU16(): Int {
            val v = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
            pos += 2
            return v
        }
        fun readI32(): Int {
            val v = ((buf[pos].toInt() and 0xFF) shl 24) or
                ((buf[pos + 1].toInt() and 0xFF) shl 16) or
                ((buf[pos + 2].toInt() and 0xFF) shl 8) or
                (buf[pos + 3].toInt() and 0xFF)
            pos += 4
            return v
        }
        fun readStr(): String {
            val len = readU16()
            if (len == 0) return ""
            val s = String(buf, pos, len, Charsets.UTF_8)
            pos += len
            return s
        }
        fun skip(n: Int) { pos += n }
    }

    private val index: LinkedHashMap<String, IndexedBrand> = LinkedHashMap()

    // Bounded LRU cache (max 12 brands materialized at a time), access-order
    private val materializedLru = object : LinkedHashMap<String, List<IrProfile>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<IrProfile>>?): Boolean = size > 12
    }

    init {
        indexAll()
    }

    private fun indexAll() {
        val cur = ByteCursor(data)
        require(cur.readI32() == MAGIC_INT) { "Invalid KkTv magic header" }
        val ver = cur.readU16()
        require(ver == FORMAT_VERSION) { "Unsupported KkTv format version: $ver" }
        val brandBlocks = cur.readU16()
        val pwrIdx = KEY_LIST.indexOf("POWER")

        for (b in 0 until brandBlocks) {
            val brandId = cur.readStr()
            val flags = cur.readU8()
            val nameZh = cur.readStr()
            val nameEn = cur.readStr()
            val tagText = cur.readStr()
            val pCount = cur.readU16()
            val blkLen = cur.readI32()
            val blkEnd = cur.pos + blkLen

            val offsets = IntArray(pCount)
            val ids = ArrayList<String>(pCount)
            var kept = 0

            for (p in 0 until pCount) {
                val profileStart = cur.pos
                val pid = cur.readStr()
                cur.readI32() // kkRid (not needed for index validation)
                cur.readI32() // fre
                val bCount = cur.readU8()
                var valid = pid.isNotEmpty() && bCount >= 6
                var mask = 0L
                for (k in 0 until bCount) {
                    val keyIdx = cur.readU8()
                    val plen = cur.readU16()
                    if (keyIdx !in KEY_LIST.indices) {
                        valid = false
                    } else {
                        val bit = 1L shl keyIdx
                        if ((mask and bit) != 0L) valid = false
                        mask = mask or bit
                    }
                    if (plen < 4 || plen > 1200) valid = false
                    for (i in 0 until plen) {
                        val u = cur.readU16()
                        if (u == 65535) {
                            val big = cur.readI32()
                            if (big <= 0 || big > 1000000) valid = false
                        }
                    }
                }
                val keyMask = mask
                if (pwrIdx in 0..63 && (keyMask and (1L shl pwrIdx)) != 0L && Integer.bitCount(keyMask.toInt()) >= 6) {
                    // valid flag already covers lengths and ranges
                } else {
                    valid = false
                }

                if (valid && cur.pos <= blkEnd) {
                    offsets[kept] = profileStart
                    ids.add(pid)
                    kept++
                }
            }
            cur.pos = blkEnd // exact block alignment guarantee

            if (kept > 0 && brandId.isNotEmpty()) {
                val finalOffsets = if (kept == pCount) offsets else offsets.copyOf(kept)
                index[brandId] = IndexedBrand(
                    brandId = brandId,
                    isNewBrand = (flags and 1) != 0,
                    isDomestic = (flags and 2) != 0,
                    nameZh = nameZh,
                    nameEn = nameEn,
                    tagText = tagText,
                    profileOffsets = finalOffsets,
                    profileIds = if (kept == pCount) ids else ids.subList(0, kept).toList()
                )
            }
        }
    }

    fun brandBlockCount(): Int = index.size
    fun indexedBrandIds(): Set<String> = index.keys.toSet()
    fun totalIndexedProfileRefs(): Int = index.values.sumOf { it.profileIds.size }

    fun mergeBrands(baseBrands: List<BrandInfo>, genericBrand: BrandInfo?): List<BrandInfo> {
        val byId = LinkedHashMap<String, BrandInfo>()
        baseBrands.forEach { byId[it.id] = it }
        val accents = listOf("#2F6BFF", "#0E9F6E", "#7C3AED", "#D97706", "#DC2626", "#0891B2", "#4F46E5", "#059669", "#C026D3", "#0284C7")
        val fallbackRoutes = genericBrand?.routes.orEmpty()

        for (ib in index.values) {
            val ids = ib.profileIds
            val existing = byId[ib.brandId]
            if (existing != null && !ib.isNewBrand) {
                byId[ib.brandId] = existing.copy(profiles = (existing.profiles + ids).distinct())
            } else if (existing == null) {
                val nm = ib.nameZh.ifBlank { ib.nameEn.ifBlank { ib.brandId } }
                val short = if (nm.any { it.code > 127 }) nm.take(2) else nm.take(2).uppercase()
                val extraTags = ib.tagText.split(' ', '\t').map { it.trim() }.filter { it.isNotBlank() }
                val tags = (listOf(nm, ib.nameEn) + extraTags).filter { it.isNotBlank() }.distinct().take(14)
                val accent = accents[Math.floorMod(ib.brandId.hashCode(), accents.size)]
                byId[ib.brandId] = BrandInfo(
                    id = ib.brandId,
                    name = nm,
                    short = short,
                    subtitle = "扩充码库 · ${ids.size} 组可用码",
                    category = if (ib.isDomestic) "国内" else "海外",
                    accent = accent,
                    notice = "本品牌已收录 ${ids.size} 组离线红外码组。试码时请对准电视，先按「音量+」看音量条是否弹出；有反应后再核对电源/方向键，无反应就切下一组或用自动轮试（每组间隔 2 秒）。",
                    tags = tags,
                    profiles = ids,
                    routes = fallbackRoutes
                )
            } else {
                // existing brandId present in binary flagged new (defensive): merge profiles safely
                byId[ib.brandId] = existing.copy(profiles = (existing.profiles + ids).distinct())
            }
        }
        return byId.values.toList()
    }

    @Synchronized
    fun profilesForBrand(brandId: String): List<IrProfile> {
        materializedLru[brandId]?.let { return it }
        val ib = index[brandId] ?: return emptyList()
        val cur = ByteCursor(data)
        val list = ArrayList<IrProfile>(ib.profileOffsets.size)
        for (off in ib.profileOffsets) {
            cur.pos = off
            val pid = cur.readStr()
            val kkRid = cur.readI32()
            val rawFre = cur.readI32()
            val fre = if (rawFre in 10000..100000) rawFre else 38000
            val bCount = cur.readU8()
            val btns = ArrayList<ButtonSignal>(bCount)
            val usedKeys = HashSet<String>(bCount * 2)
            for (k in 0 until bCount) {
                val keyIdx = cur.readU8()
                val plen = cur.readU16()
                val key = if (keyIdx in KEY_LIST.indices) KEY_LIST[keyIdx] else null
                if (key != null && key !in usedKeys && plen in 4..1200) {
                    val arr = ArrayList<Int>(plen)
                    var valid = true
                    for (i in 0 until plen) {
                        val u = cur.readU16()
                        val v = if (u == 65535) cur.readI32() else u
                        if (v <= 0 || v > 1000000) valid = false
                        arr.add(v)
                    }
                    if (valid && arr.size == plen) {
                        usedKeys.add(key)
                        btns.add(ButtonSignal(key = key, frequency = fre, pattern = arr))
                    }
                } else {
                    // Must still advance stream position even if invalid/duplicate key
                    for (i in 0 until plen) {
                        val u = cur.readU16()
                        if (u == 65535) cur.readI32()
                    }
                }
            }
            if (btns.isNotEmpty()) {
                list.add(
                    IrProfile(
                        id = pid,
                        brandId = brandId,
                        label = "扩充 #$kkRid（${btns.size}键）",
                        source = "扩充全品牌离线红外码库",
                        protocols = listOf("TV-IR"),
                        note = "原始遥控器编号 #$kkRid · 载波 ${fre}Hz · 共 ${btns.size} 个标准按键。试码优先用音量+验证，无反应切下一组。",
                        buttons = btns,
                        isCustom = false
                    )
                )
            }
        }
        materializedLru[brandId] = list
        return list
    }

    companion object {
        private const val MAGIC_INT = 0x4B4B5431 // "KKT1"
        private const val FORMAT_VERSION = 2

        val KEY_LIST = listOf(
            "POWER", "VOL_UP", "VOL_DOWN", "CH_UP", "CH_DOWN", "UP", "DOWN", "LEFT", "RIGHT",
            "OK", "MENU", "BACK", "HOME", "EXIT", "SOURCE", "MUTE", "VOICE", "DISPLAY", "INFO",
            "SETTINGS", "GUIDE", "HDMI", "DIGIT_0", "DIGIT_1", "DIGIT_2", "DIGIT_3", "DIGIT_4",
            "DIGIT_5", "DIGIT_6", "DIGIT_7", "DIGIT_8", "DIGIT_9"
        )

        fun openFromGzipStream(gzStream: InputStream): KkTvLibrary {
            GZIPInputStream(gzStream.buffered()).use { gz ->
                val out = ByteArrayOutputStream(35 * 1024 * 1024)
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = gz.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                return KkTvLibrary(out.toByteArray())
            }
        }
    }
}
