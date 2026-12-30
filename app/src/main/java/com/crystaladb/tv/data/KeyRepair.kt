package com.crystaladb.tv.data

/** Pure logic for cross-profile single-key repair / missing-key completion. */
object KeyRepair {
    /** Collect distinct signals for [key] across all [profiles], ordered by key coverage. */
    fun candidates(profiles: List<IrProfile>, key: String): List<ButtonSignal> {
        val list = profiles.flatMap { p -> p.buttons.filter { it.key == key && it.pattern.size >= 2 } }
        return list.distinctBy { b -> b.frequency to b.pattern }
    }

    /** Build a repaired custom copy of [base] with [key] replaced by [cand], preserving all other keys. */
    fun applyCandidate(base: IrProfile, key: String, cand: ButtonSignal): IrProfile {
        val others = base.buttons.filterNot { it.key == key }
        val cleanedLabel = base.label
            .substringBefore("（单键修复")
            .substringBefore("·修")
            .take(22)
        return base.copy(
            id = if (base.isCustom && base.id.startsWith("custom_fix_")) base.id else "custom_fix_${System.currentTimeMillis()}",
            label = "$cleanedLabel·修${IrKeys.shortLabel(key)}",
            source = "单键修复/补键（保留 ${others.size} 键，替换 ${IrKeys.label(key)}）",
            note = "已从当前品牌所有码组候选中替换/补齐「${IrKeys.label(key)}」，其余按键保持不变。首次使用请先试发验证。",
            buttons = others + cand.copy(key = key),
            isCustom = true
        )
    }
}
