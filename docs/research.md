# 自动连点器（com.autoclick.app）技术调研报告

> 调研目的：为三引擎（无障碍 / Root / ADB）+ 前台服务 + 悬浮窗面板 + 点位编辑器的自动连点器提供可执行的技术依据。
> 调研范围：Android 官方文档（API 34/35/36）、AOSP ADB 协议文档、社区实测（Stack Overflow / Stack Exchange / 厂商 FAQ）、同类产品功能与开源实现。
> 调研日期：2026-12。目标工程参数：minSdk 26、targetSdk 36、Java、包名 com.autoclick.app。
> 所有结论按"可信度"标注：**官方** = 官方文档明确；**实测** = 社区/厂商实测数据；**推断** = 由机制推导，需真机验证。

## 0. 结论速览（TL;DR）

1. **注入吞吐与稳定性**：无障碍 `dispatchGesture` 是最通用、延迟最低的免 Root 方案（数十毫秒级，社区实测 100ms 间隔约每秒 10 次稳定），但强依赖用户手动开启服务且易被系统/ROM 关闭；Root 的 `su -c input` 每次都要新起进程（数百毫秒），只有常驻 su shell 或直接写 `/dev/input` 才能压到毫秒级；ADB 回环受 `input` 进程启动成本限制，实际约 100–700ms/次，**不适合高频率连点，只适合"低频、精确、可远程"的场景**。
2. **targetSdk 36 的硬性要求**：前台服务必须声明 `foregroundServiceType`（本应用应使用 `specialUse` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 说明），并声明 `FOREGROUND_SERVICE` 与 `FOREGROUND_SERVICE_SPECIAL_USE` 权限；Android 13+ 必声明并在运行时申请 `POST_NOTIFICATIONS`。
3. **Android 15 起两个高危变更**：① `dataSync` 类前台服务 24 小时内累计 6 小时会被系统超时终止（本应用不要用 dataSync）；② 持有 `SYSTEM_ALERT_WINDOW` 的后台启动前台服务豁免被收窄为"必须已有可见悬浮窗"。正确顺序是**先显示悬浮窗、再启动前台服务**。
4. **ADB 引擎在技术上完全可行**：设备执行 `adb tcpip 5555` 后 adbd 在 5555/所有网卡监听，应用连 `127.0.0.1:5555` 实现本机回环；协议为 24 字节小端报文 + magic 异或 + CRC32，AUTH 用 RSA-SHA1 签名 token；导入电脑端 `~/.android/adbkey`（PEM PKCS#8）即可复用设备已授权的密钥，不会触发确认弹窗。但这是**高权限后门**：密钥泄露等于设备 shell。
5. **最常见的失败不是技术而是权限状态**：无障碍服务被系统/ROM 回收、侧载应用"受限设置"未放开、小米"USB 调试（安全设置）"未开导致 INJECT_EVENTS 报错、悬浮窗被判为"遮挡"导致目标应用不接收点击——这些应在 UI 上做成可自查的状态项，而不是让用户猜。

## 1. 三种点击注入方案对比

### 1.1 AccessibilityService.dispatchGesture（免 Root 首选）

