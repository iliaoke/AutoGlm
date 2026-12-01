# AutoGlm

一个**纯 Kotlin 原生运行在安卓手机上**的 AutoGLM（[Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM)）客户端。
无需电脑、无需 Python 运行时：App 内置 `libadb.so`，通过仿 Shizuku 的「无线调试」自动配对与连接本机，再通过 OkHttp 流式调用视觉语言模型理解屏幕并自动操作手机。

> ⚠️ 本项目仅供研究和学习使用，严禁用于非法获取信息、干扰系统或任何违法活动。自动化操作可能产生真实后果（发消息、下单等），请在了解风险后使用。

## 工作原理

```
自然语言任务 ──► Compose 界面 (MainActivity)
                    │  启动前台服务
                    ▼
           AgentForegroundService ──► PhoneAgent（截屏 → 模型推理 → 解析动作 → 执行）
                                         │                         │
                                         │ OkHttp SSE 流式接口       │ adb 命令
                                         ▼                         ▼
                                  AutoGLM 模型服务          内置 libadb.so ──(无线调试)──► 本机
```

1. 每一步通过内置 ADB 截取当前屏幕，连同任务描述发送给视觉语言模型（OpenAI 兼容 API）。
2. 模型以流式方式返回思考过程和动作指令（如 `Launch` / `Tap` / `Double Tap` / `Long Press` / `Swipe` / `Type` / `Back` / `Home` / `Wait` / `Take_over` / `finish` 等）。
3. 通过 ADB 执行动作，循环直到模型输出 `finish`、达到最大步数（默认 100）或用户点击停止。

## 功能特性

- 📱 **纯 Kotlin 原生实现**：零 Python / Chaquopy 依赖，APK 体积小、启动快，Release 已开启 R8 代码与资源压缩
- 🔗 **仿 Shizuku 无线配对体验**：点击“无线配对”自动跳转开发者选项，通过 mDNS（`NsdManager`）自动发现配对端口并在通知栏直接输入 6 位配对码，配对成功后自动连接无线调试
- ⚡ **一键自动连接**：已配对设备重启后无需再次配对，点击“自动连接”即可自动发现并连接当前无线调试端口
- 🛡️ **前台服务保活**：AI 任务（`AgentForegroundService`）与 mDNS 端口发现（`AdbPairingService`）均运行在前台服务中，切到其他 App 不易被系统冻结，并支持在通知栏随时停止任务
- 🤖 **OpenAI 兼容接口**：支持智谱 BigModel 云端 `autoglm-phone` 或自部署 vLLM / SGLang 等视觉语言模型，实时流式输出思考过程与性能耗时

## 环境要求

