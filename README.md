# 自动连点器（AutoClicker）

> 一款中文界面的 Android 自动连点工具：支持「无障碍 / Root / ADB」三种执行引擎，
> 可编辑屏幕点位并循环执行点击序列，带悬浮控制面板与前台服务，默认免 Root。

| 项目 | 值 |
| --- | --- |
| 应用名 | 自动连点器 |
| 包名 / namespace | `com.autoclick.app` |
| 版本 | 1.4.0（versionCode 8） |
| 最低系统 | Android 8.0（API 26） |
| 目标系统 | Android 16（API 36，targetSdk 36） |
| 技术栈 | Java 17 + AndroidX + Material 3，无 Kotlin |
| 构建 | Gradle Wrapper 9.1.0 + AGP 9.0.1 |
| 默认权限 | 悬浮窗 + 通知（无障碍 / Root / ADB 由用户自选） |

---

## 1. 项目简介

「自动连点器」是一套**本机运行、不访问互联网、不上传数据**的 Android 自动化点击工具。用户在透明全屏的点位编辑器里点选屏幕坐标，形成一条可循环执行的点击序列；App 通过三种可选引擎之一把点击注入到目标应用：

- **无障碍模式（默认，推荐）**：借助 `AccessibilityService.dispatchGesture()` 注入手势，**无需 Root**，Android 8.0+ 可用；
- **Root 模式**：设备已 Root 并授权 `su` 时，通过常驻 su shell 发送 `input tap/swipe` 命令；
- **ADB 模式**：在电脑上执行一次 `adb tcpip 5555` 后，App 导入电脑端的 `adbkey` 私钥，直连手机本机 `127.0.0.1:5555` 的 adbd，用 ADB 协议发送 `input` 命令。

三种引擎的点击次数、暂停/继续、停止逻辑完全一致，只是「把点击注入系统」的方式不同。

## 2. 功能特性

| 特性 | 说明 |
| --- | --- |
| 三引擎可切换 | 无障碍 / Root / ADB，主界面一键切换，方案中记录当前引擎 |
| 多点位序列循环 | 按列表顺序循环执行所有「已启用」点位，支持进入/退出循环 |
| 点位集合（v1.1.0） | 勾选若干点位打包成集合并命名；下次直接点集合即可运行；可重命名/删除，集合与方案互不影响 |
| 每点独立参数 | 每个点位可单独设置「按住时长」与「动作后延迟」，叠加在全局间隔之上 |
| 全局参数 | 点击间隔、按压时长、坐标随机偏移、循环次数（0 = 无限） |
| 随机偏移 | 每次点击坐标在 ±N px 内随机，规避机械式固定坐标 |
| 倒计时启动 | 点「开始连点」后约 1.5 秒倒计时，便于切换到目标应用 |
| 前台服务 + 常驻通知 | 降低被系统回收概率；通知栏提供「暂停/继续」「停止」按钮 |
| 悬浮窗控制面板 | 可拖动、位置记忆，含播放/暂停/停止/设置/关闭，实时显示状态与点击次数 |
| 全屏点位编辑器 | 轻点落点、拖动移动、双击删除，透明覆盖层直接取屏幕绝对坐标 |
| 震动 / 常亮 | 可选每次点击震动反馈、运行期间保持屏幕常亮 |
| 本地持久化 | 方案与悬浮窗位置保存在 SharedPreferences，启动即恢复 |
| 中文本地化 | 深色主题、全中文文案 |

## 3. 三种执行引擎对比

| 对比项 | 无障碍模式（默认） | Root 模式 | ADB 模式 |
| --- | --- | --- | --- |
| 是否需要 Root | 否 | **是**（须授权 su） | 否 |
| 是否需要电脑 | 否 | 否 | **需要一次**（执行 `adb tcpip` 并导出 adbkey） |
| 注入原理 | `dispatchGesture()` 手势 | su 常驻 shell 执行 `input tap/swipe` | App 内 ADB 协议连本机 adbd，执行 `input` 命令 |
| 前置准备 | 系统设置里开启无障碍服务 | Root 授权 + su | USB 调试 → `adb tcpip 5555` → 导入 adbkey → 连接 |
| 兼容性 | 最好，绝大多数设备可用 | 取决于 Root 方案与系统策略 | 取决于 ROM 对 adbd 的限制 |
| 典型延迟 | 低 | 中（进程/命令开销） | 中低（常驻 shell 时接近 input 命令速度） |
| 被目标应用检测/拦截 | 部分应用会禁用无障碍 | 部分游戏/银行类应用会检测 su | 较低，但受 SELinux 限制 |
| 适用场景 | 日常自动化、免 Root 首选 | 已 Root 设备、无障碍被禁用时 | 无障碍受限、又不想 Root 时 |

