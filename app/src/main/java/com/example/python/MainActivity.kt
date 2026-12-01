package com.example.autoglm

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.autoglm.adb.AdbPairingService
import com.example.autoglm.adb.AdbPairingState
import com.example.autoglm.agent.ModelConfig
import com.example.autoglm.agent.PhoneAgent
import com.example.autoglm.ui.theme.PythonTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_LOG_CHARS = 20_000

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContent {
            PythonTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    AgentRunnerScreen(
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}

private fun openDeveloperOptions(context: Context) {
    val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(devIntent)
    } catch (_: Exception) {
        val fallback = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
    }
}

@Composable
fun AgentRunnerScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sharedPrefs = remember { context.getSharedPreferences("python_agent_prefs", Context.MODE_PRIVATE) }

    var logText by remember { mutableStateOf("") }
    var isRunning by remember { mutableStateOf(false) }
    var currentAgent by remember { mutableStateOf<PhoneAgent?>(null) }
    val pairingStatus by AdbPairingState.status.collectAsState()
    val scrollState = rememberScrollState()

    var showBatteryDialog by remember { mutableStateOf(false) }
    var showStorageDialog by remember { mutableStateOf(false) }

    // 线程安全且带长度上限的日志追加函数
    val appendLog: (String) -> Unit = { msg ->
        scope.launch(Dispatchers.Main) {
            val updated = logText + msg
            logText = if (updated.length > MAX_LOG_CHARS) {
                updated.takeLast(MAX_LOG_CHARS)
            } else {
                updated
            }
        }
    }

    val startPairingFlow = {
        ContextCompat.startForegroundService(context, AdbPairingService.startIntent(context))
        openDeveloperOptions(context)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startPairingFlow()
        } else {
            appendLog("⚠️ 未授予通知权限，无法在通知栏输入配对码，请在系统设置中开启通知权限\n")
        }
    }

    // 使用记忆功能的配置状态（不再硬编码 API Key）
    var baseUrl by remember { mutableStateOf(sharedPrefs.getString("baseUrl", "https://open.bigmodel.cn/api/paas/v4") ?: "") }
    var modelName by remember { mutableStateOf(sharedPrefs.getString("modelName", "autoglm-phone") ?: "") }
    var apiKey by remember { mutableStateOf(sharedPrefs.getString("apiKey", "") ?: "") }
    var taskInput by remember { mutableStateOf(sharedPrefs.getString("taskInput", "打开美团搜索附近的火锅店") ?: "") }

    val savePref = { key: String, value: String ->
        sharedPrefs.edit().putString(key, value).apply()
    }

    // 收集来自 AdbPairingService 的实时日志
    LaunchedEffect(Unit) {
        AdbPairingState.logs.collect { msg ->
            appendLog(msg)
        }
    }

    // 1. 启动即检查所有文件访问权限 & 电池白名单
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            showStorageDialog = true
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
            showBatteryDialog = true
        }
    }

    if (showStorageDialog) {
        AlertDialog(
            onDismissRequest = { showStorageDialog = false },
            title = { Text("需要所有文件访问权限") },
            text = { Text("内置 ADB 服务需要向 /sdcard 写入运行日志，请授予“所有文件访问权限”，授权后重启或重新连接即可生效。") },
            confirmButton = {
                Button(onClick = {
                    showStorageDialog = false
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    context.startActivity(intent)
                }) { Text("去授权") }
            },
            dismissButton = {
                TextButton(onClick = { showStorageDialog = false }) { Text("以后再说") }
            }
        )
    }

    if (showBatteryDialog) {
        AlertDialog(
            onDismissRequest = { showBatteryDialog = false },
            title = { Text("后台运行保护") },
            text = { Text("为了保证 AI 自动化脚本在切换应用后不被系统冻结，请允许应用忽略电池优化。") },
            confirmButton = {
                Button(onClick = {
                    showBatteryDialog = false
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    context.startActivity(intent)
                }) { Text("立即设置") }
            },
            dismissButton = {
                TextButton(onClick = { showBatteryDialog = false }) { Text("以后再说") }
            }
        )
    }

    // 自动运行 adb start-server
    LaunchedEffect(Unit) {
        appendLog("--- 自动初始化 ADB Server ---\n")
        withContext(Dispatchers.IO) {
            Adb.exec(context, listOf("start-server")) { line ->
                appendLog("$line\n")
            }
        }
        appendLog("ADB Server 初始化完成\n")
    }

    LaunchedEffect(logText) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Column(
        modifier = modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Text("1. ADB 无线调试", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "状态：$pairingStatus",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        startPairingFlow()
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("无线配对")
            }

            OutlinedButton(
                onClick = {
                    ContextCompat.startForegroundService(context, AdbPairingService.autoConnectIntent(context))
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("自动连接")
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "提示：点击“无线配对”后将跳转开发者选项，进入“无线调试”并点击“使用配对码配对设备”，随后在弹出的通知栏直接输入 6 位配对码即可自动完成配对与连接。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(modifier = Modifier.height(16.dp))

        Text("2. AI 代理参数配置", style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it; savePref("baseUrl", it) },
            label = { Text("API Base URL") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = modelName,
            onValueChange = { modelName = it; savePref("modelName", it) },
            label = { Text("模型名称") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it; savePref("apiKey", it) },
            label = { Text("API Key") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation()
        )
        OutlinedTextField(
            value = taskInput,
            onValueChange = { taskInput = it; savePref("taskInput", it) },
            label = { Text("任务指令 (例如: 打开微信...)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2
        )

        Spacer(modifier = Modifier.height(24.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (isRunning) return@Button
                    if (apiKey.isBlank()) {
                        appendLog("请先填写 API Key\n")
                        return@Button
                    }
                    isRunning = true
                    appendLog("开始执行 AI 任务...\n")
                    val agent = PhoneAgent(
                        context = context,
                        modelConfig = ModelConfig(
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            modelName = modelName
                        ),
                        onLog = appendLog
                    )
                    currentAgent = agent
                    scope.launch(Dispatchers.IO) {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                        val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoGLM:Run").apply {
                            acquire(15 * 60 * 1000L)
                        }
                        try {
                            val result = agent.run(taskInput)
                            appendLog("任务结束：\n$result\n")
                        } catch (e: Exception) {
                            appendLog("运行错误：\n${e.message}\n")
                        } finally {
                            if (wakeLock.isHeld) wakeLock.release()
                            withContext(Dispatchers.Main) {
                                currentAgent = null
                                isRunning = false
                            }
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                enabled = !isRunning
            ) {
                Text(if (isRunning) "任务运行中..." else "开始执行任务")
            }

            if (isRunning) {
                OutlinedButton(
                    onClick = {
                        appendLog("正在请求停止任务...\n")
                        currentAgent?.requestStop()
                    }
                ) {
                    Text("停止")
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("运行日志", style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = { logText = "" }) {
                Text("清空日志")
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 500.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium
        ) {
            Box(modifier = Modifier.padding(8.dp).verticalScroll(scrollState)) {
                Text(text = logText, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