- **原理**：无障碍服务把构造好的 `GestureDescription`（一条或多条 `StrokeDescription`：Path + 起始时刻 + 持续时长）交给系统输入分发器注入触摸事件，效果等同真实手指。服务需在 manifest 中声明 `BIND_ACCESSIBILITY_SERVICE` 权限，并在无障碍配置 XML 中开启手势能力（`canPerformGestures`），否则 `dispatchGesture` 只会返回失败或静默无效。参考：[AccessibilityService 参考文档](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)、[无障碍服务开发指南](https://developer.android.com/guide/topics/ui/accessibility/service)。
- **硬性数量上限（官方/AOSP）**：单个手势最多 **10 条笔画**（`getMaxStrokeCount()`），总时长上限 **60000ms**（`getMaxGestureDuration()`）；超限时 `addStroke` 直接抛 `IllegalStateException`。因此"多点同帧齐点"最多 10 点，长按超过 60 秒必须拆成多段。参考：[GestureDescription 参考文档](https://developer.android.com/reference/android/accessibilityservice/GestureDescription)。
- **延迟量级（推断 + 实测交叉）**：单次 `dispatchGesture` 是"入队"语义，系统在下一个输入分发周期执行，通常 1–3 帧（约 16–50ms）后生效；返回 true 只代表已下发，真正结果要看 `GestureResultCallback` 的 `onCompleted` / `onCancelled`。国产连点器官方 FAQ 的实测口径是"100ms 间隔约每秒 10 次稳定，极限 10ms 间隔也很难被应用响应"，与工程经验一致：**瓶颈在目标应用的触摸响应，而不在注入本身**。参考：[自动点击器官方 FAQ（参数说明章节）](https://www.zddjq.com/category/faq)。
- **duration 取值**：单击 `duration=1` 在部分控件/应用中会被判为"闪烁"而不触发点击；实践值 30–80ms 最稳（Profile 默认 60ms 合理）。滑动时 duration 决定速度，需按目标应用的可识别阈值调；长按需 ≥ 500ms 才被识别为 long press。
- **失败模式**：
  - 服务被系统关闭/被 ROM 回收后 `isReady()` 变 false，但 UI 未刷新 → 表现为"点了没反应"；
  - 上一个手势未结束就下发新的 → 新的被取消（`onCancelled`），表现为"偶尔漏点"，因此**必须串行调度**；
  - 系统权限弹窗、锁屏、通话等场景分发被拦截；
  - 部分 ROM（MIUI/ColorOS/部分华为）对无障碍注入有额外限制或延迟；部分游戏/银行类应用检测无障碍服务并主动忽略注入事件；
  - 坐标为**屏幕绝对像素**，异形屏、导航栏、横竖屏切换会导致偏移。

### 1.2 Root（su + input / sendevent）

- **原理**：应用通过 `su` 获得 root UID 后执行 `input tap x y` / `input swipe ...`，此时 `input` 进程以 root 身份运行，拥有注入权限。**没有 root 时应用直接 `Runtime.exec("input tap ...")` 一定失败**：子进程继承应用 UID，注入时会抛 `SecurityException: Injecting to another application requires INJECT_EVENTS permission`。参考：[Stack Overflow: INJECT_EVENTS 异常](https://stackoverflow.com/questions/44435706/java-lang-securityexception-injecting-to-another-application-requires-inject-events)、[AOSP 注入权限报错源码](https://android.googlesource.com/platform/frameworks/base/+/c38cf4c7dbe7d96255d42dabf8ca801830813f5e)。
- **延迟量级（实测）**：每次 `input` 都要 fork 一个 `app_process`（ART 冷启动）→ 单次 **150–400ms** 量级；如果每个动作都 `su -c`，还要叠加 `su` 自身启动，实际常见 300–600ms/次。要真正低延迟有两条路：① 保持一个常驻 `su` shell，不断写入 `input` 命令（仍受进程启动成本限制）；② 直接 `sendevent` 写 `/dev/input/eventX`，可达毫秒级，但需逐机型适配事件协议，且 Android 12 起 shell/无特权进程写 input 设备已被 SELinux 明确禁止（root 需相应策略许可）。参考：[sendevent 被 SELinux 禁用的讨论](https://android.stackexchange.com/questions/236037/faster-alternative-to-input)。
- **失败模式**：未安装 Magisk/KernelSU、Magisk 未给本应用授予 root、`su` 授权弹窗出现时 UI 不在前台、命令被 ROM 的自研 root 管理器拦截、坐标与时序误差、`sendevent` 协议随机型变化（换机即失效）、root 检测导致目标应用拒绝对注入响应。

### 1.3 ADB（adb shell input tap，无线 / 本机回环）

- **原理**：应用在设备内通过 TCP 连到本机 adbd（默认 `127.0.0.1:5555`），用 ADB 主机协议打开 `shell` 流并写 `input tap x y`。命令以 **shell UID（2000）** 执行，shell 拥有注入权限，因此不需要 root。这也是本 SPEC 中 AdbEngine 的设计。
- **延迟量级（实测）**：社区实测"每条 `adb shell input tap` 约 0.7 秒"，纯循环甚至接近 1 秒/次；把 `adb shell` 保持常开、在 shell 内循环执行 `input` 能明显提升，但**每个 `input` 仍是一次新进程启动**（约 100–200ms）；用常驻仪器化连接（如 UiAutomator 服务）可到 0.18 秒级。结论：**ADB 引擎的合理目标是最小约 100–200ms/次、默认按 200–300ms 间隔设计**，低于 100ms 请引导用户改用无障碍引擎。参考：[Faster alternative to input?（0.7s/次）](https://android.stackexchange.com/questions/236037/faster-alternative-to-input)、[input 循环为何慢（保持 shell 常开）](https://stackoverflow.com/questions/78709452/android-adb-how-to-send-input-tap-continuous-with-delay-0s)。
- **失败模式**：未开 USB 调试；未执行 `adb tcpip 5555`（adbd 不监听 TCP）；密钥未在设备授权列表（会弹"允许 USB 调试"确认框，**而应用无法点击这个系统弹窗**）；小米/部分 ROM 未开"USB 调试（安全设置）"→ 连接成功但注入报 INJECT_EVENTS；设备重启后 TCP 调试恢复为仅 USB；Wi-Fi/省电模式导致回环连接被断；同时只允许一个 adb 客户端占用某些流。

### 1.4 对比表

| 维度 | 无障碍 dispatchGesture | Root（su + input） | ADB（回环 input） |
| --- | --- | --- | --- |
| 是否需要额外条件 | 用户手动开启无障碍服务 | 已 root 且授权 | 开 USB 调试 + `adb tcpip 5555` + 密钥授权 |
| 单次触发延迟 | 数十毫秒（1–3 帧） | 150–400ms（常驻 shell 可更低） | 100–700ms（常驻 shell 约 100–300ms） |
| 稳定高频能力 | 好（10–100 次/秒，受目标应用限制） | 差（进程启动成本） | 差 |
| 滑动/长按表达力 | 完整（Path、多指、时长） | 依赖 `input swipe`，表达力一般 | 同左 |
| 典型失败原因 | 服务被关闭、手势被取消、ROM 限制 | 无 su、授权弹窗、SELinux | 未授权密钥、端口未开、ROM 安全设置 |
| 安全影响面 | 低（系统内注入） | 高（root 进程） | 高（等价设备 shell） |
| 本项目建议定位 | **默认引擎** | 进阶/极低延迟需求 | 远程/自动化调试场景 |

## 2. Android 14/15/16（API 34/35/36）最新平台要求

### 2.1 前台服务（本项目 ClickerService 必须满足）

- **API 34 起强制声明类型**：targetSdk ≥ 34 的应用调用 `startForeground()` 时，`<service>` 必须带 `android:foregroundServiceType`，否则抛 `MissingForegroundServiceTypeException`；同时必须声明类型对应的权限（均为 normal 权限、安装即授予）。参考：[Foreground service types are required](https://developer.android.com/about/versions/14/changes/fgs-types-required)。
- **本应用应使用 `specialUse`**：自动连点不属于 camera/location/mediaPlayback/dataSync 等任何既定类型，属于"其他合法用途"。要求：manifest 声明 `android.permission.FOREGROUND_SERVICE`、`android.permission.FOREGROUND_SERVICE_SPECIAL_USE`，service 上写 `android:foregroundServiceType="specialUse"`，并在 `<service>` 内加 `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="..."/>`，value 用一句中文/英文说明用途（上架 Google Play 时审核会看这行）。参考：[Foreground service types 官方文档](https://developer.android.com/develop/background-work/services/fgs/service-types)。
- **`startForeground()` 的 type 参数**：例如 `ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE`，必须与 manifest 中声明的一致（API 29 以下用 `ServiceCompat.startForeground` 兼容）。多类型时需同时满足所有类型的运行时前置条件。
- **API 35（Android 15）新增限制**：
  - `dataSync` 前台服务 24 小时内累计运行满 6 小时，系统回调 `Service.onTimeout()`，不主动 `stopSelf()` 会抛异常 → **本项目绝不要用 dataSync 类型**；同理 `mediaProcessing` 也有 6 小时预算。
  - 从 `BOOT_COMPLETED` 广播不能启动 camera/dataSync/mediaPlayback/mediaProjection/microphone/phoneCall 等类型的前台服务（specialUse 不在禁止名单，但开机自启仍需谨慎）。
  - **`SYSTEM_ALERT_WINDOW` 的后台启动豁免收窄**：targetSdk 35 的应用必须"已持有悬浮窗权限**且**已有一个可见的 `TYPE_APPLICATION_OVERLAY` 窗口"才能从后台启动前台服务，否则抛 `ForegroundServiceStartNotAllowedException`。参考：[Behavior changes: Android 15](https://developer.android.com/about/versions/15/behavior-changes-15)、[Android 15 前台服务类型变更](https://developer.android.com/about/versions/15/changes/foreground-service-types)。
  - targetSdk 35 起强制 edge-to-edge，Activity 布局必须处理 insets，否则底部按钮会被导航栏遮住（与 SPEC 的 bottom_bar 相关）。
- **API 36（Android 16）相关变化**：应用与前台服务并行运行的 JobScheduler/WorkManager 任务受 job 运行时配额约束（不要用 job 做点击节拍）；16KB 内存页对齐、edge-to-edge 强制、predictive back 迁移。**没有新增前台服务类型要求**，specialUse 继续有效。参考：[Behavior changes: Apps targeting Android 16](https://developer.android.com/about/versions/16/behavior-changes-16)、[Behavior changes: all apps](https://developer.android.com/about/versions/16/behavior-changes-all)。
- **通知（POST_NOTIFICATIONS）**：Android 13+ 需要声明并在运行时申请 `POST_NOTIFICATIONS`。用户拒绝时，前台服务**仍可运行**，但通知不出现在下拉栏、改在"任务管理器/正在运行的应用"里提示。因此：① 拒绝通知权限不能让连点失效；② 首次启动就要引导授予，否则用户容易误以为后台不工作。参考：[通知运行时权限](https://developer.android.com/develop/ui/views/notifications/notification-permission)。

### 2.2 悬浮窗（SYSTEM_ALERT_WINDOW）

- 必须先在 manifest 声明 `SYSTEM_ALERT_WINDOW`，再用 `Settings.canDrawOverlays(context)` 检查，未授权时用 `ACTION_MANAGE_OVERLAY_PERMISSION` 跳转授权页（部分 ROM 的跳转页不同，需要 try/catch 兜底）。
- API 26+ 只能使用 `TYPE_APPLICATION_OVERLAY`，旧的 `TYPE_PHONE` 等会抛异常。窗口需带 `FLAG_NOT_FOCUSABLE`，否则会抢焦点导致目标应用收不到输入。
- **Android 12 起出现"遮挡"机制**：应用可声明 `HIDE_OVERLAY_WINDOWS` 并调用 `Window.setHideOverlayWindows(true)`，在敏感页面（支付、权限、登录）自动隐藏所有 `TYPE_APPLICATION_OVERLAY` 窗口；系统自身的权限弹窗也会这么做。**后果**：用户进入系统设置/权限页时悬浮面板会消失，必须在 UI 上说明，并在 `onWindowVisibilityChanged` 里同步内部状态（不要以为用户手动关了面板）。参考：[Android 12 新特性：隐藏应用悬浮窗](https://developer.android.com/about/versions/12/features#hide-application-overlay-windows)。
- **tapjacking / 不可信触摸**：系统会把"上层有他人悬浮窗时的触摸"标记为不可信（`FLAG_WINDOW_IS_OBSCURED`），目标应用可设置 `filterTouchesWhenObscured=true` 直接丢弃这些点击；部分 ROM 会提示"应用被其他应用遮挡"。**实践**：悬浮面板应做得小、可拖动、可贴边收起，并尽量避免覆盖在用户要点击的点位正上方；编辑点位时可临时把面板缩成一个圆点。参考：[Tapjacking 风险与缓解](https://developer.android.com/privacy-and-security/risks/tapjacking)。

### 2.3 无障碍服务的运行时限制

- 服务必须在用户手动在「设置 → 无障碍」中开启，**应用无法程序化开启**；开启后系统在服务被关闭、应用被强杀、部分 ROM 更新应用后会自动收回权限。列表项中的 `AccessibilityServiceInfo` 必须包含 `canPerformGestures` 才能注入手势。
- **Android 13+ 侧载应用的"受限设置"**：从第三方渠道（非 Play、非系统安装器）安装的应用，其无障碍/通知使用权开关默认被系统锁死，用户必须在「应用信息 → 右上角 ⋮ → 允许受限设置」中验证身份后才能开启；否则用户会卡在"开关是灰的"。参考：[Android 帮助：了解受限设置](https://support.google.com/android/answer/12623953)、[Esper 对 Android 13 侧载限制的分析](https://www.esper.io/blog/android-13-sideloading-restriction-harder-malware-abuse-accessibility-apis)。
- **官方态度**：`AccessibilityService` 文档开篇明确"应仅用于帮助残障用户使用设备与应用"，非辅助用途在 Google Play 有被拒审/下架风险；建议 README 明确说明本应用为本地工具、不采集屏幕内容、不上传数据。参考：[AccessibilityService 参考文档](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)。
- **保活现实**：Android 12+ 后台启动前台服务默认被禁止，只能由用户交互（点击按钮）触发；被系统回收后无法自启，需要用户重新点"开始"。因此 UI 必须显式展示"服务已连接/未连接"，而不是静默失败。

## 3. ADB 主机协议认证与本机回环

### 3.1 报文格式（官方）

每个报文 24 字节头，全部 32 位整数**小端**：command、arg0、arg1、data_length、data_crc32、magic；`magic = command ^ 0xFFFFFFFF`；data 为负载，CRC32 校验。命令字：`A_CNXN`(CONNECT)、`A_AUTH`、`A_OPEN`、`A_OKAY`、`A_WRTE`、`A_CLSE`、`A_STLS`。收到非法头/坏负载/未知命令必须断开连接。参考：[AOSP ADB 协议文档](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/docs/dev/protocol.md)。

### 3.2 握手流程（CNXN / AUTH）

1. 双方各发 `CNXN(version=0x01000000, maxdata=256*1024, "host::<features>")`；在收到对端 CNXN 之前不得发送其他报文。
2. 设备若需要认证，回 `AUTH(type=TOKEN(1), data=20 字节随机 token)`。
3. 主机用私钥对该 token 做 **SHA1 + PKCS#1 v1.5 签名**，回 `AUTH(type=SIGNATURE(2), data=签名)`。注意：实现上必须手工拼接 SHA-1 的 ASN.1 DigestInfo 前缀再做 RSA 私钥运算（`SHA1withRSA` 的等价实现），不能直接对原文加密。
4. 验签通过 → 设备发 `CNXN`，握手完成；失败 → 设备再发新的 `AUTH(TOKEN)` 重试其他密钥，全部失败后主机可发 `AUTH(type=RSAPUBLICKEY(3), data=公钥)` 触发手机上"是否允许 USB 调试"的系统弹窗。参考：[Diving into ADB protocol internals](https://www.synacktiv.com/en/publications/diving-into-adb-protocol-internals-22)、[adbDocumentation 握手说明](https://github.com/cstyan/adbDocumentation)。

### 3.3 adbkey 位置与格式

- 私钥：`~/.android/adbkey`（Windows 为 `%USERPROFILE%\.android\adbkey`），PEM 编码、**PKCS#8 格式、无口令**；`ADB_VENDOR_KEYS` 可指定额外私钥目录（`*.adb_key`）。
- 公钥：`adbkey.pub`，内容为 **mincrypt RSA 公钥结构的 Base64**，后跟 `user@host` 注释；adb 实际上**从不读这个 .pub 文件**，总是从私钥现场推导公钥，密钥名固定为 `username@hostname`。参考：[Tango ADB 开发指南：ADB Key](https://tangoadb.dev/next/internal/key/)。
- 对 SPEC 的印证：AdbEngine 支持 PKCS#8（`BEGIN PRIVATE KEY`）与 PKCS#1（`BEGIN RSA PRIVATE KEY`）两种 PEM 是正确的，因为用户可能从旧工具导出；公钥推导（mincrypt 结构 + `SHA256` 指纹）也符合设备端 `adb_keys` 的比对逻辑。

### 3.4 adb tcpip 5555 与本机回环可行性

- 流程：手机 USB 连一次电脑 → 电脑执行 `adb tcpip 5555`（或 `adb usb` 后切换）→ adbd 重新在 **0.0.0.0:5555** 监听 → 之后手机上的 App 直接连 `127.0.0.1:5555` 即可与本机 adbd 通信，无需电脑、无需 root。
- **设备重启后 adbd 恢复"仅 USB"模式**，需要重新 `adb tcpip`；有 root 时可 `setprop service.adb.tcp.port 5555` 并重启 adbd 使其开机生效（社区方案，如 adb-auto-enable）。参考：[adb-auto-enable](https://github.com/mouldybread/adb-auto-enable)。
- **与 Android 11+ 无线调试不是同一条路径**：无线调试使用 TLS + 配对码（端口随机、需 `adb pair`），而 `adb tcpip 5555` 是兼容旧行为、**明文 ADB + RSA 认证**，因此纯 Java 手写协议的 AdbEngine 只能走后者。参考的现成范例是 LADB（在本机内跑 ADB server，连本机 adbd），它走的是无线调试+TLS 那条路，因此必须处理配对码与分屏；本项目的导入 adbkey 方案则绕开了配对流程。参考：[LADB](https://github.com/tytydraco/LADB)。
- **关键前提**：导入的私钥必须已经在设备 `/data/misc/adb/adb_keys` 中（也就是用户之前用这台电脑 USB 调试时点过"允许"）。只要这一点满足，设备会直接接受 `AUTH(SIGNATURE)`，不会弹窗；反之若从未授权，设备会回新的 TOKEN 并要求 RSAPUBLICKEY，应用将**无法点击那个系统弹窗**，必须引导用户回电脑重新授权。

### 3.5 安全风险（必须在 README/引导中明示）

1. adbkey 私钥等于"设备 shell 权限"：可 `pm grant` 任意权限、`screencap` 截屏、安装应用、读取应用数据（shell 可见范围）。应用必须把私钥存在 `context.getFilesDir()`（MODE_PRIVATE），绝不明文导出、不写日志、不上传。
2. `adb tcpip 5555` 让 adbd 在**所有网卡**监听：在公共 Wi-Fi 下同一局域网任何人都能尝试连接（只要拿到密钥）。建议 UI 明确提示"用完后关闭无线调试/重启手机"，或至少只在本机回环使用。
3. 一旦密钥泄露，攻击者可通过 ADB 侧载提权链进一步提权（历史上有 `adb` CVE 与厂商调试接口漏洞）。
4. `AUTH` 的 SHA-1 签名属于旧算法，仅为协议兼容，不应作为应用层的安全边界。

## 4. 主流自动点击器产品功能盘点与用户痛点

### 4.1 功能盘点

- **Lyrebird Auto Clicker**（Google Play 免费）：单点/多点目标、滑动路径、长按、多指同时点击、可调点击速度与间隔、录制点击脚本并回放/导入导出、悬浮控制面板。参考：[产品页](https://lyrebirdstudio.net/apps/auto-clicker)。
- **国产"自动点击器"（zddjq，老牌免 Root 产品）**：多点位、单点/全局参数（点击频率 ms、触摸时长 ms、执行次数，0=无限循环）、脚本导入导出与分享、长按点位单独调参、常见问题页指导"重新设置无障碍权限"。参考：[官方 FAQ](https://www.zddjq.com/category/faq)。
- **应用宝类"多点自动连点点击器"**：强调"设定频率+位置即可连续点击""定制点击"、游戏挂机、免 Root。参考：[应用宝详情页](https://sj.qq.com/appdetail/com.xiangzhi.ddclick)、[魅族商店"万能自动点击器连点器"](https://app.flyme.cn/apps/public/detail?package_name=com.zidongdianji.autoclicker)。
- **开源 Azx8788/AutoClicker（国内开发者，较新）**：多点**独立**连点（每点独立参数）、圆点拖动定位、悬浮窗控制、**四层紧急停止**、圆点大小/颜色状态（蓝=待机、绿=运行、灰=停用）、多选批量编辑、**Shizuku 一键授权**（用 Shizuku 代替 Root/ADB）。参考：[GitHub 仓库](https://github.com/Azx8788/AutoClicker)。

### 4.2 用户痛点（来自厂商 FAQ、商店评论与社区）

1. **"启动按钮是灰的"**：没开无障碍或悬浮窗权限；用户不知道去哪开 → 需要分步引导 + 一键跳转。
2. **"用着用着不点了"**：无障碍权限被系统/ROM 收回，FAQ 直言"这是系统 BUG，多数情况重启手机解决"；重新授权后仍可能显示"无法运行"。
3. **"某个应用挡住了它/开不了"**：其实是悬浮球/全面屏手势/其他悬浮窗造成的遮挡检测，或目标应用主动拒绝不可信触摸。
4. **"设置的 1、2、3 号点感觉是一起点的"**：参数里"动作后延迟"没配好，或点击间隔小于目标应用响应能力。
5. **"最高能点多快？"**：官方口径 100ms≈10 次/秒，极限测试 1000/10=100 次/秒已是上限；触摸时长建议小于点击间隔，长按上限约 60 秒（与 GestureDescription 硬上限一致）。
6. **脚本导入失败**：手机对文件打开方式有特殊处理，无法正确关联到本应用。
7. **用户对权限的恐惧**：无障碍被滥用导致用户戒心；产品需要明确"本地运行、不采集数据"。
8. **深层痛点——授权路径越来越难**：Android 13 侧载受限设置 + 各 ROM 的"自启动/后台弹出界面/省电白名单"，让"一次授权"变成 3–5 步。

### 4.3 对本项目的启示

- 必须做**引擎状态自查面板**（SPEC 里 card_status 的三个圆点正是这个方向），每种权限给出"未授权/已授权/服务已连接"三态与一键跳转。
- 需要**紧急停止**：悬浮面板的 stop 之外，建议再加"摇一摇/通知栏停止"作为兜底（Azx8788 的"四层紧急停止"值得借鉴）。
- 参数上要区分**全局间隔**与**单点动作后延迟**，并给出"建议 ≥ 目标应用响应时间"的提示文案。
- 官方 FAQ 式的"常见问题"入口能显著降低售后成本，可放在设置/帮助页。

## 5. 常见坑与处理方案

| # | 现象 | 根因 | 处理 |
| --- | --- | --- | --- |
| 1 | app 内 `Runtime.exec("input tap")` 抛 INJECT_EVENTS | 子进程继承应用 UID，无注入权限 | 必须有 root 或走 ADB shell；RootEngine 先 `su -c id` 探测 |
| 2 | Root 模式下第一次点击卡住 | `su` 管理器弹授权框，等待用户确认 | 首次检测超时（如 3s）+ 明确文案"请在 root 管理器中允许" |
| 3 | ADB 连接成功但不点 | 小米系未开"USB 调试（安全设置）"，注入被拒 | 引导开启；错误文案直接引用 INJECT_EVENTS 关键词。参考：[MIUI 三开关说明](https://adbkit.com/blog/xiaomi-usb-debugging-security-settings) |
| 4 | ADB 授权弹窗点不了 | 系统"允许 USB 调试"弹窗优先级最高，注入被拦 | 引导用户回电脑 `adb devices` 授权，或提前导入已授权密钥 |
| 5 | dispatchGesture 返回 true 却没点击 | 未开 `canPerformGestures`、服务未连接、手势被取消、锁定屏 | 用 `GestureResultCallback` 判断，失败后重试并记日志；UI 显示真实结果 |
| 6 | 部分 ROM 上无障碍注入无效/延迟大 | ROM 定制策略、省电限制、注入节流 | 引导加入电池白名单/自启动；降低频率；提供引擎切换提示 |
| 7 | 悬浮窗在系统设置页消失 | Android 12 `setHideOverlayWindows` 强制隐藏 overlay | `onWindowVisibilityChanged` 同步状态，文案说明这是系统行为 |
| 8 | 目标应用"被遮挡"不响应点击 | tapjacking 防护/ROM 遮挡提示 | 面板可收起/贴边、避免覆盖点击点；必要时提示用户移动面板 |
| 9 | 无障碍开关灰掉 | Android 13+ 侧载"受限设置" | 引导"应用信息 → ⋮ → 允许受限设置" |
| 10 | 后台几分钟后停止 | 前台服务未正确启动/被系统回收/国产 ROM 清理 | 严格走 `startForeground`（5 秒内），通知常驻；引导省电白名单；被回收后 UI 必须显示"已断开" |
| 11 | 耗电明显 | 用 busy-wait/高频 WakeLock 打节拍 | 用 `Handler`/`ScheduledExecutor` 定时 + 通知计数；不要常亮 WakeLock，屏亮用 `FLAG_KEEP_SCREEN_ON`（仅悬浮窗/Activity） |
| 12 | 坐标偏移 | 异形屏/导航栏/横竖屏/多分辨率 | 点位存屏幕绝对像素并记录分辨率与方向；加载时校验并提示重新落点 |
| 13 | 启动前台服务抛 `ForegroundServiceStartNotAllowedException` | targetSdk 35 起后台启动条件收紧 | 只在用户点击"开始"时启动；如需后台启动，先显示悬浮窗再 `startForeground` |
| 14 | 通知不显示 | 权限被拒或通知渠道被关 | 请求 `POST_NOTIFICATIONS`；渠道创建时设置合适重要性；仍不显示时不影响运行 |

## 6. 对本项目的落地建议清单

### 6.1 引擎层（AccessibilityEngine / RootEngine / AdbEngine）

1. **默认引擎 = 无障碍**；UI 上按"可用性"排序并给出每个引擎的推荐场景（高频用无障碍、极低延迟用 Root、远程调试用 ADB）。
2. 无障碍引擎：`dispatch()` 只负责下发，**用回调驱动下一步**，并强制串行队列：上一手势未 `onCompleted` 前不下发下一个；`onCancelled` 时重试 1 次并累加失败计数。
3. 无障碍引擎：tap 用 `duration = clamp(action.durationMs, 30, 60000)`；长按 ≤ 60000ms；滑动 Path 用 `lineTo`；多点时注意 10 条笔画硬上限。
4. Root 引擎：可用性检测用 `su -c id`（超时 2–3s），失败时把 `lastError` 明确写成"未获得 root 权限"；命令建议 `su -c "input tap x y"`，并在每次 `dispatch` 后立刻读退出码，失败立即置 ERROR 而不是继续循环。
5. ADB 引擎：默认 `127.0.0.1:5555`；连接流程 CNXN→AUTH(TOKEN)→SIGNATURE→CNXN→OPEN shell:→WRTE/OKAY/CLSE，**先尝试常驻 shell 流，失败回退单命令 OPEN**；握手任一阶段超时（建议 5s）返回明确错误；`connect()` 阻塞在工作线程，绝不抛异常给 UI。
6. 三引擎共用：`dispatch` 返回 false 时必须写 `ClickerRuntime.log()`（SPEC 契约），让用户看到"第 3 个点失败：手势被取消"这种可行动的信息。

### 6.2 前台服务与通知

7. manifest 中 ClickerService 必须写 `android:foregroundServiceType="specialUse"` + `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" android:value="screen auto clicker running loop"/>`，并声明 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE`、`POST_NOTIFICATIONS`。
8. `startForeground(int, Notification, type)` 的 type 用 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`；调用必须在 `startForegroundService` 后 5 秒内完成，否则 ANR。
9. 通知必须常驻且提供"停止"动作（intent 指向 ACTION_STOP），这是用户最可靠的紧急停止入口。
10. 不要用 `dataSync` 类型（Android 15 六小时超时），不要用 WorkManager/JobScheduler 打点击节拍。

### 6.3 悬浮窗与点位编辑器

11. 悬浮面板用 `TYPE_APPLICATION_OVERLAY` + `FLAG_NOT_FOCUSABLE`；尺寸尽量小，支持拖动、贴边、收起为圆点；启动顺序**先 show 悬浮窗 → 再 startForeground**（满足 Android 15 后台启动豁免）。
12. 面板永远不要盖在"当前正在点击的点位"上（可自动吸附到屏幕边缘），并在面板显示"点击点被遮挡"提示。
13. `Settings.canDrawOverlays` 为 false 时按钮置灰并直接跳 `ACTION_MANAGE_OVERLAY_PERMISSION`；对 ROM 的跳转失败做兜底（跳应用详情页）。
14. 点位编辑器（PointEditorView 全屏透明 Activity）：进入时暂停引擎并记录原状态，退出时恢复；坐标存**屏幕绝对像素**并附带分辨率/方向；"重新选点"复用同一坐标回填流程（SPEC 的 dialog_point_edit 已含该入口）。
15. 进入编辑器时建议隐藏悬浮面板，避免遮挡用户落点与触发系统遮挡检测。

### 6.4 引导与文案（对应 SPEC 的 guide_* 字符串）

16. 三引擎分别给出 2–3 步图文引导：无障碍（开服务 + 允许受限设置）、Root（装 Magisk + 授权 + 可能需关闭检测）、ADB（开发者选项 + `adb tcpip 5555` + 导入 `~/.android/adbkey` + 连接 127.0.0.1:5555）。
17. ADB 引导里必须写清"必须先在同一台电脑上 USB 调试授权过该密钥，否则手机会弹确认框且本应用无法点击它"。
18. 通知权限被拒的文案要说明"不影响连点，但状态提示会在系统任务管理器里"。

### 6.5 安全与合规

19. adbkey 私钥仅存 `filesDir`，不进日志、不进备份（`android:allowBackup` 建议 false 或排除该文件）；`keyFingerprint()` 只展示指纹不展示密钥。
20. README 明确：本应用不含网络上传、不采集屏幕内容、无障碍仅用于执行用户配置的点击；提示 Google Play 对无障碍 API 的使用审查较严，分发可考虑第三方渠道。
21. 用户放弃 ADB 时应能一键 `disconnect()`，并在文案里提醒"可重启手机或关闭无线调试以关闭 5555 端口"。

### 6.6 测试矩阵建议

22. 系统版本：Android 8.0/10/12/13/14/15/16 各一台（重点 13 的受限设置、14 的 FGS 类型、15 的后台启动与 edge-to-edge）。
23. ROM：Pixel（原生）、小米/Redmi（MIUI "USB 调试（安全设置）"）、华为/荣耀、OPPO/ColorOS、vivo、三星（手势注入兼容性差异大）。
24. 场景：横竖屏切换、异形屏/挖孔屏、导航栏手势模式、锁屏后恢复、目标应用为游戏/视频/阅读类、多后台清理工具环境。

## 7. 参考链接汇总

- Android 官方：[AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)、[GestureDescription](https://developer.android.com/reference/android/accessibilityservice/GestureDescription)、[无障碍服务指南](https://developer.android.com/guide/topics/ui/accessibility/service)
- 前台服务：[Android 14 FGS 类型强制](https://developer.android.com/about/versions/14/changes/fgs-types-required)、[FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)、[Android 15 行为变更](https://developer.android.com/about/versions/15/behavior-changes-15)、[Android 15 FGS 类型变更](https://developer.android.com/about/versions/15/changes/foreground-service-types)、[Android 16 行为变更（targetSdk 36）](https://developer.android.com/about/versions/16/behavior-changes-16)
- 悬浮窗与安全：[Android 12 隐藏应用悬浮窗](https://developer.android.com/about/versions/12/features#hide-application-overlay-windows)、[Tapjacking](https://developer.android.com/privacy-and-security/risks/tapjacking)
- 通知：[通知运行时权限 POST_NOTIFICATIONS](https://developer.android.com/develop/ui/views/notifications/notification-permission)
- 受限设置：[Android 帮助：了解受限设置](https://support.google.com/android/answer/12623953)、[Esper：Android 13 侧载限制分析](https://www.esper.io/blog/android-13-sideloading-restriction-harder-malware-abuse-accessibility-apis)
- ADB：[AOSP ADB 协议文档](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/docs/dev/protocol.md)、[Synacktiv ADB 协议剖析](https://www.synacktiv.com/en/publications/diving-into-adb-protocol-internals-22)、[cstyan adbDocumentation](https://github.com/cstyan/adbDocumentation)、[Tango ADB Key 格式](https://tangoadb.dev/next/internal/key/)、[LADB](https://github.com/tytydraco/LADB)
- 社区实测：[input 0.7s/次](https://android.stackexchange.com/questions/236037/faster-alternative-to-input)、[input 循环优化](https://stackoverflow.com/questions/78709452/android-adb-how-to-send-input-tap-continuous-with-delay-0s)、[INJECT_EVENTS 异常](https://stackoverflow.com/questions/44435706/java-lang-securityexception-injecting-to-another-application-requires-inject-events)、[小米 USB 调试（安全设置）](https://adbkit.com/blog/xiaomi-usb-debugging-security-settings)
- 产品参考：[国产自动点击器官网 FAQ](https://www.zddjq.com/category/faq)、[Lyrebird Auto Clicker](https://lyrebirdstudio.net/apps/auto-clicker)、[Azx8788/AutoClicker 开源实现](https://github.com/Azx8788/AutoClicker)、[应用宝 多点自动连点点击器](https://sj.qq.com/appdetail/com.xiangzhi.ddclick)

---

### 附：与 SPEC 的差异/风险提示（供 lead 决策）

- SPEC 中 AdbEngine.dispatch 对 TYPE_LONG_PRESS 用 `input swipe x y x y duration`：可行，但 duration 超过约 60 秒时系统输入会异常，建议在 UI 上限处 clamp（与无障碍 60000ms 上限保持一致）。
- SPEC 的 `startForeground` 与通知未在文档中给出类型声明；按第 2.1 节必须补 `specialUse` + property，否则 targetSdk 36 下会直接崩溃。
- 三引擎均依赖"用户已授权"，建议在 ClickerService 启动前做一次统一 preflight（引擎可用性 + 权限 + 通知），失败时不进入 RUNNING 而直接 ERROR 并写入 `lastMessage`。