> 三种模式执行的是同一份点位方案；切换引擎不需要重新落点。

## 4. 目录结构

```text
E:\AutoClicker
├─ app/
│  ├─ build.gradle.kts              # 模块配置：minSdk 26 / targetSdk 36 / 签名 / 依赖
│  └─ src/
│     ├─ main/
│     │  ├─ AndroidManifest.xml      # 权限、Activity、前台服务、无障碍服务声明
│     │  ├─ java/com/autoclick/app/
│     │  │  ├─ MainActivity.java            # 主界面：状态、引擎、参数、点位列表、开始/停止
│     │  │  ├─ PointEditorActivity.java     # 透明全屏点位编辑页
│     │  │  ├─ model/
│     │  │  │  ├─ Profile.java              # 方案：引擎、全局参数、点位列表
│     │  │  │  ├─ ClickAction.java          # 单个点位：坐标、时长、延迟、启用状态
│     │  │  │  └─ Store.java                # SharedPreferences 持久化
│     │  │  ├─ engine/
│     │  │  │  ├─ ClickEngine.java          # 引擎接口（id/label/isAvailable/dispatch/release）
│     │  │  │  ├─ EngineManager.java        # 引擎注册表与 Root 异步检测
│     │  │  │  ├─ AccessibilityEngine.java  # 无障碍引擎
│     │  │  │  ├─ RootEngine.java           # Root 引擎（常驻 su shell）
│     │  │  │  └─ adb/
│     │  │  │     ├─ AdbEngine.java         # ADB 引擎（连接、导入 key、发命令）
│     │  │  │     ├─ AdbConnection.java     # ADB 主机协议：CNXN/AUTH/OPEN/OKAY/WRTE/CLSE
│     │  │  │     ├─ AdbPacket.java         # 24 字节包头编解码
│     │  │  │     ├─ AdbStream.java         # 单条流的状态管理
│     │  │  │     └─ AdbKeyParser.java      # adbkey PEM 解析、公钥指纹、adb 公钥编码
│     │  │  ├─ service/
│     │  │  │  ├─ ClickerService.java       # 前台服务：调度循环、通知控制
│     │  │  │  ├─ ClickerRuntime.java       # 单例运行状态，供 UI / 悬浮窗 / 通知共享
│     │  │  │  └─ AutoClickAccessibilityService.java  # 无障碍服务本体
│     │  │  ├─ ui/
│     │  │  │  ├─ FloatingPanel.java        # 悬浮窗控制面板
│     │  │  │  ├─ ActionAdapter.java        # 点位列表适配器
│     │  │  │  └─ PointEditorView.java      # 点位绘制与触摸交互
│     │  │  └─ util/
│     │  │     ├─ Randomizer.java           # 随机偏移 / 抖动
│     │  │     └─ Utils.java                # Toast、dp、读文件、时长格式化
│     │  └─ res/                            # layout / drawable / values / xml / mipmap
│     └─ test/java/com/autoclick/app/       # 单元测试：模型、随机数、ADB 协议与握手
├─ docs/                            # SPEC.md、使用说明.md、ADB配置指南.md、协议/调研/UI 报告
├─ tools/                           # 三个 PC 辅助 PowerShell 脚本
├─ keystore/autoclicker.jks         # 测试用 release 签名（勿用于正式发布）
├─ dist/                            # APK 产物与导出的 adbkey.pem
├─ build.gradle.kts / settings.gradle.kts / gradle.properties / local.properties
└─ gradlew / gradlew.bat
```

## 5. 构建

### 5.1 环境要求

