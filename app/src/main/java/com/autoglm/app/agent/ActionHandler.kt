package com.autoglm.app.agent

data class ActionResult(
    val success: Boolean,
    val shouldFinish: Boolean,
    val message: String? = null
)

data class ParsedAction(
    val metadata: String, // "do" or "finish"
    val action: String? = null,
    val params: Map<String, Any> = emptyMap()
)

object ActionParser {
    private val strParamRegex = Regex("""(\w+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|'((?:[^'\\]|\\.)*)')""")
    private val listParamRegex = Regex("""(\w+)\s*=\s*\[\s*(\d+)\s*,\s*(\d+)\s*]""")
    private val numParamRegex = Regex("""(\w+)\s*=\s*(\d+(?:\.\d+)?)\b""")

    fun parse(raw: String): ParsedAction {
        val trimmed = raw.trim()

        if (trimmed.startsWith("finish(")) {
            val msgMatch = Regex("""message\s*=\s*(?:"((?:[^"\\]|\\.)*)"|'((?:[^'\\]|\\.)*)')""").find(trimmed)
            val msg = (msgMatch?.groupValues?.get(1)?.ifEmpty { msgMatch.groupValues[2] } ?: trimmed)
                .replace("\\n", "\n")
                .replace("\\\"", "\"")
                .replace("\\'", "'")
            return ParsedAction(
                metadata = "finish",
                params = mapOf("message" to msg)
            )
        }

        if (trimmed.startsWith("do(")) {
            val params = mutableMapOf<String, Any>()
            for (m in strParamRegex.findAll(trimmed)) {
                val key = m.groupValues[1]
                val value = (m.groupValues[2].ifEmpty { m.groupValues[3] })
                    .replace("\\n", "\n")
                    .replace("\\\"", "\"")
                    .replace("\\'", "'")
                params[key] = value
            }
            for (m in listParamRegex.findAll(trimmed)) {
                val key = m.groupValues[1]
                val x = m.groupValues[2].toIntOrNull() ?: 0
                val y = m.groupValues[3].toIntOrNull() ?: 0
                params[key] = listOf(x, y)
            }
            for (m in numParamRegex.findAll(trimmed)) {
                val key = m.groupValues[1]
                if (key !in params) {
                    params[key] = m.groupValues[2]
                }
            }
            return ParsedAction(
                metadata = "do",
                action = params["action"] as? String,
                params = params
            )
        }

        return ParsedAction(metadata = "invalid", params = mapOf("message" to trimmed))
    }
}

