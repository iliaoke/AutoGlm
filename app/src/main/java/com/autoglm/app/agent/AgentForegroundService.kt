package com.autoglm.app.agent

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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.autoglm.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object AgentServiceState {
    private val _isRunning = MutableStateFlow(false)
    val isRunning = _isRunning.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused = _isPaused.asStateFlow()

    private val _statusText = MutableStateFlow("空闲")
    val statusText = _statusText.asStateFlow()

    private val _takeOverMessage = MutableStateFlow<String?>(null)
    val takeOverMessage = _takeOverMessage.asStateFlow()

    private val _logs = MutableSharedFlow<String>(extraBufferCapacity = 128)
    val logs = _logs.asSharedFlow()

    fun setRunning(running: Boolean) {
        _isRunning.value = running
        if (!running) {
            _isPaused.value = false
            _takeOverMessage.value = null
            _statusText.value = "空闲"
        }
    }

    fun setPaused(paused: Boolean) {
        _isPaused.value = paused
    }

    fun setStatusText(text: String) {
        _statusText.value = text
    }

    fun setTakeOverMessage(message: String?) {
        _takeOverMessage.value = message
    }

    fun emitLog(msg: String) {
        _logs.tryEmit(msg)
    }
}

class AgentForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "agent_execution_channel"
        private const val NOTIFICATION_ID = 1002

        const val ACTION_START = "com.autoglm.app.action.START_AGENT"
        const val ACTION_STOP = "com.autoglm.app.action.STOP_AGENT"
        const val ACTION_PAUSE = "com.autoglm.app.action.PAUSE_AGENT"
        const val ACTION_RESUME = "com.autoglm.app.action.RESUME_AGENT"
        const val ACTION_COMPLETE_TAKEOVER = "com.autoglm.app.action.COMPLETE_TAKEOVER"

        private const val EXTRA_BASE_URL = "extra_base_url"
        private const val EXTRA_MODEL = "extra_model"
        private const val EXTRA_API_KEY = "extra_api_key"
        private const val EXTRA_TASK = "extra_task"
        private const val EXTRA_CUSTOM_RULES = "extra_custom_rules"
        private const val EXTRA_MAX_STEPS = "extra_max_steps"
        private const val EXTRA_TEMPERATURE = "extra_temperature"

        fun startIntent(
            context: Context,
            baseUrl: String,
            model: String,
            apiKey: String,
            task: String,
            customRules: String = "",
            maxSteps: Int = 50,
            temperature: Double = 0.0
        ): Intent = Intent(context, AgentForegroundService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_BASE_URL, baseUrl)
            putExtra(EXTRA_MODEL, model)
            putExtra(EXTRA_API_KEY, apiKey)
            putExtra(EXTRA_TASK, task)
            putExtra(EXTRA_CUSTOM_RULES, customRules)
            putExtra(EXTRA_MAX_STEPS, maxSteps)
            putExtra(EXTRA_TEMPERATURE, temperature)
        }

        fun stopIntent(context: Context): Intent =
            Intent(context, AgentForegroundService::class.java).setAction(ACTION_STOP)

        fun pauseIntent(context: Context): Intent =
            Intent(context, AgentForegroundService::class.java).setAction(ACTION_PAUSE)

        fun resumeIntent(context: Context): Intent =
            Intent(context, AgentForegroundService::class.java).setAction(ACTION_RESUME)

        fun completeTakeOverIntent(context: Context): Intent =
            Intent(context, AgentForegroundService::class.java).setAction(ACTION_COMPLETE_TAKEOVER)
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var notificationManager: NotificationManager
    private var overlayManager: FloatingOverlayManager? = null
    private var currentAgent: PhoneAgent? = null
    private var runJob: Job? = null
    private var currentTaskText: String = ""

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
        overlayManager = FloatingOverlayManager(
            context = applicationContext,
            onTogglePause = {
                if (AgentServiceState.isPaused.value) {
                    handleResume()
                } else {
                    handlePause()
                }
            },
            onCompleteTakeOver = { handleCompleteTakeOver() },
            onStop = {
                AgentServiceState.emitLog("正在请求停止任务...\n")
                currentAgent?.requestStop()
            }
        )
    }

    private fun handlePause() {
        currentAgent?.pause()
        AgentServiceState.setPaused(true)
        overlayManager?.setPaused(true)
        AgentServiceState.emitLog("⏸️ 任务已暂停\n")
    }

    private fun handleResume() {
        currentAgent?.resume()
        AgentServiceState.setPaused(false)
        overlayManager?.setPaused(false)
        AgentServiceState.emitLog("▶️ 任务已恢复\n")
    }

    private fun handleCompleteTakeOver() {
        currentAgent?.completeTakeOver()
        AgentServiceState.setTakeOverMessage(null)
        overlayManager?.setTakeOverMode(null)
        notificationManager.notify(NOTIFICATION_ID, buildRunningNotification(currentTaskText))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val baseUrl = intent.getStringExtra(EXTRA_BASE_URL).orEmpty()
                val model = intent.getStringExtra(EXTRA_MODEL).orEmpty()
                val apiKey = intent.getStringExtra(EXTRA_API_KEY).orEmpty()
                val task = intent.getStringExtra(EXTRA_TASK).orEmpty()
                val customRules = intent.getStringExtra(EXTRA_CUSTOM_RULES).orEmpty()
                val maxSteps = intent.getIntExtra(EXTRA_MAX_STEPS, 50)
                val temperature = intent.getDoubleExtra(EXTRA_TEMPERATURE, 0.0)
                startAgentTask(baseUrl, model, apiKey, task, customRules, maxSteps, temperature)
            }
            ACTION_STOP -> {
                AgentServiceState.emitLog("正在请求停止任务...\n")
                currentAgent?.requestStop()
            }
            ACTION_PAUSE -> handlePause()
            ACTION_RESUME -> handleResume()
            ACTION_COMPLETE_TAKEOVER -> handleCompleteTakeOver()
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

    private fun startAgentTask(
        baseUrl: String,
        model: String,
        apiKey: String,
        task: String,
        customRules: String,
        maxSteps: Int,
        temperature: Double
    ) {
        if (runJob?.isActive == true) {
            AgentServiceState.emitLog("已有任务正在运行中\n")
            return
        }

        currentTaskText = task
        AgentServiceState.setRunning(true)
        AgentServiceState.setStatusText("启动中...")
        AgentServiceState.emitLog("开始执行 AI 任务...\n")
        startForegroundCompat(buildRunningNotification(task))
        overlayManager?.show("启动中...")

        val agent = PhoneAgent(
            context = applicationContext,
            modelConfig = ModelConfig(
                baseUrl = baseUrl,
                apiKey = apiKey,
                modelName = model,
                temperature = temperature
            ),
            maxSteps = maxSteps,
            customRules = customRules,
            onLog = { msg ->
                AgentServiceState.emitLog(msg)
                overlayManager?.appendProcessLog(msg)
            },
            onStatusChange = { status ->
                AgentServiceState.setStatusText(status)
                overlayManager?.updateStatus(status)
            },
            onTakeOverStateChange = { msg ->
                AgentServiceState.setTakeOverMessage(msg)
                overlayManager?.setTakeOverMode(msg)
                if (msg != null) {
                    notificationManager.notify(NOTIFICATION_ID, buildTakeOverNotification(msg))
                }
            }
        )
        currentAgent = agent

        runJob = serviceScope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoGLM:AgentService").apply {
                acquire(15 * 60 * 1000L)
            }
            try {
                val result = agent.run(task)
                val status = when {
                    result.contains("已被用户停止") -> "stopped"
                    result.startsWith("错误") || result.startsWith("模型请求失败") -> "error"
                    else -> "completed"
                }
                com.autoglm.app.AppPreferences.addHistory(applicationContext, task, status, result)
                AgentServiceState.emitLog("任务结束：\n$result\n")
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildResultNotification("AutoGLM 任务结束", result)
                )
            } catch (e: Exception) {
                com.autoglm.app.AppPreferences.addHistory(
                    applicationContext,
                    task,
                    "error",
                    e.message ?: "未知错误"
                )
                AgentServiceState.emitLog("运行错误：\n${e.message}\n")
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildResultNotification("AutoGLM 运行出错", e.message ?: "未知错误")
                )
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                overlayManager?.dismiss()
                currentAgent = null
                AgentServiceState.setRunning(false)
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AI 任务执行",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "用于保持 AI 自动化任务在后台稳定运行"
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildRunningNotification(task: String): Notification {
        val stopPending = PendingIntent.getService(
            this,
            10,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AutoGLM 正在执行任务")
            .setContentText(task.ifBlank { "自动化执行中..." })
            .setOngoing(true)
            .addAction(0, "停止任务", stopPending)
            .build()
    }

    private fun buildTakeOverNotification(message: String): Notification {
        val continuePending = PendingIntent.getService(
            this,
            11,
            completeTakeOverIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this,
            10,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AutoGLM 需要人工接管")
            .setContentText(message)
            .setOngoing(true)
            .addAction(0, "我已完成，继续", continuePending)
            .addAction(0, "停止任务", stopPending)
            .build()
    }

    private fun buildResultNotification(title: String, text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        overlayManager?.dismiss()
        currentAgent?.requestStop()
        serviceScope.cancel()
        AgentServiceState.setRunning(false)
        super.onDestroy()
    }
}
