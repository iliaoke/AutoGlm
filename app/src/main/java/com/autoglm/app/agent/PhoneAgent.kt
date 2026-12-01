package com.autoglm.app.agent

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class PhoneAgent(
    private val context: Context,
    private val modelConfig: ModelConfig,
    private val maxSteps: Int = 100,
    private val customRules: String = "",
    private val onLog: (String) -> Unit,
    private val onStatusChange: (String) -> Unit = {},
    private val onBeforeScreenshot: () -> Unit = {},
    private val onAfterScreenshot: () -> Unit = {},
    private val onTakeOverStateChange: (String?) -> Unit = {}
) {
    private val stopRequested = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val waitingTakeOver = AtomicBoolean(false)
    private val waitLock = Object()
    private val messages = mutableListOf<JSONObject>()
    @Volatile
    private var activeModelClient: ModelClient? = null

    fun requestStop() {
        stopRequested.set(true)
        paused.set(false)
        waitingTakeOver.set(false)
        onTakeOverStateChange(null)
        activeModelClient?.cancel()
        synchronized(waitLock) { waitLock.notifyAll() }
    }

    fun pause() {
        if (!stopRequested.get()) {
            paused.set(true)
            onStatusChange("已暂停")
        }
    }

    fun resume() {
        paused.set(false)
        synchronized(waitLock) { waitLock.notifyAll() }
    }

    fun completeTakeOver() {
        waitingTakeOver.set(false)
        onTakeOverStateChange(null)
        synchronized(waitLock) { waitLock.notifyAll() }
    }

    private fun awaitIfPaused(): Boolean {
        synchronized(waitLock) {
            while (paused.get() && !stopRequested.get()) {
                try {
                    waitLock.wait(500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return !stopRequested.get()
    }

    private fun awaitTakeOver(message: String): Boolean {
        waitingTakeOver.set(true)
        onStatusChange("等待人工接管")
        onTakeOverStateChange(message)
        synchronized(waitLock) {
            while (waitingTakeOver.get() && !stopRequested.get()) {
                try {
                    waitLock.wait(500L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        onTakeOverStateChange(null)
        return !stopRequested.get()
    }

    fun run(task: String): String {
        stopRequested.set(false)
        messages.clear()

        val probeDevice = AdbDevice(context)
        val devices = probeDevice.listOnlineDevices()
        if (devices.isEmpty()) {
            return "错误：未检测到已连接的 ADB 设备，请先完成无线配对并建立连接。"
        }
        val selectedDeviceId = devices.first()
        onLog("💡 自动选择设备: $selectedDeviceId\n")
        onLog("🚀 开始执行任务: $task\n")

        val device = AdbDevice(context, selectedDeviceId)
        val modelClient = ModelClient(modelConfig)
        activeModelClient = modelClient
        val actionHandler = ActionHandler(
            device = device,
            onLog = onLog,
            onTakeOver = { msg -> awaitTakeOver(msg) },
            isStopRequested = { stopRequested.get() }
        )

        var consecutiveInvalidCount = 0

        for (step in 1..maxSteps) {
            if (!awaitIfPaused() || stopRequested.get()) {
                return "任务已被用户停止"
            }

            onStatusChange("第 $step 步 · 截屏中")
            onLog("\n" + "=".repeat(40) + "\n")
            onLog("📍 第 $step 步\n")

            val screenshot = device.getScreenshot()
            val currentApp = device.getCurrentApp()
            val screenInfo = MessageBuilder.buildScreenInfo(currentApp)

            if (step == 1) {
                messages.add(MessageBuilder.createSystemMessage(Prompts.buildSystemPrompt(customRules)))
                messages.add(
                    MessageBuilder.createUserMessage(
                        text = "$task\n\n$screenInfo",
                        imageBase64 = screenshot.base64Data,
                        mimeType = screenshot.mimeType
                    )
                )
            } else {
                messages.add(
                    MessageBuilder.createUserMessage(
                        text = "** Screen Info **\n\n$screenInfo",
                        imageBase64 = screenshot.base64Data,
                        mimeType = screenshot.mimeType
                    )
                )
            }

            onStatusChange("第 $step 步 · 思考中")
            onLog("💭 思考中...\n")
            val response = try {
                modelClient.request(messages, onLog)
            } catch (e: Exception) {
                if (stopRequested.get()) {
                    return "任务已被用户停止"
                }
                return "模型请求失败: ${e.message}"
            }

            if (stopRequested.get()) {
                return "任务已被用户停止"
            }

            val parsedAction = ActionParser.parse(response.action)

            // 移除历史消息中的图片以节省 token 和内存
            val lastIdx = messages.lastIndex
            messages[lastIdx] = MessageBuilder.removeImagesFromMessage(messages[lastIdx])

            if (parsedAction.metadata == "invalid") {
                consecutiveInvalidCount++
                val reasonHint = when (response.finishReason) {
                    "sensitive", "content_filter" -> "触发了模型服务端内容安全过滤（屏幕中可能包含敏感词）"
                    "length" -> "模型输出达到长度上限被截断"
                    else -> "模型输出被中途截断或未按格式输出指令 (finish_reason=${response.finishReason ?: "unknown"})"
                }
                onLog("⚠️ 第 $step 步未解析到有效动作：$reasonHint\n")
                if (consecutiveInvalidCount >= 3) {
                    return "错误：连续 3 次未获取到有效动作（$reasonHint）"
                }
                onLog("🔄 1 秒后自动重试...\n")
                Thread.sleep(1000L)
                continue
            }
            consecutiveInvalidCount = 0

            onStatusChange("第 $step 步 · ${parsedAction.action ?: parsedAction.metadata}")
            onLog("🎯 执行动作: ${parsedAction.metadata} ${parsedAction.action.orEmpty()} ${parsedAction.params}\n")

            val actionResult = actionHandler.execute(parsedAction, screenshot.width, screenshot.height)

            messages.add(
                MessageBuilder.createAssistantMessage(
                    "<think>${response.thinking}</think><answer>${response.action}</answer>"
                )
            )

            if (parsedAction.metadata == "finish" || actionResult.shouldFinish) {
                val finalMsg = actionResult.message
                    ?: (parsedAction.params["message"] as? String)
                    ?: "任务完成"
                onLog("\n✅ 任务完成: $finalMsg\n")
                return finalMsg
            }
        }

        return "已达到最大步数限制 ($maxSteps)"
    }
}
