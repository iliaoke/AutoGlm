package com.example.autoglm.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.example.autoglm.Adb
import com.example.autoglm.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object AdbPairingState {
    private val _logs = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val logs = _logs.asSharedFlow()

    private val _status = MutableStateFlow("未连接")
    val status = _status.asStateFlow()

    fun emitLog(msg: String) {
        _logs.tryEmit(msg)
    }

    fun updateStatus(newStatus: String) {
        _status.value = newStatus
    }
}

class AdbPairingService : Service() {

    companion object {
        private const val CHANNEL_ID = "adb_pairing_channel"
        private const val NOTIFICATION_ID = 1001
        private const val KEY_PAIRING_CODE = "key_pairing_code"

        const val ACTION_START = "com.example.autoglm.action.START_PAIRING"
        const val ACTION_STOP = "com.example.autoglm.action.STOP_PAIRING"
        const val ACTION_REPLY = "com.example.autoglm.action.REPLY_PAIRING_CODE"
        const val ACTION_AUTO_CONNECT = "com.example.autoglm.action.AUTO_CONNECT"

        fun startIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(ACTION_START)

        fun stopIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(ACTION_STOP)

        fun autoConnectIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(ACTION_AUTO_CONNECT)
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var notificationManager: NotificationManager

    private var pairingMdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
    private var mdnsPollJob: Job? = null
    @Volatile
    private var foundHost: String? = null
    @Volatile
    private var foundPort: Int = -1

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startPairingDiscovery()
            ACTION_REPLY -> handleReply(intent)
            ACTION_AUTO_CONNECT -> startAutoConnect()
            ACTION_STOP -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startPairingDiscovery() {
        stopAllMdns()
        foundHost = null
        foundPort = -1

        AdbPairingState.updateStatus("正在搜索无线配对服务...")
        AdbPairingState.emitLog("--- 开始监听无线配对服务，请在“无线调试”中点击“使用配对码配对设备” ---\n")
        startForegroundCompat(buildSearchingNotification())

        val onPairingFound: (String, Int) -> Unit = { host, port ->
            if (foundHost != host || foundPort != port) {
                foundHost = host
                foundPort = port
                AdbPairingState.emitLog("发现配对服务: $host:$port，请在通知栏输入6位配对码\n")
                AdbPairingState.updateStatus("已发现配对服务 ($host:$port)，请在通知栏输入配对码")
                notificationManager.notify(NOTIFICATION_ID, buildInputCodeNotification(host, port))
            }
        }

        pairingMdns = AdbMdns(this, AdbMdns.TLS_PAIRING, onPairingFound).also { it.start() }
        startAdbMdnsPolling("_adb-tls-pairing._tcp", onPairingFound)
    }

    private fun startAdbMdnsPolling(serviceType: String, onFound: (String, Int) -> Unit) {
        mdnsPollJob?.cancel()
        mdnsPollJob = serviceScope.launch {
            val regex = Regex("""(\d+\.\d+\.\d+\.\d+):(\d+)""")
            while (isActive) {
                try {
                    val out = Adb.exec(this@AdbPairingService, listOf("mdns", "services"), timeoutSeconds = 5L)
                    for (line in out.lines()) {
                        if (serviceType in line) {
                            val match = regex.find(line)
                            if (match != null) {
                                val host = match.groupValues[1]
                                val port = match.groupValues[2].toIntOrNull() ?: 0
                                if (port > 0) {
                                    onFound(host, port)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {}
                delay(1500L)
            }
        }
    }

    private fun handleReply(intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_PAIRING_CODE)
            ?.toString()
            ?.trim()
            .orEmpty()

        val host = foundHost
        val port = foundPort
        if (code.isEmpty() || host == null || port <= 0) {
            AdbPairingState.emitLog("配对码为空或配对服务已失效，请重试\n")
            return
        }

        notificationManager.notify(NOTIFICATION_ID, buildWorkingNotification("正在配对 (127.0.0.1:$port)..."))
        AdbPairingState.updateStatus("正在配对...")

        serviceScope.launch {
            val output = Adb.pair(this@AdbPairingService, "127.0.0.1:$port", code) { line ->
                AdbPairingState.emitLog("$line\n")
            }
            if (output.contains("Successfully paired", ignoreCase = true)) {
                AdbPairingState.emitLog("✅ 无线配对成功！正在自动连接无线调试...\n")
                AdbPairingState.updateStatus("配对成功，正在自动连接...")
                pairingMdns?.stop()
                discoverAndConnect()
            } else {
                AdbPairingState.emitLog("❌ 配对失败，请确认配对码后重试\n")
                AdbPairingState.updateStatus("配对失败")
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildResultNotification("配对失败", "请重新点击“使用配对码配对设备”并输入正确配对码")
                )
            }
        }
    }

    private fun startAutoConnect() {
        stopAllMdns()
        AdbPairingState.updateStatus("正在搜索无线调试端口...")
        AdbPairingState.emitLog("--- 正在自动发现并连接无线调试 ---\n")
        startForegroundCompat(buildWorkingNotification("正在自动连接无线调试..."))
        discoverAndConnect()
    }

    private fun discoverAndConnect() {
        connectMdns?.stop()
        mdnsPollJob?.cancel()
        var connected = false
        val onConnectFound: (String, Int) -> Unit = { host, port ->
            if (!connected) {
                connected = true
                connectMdns?.stop()
                mdnsPollJob?.cancel()
                serviceScope.launch {
                    val out = Adb.connect(this@AdbPairingService, "127.0.0.1:$port") { line ->
                        AdbPairingState.emitLog("$line\n")
                    }
                    if (out.contains("connected to", ignoreCase = true)) {
                        AdbPairingState.updateStatus("已连接: 127.0.0.1:$port")
                        AdbPairingState.emitLog("✅ 无线调试已连接: 127.0.0.1:$port\n")
                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildResultNotification("连接成功", "已连接到 127.0.0.1:$port，可返回 AutoGLM 执行任务")
                        )
                    } else {
                        AdbPairingState.updateStatus("连接失败，请确认已开启无线调试")
                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildResultNotification("连接失败", "请确认开发者选项中的“无线调试”已开启")
                        )
                    }
                    stopForeground(STOP_FOREGROUND_DETACH)
                    stopSelf()
                }
            }
        }
        connectMdns = AdbMdns(this, AdbMdns.TLS_CONNECT, onConnectFound).also { it.start() }
        startAdbMdnsPolling("_adb-tls-connect._tcp", onConnectFound)
    }

    private fun stopAllMdns() {
        mdnsPollJob?.cancel()
        mdnsPollJob = null
        pairingMdns?.stop()
        pairingMdns = null
        connectMdns?.stop()
        connectMdns = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "ADB 无线配对",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "用于无线调试配对码输入与状态通知"
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun stopAction(): NotificationCompat.Action {
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action.Builder(0, "停止搜索", stopPending).build()
    }

    private fun buildSearchingNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("正在搜索配对服务")
            .setContentText("请在“开发者选项 → 无线调试”中点击“使用配对码配对设备”")
            .setOngoing(true)
            .addAction(stopAction())
            .build()

    private fun buildInputCodeNotification(host: String, port: Int): Notification {
        val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
            .setLabel("输入 6 位配对码")
            .build()

        val replyIntent = Intent(this, AdbPairingService::class.java).setAction(ACTION_REPLY)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPendingIntent = PendingIntent.getService(this, 2, replyIntent, flags)

        val replyAction = NotificationCompat.Action.Builder(0, "输入配对码", replyPendingIntent)
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("已找到配对服务 ($host:$port)")
            .setContentText("点击下方“输入配对码”直接输入 6 位数字")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(Notification.DEFAULT_ALL)
            .setOngoing(true)
            .addAction(replyAction)
            .addAction(stopAction())
            .build()
    }

    private fun buildWorkingNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AutoGLM 无线调试")
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun buildResultNotification(title: String, text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopAllMdns()
        serviceScope.cancel()
        super.onDestroy()
    }
}
