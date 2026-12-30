package com.crystaladb.tv.adb

enum class DebloatLevel { SAFE_AD, REVIEW, PROTECTED }

data class DebloatAdvice(
    val level: DebloatLevel,
    val reason: String,
    val defaultChecked: Boolean = false
)

/**
 * Reversible TV debloat safety rules. Uses pm disable-user (reversible) instead of root removal,
 * and hard-protects launcher/settings/systemui/inputmethod/installer/wireless-adb related components.
 */
object TvDebloater {
    private val protectedExact = setOf(
        "android", "com.android.settings", "com.android.systemui", "com.android.packageinstaller",
        "com.android.tv.settings", "com.android.tv", "com.android.bluetooth", "com.android.wifi",
        "com.android.networkstack", "com.android.shell", "com.android.providers.settings",
        "com.google.android.tungsten.setupwraith", "com.google.android.katniss",
        "com.crystaladb.tv", "com.crystaladb.keeper"
    )

    private val protectedSubstrings = listOf(
        "launcher", "systemui", "settings", "inputmethod", "keyboard", "ime.",
        "packageinstaller", "permissioncontroller", "ext.services", "extshared",
        "crystaladb", "webview", "gkwebview", "adbd"
    )

    private val exactKnownAds = setOf(
        "com.miui.systemAdSolution",
        "com.xiaomi.ad.service"
    )

    private val strongAdTokens = setOf(
        "ad", "ads", "adsdk", "adpush", "adserver", "adplugin", "advert", "advertisement", "adx", "adkit"
    )

    private val reviewTokens = listOf("push", "analytics", "promotion", "marketing", "recommend", "stat", "track", "ota", "update")

    fun adviceFor(pkg: String, label: String, system: Boolean): DebloatAdvice {
        val p = pkg.lowercase()
        if (pkg in protectedExact || protectedSubstrings.any { p.contains(it) }) {
            return DebloatAdvice(DebloatLevel.PROTECTED, "核心系统/桌面/输入法/安装保护组件，禁止停用")
        }
        if (exactKnownAds.contains(pkg)) {
            return DebloatAdvice(DebloatLevel.SAFE_AD, "已知广告服务组件（停用可恢复）", defaultChecked = true)
        }
        val segments = p.split('.', '_', '-')
        if (segments.any { it in strongAdTokens } || p.contains("systemadsolution") || p.contains("adpush") || p.contains("adsdk")) {
            return DebloatAdvice(DebloatLevel.SAFE_AD, "包名含明确广告标识（请核对名称后处理）", defaultChecked = system)
        }
        if (reviewTokens.any { p.contains(it) }) {
            return DebloatAdvice(DebloatLevel.REVIEW, "含推送/统计/升级/营销特征，可能是广告来源也可能是系统功能，需人工核对")
        }
        if (system) {
            return DebloatAdvice(DebloatLevel.REVIEW, "系统/预装应用：不需要可手动勾选停用（可随时恢复）")
        }
        return DebloatAdvice(DebloatLevel.REVIEW, "第三方应用：可手动勾选停用")
    }

    /** Batch-safe command for reversible disable. Never runs on protected packages. */
    fun disableCommand(pkgs: List<String>): String? {
        if (pkgs.isEmpty()) return null
        val valid = pkgs.filter { pkg -> adviceFor(pkg, pkg, true).level != DebloatLevel.PROTECTED }.distinct()
        if (valid.isEmpty()) return null
        return valid.joinToString(" ; ") { pkg ->
            val q = AdbManager.shellQuote(pkg)
            "(pm disable-user --user 0 $q || pm disable $q) >/dev/null 2>&1; echo \"$pkg:\$?\""
        }
    }

    fun enableCommand(pkgs: List<String>): String? {
        if (pkgs.isEmpty()) return null
        return pkgs.distinct().joinToString(" ; ") { pkg ->
            val q = AdbManager.shellQuote(pkg)
            "(pm enable $q; cmd package install-existing $q >/dev/null 2>&1) ; echo \"$pkg:\$?\""
        }
    }

    /** Parses lines like "com.foo:0" emitted by disableCommand/enableCommand into per-package exit codes. */
    fun parseCommandResults(output: String): Map<String, Int> {
        val map = LinkedHashMap<String, Int>()
        for (raw in output.lines()) {
            val line = raw.trim()
            val idx = line.lastIndexOf(':')
            if (idx <= 0 || idx >= line.length - 1) continue
            val pkg = line.substring(0, idx).trim()
            val code = line.substring(idx + 1).trim().toIntOrNull() ?: continue
            if (pkg.startsWith("com.") || pkg.startsWith("android") || pkg.contains('.')) map[pkg] = code
        }
        return map
    }
}
