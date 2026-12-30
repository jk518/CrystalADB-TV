package com.crystaladb.tv.adb

object AdbSafety {
    private val patterns = listOf(
        Regex("""\breboot\b""", RegexOption.IGNORE_CASE),
        Regex("""\brm\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpm\s+(clear|uninstall|disable|hide|suspend)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(cmd\s+package\s+uninstall)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(settings\s+put|setprop|svc\s+|dd\s+|mkfs|format\s+/|wipe\s+)""", RegexOption.IGNORE_CASE),
        Regex("""\binput\s+(text|swipe|keyevent)\b""", RegexOption.IGNORE_CASE)
    )

    fun isDangerousShell(cmd: String): Boolean = patterns.any { it.containsMatchIn(cmd) }
}
