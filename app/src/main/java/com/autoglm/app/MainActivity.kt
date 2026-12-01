package com.autoglm.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.autoglm.app.adb.AdbPairingService
import com.autoglm.app.adb.AdbPairingState
import com.autoglm.app.agent.AgentForegroundService
import com.autoglm.app.agent.AgentServiceState
import com.autoglm.app.agent.ModelClient
import com.autoglm.app.agent.ModelConfig
import com.autoglm.app.ui.theme.AutoGLMTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MAX_LOG_CHARS = 20_000

private enum class MainTab(val label: String) {
    HOME("任务台"),
    HISTORY("历史"),
    SETTINGS("设置")
}

private val QUICK_TASK_TEMPLATES = listOf(
    "打开美团搜索附近的火锅店",
    "打开微信查看未读消息",
    "打开设置查看电池电量"
)

private val QUICK_RULE_TEMPLATES = listOf(
    "不要点击支付或确认付款",
    "遇到登录/验证码请使用 Take_over",
    "回复语气自然简短"
)

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContent {
            AutoGLMTheme {
                AutoGlmApp()
            }
        }
    }
}

private fun openDeveloperOptions(context: Context) {
    val fragmentArgs = Bundle().apply {
        putString(":settings:fragment_args_key", "toggle_adb_wireless")
    }
    val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
        putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        putExtra(":settings:show_fragment_args", fragmentArgs)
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

private fun openAllFilesPermission(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}

private fun openBatteryOptimizationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun openOverlayPermission(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoGlmApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var logText by remember { mutableStateOf("") }
    val isRunning by AgentServiceState.isRunning.collectAsState()
    val isPaused by AgentServiceState.isPaused.collectAsState()
    val takeOverMessage by AgentServiceState.takeOverMessage.collectAsState()
    val pairingStatus by AdbPairingState.status.collectAsState()

    var baseUrl by remember { mutableStateOf(AppPreferences.getBaseUrl(context)) }
    var modelName by remember { mutableStateOf(AppPreferences.getModelName(context)) }
    var apiKey by remember { mutableStateOf(AppPreferences.getApiKey(context)) }
    var taskInput by remember { mutableStateOf(AppPreferences.getTaskInput(context)) }
    var customRules by remember { mutableStateOf(AppPreferences.getCustomRules(context)) }
    var maxSteps by remember { mutableIntStateOf(AppPreferences.getMaxSteps(context)) }
    var temperature by remember { mutableFloatStateOf(AppPreferences.getTemperature(context)) }

    var historyList by remember { mutableStateOf(AppPreferences.getHistory(context)) }
    var envStatus by remember { mutableStateOf(EnvStatus()) }
    var showStorageDialog by remember { mutableStateOf(false) }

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

    val refreshEnv: () -> Unit = {
        scope.launch {
            envStatus = withContext(Dispatchers.IO) { EnvChecker.check(context) }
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
        refreshEnv()
    }

    val onRequestPairing: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startPairingFlow()
        }
    }

    LaunchedEffect(Unit) {
        launch { AdbPairingState.logs.collect { msg -> appendLog(msg) } }
        launch { AgentServiceState.logs.collect { msg -> appendLog(msg) } }
    }

    LaunchedEffect(isRunning) {
        if (!isRunning) {
            historyList = AppPreferences.getHistory(context)
        }
    }

    LaunchedEffect(pairingStatus) {
        refreshEnv()
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            showStorageDialog = true
        }
        appendLog("--- 自动初始化 ADB Server ---\n")
        withContext(Dispatchers.IO) {
            Adb.exec(context, listOf("start-server")) { line ->
                appendLog("$line\n")
            }
        }
        appendLog("ADB Server 初始化完成\n")
        refreshEnv()
    }

    if (showStorageDialog) {
        AlertDialog(
            onDismissRequest = { showStorageDialog = false },
            title = { Text("需要所有文件访问权限") },
            text = { Text("内置 ADB 服务需要向 /sdcard 写入运行日志，请授予“所有文件访问权限”，授权后重启或重新连接即可生效。") },
            confirmButton = {
                Button(onClick = {
                    showStorageDialog = false
                    openAllFilesPermission(context)
                }) { Text("去授权") }
            },
            dismissButton = {
                TextButton(onClick = { showStorageDialog = false }) { Text("以后再说") }
            }
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("AutoGLM", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (envStatus.onlineDevices.isNotEmpty()) {
                                "已连接：${envStatus.onlineDevices.first()}"
                            } else {
                                "ADB：$pairingStatus"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (envStatus.onlineDevices.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                },
                actions = {
                    IconButton(onClick = refreshEnv) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新状态")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == MainTab.HOME,
                    onClick = { currentTab = MainTab.HOME },
                    icon = { Icon(Icons.Default.Home, contentDescription = MainTab.HOME.label) },
                    label = { Text(MainTab.HOME.label) }
                )
                NavigationBarItem(
                    selected = currentTab == MainTab.HISTORY,
                    onClick = {
                        historyList = AppPreferences.getHistory(context)
                        currentTab = MainTab.HISTORY
                    },
                    icon = { Icon(Icons.Default.List, contentDescription = MainTab.HISTORY.label) },
                    label = { Text(MainTab.HISTORY.label) }
                )
                NavigationBarItem(
                    selected = currentTab == MainTab.SETTINGS,
                    onClick = {
                        refreshEnv()
                        currentTab = MainTab.SETTINGS
                    },
                    icon = { Icon(Icons.Default.Settings, contentDescription = MainTab.SETTINGS.label) },
                    label = { Text(MainTab.SETTINGS.label) }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (currentTab) {
                MainTab.HOME -> HomeTab(
                    pairingStatus = pairingStatus,
                    onlineDevices = envStatus.onlineDevices,
                    taskInput = taskInput,
                    onTaskInputChange = {
                        taskInput = it
                        AppPreferences.setTaskInput(context, it)
                    },
                    customRules = customRules,
                    onCustomRulesChange = {
                        customRules = it
                        AppPreferences.setCustomRules(context, it)
                    },
                    isRunning = isRunning,
                    isPaused = isPaused,
                    takeOverMessage = takeOverMessage,
                    logText = logText,
                    onClearLog = { logText = "" },
                    onCopyLog = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("AutoGLM Log", logText))
                        Toast.makeText(context, "日志已复制", Toast.LENGTH_SHORT).show()
                    },
                    onStartPairing = onRequestPairing,
                    onAutoConnect = {
                        ContextCompat.startForegroundService(
                            context,
                            AdbPairingService.autoConnectIntent(context)
                        )
                    },
                    onStartTask = {
                        if (isRunning) return@HomeTab
                        if (apiKey.isBlank()) {
                            appendLog("⚠️ 请先在「设置」页填写 API Key\n")
                            Toast.makeText(context, "请先在设置页填写 API Key", Toast.LENGTH_SHORT).show()
                            currentTab = MainTab.SETTINGS
                            return@HomeTab
                        }
                        if (taskInput.isBlank()) {
                            Toast.makeText(context, "请输入任务指令", Toast.LENGTH_SHORT).show()
                            return@HomeTab
                        }
                        ContextCompat.startForegroundService(
                            context,
                            AgentForegroundService.startIntent(
                                context = context,
                                baseUrl = baseUrl,
                                model = modelName,
                                apiKey = apiKey,
                                task = taskInput,
                                customRules = customRules,
                                maxSteps = maxSteps,
                                temperature = temperature.toDouble()
                            )
                        )
                    },
                    onTogglePause = {
                        val intent = if (isPaused) {
                            AgentForegroundService.resumeIntent(context)
                        } else {
                            AgentForegroundService.pauseIntent(context)
                        }
                        context.startService(intent)
                    },
                    onCompleteTakeOver = {
                        context.startService(AgentForegroundService.completeTakeOverIntent(context))
                    },
                    onStopTask = {
                        context.startService(AgentForegroundService.stopIntent(context))
                    }
                )

                MainTab.HISTORY -> HistoryTab(
                    history = historyList,
                    onUseTask = { task ->
                        taskInput = task
                        AppPreferences.setTaskInput(context, task)
                        currentTab = MainTab.HOME
                    },
                    onClearHistory = {
                        AppPreferences.clearHistory(context)
                        historyList = emptyList()
                    }
                )

                MainTab.SETTINGS -> SettingsTab(
                    envStatus = envStatus,
                    onRefreshEnv = refreshEnv,
                    onStartPairing = onRequestPairing,
                    onRequestStorage = { openAllFilesPermission(context) },
                    onRequestNotification = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onOpenOverlaySettings = { openOverlayPermission(context) },
                    onOpenBatterySettings = { openBatteryOptimizationSettings(context) },
                    onReloadConfig = {
                        baseUrl = AppPreferences.getBaseUrl(context)
                        modelName = AppPreferences.getModelName(context)
                        apiKey = AppPreferences.getApiKey(context)
                        maxSteps = AppPreferences.getMaxSteps(context)
                        temperature = AppPreferences.getTemperature(context)
                    },
                    baseUrl = baseUrl,
                    onBaseUrlChange = {
                        baseUrl = it
                        AppPreferences.setBaseUrl(context, it)
                    },
                    modelName = modelName,
                    onModelNameChange = {
                        modelName = it
                        AppPreferences.setModelName(context, it)
                    },
                    apiKey = apiKey,
                    onApiKeyChange = {
                        apiKey = it
                        AppPreferences.setApiKey(context, it)
                    },
                    maxSteps = maxSteps,
                    onMaxStepsChange = {
                        maxSteps = it
                        AppPreferences.setMaxSteps(context, it)
                    },
                    temperature = temperature,
                    onTemperatureChange = {
                        temperature = it
                        AppPreferences.setTemperature(context, it)
                    }
                )
            }
        }
    }
}

