package com.autoglm.app.agent

import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ModelConfig(
    val baseUrl: String,
    val apiKey: String,
    val modelName: String,
    val maxTokens: Int = 3000,
    val temperature: Double = 0.0,
    val topP: Double = 0.85,
    val frequencyPenalty: Double = 0.2
)

data class ModelResponse(
    val thinking: String,
    val action: String,
    val rawContent: String,
    val finishReason: String? = null,
    val timeToFirstToken: Double? = null,
    val timeToThinkingEnd: Double? = null,
    val totalTime: Double = 0.0
)

object MessageBuilder {
    fun createSystemMessage(content: String): JSONObject =
        JSONObject().put("role", "system").put("content", content)

    fun createUserMessage(
        text: String,
        imageBase64: String? = null,
        mimeType: String = "image/jpeg"
    ): JSONObject {
        val contentArray = JSONArray()
        if (!imageBase64.isNullOrBlank()) {
            contentArray.put(
                JSONObject()
                    .put("type", "image_url")
                    .put(
                        "image_url",
                        JSONObject().put("url", "data:$mimeType;base64,$imageBase64")
                    )
            )
        }
        contentArray.put(JSONObject().put("type", "text").put("text", text))
        return JSONObject().put("role", "user").put("content", contentArray)
    }

    fun createAssistantMessage(content: String): JSONObject =
        JSONObject().put("role", "assistant").put("content", content)

    fun removeImagesFromMessage(message: JSONObject): JSONObject {
        val content = message.opt("content")
        if (content is JSONArray) {
            val filtered = JSONArray()
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i)
                if (item != null && item.optString("type") == "text") {
                    filtered.put(item)
                }
            }
            return JSONObject().put("role", message.optString("role")).put("content", filtered)
        }
        return message
    }

    fun buildScreenInfo(currentApp: String): String =
        JSONObject().put("current_app", currentApp).toString()
}

