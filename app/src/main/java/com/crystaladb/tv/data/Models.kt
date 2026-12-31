package com.crystaladb.tv.data

data class ButtonSignal(
    val key: String,
    val frequency: Int,
    val pattern: List<Int>
)

data class IrProfile(
    val id: String,
    val brandId: String,
    val label: String,
    val source: String,
    val protocols: List<String>,
    val note: String = "",
    val buttons: List<ButtonSignal>,
    val isCustom: Boolean = false
) {
    val byKey: Map<String, ButtonSignal> by lazy { buttons.associateBy { it.key } }
    fun has(key: String): Boolean = byKey.containsKey(key)
    fun signal(key: String): ButtonSignal? = byKey[key]
}

data class RecipeStep(
    val title: String,
    val detail: String,
    val expected: String,
    val mode: String, // MANUAL, AUTO_KEYS
    val keys: List<String>,
    val delayMs: Long,
    val action: String = ""
)

data class RecipeRoute(
    val id: String,
    val title: String,
    val subtitle: String,
    val riskLevel: String, // SAFE, CAUTION, FACTORY
    val riskNotice: String,
    val needConsent: Boolean,
    val steps: List<RecipeStep>,
    val isCustom: Boolean = false
)

data class BrandInfo(
    val id: String,
    val name: String,
    val short: String,
    val subtitle: String,
    val category: String,
    val accent: String,
    val notice: String,
    val tags: List<String>,
    val profiles: List<String>,
    val routes: List<RecipeRoute>
)

data class SavedDevice(
    val host: String,
    val port: Int = 5555,
    val alias: String = "",
    val lastConnected: Long = System.currentTimeMillis()
) {
    val endpoint: String get() = "$host:$port"
}

data class CommandLog(
    val command: String,
    val output: String,
    val exitCode: Int,
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis()
)

data class AppEntry(
    val packageName: String,
    val system: Boolean
)

data class RemoteFileEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val sizeText: String
)

object IrKeys {
    val labels = linkedMapOf(
        "UP" to "上", "DOWN" to "下", "LEFT" to "左", "RIGHT" to "右", "OK" to "确认 OK",
        "BACK" to "返回", "HOME" to "主页", "MENU" to "菜单", "SETTINGS" to "设置",
        "SOURCE" to "信源", "EXIT" to "退出 Exit", "MUTE" to "静音",
        "VOL_UP" to "音量 +", "VOL_DOWN" to "音量 -", "CH_UP" to "频道 +", "CH_DOWN" to "频道 -",
        "POWER" to "电源（危险）",
        "DIGIT_0" to "数字 0", "DIGIT_1" to "数字 1", "DIGIT_2" to "数字 2", "DIGIT_3" to "数字 3",
        "DIGIT_4" to "数字 4", "DIGIT_5" to "数字 5", "DIGIT_6" to "数字 6", "DIGIT_7" to "数字 7",
        "DIGIT_8" to "数字 8", "DIGIT_9" to "数字 9",
        "VOICE" to "语音", "DISPLAY" to "屏显", "INFO" to "信息", "HDMI" to "HDMI", "GUIDE" to "指南"
    )

    // Auto sequences may never emit these without an explicit standalone user action.
    val autoAllowed = labels.keys.filter { it != "POWER" }.toSet()
    val safeTestKeys = listOf("UP", "LEFT", "OK", "RIGHT", "DOWN", "SETTINGS", "HOME", "MENU")

    fun label(key: String): String = labels[key] ?: key

    fun shortLabel(key: String): String = when (key) {
        "UP" -> "↑"; "DOWN" -> "↓"; "LEFT" -> "←"; "RIGHT" -> "→"; "OK" -> "OK"
        else -> labels[key]?.replace("确认 ", "")?.replace("数字 ", "") ?: key
    }

