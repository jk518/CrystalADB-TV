package com.crystaladb.tv.data

data class MacroSegment(
    val label: String,
    val keys: List<String>,
    val keyDelayMs: Long = 420,
    val afterDelayMs: Long = 2000,
    val checkpointPrompt: String = ""
)

object OneClickMacros {
    /** Never allow blind POWER or factory-menu destructive combos in one-click macros. */
    fun isKeyAllowed(key: String): Boolean = key != "POWER" && key in IrKeys.autoAllowed

    fun validateSegments(segments: List<MacroSegment>): List<String> {
        val errors = mutableListOf<String>()
        if (segments.isEmpty()) errors.add("宏段不能为空")
        segments.forEachIndexed { i, seg ->
            val bad = seg.keys.filterNot { isKeyAllowed(it) }
            if (bad.isNotEmpty()) errors.add("第${i + 1}段含不允许自动连发的键：${bad.joinToString(",")}")
            if (seg.keyDelayMs !in 60..3_000) errors.add("第${i + 1}段按键间隔超出安全范围")
            if (seg.afterDelayMs !in 100..20_000) errors.add("第${i + 1}段段后等待超出范围")
        }
        return errors
    }

    /**
     * Build brand-aware macro segments for the one-click cockpit.
     * Navigation segments with uncertain focus start clean (keys empty) and ask user to use embedded remote;
     * deterministic segments (7x OK build number, TCL UP-DOWN-LEFT-RIGHT) run automatically with real IR pulses.
     */
    fun segmentsFor(brandId: String, route: RecipeRoute? = null): List<MacroSegment> {
        // For Haier and user-defined routes, derive macro segments directly from the selected route's steps
        // so manual steps (e.g. press physical signal key on TV body) and exact key sequences (左左上右 @550ms)
        // are honoured instead of sending an irrelevant generic HOME+SETTINGS template.
        if (route != null && (brandId == "haier" || route.isCustom)) {
            val fromSteps = segmentsFromRouteSteps(route)
            if (fromSteps.isNotEmpty()) return fromSteps
        }
        val cleanRouteTitle = route?.title?.take(20) ?: ""
        return when (brandId) {
            "xiaomi" -> listOf(
                MacroSegment(
                    label = "回桌面并打开设置",
                    keys = listOf("HOME", "SETTINGS"),
                    keyDelayMs = 850,
                    afterDelayMs = 2200,
                    checkpointPrompt = "请看一眼电视：是否已进入小米「设置」菜单？如果没有或码组没对上，请先用下方遥控微调（或换码组），到位后点继续。"
                ),
                MacroSegment(
                    label = "进入「关于」页",
                    keys = emptyList(),
                    afterDelayMs = 5000,
                    checkpointPrompt = "请用下方方向键进入「设置 → 关于」（光标停在「关于」页里，能找到「产品型号」），然后点「继续」。"
                ),
                MacroSegment(
                    label = "自动连按「产品型号」7 次开启开发者模式",
                    keys = List(7) { "OK" },
                    keyDelayMs = 320,
                    afterDelayMs = 2200,
                    checkpointPrompt = "请确认按 7 次 OK 前光标在「产品型号」上（如果不在，先点上方「⏹ 停止发送」，用下方方向键把光标移过去再点继续）。开启开发者模式后，下一步去「账号与安全」开 ADB。"
                ),
                MacroSegment(
                    label = "开启「ADB 调试」并自动连接",
                    keys = emptyList(),
                    afterDelayMs = 6000,
                    checkpointPrompt = "现在请按「返回」回到上级，用下方方向键进入「账号与安全」，把「ADB 调试」设为允许（同时建议开启「安装未知来源应用」）。后台正在自动嗅探 ADB 端口，开关一开手机就自动连！"
                )
            )

            "tcl", "ffalcon" -> listOf(
                MacroSegment(
                    label = "回桌面并打开设置",
                    keys = listOf("HOME", "SETTINGS"),
                    keyDelayMs = 850,
                    afterDelayMs = 2200,
                    checkpointPrompt = "请确认电视已进入系统设置菜单（没进入请用下方方向键手动打开设置）。"
                ),
                MacroSegment(
                    label = "进入「本机信息」页",
                    keys = emptyList(),
                    afterDelayMs = 5000,
                    checkpointPrompt = "请用下方方向键进入「设置 → 关于 → 本机信息」（停留在本机信息页面即可），然后点「继续」，手机将自动发送快捷序列「上 → 下 → 左 → 右」。"
                ),
                MacroSegment(
                    label = "自动发送 TCL 快捷序列「上→下→左→右」",
                    keys = listOf("UP", "DOWN", "LEFT", "RIGHT"),
                    keyDelayMs = 180,
                    afterDelayMs = 2500,
                    checkpointPrompt = "若电视底部弹出「更多 / ADB 开关」，请用下方方向键移过去按 OK 打开 ADB；若没弹出，可点「换码组」换一个码组重发本段。后台端口嗅探已开启。"
                ),
                MacroSegment(
                    label = "等待 ADB 打开并自动连接",
                    keys = emptyList(),
                    afterDelayMs = 6000,
                    checkpointPrompt = "只要电视上的 ADB 开关被打开，后台嗅探到端口后 2 秒内就会自动连接并开启保活。请稍候或继续用下方遥控微调。"
                )
            )

            "hisense" -> listOf(
                MacroSegment(
                    label = "打开海信设置",
                    keys = listOf("SETTINGS"),
                    keyDelayMs = 600,
                    afterDelayMs = 2200,
                    checkpointPrompt = "请确认电视已进入设置页（海信部分机型也可按遥控器「菜单/设置」键进入），然后点「继续」。"
                ),
                MacroSegment(
                    label = "进入关于 / 版本信息页",
                    keys = emptyList(),
                    afterDelayMs = 5000,
                    checkpointPrompt = "请用下方方向键进入「系统 → 关于本机」（部分机型叫「本机信息」），并把光标停在「内部版本号 / Build / 产品型号」上，然后点「继续」自动连按 7 次 OK。"
                ),
                MacroSegment(
                    label = "自动连按版本号 7 次开启开发者模式",
                    keys = List(7) { "OK" },
                    keyDelayMs = 330,
                    afterDelayMs = 2000,
                    checkpointPrompt = "请确认光标原先停在「内部版本号」上（若没有请用下方方向键就位后点下方「↻ 重发上一段动作」）。随后进入「开发者选项」打开「USB 调试 / ADB 调试」。"
                ),
                MacroSegment(
                    label = "开启 ADB 调试并自动连接",
                    keys = emptyList(),
                    afterDelayMs = 6000,
                    checkpointPrompt = "请用下方方向键打开「开发者选项」里的「USB 调试 / 网络调试」开关（若提示授权确认请选允许）。后台正在自动嗅探端口并自动连接。"
                )
            )

            else -> genericSegments(cleanRouteTitle)
        }
    }