| 项目 | 要求 |
| --- | --- |
| 手机系统 | Android 10+（`minSdk 29`），推荐使用 Android 11+（系统原生支持无线调试配对码） |
| CPU 架构 | `arm64-v8a` |
| 网络 | 手机需连接 WiFi（系统无线调试要求），并能访问模型 API |
| 输入法 | 需要输入文字时，建议安装并启用 [ADB Keyboard](https://github.com/senzhk/ADBKeyBoard/releases) |

## 使用方法

### 1. 准备手机

1. 开启开发者模式：`设置 → 关于手机 → 版本号` 连续点击约 10 次。
2. 首次打开 App 时，按提示授予 **所有文件访问权限**（内置 `libadb.so` 启动 daemon 时需向 `/sdcard` 写入日志）。
3. 如需文字输入，安装并启用 ADB Keyboard。

### 2. 无线配对与连接

1. 点击 App 中的 **「无线配对」**（Android 13+ 会先请求通知权限），App 会启动后台 mDNS 监听并自动跳转到「开发者选项」。
2. 在开发者选项中开启并进入 **「无线调试」**，点击 **「使用配对码配对设备」**。
3. 此时通知栏会自动弹出 **「已找到配对服务」** 通知，点击 **「输入配对码」** 直接输入屏幕上的 6 位数字。
4. 配对成功后，App 会自动发现无线调试端口并完成连接。
5. 下次重启 App 后无需重新配对，点击 **「自动连接」** 即可一键重连。

### 3. 配置模型并运行

在「2. AI 代理参数配置」中填写：

| 字段 | 说明 | 默认值 |
| --- | --- | --- |
| API Base URL | OpenAI 兼容接口地址 | `https://open.bigmodel.cn/api/paas/v4` |
| 模型名称 | 服务端模型名 | `autoglm-phone` |
| API Key | 你自己的密钥（掩码显示，本地保存） | 空 |

填写任务指令（例如：`打开美团搜索附近的火锅店`），点击 **「开始执行任务」**，下方日志区会实时流式显示思考过程与执行动作；随时可在界面或通知栏点击 **「停止」** 中断任务。

**使用自部署模型**：模型下载地址见 [AutoGLM-Phone-9B](https://huggingface.co/zai-org/AutoGLM-Phone-9B) / [Multilingual 版](https://huggingface.co/zai-org/AutoGLM-Phone-9B-Multilingual)，部署后将 Base URL 改为 `http://<服务器IP>:<端口>/v1` 即可。

## 构建与 CI/CD

### 本地构建环境

- Android Studio / JDK 21（`compileOptions` 为 Java 17）
- AGP `9.5.0`、Gradle `9.9.3`、Kotlin `2.4.21`、`compileSdk 37`
- 核心依赖：Jetpack Compose BOM `2026.05.01`、OkHttp `5.5.1`

```bash
./gradlew assembleRelease
# 或
./gradlew assembleDebug
```

### GitHub Actions 自动构建

项目已配置 `.github/workflows/build.yml`：
- 推送到 `main` 分支、提交 PR 或手动触发时自动构建，**先编译并上传 Release，再编译并上传 Debug**。
- 推送 `tag` 时自动创建 GitHub Release。
- 可在仓库 `Settings → Secrets` 中配置 `SIGNING_KEY`（`.jks` 的 Base64）、`KEY_STORE_PASSWORD`、`ALIAS`、`KEY_PASSWORD` 开启自动 V2 签名。

## 项目结构

```
AutoGlm/
├── .github/workflows/build.yml        # GitHub Actions 自动构建与发布
├── app/
│   ├── build.gradle.kts               # Android / Compose / OkHttp / R8 配置
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/example/python/
│       │   ├── MainActivity.kt        # Compose 界面
│       │   ├── Adb.kt                 # 封装 libadb.so（带超时保护与环境变量）
│       │   ├── adb/
│       │   │   ├── AdbMdns.kt         # NsdManager mDNS 无线端口发现
│       │   │   └── AdbPairingService.kt # 仿 Shizuku 通知栏配对与自动连接前台服务
│       │   ├── agent/
│       │   │   ├── PhoneAgent.kt      # Agent 主循环
│       │   │   ├── AgentForegroundService.kt # AI 任务前台保活服务
│       │   │   ├── ModelClient.kt     # OkHttp SSE 流式客户端与响应解析
│       │   │   ├── ActionHandler.kt   # 动作指令解析与执行
│       │   │   ├── AdbDevice.kt       # 截屏、输入、点击、滑动、应用启动
│       │   │   ├── Prompts.kt         # 系统提示词
│       │   │   └── AppPackages.kt     # 应用名称与包名映射
│       │   └── ui/theme/
│       └── jniLibs/arm64-v8a/libadb.so # 内置 ADB 二进制
└── gradle/libs.versions.toml          # 依赖版本管理
```

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 调用视觉语言模型 API |
| `WAKE_LOCK` | 任务运行期间防止 CPU 休眠 |
| `POST_NOTIFICATIONS` | 无线配对通知栏输入配对码及任务进度通知 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` | 运行无线配对服务与 AI 任务前台服务 |
| `MANAGE_EXTERNAL_STORAGE` | 内置 `libadb.so` 启动 daemon 时需向 `/sdcard` 写入日志 |

## 常见问题

- **ADB 报错 `cannot open /sdcard/adb.*.log: Operation not permitted`**：请授予 App「所有文件访问权限」后重启应用。
- **点击“使用配对码配对设备”后没弹出通知**：确认已授予通知权限，且手机已连接 WiFi。
- **文字无法输入**：检查 [ADB Keyboard](https://github.com/senzhk/ADBKeyBoard) 是否已安装并启用。
- **国产 ROM 切换应用后仍被杀后台**：除前台服务外，建议在系统设置的「应用管理 → AutoGLM → 省电策略」中手动设为「无限制」。
- **敏感页面（支付、密码等）截图为黑屏**：属 Android 系统安全限制，模型会请求人工接管。

## 致谢

基于 [Open-AutoGLM](https://github.com/zai-org/Open-AutoGLM)、[Shizuku](https://github.com/RikkaApps/Shizuku) 无线配对思路、[ADB Keyboard](https://github.com/senzhk/ADBKeyBoard)。
