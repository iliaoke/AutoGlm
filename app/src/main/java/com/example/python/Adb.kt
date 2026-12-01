package com.example.autoglm

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object Adb {
    /**
     * 执行 ADB 命令，支持超时保护，避免无线配对/连接卡死
     */
    fun exec(
        ctx: Context,
        args: List<String>,
        input: String? = null,
        timeoutSeconds: Long = 15L,
        onLine: ((String) -> Unit)? = null
    ): String {
        val adbPath = File(ctx.applicationInfo.nativeLibraryDir, "libadb.so").absolutePath

        val process = ProcessBuilder(listOf(adbPath) + args)
            .apply {
                val env = environment()
                env["HOME"] = ctx.filesDir.absolutePath
                env["TMPDIR"] = ctx.cacheDir.absolutePath
            }
            .redirectErrorStream(true)
            .start()

        input?.let {
            try {
                process.outputStream.bufferedWriter().use { w ->
                    w.write(it)
                    w.newLine()
                    w.flush()
                }
            } catch (_: Exception) {}
        } ?: try { process.outputStream.close() } catch (_: Exception) {}

        val output = StringBuilder()
        val readerThread = Thread {
            try {
                process.inputStream.bufferedReader().use { reader ->
                    reader.forEachLine { line ->
                        onLine?.invoke(line)
                        output.append(line).append("\n")
                    }
                }
            } catch (_: Exception) {}
        }
        readerThread.start()

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            val timeoutMsg = "命令执行超时 (${timeoutSeconds}s): adb ${args.joinToString(" ")}"
            onLine?.invoke(timeoutMsg)
            output.append(timeoutMsg).append("\n")
        }
        readerThread.join(1000L)
        return output.toString().trim()
    }

    fun connect(ctx: Context, addr: String, onLine: ((String) -> Unit)? = null) = 
        exec(ctx, listOf("connect", addr), onLine = onLine)

    fun pair(ctx: Context, addr: String, code: String, onLine: ((String) -> Unit)? = null) = 
        exec(ctx, listOf("pair", addr), input = code, onLine = onLine)
}