    private fun segmentsFromRouteSteps(route: RecipeRoute): List<MacroSegment> {
        val out = mutableListOf<MacroSegment>()
        route.steps.forEach { step ->
            val safeKeys = step.keys.filter { isKeyAllowed(it) }
            when {
                step.mode == "AUTO_KEYS" && safeKeys.isNotEmpty() -> {
                    out.add(
                        MacroSegment(
                            label = step.title,
                            keys = safeKeys,
                            keyDelayMs = step.delayMs.coerceIn(150L, 3_000L),
                            afterDelayMs = 2_200L,
                            checkpointPrompt = buildString {
                                append(step.detail)
                                if (step.expected.isNotBlank()) append("\n完成后请核对：${step.expected}")
                                append("\n\n若电视无反应：点「⏹ 停止」，先换码组（海尔优先第 1 组地址 0x18），再点「↻ 重发上一段」。")
                            }
                        )
                    )
                }
                step.mode == "MANUAL" || step.keys.isEmpty() -> {
                    out.add(
                        MacroSegment(
                            label = step.title,
                            keys = emptyList(),
                            keyDelayMs = 500L,
                            afterDelayMs = 1_200L,
                            checkpointPrompt = buildString {
                                append(step.detail)
                                if (step.expected.isNotBlank()) append("\n完成后核对：${step.expected}")
                                append("\n\n完成本步并核对电视屏幕后，点下方「继续」执行下一段；如需手动调整光标可用内嵌遥控。")
                            }
                        )
                    )
                }
            }
        }
        return out
    }

    private fun genericSegments(routeTitle: String): List<MacroSegment> = listOf(
        MacroSegment(
            label = "回桌面并尝试打开系统设置",
            keys = listOf("HOME", "SETTINGS"),
            keyDelayMs = 850,
            afterDelayMs = 2200,
            checkpointPrompt = "已尝试发送「主页 + 设置」。请看电视是否进入了设置菜单；若没有（部分电视 HOME 直接弹菜单），请用下方方向键进入「设置」，然后点「继续」。"
        ),
        MacroSegment(
            label = "进入「关于 / 本机信息」并对准版本号",
            keys = emptyList(),
            afterDelayMs = 5000,
            checkpointPrompt = "请用下方方向键进入「设置 → 关于 / 设备偏好设置 → 关于」(${routeTitle})，把光标停在「内部版本号 / Build / 软件版本」上（注意不是 Android 版本），然后点「继续」。"
        ),
        MacroSegment(
            label = "自动连按 OK 7 次开启开发者模式",
            keys = List(7) { "OK" },
            keyDelayMs = 330,
            afterDelayMs = 2000,
            checkpointPrompt = "已连发 7 次 OK。若屏幕提示「您现在处于开发者模式」即成功；若未成功，请先检查光标位置，再用下方「↻ 重发上一段动作」重发本段或遥控试键。"
        ),
        MacroSegment(
            label = "开启 USB/网络/ADB 调试并自动连接",
            keys = emptyList(),
            afterDelayMs = 6000,
            checkpointPrompt = "请用下方方向键进入「开发者选项」并打开「USB 调试 / 网络调试 / ADB 调试」开关。后台正在每 2 秒嗅探电视 ADB 端口，开启后自动连接并写入保活！"
        )
    )

    /** Find a non-factory route (SAFE or CAUTION first), falling back to first non-factory route. */
    fun pickDefaultRoute(routes: List<RecipeRoute>): RecipeRoute? {
        val safeRoutes = routes.filter { it.riskLevel != "FACTORY" && !it.isCustom }
        return safeRoutes.firstOrNull { it.riskLevel == "SAFE" } ?: safeRoutes.firstOrNull() ?: routes.firstOrNull { it.riskLevel != "FACTORY" }
    }

    /** Clean candidate strings that point to non-TV subnets or illegal octets. */
    fun isPrivateLanHost(host: String): Boolean {
        val parts = host.trim().split('.')
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it !in 0..255 }) return false
        return nums[0] == 10 || (nums[0] == 172 && nums[1] in 16..31) || (nums[0] == 192 && nums[1] == 168)
    }
}
