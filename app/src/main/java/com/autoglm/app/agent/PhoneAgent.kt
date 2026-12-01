package com.autoglm.app.agent

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class PhoneAgent(
    private val context: Context,
    private val modelConfig: ModelConfig,
    private val maxSteps: Int = 100,
    private val onLog: (String) -> Unit
) {
    private val stopRequested = AtomicBoolean(false)
    private val messages = mutableListOf<JSONObject>()
    @Volatile
    private var activeModelClient: ModelClient? = null

    fun requestStop() {
        stopRequested.set(true)
        activeModelClient?.cancel()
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
        val actionHandler = ActionHandler(device, onLog)

        for (step in 1..maxSteps) {
            if (stopRequested.get()) {
                return "任务已被用户停止"
            }

            onLog("\n" + "=".repeat(40) + "\n")
            onLog("📍 第 $step 步\n")

            val screenshot = device.getScreenshot()
            val currentApp = device.getCurrentApp()
            val screenInfo = MessageBuilder.buildScreenInfo(currentApp)

            if (step == 1) {
                messages.add(MessageBuilder.createSystemMessage(Prompts.buildSystemPrompt()))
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
            onLog("🎯 执行动作: ${parsedAction.metadata} ${parsedAction.action.orEmpty()} ${parsedAction.params}\n")

            // 移除历史消息中的图片以节省 token 和内存
            val lastIdx = messages.lastIndex
            messages[lastIdx] = MessageBuilder.removeImagesFromMessage(messages[lastIdx])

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