| 依赖 | 要求 |
| --- | --- |
| 操作系统 | Windows 10 / 11（x64） |
| JDK | JDK 17（构建脚本默认使用 `C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot`） |
| Android SDK | Platform `android-36`、Build-Tools `36.0.0` |
| SDK 路径 | 已写入 `local.properties` 的 `sdk.dir` |
| Gradle | 使用项目自带 Wrapper（9.1.0），无需单独安装 |

### 5.2 Release 构建命令

在 Git Bash / MSYS2 中：

```bash
cd /e/AutoClicker
export JAVA_HOME="C:/Program Files/Eclipse Adoptium/jdk-17.0.21.9-hotspot"
cmd //c "gradlew.bat :app:assembleRelease --console=plain"
```

在 Windows PowerShell 中：

```powershell
cd E:\AutoClicker
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot"
.\gradlew.bat :app:assembleRelease --console=plain
```

也可以直接使用封装脚本（自动设置 JAVA_HOME 并把产物复制到 `dist\`）：

```powershell
powershell -ExecutionPolicy Bypass -File tools\build-apk.ps1
```

### 5.3 构建产物

| 构建类型 | 输出路径 | 说明 |
| --- | --- | --- |
| Debug | `app/build/outputs/apk/debug/app-debug.apk` | 包名带 `.debug` 后缀，可与 Release 共存 |
| Release | `app/build/outputs/apk/release/app-release.apk` | 已用测试 keystore 签名，可直接安装 |
| 复制产物 | `dist/自动连点器-v1.2.0.apk` | `tools/build-apk.ps1` 自动复制（dist/ 与 APK 不入库） |

> **签名说明**：签名信息**不写入仓库**。在项目根目录新建 `keystore.properties`（已被 .gitignore 忽略），内容形如：
>
> ```properties
> KEYSTORE_PATH=keystore/autoclicker.jks
> KEYSTORE_STORE_PASSWORD=你的口令
> KEYSTORE_KEY_ALIAS=autoclicker
> KEYSTORE_KEY_PASSWORD=你的口令
> ```
>
> 也可以改用环境变量 `KEYSTORE_PATH` / `KEYSTORE_STORE_PASSWORD` / `KEYSTORE_KEY_ALIAS` / `KEYSTORE_KEY_PASSWORD`（CI 推荐）。未配置签名时 Release 仍可构建，产出**未签名** APK；`keystore/` 与 `*.jks` 均已忽略，不会入库。

### 5.4 单元测试（开发者）

```powershell
.\gradlew.bat :app:testDebugUnitTest --console=plain
```

覆盖内容：`Profile` / `ClickAction` 的 JSON 与边界值、`Randomizer` 随机范围、ADB 包头编解码、adbkey 解析与验签、本地假 adbd 的完整握手流程。

## 6. 安装

### 6.1 通过 adb 安装（推荐）

```bash
adb install -r "E:\AutoClicker\dist\自动连点器-v1.0.1.apk"
```

Debug 包：

```bash
adb install -r "E:\AutoClicker\dist\自动连点器-v1.0.1-debug.apk"
```

### 6.2 直接安装

把 APK 复制到手机（数据线 / 微信文件传输助手 / 网盘），用文件管理器点开安装；系统提示时允许「安装未知应用」。

### 6.3 应用权限

| 权限（Manifest） | 用途 | 何时申请 |
| --- | --- | --- |
| `SYSTEM_ALERT_WINDOW` | 显示悬浮控制面板 | 首次点「悬浮窗」时跳转系统设置授权 |
| `POST_NOTIFICATIONS` | 前台服务常驻通知 | Android 13+ 首次点「开始连点」时申请 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | 连点期间保活（specialUse） | 运行时由系统校验 |
| `VIBRATE` | 点击震动反馈（可关闭） | 无运行时弹窗 |
| `WAKE_LOCK` | 「保持屏幕常亮」 | 勾选后运行期间持有 |
| `INTERNET` / `ACCESS_NETWORK_STATE` | 仅 ADB 模式使用 TCP 连接（本机回环 / 局域网） | 无运行时弹窗 |

> 无障碍服务与 Root 不属于普通权限：前者需在系统「无障碍」设置中手动开启，后者由设备 Root 管理器授权。

## 7. PC 辅助脚本（tools/）

三个脚本均为 PowerShell 5.1+ 可运行，文件为 UTF-8（含 BOM），脚本内已执行 `chcp 65001`，中文输出不会乱码。

| 脚本 | 作用 | 依赖 |
| --- | --- | --- |
| `tools/adb-tcpip.ps1` | 检查已连接的 adb 设备，执行 `adb tcpip 5555`，并打印手机 IP 与下一步提示 | 电脑已安装 adb（platform-tools） |
| `tools/export-adbkey.ps1` | 把 `%USERPROFILE%\.android\adbkey` 复制到 `dist\adbkey.pem`，并打印 App 内导入步骤 | 电脑已有 adbkey（连过一次 adb 即会生成） |
| `tools/build-apk.ps1` | 调用 Gradle 构建 Release APK，并把产物复制为 `dist/自动连点器-v1.0.1.apk` | JDK 17、Android SDK 36 |

运行方式：

```powershell
powershell -ExecutionPolicy Bypass -File tools\adb-tcpip.ps1
powershell -ExecutionPolicy Bypass -File tools\export-adbkey.ps1
powershell -ExecutionPolicy Bypass -File tools\build-apk.ps1
```

ADB 模式的完整配置步骤见 [docs/ADB配置指南.md](docs/ADB配置指南.md)。

## 8. 快速开始

### 8.1 普通用户

1. 安装并打开「自动连点器」；
2. 在「权限与引擎状态」确认引擎可用（默认无障碍，按引导开启服务）；
3. 点「＋ 添加点位」，在全屏编辑器里点选要点击的位置，「完成」保存；
4. 调整点击间隔、按压时长、循环次数等参数；
5. 点「开始连点」，约 1.5 秒倒计时内切换到目标应用；
6. 用悬浮窗或通知栏的「暂停 / 继续 / 停止」控制运行。

### 8.2 使用 ADB 模式

1. 手机开启开发者选项与 USB 调试，用数据线连接电脑；
2. 运行 `tools\adb-tcpip.ps1`（或手动 `adb tcpip 5555`）；
3. 运行 `tools\export-adbkey.ps1`，把 `dist\adbkey.pem` 传到手机；
4. App 内点「ADB 调试」→「导入 adbkey」→「连接」（主机 `127.0.0.1`、端口 `5555`）；
5. 状态变为「已连接」后，引擎选择 ADB 即可开始。

详细说明：[docs/ADB配置指南.md](docs/ADB配置指南.md)。

## 9. 文档索引

| 文档 | 内容 |
| --- | --- |
| [docs/使用说明.md](docs/使用说明.md) | 面向普通用户：首次使用流程、参数含义、悬浮窗、点位编辑、常见问题排查 |
| [docs/ADB配置指南.md](docs/ADB配置指南.md) | ADB 模式原理、配置步骤、adbkey 格式、错误码与安全提醒 |
| [docs/SPEC.md](docs/SPEC.md) | 项目规范与协作契约（类名、资源 ID、接口签名） |
| [docs/adb-protocol-notes.md](docs/adb-protocol-notes.md) | ADB 协议实现笔记 |
| [docs/ui-report.md](docs/ui-report.md) | UI 资源清单与 ID 对照 |
| [docs/research.md](docs/research.md) | 前期技术调研 |
| [docs/更新记录.md](docs/更新记录.md) | 版本更新与缺陷修复记录 |
| [docs/验收报告.md](docs/验收报告.md) | 构建 / 测试 / Lint / 审查修复 / 交付验收证据 |

## 10. 常见问题（FAQ）

| 问题 | 快速处理 |
| --- | --- |
| 无障碍显示「未开启」 | 系统设置 → 无障碍 → 已下载的服务 → 开启「自动连点器」；部分 ROM 需允许自启动 |
| 点击位置偏移 | 坐标是按竖屏绝对像素保存的；换设备/换分辨率/横屏后重新落点；可把随机偏移设为 0 排查 |
| 计数增加但目标应用没反应 | 目标应用可能禁止无障碍注入，改用 Root 或 ADB 模式 |
| 悬浮窗不显示 | 授予「显示在其他应用上层」权限；部分 ROM 还需「后台弹出界面」 |
| 悬浮窗拖不动 / 暂停后状态不同步 | **v1.0.2 已修复**：整个面板除按钮外都可按住拖动；播放键为双向暂停/继续；主界面按钮随之显示「暂停 / 继续连点」，并新增停止按钮 |
| 授予悬浮窗权限后 App 打不开 / 闪退 | **v1.0.1 已修复**（1.0.0 的悬浮窗控件类型转换缺陷）。请安装 `dist/自动连点器-v1.0.1.apk`；若旧版完全无法启动，先卸载再装。仍有异常时导出 `Android/data/com.autoclick.app/files/logs/crash-*.log` 反馈 |
| 连点跑一会儿就停 | 关闭电池优化 / 允许后台运行；保持通知权限开启 |
| Root 模式提示未获取 root | 确认 Magisk/su 已授权；个别机型 `input` 命令受 SELinux 限制 |
| ADB 提示未连接 / connection refused | 重新执行 `adb tcpip 5555`；手机重启后需重做，见 ADB 指南 |
| ADB 提示 adbkey 未被授权 | 先在电脑端用同一把 adbkey 授权，再导入 App，见 ADB 指南 |

完整排查表见 [docs/使用说明.md 常见问题排查](docs/使用说明.md#10-常见问题排查)。

## 11. 已知限制

- **ADB 授权弹窗**：首次使用未授权的 adbkey 时，手机可能弹出「是否允许 USB 调试」；App 无法自动点确认。解决办法：先在电脑端 `adb` 用同一把 adbkey 完成授权，再在 App 里导入并使用同一把 key。
- **无线调试（adb pair）不支持**：Android 11+ 的「无线调试」使用 TLS 配对，本应用只支持经典 RSA 认证的 USB `adb tcpip 5555` 模式。
- **手机重启后 ADB 失效**：`adb tcpip` 配置不跨重启，需重新在电脑执行一次。
- **厂商 ROM 限制**：部分 ROM 会限制无障碍服务、悬浮窗或后台服务，需要单独加白名单。
- **高频点击**：建议点击间隔 ≥ 50 ms；间隔过小可能被目标应用丢弃，表现为「计数增加但无实际效果」。
- **无障碍版本要求**：`dispatchGesture` 需要 Android 8.0（API 26）及以上。
- **Root 模式 SELinux**：部分机型会限制 `input` 命令，导致点击失败。
- **坐标与分辨率绑定**：方案保存的是绝对像素坐标，跨设备/横竖屏切换后需重新落点。
- **单一方案**：当前版本只保存一套方案，不支持多方案命名切换。

## 12. 安全与合规

- 项目全程**本机执行**，不联网、不上传点位或截图；ADB 模式仅在本机回环（或用户填写的局域网地址）建立连接。
- `dist\adbkey.pem` 是**私钥**，等同于手机的 adb 调试权限。请勿上传、提交到 Git 或分享给他人；使用完可删除，并避免使用公共电脑导出。
- 本工具面向个人设备上的重复操作自动化（如签到、测试脚本、无障碍辅助）。请遵守目标应用的服务条款与当地法律法规，**不要用于刷单、外挂、抢购、骚扰等违规场景**；由此产生的一切后果由使用者自行承担。

## 13. 开发者附注

- 新增执行方式：实现 `com.autoclick.app.engine.ClickEngine` 接口（`id/label/isAvailable/statusText/dispatch/release`），在 `EngineManager` 注册，并在 `Profile.engineId` 中加入对应常量。
- 调度核心在 `ClickerService.tick()`：按列表顺序取「已启用」点位，等待 `全局间隔 + 点位延迟 ± 随机抖动`，失败连续 5 次自动停止。
- UI、前台服务、悬浮窗之间通过 `ClickerRuntime` 单例同步状态与点击计数。
- 方案 JSON 字段与默认值见 `Profile`（`intervalMs=100`、`tapDurationMs=60`、`randomOffsetPx=0`、`loopCount=0`、`startDelayMs=1500` 等）。

---

若文档与代码不一致，以 `app/src/main/java` 下的实际实现为准；也欢迎先读 [docs/SPEC.md](docs/SPEC.md) 了解项目契约。
