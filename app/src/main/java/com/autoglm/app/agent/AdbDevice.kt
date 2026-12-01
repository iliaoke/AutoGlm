package com.autoglm.app.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.autoglm.app.Adb
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class Screenshot(
    val base64Data: String,
    val width: Int,
    val height: Int,
    val isSensitive: Boolean = false,
    val mimeType: String = "image/jpeg"
)

class AdbDevice(
    private val context: Context,
    private val deviceId: String? = null
) {
    private fun prefix(): List<String> =
        if (!deviceId.isNullOrBlank()) listOf("-s", deviceId) else emptyList()

    fun listOnlineDevices(): List<String> {
        val output = Adb.exec(context, listOf("devices"), timeoutSeconds = 10L)
        return output.lines()
            .drop(1)
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains("\tdevice") }
            .map { it.substringBefore("\t").trim() }
    }

    fun getCurrentApp(): String {
        val output = Adb.exec(
            context,
            prefix() + listOf("shell", "dumpsys", "window"),
            timeoutSeconds = 10L
        )
        for (line in output.lines()) {
            if ("mCurrentFocus" in line || "mFocusedApp" in line) {
                for ((appName, pkg) in AppPackages.MAP) {
                    if (pkg in line) return appName
                }
            }
        }
        return "System Home"
    }

    fun getScreenshot(
        onBeforeScreencap: () -> Unit = {},
        onAfterScreencap: () -> Unit = {}
    ): Screenshot {
        val tempFile = File(context.cacheDir, "screenshot_${UUID.randomUUID()}.png")
        return try {
            onBeforeScreencap()
            val capOut = try {
                Adb.exec(
                    context,
                    prefix() + listOf("shell", "screencap", "-p", "/sdcard/tmp.png"),
                    timeoutSeconds = 10L
                )
            } finally {
                onAfterScreencap()
            }
            if ("Status: -1" in capOut || "Failed" in capOut) {
                return createFallbackScreenshot(isSensitive = true)
            }

            Adb.exec(
                context,
                prefix() + listOf("pull", "/sdcard/tmp.png", tempFile.absolutePath),
                timeoutSeconds = 10L
            )
            if (!tempFile.exists() || tempFile.length() == 0L) {
                return createFallbackScreenshot(isSensitive = false)
            }

            val bytes = tempFile.readBytes()
            val originalBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return createFallbackScreenshot(isSensitive = false)

            val width = if (originalBitmap.width > 0) originalBitmap.width else 1080
            val height = if (originalBitmap.height > 0) originalBitmap.height else 2400

            val maxSide = 1280
            val scaledBitmap = if (maxOf(width, height) > maxSide) {
                val scale = maxSide.toFloat() / maxOf(width, height).toFloat()
                val targetW = (width * scale).toInt().coerceAtLeast(1)
                val targetH = (height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(originalBitmap, targetW, targetH, true).also {
                    if (it !== originalBitmap) originalBitmap.recycle()
                }
            } else {
                originalBitmap
            }

            val baos = ByteArrayOutputStream()
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            scaledBitmap.recycle()
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)

            Screenshot(
                base64Data = b64,
                width = width,
                height = height,
                isSensitive = false,
                mimeType = "image/jpeg"
            )
        } catch (_: Exception) {
            createFallbackScreenshot(isSensitive = false)
        } finally {
            tempFile.delete()
        }
    }

    private fun createFallbackScreenshot(isSensitive: Boolean): Screenshot {
        val width = 1080
        val height = 2400
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        bitmap.eraseColor(Color.BLACK)
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bitmap.recycle()
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        return Screenshot(base64Data = b64, width = width, height = height, isSensitive = isSensitive, mimeType = "image/png")
    }

    fun tap(x: Int, y: Int, delayMs: Long = 1000L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "tap", x.toString(), y.toString()))
        Thread.sleep(delayMs)
    }

    fun doubleTap(x: Int, y: Int, delayMs: Long = 1000L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "tap", x.toString(), y.toString()))
        Thread.sleep(100L)
        Adb.exec(context, prefix() + listOf("shell", "input", "tap", x.toString(), y.toString()))
        Thread.sleep(delayMs)
    }

    fun longPress(x: Int, y: Int, durationMs: Int = 3000, delayMs: Long = 1000L) {
        Adb.exec(
            context,
            prefix() + listOf(
                "shell", "input", "swipe",
                x.toString(), y.toString(), x.toString(), y.toString(), durationMs.toString()
            )
        )
        Thread.sleep(delayMs)
    }

    fun swipe(startX: Int, startY: Int, endX: Int, endY: Int, durationMs: Int? = null, delayMs: Long = 1000L) {
        val actualDuration = durationMs ?: run {
            val dx = (startX - endX).toLong()
            val dy = (startY - endY).toLong()
            ((dx * dx + dy * dy) / 1000L).toInt().coerceIn(1000, 2000)
        }
        Adb.exec(
            context,
            prefix() + listOf(
                "shell", "input", "swipe",
                startX.toString(), startY.toString(),
                endX.toString(), endY.toString(),
                actualDuration.toString()
            )
        )
        Thread.sleep(delayMs)
    }

    fun back(delayMs: Long = 1000L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", "4"))
        Thread.sleep(delayMs)
    }

    fun home(delayMs: Long = 1000L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", "KEYCODE_HOME"))
        Thread.sleep(delayMs)
    }

    fun recentApps(delayMs: Long = 800L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", "KEYCODE_APP_SWITCH"))
        Thread.sleep(delayMs)
    }

    fun enter(delayMs: Long = 600L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", "KEYCODE_ENTER"))
        Thread.sleep(delayMs)
    }

    fun deleteKey(count: Int = 1, delayMs: Long = 400L) {
        val safeCount = count.coerceIn(1, 50)
        repeat(safeCount) {
            Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", "KEYCODE_DEL"))
        }
        Thread.sleep(delayMs)
    }

    fun keyEvent(keyCode: String, delayMs: Long = 500L) {
        Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", keyCode))
        Thread.sleep(delayMs)
    }

    fun volumeUp(delayMs: Long = 300L) = keyEvent("KEYCODE_VOLUME_UP", delayMs)

    fun volumeDown(delayMs: Long = 300L) = keyEvent("KEYCODE_VOLUME_DOWN", delayMs)

    fun volumeMute(delayMs: Long = 300L) = keyEvent("KEYCODE_VOLUME_MUTE", delayMs)

    fun power(delayMs: Long = 500L) = keyEvent("KEYCODE_POWER", delayMs)

    fun copy(delayMs: Long = 400L) = keyEvent("KEYCODE_COPY", delayMs)

    fun paste(delayMs: Long = 400L) = keyEvent("KEYCODE_PASTE", delayMs)

    fun expandNotifications(delayMs: Long = 600L) {
        Adb.exec(context, prefix() + listOf("shell", "cmd", "statusbar", "expand-notifications"))
        Thread.sleep(delayMs)
    }

    fun expandQuickSettings(delayMs: Long = 600L) {
        Adb.exec(context, prefix() + listOf("shell", "cmd", "statusbar", "expand-settings"))
        Thread.sleep(delayMs)
    }

    fun collapseStatusBar(delayMs: Long = 500L) {
        Adb.exec(context, prefix() + listOf("shell", "cmd", "statusbar", "collapse"))
        Thread.sleep(delayMs)
    }

    fun openUrl(url: String, delayMs: Long = 1200L) {
        Adb.exec(
            context,
            prefix() + listOf("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", url)
        )
        Thread.sleep(delayMs)
    }

    fun forceStopApp(appName: String, delayMs: Long = 600L): Boolean {
        val pkg = AppPackages.getPackageName(appName) ?: return false
        Adb.exec(context, prefix() + listOf("shell", "am", "force-stop", pkg))
        Thread.sleep(delayMs)
        return true
    }

    fun launchApp(appName: String, delayMs: Long = 1000L): Boolean {
        val pkg = AppPackages.getPackageName(appName) ?: return false
        val resolveOut = Adb.exec(
            context,
            prefix() + listOf("shell", "cmd", "package", "resolve-activity", "--brief", pkg),
            timeoutSeconds = 8L
        )
        val component = resolveOut.lines()
            .map { it.trim() }
            .lastOrNull { it.contains("/") && !it.startsWith("priority=") }

        if (!component.isNullOrBlank()) {
            Adb.exec(
                context,
                prefix() + listOf("shell", "am", "start", "-n", component)
            )
        } else {
            Adb.exec(
                context,
                prefix() + listOf(
                    "shell", "am", "start",
                    "-a", "android.intent.action.MAIN",
                    "-c", "android.intent.category.LAUNCHER",
                    pkg
                )
            )
        }
        Thread.sleep(delayMs)
        return true
    }

    fun detectAndSetAdbKeyboard(): String {
        val currentIme = Adb.exec(
            context,
            prefix() + listOf("shell", "settings", "get", "secure", "default_input_method")
        ).trim()
        if ("com.android.adbkeyboard/.AdbIME" !in currentIme) {
            Adb.exec(
                context,
                prefix() + listOf("shell", "ime", "set", "com.android.adbkeyboard/.AdbIME")
            )
        }
        typeText("")
        return currentIme
    }

    fun clearText() {
        Adb.exec(
            context,
            prefix() + listOf("shell", "am", "broadcast", "-a", "ADB_CLEAR_TEXT")
        )
    }

    fun typeText(text: String) {
        val encoded = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        Adb.exec(
            context,
            prefix() + listOf(
                "shell", "am", "broadcast",
                "-a", "ADB_INPUT_B64",
                "--es", "msg", encoded
            )
        )
    }

    fun restoreKeyboard(ime: String) {
        if (ime.isNotBlank()) {
            Adb.exec(context, prefix() + listOf("shell", "ime", "set", ime))
        }
    }

    fun isAdbKeyboardEnabled(): Boolean {
        val output = Adb.exec(
            context,
            prefix() + listOf("shell", "ime", "list", "-s"),
            timeoutSeconds = 8L
        )
        return "com.android.adbkeyboard/.AdbIME" in output
    }

    fun pasteTextViaClipboard(text: String) {
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("AutoGLM", text))
            } catch (_: Exception) {
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        Thread.sleep(200L)
        // KEYCODE_PASTE = 279
        Adb.exec(context, prefix() + listOf("shell", "input", "keyevent", "279"))
    }
}