class ModelClient(private val config: ModelConfig) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var currentCall: Call? = null

    fun cancel() {
        currentCall?.cancel()
    }

    fun testConnection(): Result<String> {
        val startMs = System.currentTimeMillis()
        val endpoint = config.baseUrl.trimEnd('/') + "/chat/completions"
        val messagesArray = JSONArray().put(
            JSONObject().put("role", "user").put("content", "ping")
        )
        val bodyJson = JSONObject()
            .put("model", config.modelName)
            .put("messages", messagesArray)
            .put("max_tokens", 8)
            .put("stream", false)

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val elapsed = System.currentTimeMillis() - startMs
                if (response.isSuccessful) {
                    Result.success("连接成功 (${elapsed}ms)")
                } else {
                    val err = response.body.string().take(160)
                    Result.failure(IOException("HTTP ${response.code}: $err"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun request(
        messages: List<JSONObject>,
        onLog: (String) -> Unit
    ): ModelResponse {
        val maxRetries = 2
        var lastError: Exception? = null
        for (attempt in 0..maxRetries) {
            try {
                return executeSingleRequest(messages, onLog)
            } catch (e: Exception) {
                lastError = e
                val isCancelled = e.message?.contains("Canceled", ignoreCase = true) == true
                val isClientError = e is HttpStatusException && e.code in 400..499 && e.code != 429
                if (isCancelled || isClientError || attempt == maxRetries) {
                    throw IOException(toFriendlyErrorMessage(e), e)
                }
                val delayMs = (attempt + 1) * 1500L
                onLog("⚠️ 网络波动 (${toFriendlyErrorMessage(e)})，${delayMs / 1000.0} 秒后自动重试 (${attempt + 1}/$maxRetries)...\n")
                Thread.sleep(delayMs)
            }
        }
        throw IOException(toFriendlyErrorMessage(lastError ?: IOException("未知网络错误")))
    }

    private class HttpStatusException(val code: Int, message: String) : IOException(message)

    private fun toFriendlyErrorMessage(e: Exception): String {
        if (e is HttpStatusException) {
            return when (e.code) {
                401 -> "API Key 无效或已过期 (HTTP 401)，请在「设置」页检查 API Key"
                402 -> "API 账户余额不足 (HTTP 402)，请检查服务商账单"
                403 -> "无权访问该模型 (HTTP 403)，请检查模型名称与权限"
                404 -> "API 地址或模型不存在 (HTTP 404)，请检查 Base URL 与模型名"
                429 -> "请求过于频繁或触发限流 (HTTP 429)，请稍后再试"
                in 500..599 -> "模型服务端暂时异常 (HTTP ${e.code})"
                else -> "接口返回错误 (HTTP ${e.code})"
            }
        }
        val msg = e.message.orEmpty()
        return when {
            msg.contains("Unable to resolve host", ignoreCase = true) ->
                "无法解析服务器域名，请检查手机网络连接或 Base URL"
            msg.contains("timeout", ignoreCase = true) ->
                "模型响应超时，请检查网络状况"
            msg.contains("Failed to connect", ignoreCase = true) ->
                "无法连接到模型服务器，请确认地址和端口是否正确"
            else -> msg.ifBlank { "网络请求失败" }
        }
    }

    private fun executeSingleRequest(
        messages: List<JSONObject>,
        onLog: (String) -> Unit
    ): ModelResponse {
        val startMs = System.currentTimeMillis()
        var timeToFirstToken: Double? = null
        var timeToThinkingEnd: Double? = null

        val endpoint = config.baseUrl.trimEnd('/') + "/chat/completions"
        val messagesArray = JSONArray()
        for (m in messages) messagesArray.put(m)

        val bodyJson = JSONObject()
            .put("model", config.modelName)
            .put("messages", messagesArray)
            .put("max_tokens", config.maxTokens)
            .put("temperature", config.temperature)
            .put("top_p", config.topP)
            .put("frequency_penalty", config.frequencyPenalty)
            .put("stream", true)

        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .header("Content-Type", "application/json")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        val rawContent = StringBuilder()
        val buffer = StringBuilder()
        val actionMarkers = listOf("finish(message=", "do(action=")
        var inActionPhase = false
        var firstTokenReceived = false
        var finishReason: String? = null

        val call = client.newCall(request)
        currentCall = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body.string()
                    throw HttpStatusException(response.code, "HTTP ${response.code}: $errBody")
                }

                val reader = response.body.charStream().buffered()

                reader.useLines { lines ->
                    for (line in lines) {
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty() || data == "[DONE]") continue

                        val chunk = try {
                            JSONObject(data)
                        } catch (_: Exception) {
                            continue
                        }
                        val choices = chunk.optJSONArray("choices") ?: continue
                        if (choices.length() == 0) continue
                        val firstChoice = choices.optJSONObject(0) ?: continue
                        val reason = firstChoice.optString("finish_reason", "")
                        if (reason.isNotBlank() && reason != "null") {
                            finishReason = reason
                        }
                        val delta = firstChoice.optJSONObject("delta") ?: continue
                        val content = delta.optString("content", "")
                        if (content.isEmpty()) continue

                        rawContent.append(content)
                        if (!firstTokenReceived) {
                            timeToFirstToken = (System.currentTimeMillis() - startMs) / 1000.0
                            firstTokenReceived = true
                        }

                        if (inActionPhase) continue

                        buffer.append(content)
                        val bufStr = buffer.toString()

                        var markerFound = false
                        for (marker in actionMarkers) {
                            val idx = bufStr.indexOf(marker)
                            if (idx >= 0) {
                                onLog(bufStr.substring(0, idx) + "\n")
                                inActionPhase = true
                                markerFound = true
                                if (timeToThinkingEnd == null) {
                                    timeToThinkingEnd = (System.currentTimeMillis() - startMs) / 1000.0
                                }
                                break
                            }
                        }
                        if (markerFound) continue

                        var isPotentialMarker = false
                        for (marker in actionMarkers) {
                            for (len in 1 until marker.length) {
                                if (bufStr.endsWith(marker.substring(0, len))) {
                                    isPotentialMarker = true
                                    break
                                }
                            }
                            if (isPotentialMarker) break
                        }

                        if (!isPotentialMarker) {
                            onLog(bufStr)
                            buffer.clear()
                        }
                    }
                }
            }
        } finally {
            currentCall = null
        }

        val totalTime = (System.currentTimeMillis() - startMs) / 1000.0
        val raw = rawContent.toString()
        val (thinking, action) = parseResponse(raw)

        onLog("\n" + "=".repeat(40) + "\n")
        onLog("⏱️ 性能指标:\n")
        timeToFirstToken?.let { onLog("首字延迟: %.3fs\n".format(it)) }
        timeToThinkingEnd?.let { onLog("思考耗时: %.3fs\n".format(it)) }
        onLog("总推理耗时: %.3fs\n".format(totalTime))
        onLog("=".repeat(40) + "\n")

        return ModelResponse(
            thinking = thinking,
            action = action,
            rawContent = raw,
            finishReason = finishReason,
            timeToFirstToken = timeToFirstToken,
            timeToThinkingEnd = timeToThinkingEnd,
            totalTime = totalTime
        )
    }

    private fun parseResponse(content: String): Pair<String, String> {
        val finishIdx = content.indexOf("finish(message=")
        if (finishIdx >= 0) {
            return content.substring(0, finishIdx).trim() to content.substring(finishIdx).trim()
        }
        val doIdx = content.indexOf("do(action=")
        if (doIdx >= 0) {
            return content.substring(0, doIdx).trim() to content.substring(doIdx).trim()
        }
        val ansIdx = content.indexOf("<answer>")
        if (ansIdx >= 0) {
            val thinking = content.substring(0, ansIdx)
                .replace("<think>", "")
                .replace("</think>", "")
                .trim()
            val action = content.substring(ansIdx + "<answer>".length)
                .replace("</answer>", "")
                .trim()
            return thinking to action
        }
        return "" to content.trim()
    }
}
