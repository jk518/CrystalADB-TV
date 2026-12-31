package com.crystaladb.tv.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class Repository(private val context: Context) {
    private val prefs = context.getSharedPreferences("crystal_adb_prefs", Context.MODE_PRIVATE)

    private val _builtInProfiles = MutableStateFlow<List<IrProfile>>(emptyList())
    val builtInProfiles: StateFlow<List<IrProfile>> = _builtInProfiles

    private var kkLib: KkTvLibrary? = null

    private val _brands = MutableStateFlow<List<BrandInfo>>(emptyList())
    val brands: StateFlow<List<BrandInfo>> = _brands

    private val _genericBrand = MutableStateFlow<BrandInfo?>(null)
    val genericBrand: StateFlow<BrandInfo?> = _genericBrand

    private val _customProfiles = MutableStateFlow(loadCustomProfiles())
    val customProfiles: StateFlow<List<IrProfile>> = _customProfiles

    private val _customRoutes = MutableStateFlow<Map<String, List<RecipeRoute>>>(loadCustomRoutes())
    val customRoutes: StateFlow<Map<String, List<RecipeRoute>>> = _customRoutes

    private val _selectedProfileIds = MutableStateFlow<Map<String, String>>(loadSelectedProfiles())
    val selectedProfileIds: StateFlow<Map<String, String>> = _selectedProfileIds

    private val _savedDevices = MutableStateFlow<List<SavedDevice>>(loadSavedDevices())
    val savedDevices: StateFlow<List<SavedDevice>> = _savedDevices

    private val _darkTheme = MutableStateFlow(prefs.getBoolean("dark_theme", false))
    val darkTheme: StateFlow<Boolean> = _darkTheme

    private val _remoteHapticEnabled = MutableStateFlow(prefs.getBoolean("remote_haptic_enabled", true))
    val remoteHapticEnabled: StateFlow<Boolean> = _remoteHapticEnabled.asStateFlow()

    private val _digitAutoOk = MutableStateFlow(prefs.getBoolean("digit_auto_ok", false))
    val digitAutoOk: StateFlow<Boolean> = _digitAutoOk.asStateFlow()

    private val _keepServiceEnabled = MutableStateFlow(prefs.getBoolean("keep_service_enabled", false))
    val keepServiceEnabled: StateFlow<Boolean> = _keepServiceEnabled.asStateFlow()

    fun getKeepTargets(): List<Pair<String, Int>> {
        val arrText = prefs.getString("keep_targets_json", null)
        val list = mutableListOf<Pair<String, Int>>()
        if (arrText != null) {
            runCatching {
                val arr = JSONArray(arrText)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val h = o.optString("host", "")
                    val p = o.optInt("port", 5555)
                    if (h.isNotBlank() && p in 1..65535 && !LocalNetworkUtils.isSelfIp(context, h)) list.add(h to p)
                }
            }
        }
        if (list.isEmpty()) {
            val h = prefs.getString("keep_host", "").orEmpty()
            if (h.isNotBlank() && !LocalNetworkUtils.isSelfIp(context, h)) list.add(h to prefs.getInt("keep_port", 5555))
        }
        return list.distinctBy { it.first to it.second }
    }

    fun getKeepTarget(): Pair<String, Int> = getKeepTargets().firstOrNull() ?: ((prefs.getString("keep_host", "") ?: "") to prefs.getInt("keep_port", 5555))

    fun removeKeepTarget(host: String, port: Int) {
        val rest = getKeepTargets().filterNot { it.first == host && it.second == port }
        persistKeepTargets(rest)
    }

    fun setKeepServiceEnabled(enabled: Boolean, host: String = "", port: Int = 5555) {
        val validHost = host.isBlank() || !LocalNetworkUtils.isSelfIp(context, host)
        _keepServiceEnabled.value = enabled
        prefs.edit().putBoolean("keep_service_enabled", enabled).apply()
        if (host.isNotBlank() && validHost) {
            val cur = getKeepTargets().toMutableList()
            if (cur.none { it.first == host && it.second == port }) {
                cur.add(host to port)
                persistKeepTargets(cur)
            }
            prefs.edit().putString("keep_host", host).putInt("keep_port", port).apply()
        }
    }

    private fun persistKeepTargets(list: List<Pair<String, Int>>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("host", it.first).put("port", it.second)) }
        prefs.edit().putString("keep_targets_json", arr.toString()).apply()
    }

    fun getDisabledPkgs(): Set<String> = prefs.getStringSet("disabled_by_us", emptySet())?.toSet() ?: emptySet()
    fun markDisabled(pkgs: Collection<String>, disabled: Boolean) {
        val cur = getDisabledPkgs().toMutableSet()
        if (disabled) cur.addAll(pkgs) else cur.removeAll(pkgs.toSet())
        prefs.edit().putStringSet("disabled_by_us", cur).apply()
    }

    fun updateDeviceAlias(host: String, port: Int, alias: String) {
        saveDevice(SavedDevice(host, port, alias.trim()))
    }

    fun exportCodeBundleJson(): String = JSONObject().apply {
        put("format", "crystal-ir-bundle")
        put("version", 1)
        put("exportedAt", System.currentTimeMillis())
        put("profiles", JSONArray().also { arr -> _customProfiles.value.forEach { arr.put(profileToJson(it)) } })
    }.toString(2)

    fun importCodeBundleJson(text: String): Int {
        val trimmed = text.trim()
        val arr = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            else -> {
                val o = JSONObject(trimmed)
                o.optJSONArray("profiles") ?: o.optJSONArray("customProfiles") ?: throw IllegalArgumentException("未在 JSON 中找到 profiles 码组数组")
            }
        }
        var count = 0
        for (i in 0 until arr.length()) {
            runCatching {
                val p = profileFromJson(arr.getJSONObject(i))
                saveCustomProfile(p, null)
                count++
            }
        }
        return count
    }

    private val _confirmDangerous = MutableStateFlow(prefs.getBoolean("confirm_dangerous", true))
    val confirmDangerous: StateFlow<Boolean> = _confirmDangerous

    private val _commandHistory = MutableStateFlow<List<CommandLog>>(emptyList())
    val commandHistory: StateFlow<List<CommandLog>> = _commandHistory

    private val _activityLogs = MutableStateFlow<List<String>>(loadActivityLogs())
    val activityLogs: StateFlow<List<String>> = _activityLogs

    init {
        loadBundledAssets()
        migrateAndSanitizeSelfEntries()
    }

    private fun migrateAndSanitizeSelfEntries() {
        if (prefs.getInt("sanitize_version", 0) >= 2) return
        // 1) Parse RAW persisted saved_devices to also catch stale cellular self IPs (e.g. 10.103.x.x after mobile data drops)
        //    and entries saved with this phone's own Build.MODEL as alias (e.g. alias="PJF110" from v1.6.0 self-connect).
        val selfHosts = mutableSetOf<String>()
        val rawSavedArr = runCatching { JSONArray(prefs.getString("saved_devices", "[]") ?: "[]") }.getOrNull()
        if (rawSavedArr != null) {
            for (i in 0 until rawSavedArr.length()) {
                val o = rawSavedArr.optJSONObject(i) ?: continue
                val h = o.optString("host", "").trim()
                val a = o.optString("alias", "").trim()
                if (h.isBlank()) continue
                val isSelfModel = a.isNotBlank() && a == android.os.Build.MODEL.trim() && a.lowercase() !in setOf("tv", "androidtv", "android tv")
                if (LocalNetworkUtils.isSelfIp(context, h) || isSelfModel) selfHosts.add(h)
            }
        }
        val cleanDevices = _savedDevices.value.filterNot { it.host in selfHosts || LocalNetworkUtils.isSelfIp(context, it.host) }
        _savedDevices.value = cleanDevices
        val arr = JSONArray()
        cleanDevices.forEach { arr.put(JSONObject().put("host", it.host).put("port", it.port).put("alias", it.alias).put("last", it.lastConnected)) }
        prefs.edit().putString("saved_devices", arr.toString()).apply()
        // 2) Purge self-IPs and selfHosts from keep-alive targets; disable keep daemon if nothing real remains
        val rawTargets = getKeepTargets()
        val cleanTargets = rawTargets.filterNot { it.first in selfHosts || LocalNetworkUtils.isSelfIp(context, it.first) }
        persistKeepTargets(cleanTargets)
        val cleanFirst = cleanTargets.firstOrNull()
        if (cleanFirst != null) {
            prefs.edit().putString("keep_host", cleanFirst.first).putInt("keep_port", cleanFirst.second).apply()
        } else {
            prefs.edit().remove("keep_host").apply()
            if (prefs.getBoolean("keep_service_enabled", false)) {
                prefs.edit().putBoolean("keep_service_enabled", false).apply()
                _keepServiceEnabled.value = false
            }
        }
        // 3) Migrate stale Haier selection (especially 2025 CVIA national codes picked while cycling) to verified group #1
        val haierList = allProfilesFor("haier")
        val curHaierSel = _selectedProfileIds.value["haier"].orEmpty()
        if (curHaierSel.startsWith("cvia_") || haierList.none { it.id == curHaierSel }) {
            val nextSel = _selectedProfileIds.value.toMutableMap().apply { put("haier", "p_mi_haier_1") }
            _selectedProfileIds.value = nextSel
            prefs.edit().putString("selected_profiles", JSONObject(nextSel as Map<*, *>).toString()).apply()
            logActivity("升级自动修正：海尔码组已由国标兜底码切换为实测首选「${haierList.firstOrNull()?.label ?: "第1组"}」")
        }
        prefs.edit().putBoolean("v161_sanitize_done", true).putInt("sanitize_version", 2).apply()
    }

    private fun loadBundledAssets() {
        val pText = context.assets.open("ir_profiles.json").bufferedReader().use { it.readText() }
        val pArr = JSONArray(pText)
        val profiles = (0 until pArr.length()).map { profileFromJson(pArr.getJSONObject(it)) }
        _builtInProfiles.value = profiles

        val rText = context.assets.open("recipes.json").bufferedReader().use { it.readText() }
        val root = JSONObject(rText)
        val bArr = root.getJSONArray("brands")
        _brands.value = (0 until bArr.length()).map { brandFromJson(bArr.getJSONObject(it)) }
        _genericBrand.value = brandFromJson(root.getJSONObject("genericBrand"))

        // 并入扩充全品牌离线码库（原生字节索引 + 按品牌惰性物化，避免低配机启动装箱大数组 OOM）
        runCatching {
            val lib = context.assets.open(KkTvLibraryAssetName).use { KkTvLibrary.openFromGzipStream(it) }
            kkLib = lib
            _brands.value = lib.mergeBrands(_brands.value, _genericBrand.value)
        }.onFailure {
            android.util.Log.e("Repository", "扩充码库 ir_kk_tv.bin 加载失败，保留原基础码库", it)
        }
    }

    companion object {
        private const val KkTvLibraryAssetName = "ir_kk_tv.bin"
    }

    fun allProfilesFor(brandId: String): List<IrProfile> {
        val brand = findBrand(brandId)
        val ids = brand?.profiles.orEmpty().toSet()
        val built = _builtInProfiles.value.filter { it.brandId == brandId && (ids.isEmpty() || it.id in ids) }
        val kk = kkLib?.profilesForBrand(brandId).orEmpty().filter { ids.isEmpty() || it.id in ids }
        val base = if (kk.isEmpty()) built else built + kk
        val custom = _customProfiles.value.filter { it.brandId == brandId }
        val merged = base.map { b -> custom.firstOrNull { it.id == b.id } ?: b }.toMutableList()
        custom.filter { c -> base.none { it.id == c.id } }.forEach { merged.add(it) }
        return merged
    }

    fun findBrand(id: String): BrandInfo? = _brands.value.firstOrNull { it.id == id } ?: _genericBrand.value?.takeIf { it.id == id }

    fun routesFor(brandId: String): List<RecipeRoute> {
        val base = findBrand(brandId)?.routes.orEmpty()
        return base + (_customRoutes.value[brandId].orEmpty())
    }

    fun selectedProfileFor(brandId: String): IrProfile? {
        val list = allProfilesFor(brandId)
        val selectedId = _selectedProfileIds.value[brandId]
        return list.firstOrNull { it.id == selectedId } ?: list.firstOrNull()
    }

    fun selectProfile(brandId: String, profileId: String) {
        val next = _selectedProfileIds.value.toMutableMap().apply { put(brandId, profileId) }
        _selectedProfileIds.value = next
        prefs.edit().putString("selected_profiles", JSONObject(next as Map<*, *>).toString()).apply()
        logActivity("已为品牌 $brandId 选择码组 $profileId")
    }

    fun saveCustomProfile(profile: IrProfile, brandIdForSelection: String? = null) {
        val next = _customProfiles.value.filterNot { it.id == profile.id } + profile
        _customProfiles.value = next
        prefs.edit().putString("custom_profiles", JSONArray().also { a -> next.forEach { a.put(profileToJson(it)) } }.toString()).apply()
        if (brandIdForSelection != null) selectProfile(brandIdForSelection, profile.id)
        logActivity("保存自定义码组：${profile.label}（${profile.buttons.size} 键）")
    }

    fun updateCustomMapping(profile: IrProfile, key: String, frequency: Int, pattern: List<Int>) {
        val list = profile.buttons.filterNot { it.key == key } + ButtonSignal(key, frequency, pattern)
        val updated = profile.copy(id = if (profile.isCustom) profile.id else "custom_edit_${System.currentTimeMillis()}",
            label = if (profile.isCustom) profile.label else "${profile.label}（自定义键位）",
            buttons = list, isCustom = true, source = "用户自定义按键映射")
        saveCustomProfile(updated)
    }

    fun deleteCustomProfile(id: String) {
        val next = _customProfiles.value.filterNot { it.id == id }
        _customProfiles.value = next
        prefs.edit().putString("custom_profiles", JSONArray().also { a -> next.forEach { a.put(profileToJson(it)) } }.toString()).apply()
        val sel = _selectedProfileIds.value.filterValues { it != id }
        _selectedProfileIds.value = sel
        prefs.edit().putString("selected_profiles", JSONObject(sel as Map<*, *>).toString()).apply()
    }

    fun saveCustomRoute(brandId: String, route: RecipeRoute) {
        val r = if (route.isCustom) route else route.copy(id = "custom_${System.currentTimeMillis()}", isCustom = true)
        val map = _customRoutes.value.toMutableMap()
        map[brandId] = (map[brandId].orEmpty().filterNot { it.id == r.id }) + r
        _customRoutes.value = map
        persistCustomRoutes(map)
        prefs.edit().putString("pending_custom_route", "$brandId|${r.id}").apply()
        logActivity("保存自定义配方：${r.title}")
    }

    fun consumePendingCustomRoute(brandId: String): String? {
        val raw = prefs.getString("pending_custom_route", "") ?: ""
        if (!raw.startsWith("$brandId|")) return null
        prefs.edit().remove("pending_custom_route").apply()
        return raw.substringAfter("|").takeIf { it.isNotBlank() }
    }

    fun deleteCustomRoute(brandId: String, routeId: String) {
        val map = _customRoutes.value.toMutableMap()
        map[brandId] = map[brandId].orEmpty().filterNot { it.id == routeId }
        _customRoutes.value = map
        persistCustomRoutes(map)
    }

    private fun persistCustomRoutes(map: Map<String, List<RecipeRoute>>) {
        val arr = JSONArray()
        map.forEach { (bid, routes) -> routes.forEach { arr.put(JSONObject().put("brandId", bid).put("route", routeToJson(it))) } }
        prefs.edit().putString("custom_routes", arr.toString()).apply()
    }

    fun exportUserDataJson(): String {
        val root = JSONObject()
        root.put("version", 1)
        root.put("customProfiles", JSONArray().also { a -> _customProfiles.value.forEach { a.put(profileToJson(it)) } })
        root.put("customRoutes", JSONArray().also { a ->
            _customRoutes.value.forEach { (bid, rs) -> rs.forEach { a.put(JSONObject().put("brandId", bid).put("route", routeToJson(it))) } }
        })
        root.put("savedDevices", JSONArray().also { a -> _savedDevices.value.forEach { a.put(JSONObject().put("host", it.host).put("port", it.port).put("alias", it.alias)) } })
        return root.toString(2)
    }

    fun importUserDataJson(text: String): Int {
        val root = JSONObject(text)
        var count = 0
        root.optJSONArray("customProfiles")?.let { arr ->
            for (i in 0 until arr.length()) {
                runCatching {
                    saveCustomProfile(profileFromJson(arr.getJSONObject(i)))
                    count++
                }
            }
        }
        root.optJSONArray("customRoutes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                saveCustomRoute(o.getString("brandId"), routeFromJson(o.getJSONObject("route")))
                count++
            }
        }
        root.optJSONArray("savedDevices")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                saveDevice(SavedDevice(o.getString("host"), o.optInt("port", 5555), o.optString("alias")))
            }
        }
        return count
    }

    fun saveDevice(device: SavedDevice) {
        if (LocalNetworkUtils.isSelfIp(context, device.host)) return
        if (device.alias.isNotBlank() && device.alias.trim() == android.os.Build.MODEL.trim() && device.alias.trim().lowercase() !in setOf("tv", "androidtv")) return
        val existing = _savedDevices.value.firstOrNull { it.host == device.host && it.port == device.port }
        val aliasToSave = device.alias.ifBlank { existing?.alias.orEmpty() }
        val next = (listOf(device.copy(alias = aliasToSave)) + _savedDevices.value.filterNot { it.host == device.host && it.port == device.port }).take(20)
        _savedDevices.value = next
        val arr = JSONArray()
        next.forEach { arr.put(JSONObject().put("host", it.host).put("port", it.port).put("alias", it.alias).put("last", it.lastConnected)) }
        prefs.edit().putString("saved_devices", arr.toString()).apply()
    }

    fun removeDevice(endpoint: String) {
        val next = _savedDevices.value.filterNot { it.endpoint == endpoint }
        _savedDevices.value = next
        val arr = JSONArray()
        next.forEach { arr.put(JSONObject().put("host", it.host).put("port", it.port).put("alias", it.alias)) }
        prefs.edit().putString("saved_devices", arr.toString()).apply()
    }

    fun setDarkTheme(dark: Boolean) { _darkTheme.value = dark; prefs.edit().putBoolean("dark_theme", dark).apply() }
    fun setRemoteHapticEnabled(v: Boolean) { _remoteHapticEnabled.value = v; prefs.edit().putBoolean("remote_haptic_enabled", v).apply() }
    fun setDigitAutoOk(v: Boolean) { _digitAutoOk.value = v; prefs.edit().putBoolean("digit_auto_ok", v).apply() }
    fun setConfirmDangerous(v: Boolean) { _confirmDangerous.value = v; prefs.edit().putBoolean("confirm_dangerous", v).apply() }

    fun addCommandLog(log: CommandLog) {
        _commandHistory.value = (listOf(log) + _commandHistory.value).take(80)
    }

    fun clearCommandHistory() { _commandHistory.value = emptyList() }

    fun logActivity(text: String) {
        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        val next = (listOf("$time  $text") + _activityLogs.value).take(200)
        _activityLogs.value = next
        runCatching {
            prefs.edit().putString("activity_logs_json", JSONArray(next).toString()).apply()
        }
    }

    fun clearActivityLogs() {
        _activityLogs.value = emptyList()
        prefs.edit().remove("activity_logs_json").apply()
    }

    private fun loadActivityLogs(): List<String> = runCatching {
        val s = prefs.getString("activity_logs_json", null) ?: return@runCatching emptyList()
        val arr = JSONArray(s)
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    private fun loadCustomProfiles(): List<IrProfile> = runCatching {
        val arr = JSONArray(prefs.getString("custom_profiles", "[]") ?: "[]")
        (0 until arr.length()).map { profileFromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun loadCustomRoutes(): Map<String, List<RecipeRoute>> = runCatching {
        val arr = JSONArray(prefs.getString("custom_routes", "[]") ?: "[]")
        val map = mutableMapOf<String, MutableList<RecipeRoute>>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            map.getOrPut(o.getString("brandId")) { mutableListOf() }.add(routeFromJson(o.getJSONObject("route")))
        }
        map.mapValues { it.value.toList() }
    }.getOrDefault(emptyMap())

    private fun loadSelectedProfiles(): Map<String, String> = runCatching {
        val obj = JSONObject(prefs.getString("selected_profiles", "{}") ?: "{}")
        obj.keys().asSequence().associateWith { obj.getString(it) }
    }.getOrDefault(emptyMap())

    private fun loadSavedDevices(): List<SavedDevice> = runCatching {
        val arr = JSONArray(prefs.getString("saved_devices", "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            SavedDevice(o.getString("host"), o.optInt("port", 5555), o.optString("alias"), o.optLong("last", 0L))
        }.filterNot { LocalNetworkUtils.isSelfIp(context, it.host) }
    }.getOrDefault(emptyList())

    private fun profileToJson(p: IrProfile) = JSONObject().apply {
        put("id", p.id); put("brandId", p.brandId); put("label", p.label); put("source", p.source)
        put("note", p.note); put("isCustom", true)
        put("protocols", JSONArray(p.protocols))
        put("buttons", JSONArray().also { arr ->
            p.buttons.forEach { b -> arr.put(JSONObject().put("key", b.key).put("frequency", b.frequency).put("pattern", JSONArray(b.pattern))) }
        })
    }

    private fun profileFromJson(o: JSONObject): IrProfile {
        val prot = o.optJSONArray("protocols")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf("RAW")
        val bArr = o.getJSONArray("buttons")
        val buttons = (0 until bArr.length()).map { i ->
            val b = bArr.getJSONObject(i)
            val pArr = b.getJSONArray("pattern")
            ButtonSignal(b.getString("key"), b.getInt("frequency"), (0 until pArr.length()).map { pArr.getInt(it) })
        }
        return IrProfile(o.getString("id"), o.optString("brandId", "custom"), o.getString("label"), o.optString("source"),
            prot, o.optString("note", ""), buttons, o.optBoolean("isCustom", true))
    }

    private fun routeFromJson(o: JSONObject, isCustom: Boolean = true): RecipeRoute {
        val arr = o.getJSONArray("steps")
        val steps = (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i)
            val ka = s.optJSONArray("keys")
            RecipeStep(s.getString("title"), s.getString("detail"), s.optString("expected", ""), s.optString("mode", "MANUAL"),
                if (ka == null) emptyList() else (0 until ka.length()).map { ka.getString(it) },
                s.optLong("delayMs", 360L), s.optString("action", ""))
        }
        return RecipeRoute(o.getString("id"), o.getString("title"), o.optString("subtitle", ""), o.optString("riskLevel", "SAFE"),
            o.optString("riskNotice", ""), o.optBoolean("needConsent", false), steps, isCustom)
    }

    private fun routeToJson(r: RecipeRoute) = JSONObject().apply {
        put("id", r.id); put("title", r.title); put("subtitle", r.subtitle); put("riskLevel", r.riskLevel)
        put("riskNotice", r.riskNotice); put("needConsent", r.needConsent)
        put("steps", JSONArray().also { arr ->
            r.steps.forEach { s -> arr.put(JSONObject().put("title", s.title).put("detail", s.detail).put("expected", s.expected)
                .put("mode", s.mode).put("keys", JSONArray(s.keys)).put("delayMs", s.delayMs).put("action", s.action)) }
        })
    }

    private fun brandFromJson(o: JSONObject): BrandInfo {
        val ra = o.getJSONArray("routes")
        val pa = o.optJSONArray("profiles")
        val ta = o.optJSONArray("tags")
        return BrandInfo(
            id = o.getString("id"), name = o.getString("name"), short = o.getString("short"), subtitle = o.getString("subtitle"),
            category = o.getString("category"), accent = o.getString("accent"), notice = o.optString("notice", ""),
            tags = if (ta == null) emptyList() else (0 until ta.length()).map { ta.getString(it) },
            profiles = if (pa == null) emptyList() else (0 until pa.length()).map { pa.getString(it) },
            routes = (0 until ra.length()).map { routeFromJson(ra.getJSONObject(it), false) }
        )
    }
}
