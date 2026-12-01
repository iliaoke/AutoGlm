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

        val call = client.newCall(request)
        currentCall = call
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body.string()
                    throw IOException("HTTP ${response.code}: $errBody")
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
                        val delta = choices.optJSONObject(0)?.optJSONObject("delta") ?: continue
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
