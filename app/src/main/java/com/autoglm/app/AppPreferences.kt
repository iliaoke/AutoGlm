package com.autoglm.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.util.Base64
import androidx.core.content.ContextCompat
import com.autoglm.app.agent.AdbDevice
import org.json.JSONArray
import org.json.JSONObject

data class TaskHistoryItem(
    val id: Long,
    val task: String,
    val status: String, // "completed", "stopped", "error"
    val summary: String,
    val timestamp: Long
)

data class EnvStatus(
    val storageGranted: Boolean = false,
    val notificationGranted: Boolean = true,
    val overlayGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val onlineDevices: List<String> = emptyList(),
    val adbKeyboardEnabled: Boolean = false
)

object AppPreferences {
    private const val PREFS_NAME = "autoglm_prefs"
    private const val KEY_BASE_URL = "baseUrl"
    private const val KEY_MODEL_NAME = "modelName"
    private const val KEY_API_KEY = "apiKey"
    private const val KEY_TASK_INPUT = "taskInput"
    private const val KEY_MAX_STEPS = "maxSteps"
    private const val KEY_TEMPERATURE = "temperature"
    private const val KEY_HISTORY = "taskHistory"

    private const val MAX_HISTORY_ITEMS = 30

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getBaseUrl(context: Context): String =
        prefs(context).getString(KEY_BASE_URL, "https://open.bigmodel.cn/api/paas/v4") ?: ""

    fun setBaseUrl(context: Context, value: String) {
        prefs(context).edit().putString(KEY_BASE_URL, value).apply()
    }

    fun getModelName(context: Context): String =
        prefs(context).getString(KEY_MODEL_NAME, "autoglm-phone") ?: ""

    fun setModelName(context: Context, value: String) {
        prefs(context).edit().putString(KEY_MODEL_NAME, value).apply()
    }

    fun getApiKey(context: Context): String =
        prefs(context).getString(KEY_API_KEY, "") ?: ""

    fun setApiKey(context: Context, value: String) {
        prefs(context).edit().putString(KEY_API_KEY, value).apply()
    }

    fun getTaskInput(context: Context): String =
        prefs(context).getString(KEY_TASK_INPUT, "打开美团搜索附近的火锅店") ?: ""

    fun setTaskInput(context: Context, value: String) {
        prefs(context).edit().putString(KEY_TASK_INPUT, value).apply()
    }

    fun getMaxSteps(context: Context): Int =
        prefs(context).getInt(KEY_MAX_STEPS, 50).coerceIn(5, 100)

    fun setMaxSteps(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_MAX_STEPS, value.coerceIn(5, 100)).apply()
    }

    fun getTemperature(context: Context): Float =
        prefs(context).getFloat(KEY_TEMPERATURE, 0.0f).coerceIn(0.0f, 1.0f)

    fun setTemperature(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_TEMPERATURE, value.coerceIn(0.0f, 1.0f)).apply()
    }

    fun getHistory(context: Context): List<TaskHistoryItem> {
        val raw = prefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        TaskHistoryItem(
                            id = obj.optLong("id", 0L),
                            task = obj.optString("task", ""),
                            status = obj.optString("status", "completed"),
                            summary = obj.optString("summary", ""),
                            timestamp = obj.optLong("timestamp", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addHistory(context: Context, task: String, status: String, summary: String) {
        val current = getHistory(context).toMutableList()
        val now = System.currentTimeMillis()
        current.add(
            0,
            TaskHistoryItem(
                id = now,
                task = task,
                status = status,
                summary = summary.take(200),
                timestamp = now
            )
        )
        val trimmed = current.take(MAX_HISTORY_ITEMS)
        val arr = JSONArray()
        for (item in trimmed) {
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("task", item.task)
                    .put("status", item.status)
                    .put("summary", item.summary)
                    .put("timestamp", item.timestamp)
            )
        }
        prefs(context).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun clearHistory(context: Context) {
        prefs(context).edit().remove(KEY_HISTORY).apply()
    }

    fun exportConfigToken(context: Context): String {
        val json = JSONObject()
            .put("baseUrl", getBaseUrl(context))
            .put("modelName", getModelName(context))
            .put("apiKey", getApiKey(context))
            .put("maxSteps", getMaxSteps(context))
            .put("temperature", getTemperature(context).toDouble())
            .toString()
        val encoded = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "AUTOGLM:$encoded"
    }

    fun importConfigToken(context: Context, token: String): Boolean {
        val trimmed = token.trim()
        if (!trimmed.startsWith("AUTOGLM:")) return false
        return try {
            val raw = String(
                Base64.decode(trimmed.removePrefix("AUTOGLM:"), Base64.DEFAULT),
                Charsets.UTF_8
            )
            val json = JSONObject(raw)
            val baseUrl = json.optString("baseUrl", "")
            val modelName = json.optString("modelName", "")
            val apiKey = json.optString("apiKey", "")
            if (baseUrl.isBlank() || modelName.isBlank()) return false
            setBaseUrl(context, baseUrl)
            setModelName(context, modelName)
            setApiKey(context, apiKey)
            if (json.has("maxSteps")) setMaxSteps(context, json.optInt("maxSteps", 50))
            if (json.has("temperature")) setTemperature(context, json.optDouble("temperature", 0.0).toFloat())
            true
        } catch (_: Exception) {
            false
        }
    }
}

object EnvChecker {
    fun check(context: Context): EnvStatus {
        val storageGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }

        val notificationGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false

        val device = AdbDevice(context)
        val devices = try {
            device.listOnlineDevices()
        } catch (_: Exception) {
            emptyList()
        }

        val adbKeyboardEnabled = if (devices.isNotEmpty()) {
            try {
                AdbDevice(context, devices.first()).isAdbKeyboardEnabled()
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }

        val overlayGranted = Settings.canDrawOverlays(context)

        return EnvStatus(
            storageGranted = storageGranted,
            notificationGranted = notificationGranted,
            overlayGranted = overlayGranted,
            batteryUnrestricted = batteryUnrestricted,
            onlineDevices = devices,
            adbKeyboardEnabled = adbKeyboardEnabled
        )
    }
}