    private val exactMap = buildMap<String, String> {
        fun putMany(value: String, vararg names: String) = names.forEach { put(it, value) }
        putMany("UP", "up", "up_arrow", "arrow_up", "cursor_up", "up_1", "direction_up", "key_up")
        putMany("DOWN", "down", "down_arrow", "arrow_down", "cursor_down", "down_1", "direction_down", "key_down")
        putMany("LEFT", "left", "left_arrow", "arrow_left", "cursor_left", "left_1", "direction_left", "key_left")
        putMany("RIGHT", "right", "right_arrow", "arrow_right", "cursor_right", "right_1", "direction_right", "key_right")
        putMany("OK", "ok", "enter", "select", "center", "ok/enter", "ok_1", "ok_enter")
        putMany("BACK", "back", "return", "back_return", "back_1")
        putMany("EXIT", "exit", "exit_1")
        putMany("HOME", "home", "house", "home_1", "homepage")
        putMany("MENU", "menu", "more", "menu_1")
        putMany("VOICE", "voice", "mic", "microphone")
        putMany("DISPLAY", "display", "screen display", "info display")
        putMany("INFO", "info", "information")
        putMany("HDMI", "hdmi", "hdmi 1", "hdmi1")
        putMany("GUIDE", "guide", "epg", "program guide")
        putMany("SETTINGS", "settings", "setting", "setup")
        putMany("POWER", "power", "power_toggle", "standby", "power_off", "toggle_power")
        putMany("MUTE", "mute")
        putMany("VOL_UP", "vol_up", "vol+", "volup", "volume_up", "vol_up_1", "volume+", "volume up", "volume+", "volume_plus", "vol plus")
        putMany("VOL_DOWN", "vol_dn", "vol-", "voldown", "vol_down", "volume_down", "volume-", "volume down", "volume_minus", "vol minus")
        putMany("CH_UP", "ch_next", "chnext", "ch+", "channel_up", "prog+", "channel+", "channel up", "pr+", "pr up", "ch_up")
        putMany("CH_DOWN", "ch_prev", "chprev", "ch-", "channel_down", "prog-", "channel-", "channel down", "pr-", "pr dn", "ch_down")
        putMany("SOURCE", "source", "input", "input_select", "tv/video", "sources", "tv_av", "av")
        putMany("BACK", "return", "last")
        putMany("OK", "centre", "ok/select", "confirm")
        (0..9).forEach { putMany("DIGIT_$it", it.toString(), "num_$it", "num $it", "digit_$it", "key_$it") }
        putMany("UP", "上", "向上"); putMany("DOWN", "下", "向下"); putMany("LEFT", "左", "向左"); putMany("RIGHT", "右", "向右")
        putMany("OK", "确认", "确定", "确认键"); putMany("BACK", "返回", "返回键"); putMany("HOME", "主页", "首页", "主页键")
        putMany("MENU", "菜单"); putMany("SETTINGS", "设置"); putMany("POWER", "电源", "开关机", "开关")
        putMany("VOL_UP", "音量+", "音量加"); putMany("VOL_DOWN", "音量-", "音量减"); putMany("SOURCE", "信号源", "信源")
        val cnNums = listOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九")
        cnNums.forEachIndexed { i, s -> put("DIGIT_$i", s) }
    }

    fun normalize(name: String): String? {
        val n = name.trim().lowercase()
        exactMap[n]?.let { return it }
        // Sign-preserving whitespace/underscore normalization so "Vol -" / "vol-" never collide with "vol+".
        val hasSign = n.contains('+') || n.contains('-') || n.contains('－') || n.contains('＋')
        val wsNormalized = n.replace('－', '-').replace('＋', '+').replace(Regex("[\\s_]+"), "")
        if (wsNormalized.isNotEmpty()) {
            exactMap.entries.firstOrNull { (k, _) ->
                k.replace(Regex("[\\s_]+"), "").equals(wsNormalized, ignoreCase = true)
            }?.let { return it.value }
        }
        // Alphanumeric-only compact fallback only when no +/- sign is present (prevents vol- matching vol+).
        if (!hasSign) {
            val compact = n.filter { it.isLetterOrDigit() }
            exactMap.entries.firstOrNull { it.key.filter { c -> c.isLetterOrDigit() } == compact }?.let { return it.value }
        }
        return null
    }
}