class ActionHandler(
    private val device: AdbDevice,
    private val onLog: (String) -> Unit,
    private val onTakeOver: ((String) -> Boolean)? = null,
    private val isStopRequested: () -> Boolean = { false }
) {
    fun execute(action: ParsedAction, screenWidth: Int, screenHeight: Int): ActionResult {
        if (action.metadata == "finish") {
            return ActionResult(
                success = true,
                shouldFinish = true,
                message = action.params["message"] as? String
            )
        }
        if (action.metadata != "do") {
            return ActionResult(false, true, "Unknown action type: ${action.metadata}")
        }

        return try {
            when (action.action) {
                "Launch" -> handleLaunch(action.params)
                "Tap" -> handleTap(action.params, screenWidth, screenHeight)
                "Double Tap" -> handleDoubleTap(action.params, screenWidth, screenHeight)
                "Long Press" -> handleLongPress(action.params, screenWidth, screenHeight)
                "Swipe" -> handleSwipe(action.params, screenWidth, screenHeight)
                "Type", "Type_Name" -> handleType(action.params)
                "Back" -> {
                    device.back()
                    ActionResult(true, false)
                }
                "Home" -> {
                    device.home()
                    ActionResult(true, false)
                }
                "Recent", "App_Switch" -> {
                    device.recentApps()
                    ActionResult(true, false)
                }
                "Enter" -> {
                    device.enter()
                    ActionResult(true, false)
                }
                "Delete", "Backspace" -> {
                    val count = (action.params["count"] as? String)?.toIntOrNull() ?: 1
                    device.deleteKey(count)
                    ActionResult(true, false)
                }
                "Volume_Up" -> {
                    device.volumeUp()
                    ActionResult(true, false)
                }
                "Volume_Down" -> {
                    device.volumeDown()
                    ActionResult(true, false)
                }
                "Mute" -> {
                    device.volumeMute()
                    ActionResult(true, false)
                }
                "Power" -> {
                    device.power()
                    ActionResult(true, false)
                }
                "Copy" -> {
                    device.copy()
                    ActionResult(true, false)
                }
                "Paste" -> {
                    device.paste()
                    ActionResult(true, false)
                }
                "Notification" -> {
                    device.expandNotifications()
                    ActionResult(true, false)
                }
                "Quick_Settings" -> {
                    device.expandQuickSettings()
                    ActionResult(true, false)
                }
                "Collapse_Status_Bar" -> {
                    device.collapseStatusBar()
                    ActionResult(true, false)
                }
                "Open_URL" -> {
                    val url = action.params["url"] as? String
                        ?: return ActionResult(false, false, "No URL specified")
                    device.openUrl(url)
                    ActionResult(true, false)
                }
                "Force_Stop" -> {
                    val appName = action.params["app"] as? String
                        ?: return ActionResult(false, false, "No app name specified")
                    val ok = device.forceStopApp(appName)
                    if (ok) ActionResult(true, false) else ActionResult(false, false, "App not found: $appName")
                }
                "KeyEvent" -> {
                    val key = action.params["key"] as? String
                        ?: return ActionResult(false, false, "No key specified")
                    device.keyEvent(key)
                    ActionResult(true, false)
                }
                "Wait" -> handleWait(action.params)
                "Take_over" -> {
                    val msg = action.params["message"] as? String ?: "需要人工接管（如登录/验证码/支付）"
                    if (onTakeOver != null) {
                        onLog("⚠️ 需要人工接管：$msg（请在悬浮窗或通知栏点击「继续执行」）\n")
                        val shouldContinue = onTakeOver.invoke(msg)
                        if (shouldContinue) {
                            onLog("▶️ 人工接管已完成，继续执行任务...\n")
                            ActionResult(true, false)
                        } else {
                            ActionResult(false, true, "任务已被用户停止")
                        }
                    } else {
                        onLog("⚠️ 需要人工接管: $msg（暂停 10 秒等待操作）\n")
                        Thread.sleep(10_000L)
                        ActionResult(true, false)
                    }
                }
                "Note", "Call_API", "Interact" -> ActionResult(true, false)
                else -> ActionResult(false, false, "Unknown action: ${action.action}")
            }
        } catch (e: Exception) {
            ActionResult(false, false, "Action failed: ${e.message}")
        }
    }

    private fun toAbsolute(coords: List<Int>, width: Int, height: Int): Pair<Int, Int> {
        val x = (coords[0] / 1000.0 * width).toInt()
        val y = (coords[1] / 1000.0 * height).toInt()
        return x to y
    }

    private fun handleLaunch(params: Map<String, Any>): ActionResult {
        val appName = params["app"] as? String
            ?: return ActionResult(false, false, "No app name specified")
        val ok = device.launchApp(appName)
        return if (ok) ActionResult(true, false) else ActionResult(false, false, "App not found: $appName")
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleTap(params: Map<String, Any>, width: Int, height: Int): ActionResult {
        val element = params["element"] as? List<Int>
            ?: return ActionResult(false, false, "No element coordinates")
        val (x, y) = toAbsolute(element, width, height)
        device.tap(x, y)
        return ActionResult(true, false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleDoubleTap(params: Map<String, Any>, width: Int, height: Int): ActionResult {
        val element = params["element"] as? List<Int>
            ?: return ActionResult(false, false, "No element coordinates")
        val (x, y) = toAbsolute(element, width, height)
        device.doubleTap(x, y)
        return ActionResult(true, false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleLongPress(params: Map<String, Any>, width: Int, height: Int): ActionResult {
        val element = params["element"] as? List<Int>
            ?: return ActionResult(false, false, "No element coordinates")
        val (x, y) = toAbsolute(element, width, height)
        device.longPress(x, y)
        return ActionResult(true, false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun handleSwipe(params: Map<String, Any>, width: Int, height: Int): ActionResult {
        val start = params["start"] as? List<Int>
        val end = params["end"] as? List<Int>
        if (start == null || end == null) {
            return ActionResult(false, false, "Missing swipe coordinates")
        }
        val (sx, sy) = toAbsolute(start, width, height)
        val (ex, ey) = toAbsolute(end, width, height)
        device.swipe(sx, sy, ex, ey)
        return ActionResult(true, false)
    }

    private fun handleType(params: Map<String, Any>): ActionResult {
        val text = params["text"] as? String ?: ""
        device.pasteTextViaClipboard(text)
        Thread.sleep(600L)
        return ActionResult(true, false)
    }

    private fun handleWait(params: Map<String, Any>): ActionResult {
        val raw = (params["duration"] ?: params["seconds"] ?: "1").toString()
        val cleaned = raw
            .replace("seconds", "", ignoreCase = true)
            .replace("second", "", ignoreCase = true)
            .replace("sec", "", ignoreCase = true)
            .replace("s", "", ignoreCase = true)
            .replace("秒", "")
            .trim()
        val seconds = (cleaned.toDoubleOrNull() ?: 1.0).coerceIn(0.5, 60.0)
        onLog("⏳ 等待 ${"%.1f".format(seconds)} 秒...\n")
        val endTime = System.currentTimeMillis() + (seconds * 1000).toLong()
        while (System.currentTimeMillis() < endTime) {
            if (isStopRequested()) {
                return ActionResult(false, true, "任务已被用户停止")
            }
            val remaining = endTime - System.currentTimeMillis()
            Thread.sleep(remaining.coerceAtMost(200L).coerceAtLeast(1L))
        }
        return ActionResult(true, false)
    }
}