@Composable
private fun HomeTab(
    pairingStatus: String,
    onlineDevices: List<String>,
    taskInput: String,
    onTaskInputChange: (String) -> Unit,
    customRules: String,
    onCustomRulesChange: (String) -> Unit,
    isRunning: Boolean,
    isPaused: Boolean,
    takeOverMessage: String?,
    logText: String,
    onClearLog: () -> Unit,
    onCopyLog: () -> Unit,
    onStartPairing: () -> Unit,
    onAutoConnect: () -> Unit,
    onStartTask: () -> Unit,
    onTogglePause: () -> Unit,
    onCompleteTakeOver: () -> Unit,
    onStopTask: () -> Unit
) {
    val logScrollState = rememberScrollState()
    var showRulesEditor by remember { mutableStateOf(customRules.isNotBlank()) }

    LaunchedEffect(logText) {
        logScrollState.animateScrollTo(logScrollState.maxValue)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ADB 无线调试", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = if (onlineDevices.isNotEmpty()) "已就绪" else pairingStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (onlineDevices.isNotEmpty()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onStartPairing,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("无线配对")
                    }
                    OutlinedButton(
                        onClick = onAutoConnect,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("自动连接")
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                OutlinedTextField(
                    value = taskInput,
                    onValueChange = onTaskInputChange,
                    label = { Text("输入自然语言任务指令") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QUICK_TASK_TEMPLATES.forEach { template ->
                        SuggestionChip(
                            onClick = { onTaskInputChange(template) },
                            label = { Text(template, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { showRulesEditor = !showRulesEditor },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Text(
                            if (showRulesEditor) "收起本次规则/注意事项"
                            else if (customRules.isNotBlank()) "本次规则/注意事项（已填写）"
                            else "+ 添加本次规则/注意事项"
                        )
                    }
                    if (showRulesEditor && customRules.isNotBlank()) {
                        TextButton(
                            onClick = { onCustomRulesChange("") },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                        ) {
                            Text("清空")
                        }
                    }
                }
                if (showRulesEditor) {
                    OutlinedTextField(
                        value = customRules,
                        onValueChange = onCustomRulesChange,
                        label = { Text("本次规则 / 注意事项（可选）") },
                        placeholder = { Text("例如：不要点付款、遇到验证码请人工接管...") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 1,
                        maxLines = 3
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QUICK_RULE_TEMPLATES.forEach { rule ->
                            SuggestionChip(
                                onClick = {
                                    val updated = if (customRules.isBlank()) rule
                                    else if (rule in customRules) customRules
                                    else "$customRules\n$rule"
                                    onCustomRulesChange(updated)
                                },
                                label = { Text(rule, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (takeOverMessage != null) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        )
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "⚠️ 需要人工接管：$takeOverMessage",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Button(
                                onClick = onCompleteTakeOver,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("我已完成，继续执行")
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isRunning) {
                        Button(
                            onClick = onStartTask,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("开始执行任务")
                        }
                    } else {
                        FilledTonalButton(
                            onClick = onTogglePause,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isPaused) "继续任务" else "暂停任务")
                        }
                        FilledTonalButton(
                            onClick = onStopTask,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("停止")
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("实时运行日志", style = MaterialTheme.typography.titleSmall)
            Row {
                TextButton(onClick = onCopyLog, enabled = logText.isNotBlank()) {
                    Text("复制")
                }
                TextButton(onClick = onClearLog, enabled = logText.isNotBlank()) {
                    Text("清空")
                }
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp)
                    .verticalScroll(logScrollState)
            ) {
                Text(
                    text = logText.ifBlank { "等待执行任务..." },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }
    }
}

@Composable
private fun HistoryTab(
    history: List<TaskHistoryItem>,
    onUseTask: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("最近任务记录 (${history.size})", style = MaterialTheme.typography.titleMedium)
            if (history.isNotEmpty()) {
                TextButton(onClick = onClearHistory) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("清空")
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (history.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "暂无历史任务记录",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(history, key = { it.id }) { item ->
                    val statusLabel = when (item.status) {
                        "completed" -> "已完成"
                        "stopped" -> "已停止"
                        else -> "出错"
                    }
                    val statusColor = when (item.status) {
                        "completed" -> MaterialTheme.colorScheme.primary
                        "stopped" -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.error
                    }

                    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusColor,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = formatter.format(Date(item.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = item.task,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            if (item.summary.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = item.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                FilledTonalButton(onClick = { onUseTask(item.task) }) {
                                    Text("填入重跑")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    envStatus: EnvStatus,
    onRefreshEnv: () -> Unit,
    onStartPairing: () -> Unit,
    onRequestStorage: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onReloadConfig: () -> Unit,
    baseUrl: String,
    onBaseUrlChange: (String) -> Unit,
    modelName: String,
    onModelNameChange: (String) -> Unit,
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    maxSteps: Int,
    onMaxStepsChange: (Int) -> Unit,
    temperature: Float,
    onTemperatureChange: (Float) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showApiKey by remember { mutableStateOf(false) }
    var isTestingApi by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importTokenInput by remember { mutableStateOf("") }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入配置口令") },
            text = {
                OutlinedTextField(
                    value = importTokenInput,
                    onValueChange = { importTokenInput = it },
                    label = { Text("粘贴 AUTOGLM:... 口令") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )
            },
            confirmButton = {
                Button(onClick = {
                    val ok = AppPreferences.importConfigToken(context, importTokenInput)
                    if (ok) {
                        onReloadConfig()
                        Toast.makeText(context, "配置导入成功", Toast.LENGTH_SHORT).show()
                        showImportDialog = false
                        importTokenInput = ""
                    } else {
                        Toast.makeText(context, "口令格式无效，请检查", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) { Text("取消") }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("环境自检仪表盘", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onRefreshEnv) { Text("重新检测") }
                }

                EnvCheckRow(
                    title = "ADB 无线调试",
                    ok = envStatus.onlineDevices.isNotEmpty(),
                    detail = if (envStatus.onlineDevices.isNotEmpty()) {
                        envStatus.onlineDevices.joinToString(", ")
                    } else {
                        "未连接设备"
                    },
                    actionLabel = "去配对",
                    onAction = onStartPairing
                )
                EnvCheckRow(
                    title = "所有文件访问权限",
                    ok = envStatus.storageGranted,
                    detail = if (envStatus.storageGranted) "已授权" else "libadb.so 日志需要",
                    actionLabel = "去授权",
                    onAction = onRequestStorage
                )
                EnvCheckRow(
                    title = "通知权限",
                    ok = envStatus.notificationGranted,
                    detail = if (envStatus.notificationGranted) "已授权" else "配对码输入与保活需要",
                    actionLabel = "去开启",
                    onAction = onRequestNotification
                )
                EnvCheckRow(
                    title = "悬浮窗权限",
                    ok = envStatus.overlayGranted,
                    detail = if (envStatus.overlayGranted) "已开启（支持切出后急停）" else "开启后可在任意界面控制任务",
                    actionLabel = "去开启",
                    onAction = onOpenOverlaySettings
                )
                EnvCheckRow(
                    title = "电池优化白名单",
                    ok = envStatus.batteryUnrestricted,
                    detail = if (envStatus.batteryUnrestricted) "无限制" else "防止切出后被系统杀后台",
                    actionLabel = "去设置",
                    onAction = onOpenBatterySettings
                )
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("AI 模型配置", style = MaterialTheme.typography.titleMedium)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(
                        onClick = {
                            onBaseUrlChange("https://open.bigmodel.cn/api/paas/v4")
                            onModelNameChange("autoglm-phone")
                        },
                        label = { Text("智谱 BigModel") }
                    )
                    AssistChip(
                        onClick = {
                            onBaseUrlChange("http://192.168.1.100:8000/v1")
                            onModelNameChange("autoglm-phone-9b")
                        },
                        label = { Text("本地 vLLM 模板") }
                    )
                }

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = onBaseUrlChange,
                    label = { Text("API Base URL") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = modelName,
                    onValueChange = onModelNameChange,
                    label = { Text("模型名称") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = onApiKeyChange,
                    label = { Text("API Key") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = if (showApiKey) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { showApiKey = !showApiKey }) {
                            Text(if (showApiKey) "隐藏" else "显示")
                        }
                    }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        enabled = !isTestingApi && baseUrl.isNotBlank() && modelName.isNotBlank() && apiKey.isNotBlank(),
                        onClick = {
                            isTestingApi = true
                            testResultText = "正在测试连通性..."
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    ModelClient(
                                        ModelConfig(
                                            baseUrl = baseUrl,
                                            apiKey = apiKey,
                                            modelName = modelName
                                        )
                                    ).testConnection()
                                }
                                testResultText = res.fold(
                                    onSuccess = { "✅ $it" },
                                    onFailure = { "❌ ${it.message ?: "连接失败"}" }
                                )
                                isTestingApi = false
                            }
                        }
                    ) {
                        Text(if (isTestingApi) "测试中..." else "测试连通性")
                    }
                    OutlinedButton(
                        onClick = {
                            val token = AppPreferences.exportConfigToken(context)
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("AutoGLM Config", token))
                            Toast.makeText(context, "配置口令已复制，可发给朋友导入", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("分享口令")
                    }
                    TextButton(onClick = { showImportDialog = true }) {
                        Text("导入")
                    }
                }

                testResultText?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (msg.startsWith("✅")) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("高级运行参数", style = MaterialTheme.typography.titleMedium)

                Text("最大执行步数：$maxSteps 步", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = maxSteps.toFloat(),
                    onValueChange = { onMaxStepsChange(it.toInt()) },
                    valueRange = 5f..100f,
                    steps = 18
                )

                Text(
                    text = "采样温度 (Temperature)：${"%.2f".format(temperature)}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = temperature,
                    onValueChange = onTemperatureChange,
                    valueRange = 0.0f..1.0f
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun EnvCheckRow(
    title: String,
    ok: Boolean,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (ok) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp)
            )
            Column {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!ok) {
            TextButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
