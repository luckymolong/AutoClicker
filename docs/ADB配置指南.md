# 自动连点器 · ADB 模式配置指南

> 适用版本：自动连点器 1.3.0 ｜ 包名：`com.autoclick.app`
> 本文说明 **ADB 模式** 的原理、配置步骤、adbkey 格式以及常见报错处理。
> 普通界面操作见 [使用说明](使用说明.md)。

---

## 1. 什么时候用 ADB 模式

ADB 模式适合以下情况：

- 目标应用**禁用了无障碍服务**（部分游戏、银行、安全类应用）；
- 设备**没有 Root**，但希望用 `input` 命令级别的注入；
- 无障碍模式被 ROM 限制、或注入成功率不稳定。

它的代价是：**首次配置需要一台电脑和一根数据线**，并且手机重启后需要重新执行一次 `adb tcpip 5555`。

> 如果无障碍模式可用，优先用无障碍模式——它不需要电脑、配置最简单。

---

## 2. 原理

### 2.1 一句话版本

电脑通过 USB 让手机的 `adbd` 在 **5555 端口**监听；App 在手机内部用**电脑上那把已授权的 adbkey 私钥**完成 ADB 协议的 RSA 认证，连上手机自己的 `127.0.0.1:5555`，然后像电脑上的 `adb shell` 一样发送 `input tap x y` 命令。

### 2.2 连接拓扑

```text
                    USB 数据线（仅首次配置需要）
  ┌────────────┐   adb tcpip 5555   ┌──────────────────────────────┐
  │  电脑 PC   │ ─────────────────▶ │ 手机 Android                  │
  │ adb server │                    │  adbd 重启并监听 0.0.0.0:5555 │
  │ adbkey     │                    │        ▲                     │
  └────────────┘                    │        │ TCP 127.0.0.1:5555  │
                                    │  ┌─────┴──────────────┐      │
                                    │  │ App（ADB 引擎）     │      │
                                    │  │ 使用导入的 adbkey   │      │
                                    │  └────────────────────┘      │
                                    └──────────────────────────────┘
```

关键点：

1. `adb tcpip 5555` 让手机 adbd **自己**监听 5555 端口，之后 App 连接的是**手机本机的回环地址**，不经过电脑的 adb server；
2. 因此连接建立后**拔掉数据线也能继续用**（只要 adbd 保持 TCP 模式、没有被重启）；
3. App 必须持有**与电脑上同一把 adbkey 私钥**：adbd 只认设备上已授权的公钥，而认证靠私钥做 RSA 签名；
4. 手机重启后 adbd 恢复 USB 模式，5555 不再监听，需要重新执行 `adb tcpip 5555`。

### 2.3 协议时序

App 内实现的 ADB 主机协议（`engine/adb/AdbConnection.java`）：

```text
host (App)                                device (adbd)
    │  CNXN  "host::" 版本/最大数据量  ─────▶
    │                                  ◀────  AUTH(TOKEN, 20 字节随机数)
    │  AUTH(SIGNATURE = SHA1withRSA(token)) ─▶
    │                                  ◀────  CNXN        （认证通过）
    │                                  ◀────  AUTH(TOKEN) （签名不对时）
    │  AUTH(RSAPUBLICKEY, 公钥)        ─────▶
    │                                  ◀────  CNXN / 或再次 AUTH(TOKEN)=拒绝
    │  OPEN "shell:"                    ─────▶
    │                                  ◀────  OKAY
    │  WRTE "input tap 100 200\n"       ─────▶
    │                                  ◀────  OKAY
    │  WRTE 后续命令……                  ─────▶   （复用同一条常驻 shell 流）
```

- 报文格式：24 字节小端包头（命令、arg0、arg1、data 长度、data 校验和、magic = 命令 xor `0xFFFFFFFF`）+ 数据体；
- 认证算法：默认 `SHA1withRSA`，签名失败后 App 会提交 RSA 公钥（此时设备可能弹出「是否允许 USB 调试」）；
- App 会优先复用一条常驻 `shell:` 流发送命令，失败时自动回退为「每条命令单独 OPEN `shell:<cmd>`」；
- **不支持** Android 11+ 「无线调试（adb pair）」的 TLS 通道（设备若要求 `STLS` 会明确报错），必须走 USB `adb tcpip 5555` 的经典 RSA 认证。

### 2.4 支持的动作

| 点位动作 | App 发出的 shell 命令 |
| --- | --- |
| 单击 | `input tap x y` |
| 长按 | `input swipe x y x y duration` |
| 滑动 | `input swipe x1 y1 x2 y2 duration` |
| 等待 | 不发命令，由调度器等待 |

坐标随机偏移、按压时长、点击间隔都由 App 侧处理，与无障碍/Root 模式一致。

---

## 3. 前置条件

| 条件 | 说明 |
| --- | --- |
| 手机系统 | Android 8.0+（与 App 支持范围一致） |
| 开发者选项 | 设置 → 关于手机 → 连点「版本号」7 次开启 |
| USB 调试 | 开发者选项 → 打开「USB 调试」 |
| 数据线 | 支持数据传输（不是只能充电的线） |
| 电脑 | Windows 10/11，已安装 Android SDK Platform-Tools（`adb`） |
| 电脑端 adbkey | 电脑连接过手机、`adb devices` 正常后自动生成：`%USERPROFILE%\.android\adbkey` |
| 手机端 App | 已安装「自动连点器」（`com.autoclick.app`） |

检查 adb 是否可用：

```powershell
adb version
adb devices -l
```

若 `adb` 不在 PATH，可先用脚本自动查找（`tools/adb-tcpip.ps1` 会依次查找 PATH、`ANDROID_HOME`、`%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe` 等常见位置）。

---

## 3.5 无线调试配对（v1.3.0 新增，推荐，无需电脑）

如果你只是想用 ADB 模式、又**没有电脑**，用这个方式。

### 3.5.1 前置条件

- 手机 Android **12（API 31）及以上**（Android 11 支持无线调试，但系统未公开 TLS 密钥导出接口，本 App 无法完成配对）；
- 手机与 App 在**同一 Wi-Fi**；
- 手机保持亮屏；
- 手机已开启「开发者选项」。

### 3.5.2 手机侧操作

1. 设置 → 系统 → 开发者选项 → **无线调试** → 打开；
2. 点「**使用配对码配对设备**」，会弹出窗口，里面有：
   - **IP 地址和端口**（形如 `192.168.1.23:37xxx`）—— 这是**配对端口**；
   - **6 位配对码**；
3. **不要关闭这个弹窗**，回到 App 填信息（关掉就失效，需要重新生成）。

### 3.5.3 App 侧操作

1. 主界面「ADB 调试」行 →「无线调试」按钮；
2. 填写：

   | 字段 | 填什么 |
   | --- | --- |
   | 手机 IP | 弹窗里冒号前的部分，如 `192.168.1.23` |
   | 配对端口 | 弹窗里冒号后的数字 |
   | 配对码 | 弹窗里的 6 位数字 |
   | 连接端口 | **无线调试主页**上「IP 地址和端口」里冒号后的数字（与配对端口不同） |

3. 点「**配对并连接**」。成功后状态显示「无线已连接」；
4. 之后每次重开无线调试，端口会变，只需重新填 IP + 连接端口（不用再配对）。

### 3.5.4 两个端口别填反

| | 在哪看 | 用途 |
| --- | --- | --- |
| 配对端口 | 「使用配对码配对设备」弹窗 | 只在配对时用一次 |
| 连接端口 | 「无线调试」主页面 | 每次连 ADB 都用 |

### 3.5.5 与经典方式的关系

无线配对成功后，App 会保存本机生成的 RSA-2048 密钥（与配对上报的公钥是同一把）。这条通道使用 TLS + 该密钥认证，**不需要导入电脑的 adbkey**。经典方式（USB + `adb tcpip 5555`）仍保留，作为低版本系统或无线不可用时的回退。

---

## 4. 配置步骤

### 4.1 方式 A：使用 PC 辅助脚本（推荐）

```powershell
# 1) 手机用数据线连电脑，确认已授权 USB 调试
adb devices

# 2) 让手机 adbd 监听 5555，并打印手机 IP 提示
powershell -ExecutionPolicy Bypass -File tools\adb-tcpip.ps1

# 3) 导出电脑端 adbkey 私钥到 dist\adbkey.pem
powershell -ExecutionPolicy Bypass -File tools\export-adbkey.ps1
```

脚本执行完后：

4. 把 `E:\AutoClicker\dist\adbkey.pem` 传到手机（USB 文件传输、微信文件传输助手、网盘均可）；
5. 手机上打开「自动连点器」→ 点「ADB 调试」行，打开连接对话框；
6. 点「导入 adbkey」→ 在系统文件选择器里选择刚传过去的 `adbkey.pem`；
7. 对话框会显示「adbkey 已导入 · SHA256:xxxxxxxxxxxxxxxx」；主机填 `127.0.0.1`、端口填 `5555`；
8. 点「连接」，状态变为「已连接 127.0.0.1:5555」即成功；
9. 回主界面把引擎切到「ADB」，添加点位后即可开始连点。

### 4.2 方式 B：手动命令

```powershell
# 1. 检查设备（应为 device 状态；unauthorized 需先在手机上允许 USB 调试）
adb devices -l

# 2. adbd 切换到 TCP 监听 5555（USB 连接断开是正常现象）
adb tcpip 5555

# 3. 找到手机局域网 IP（可选，记录备用）
adb shell ip -f inet addr show wlan0

# 4. 导出电脑端 adbkey 私钥（adb 默认生成的 2048 位 RSA 私钥）
Copy-Item "$env:USERPROFILE\.android\adbkey" "E:\AutoClicker\dist\adbkey.pem" -Force

# 5. 验证电脑能否通过 TCP 连上（可选；验证完可 adb disconnect）
adb connect 127.0.0.1:5555
adb disconnect 127.0.0.1:5555
```

之后按 4.1 的第 4–9 步，把 `adbkey.pem` 传到手机并在 App 内导入、连接。

> 注意：App 里的主机默认填 **`127.0.0.1`**（手机本机回环），**不是电脑的 IP**。只有在连接局域网内另一台设备的 adbd 时才填那台设备的 IP。

### 4.3 连接成功后

- App 的「ADB 调试」状态显示「已连接 127.0.0.1:5555」；
- 可以拔掉数据线（adbd 仍监听 5555，App 走本机回环）；
- 手机重启、或执行过 `adb usb` / 重新插拔触发 adbd 重启后，需要重新执行 `adb tcpip 5555`；
- 不需要 ADB 模式时，可在电脑执行 `adb usb` 恢复 USB 模式，或在 App 里点「关闭」断开连接。

---

## 5. adbkey 格式与安全

### 5.1 它是什么

`adbkey` 是 adb 的 **RSA 私钥**，默认由 adb 在首次连接设备时自动生成，与同目录的 `adbkey.pub`（公钥）成对出现。设备端的 `/data/misc/adb/adb_keys` 保存已授权的公钥；客户端用私钥签名挑战值即可通过认证。

| 平台 | 默认私钥路径 |
| --- | --- |
| Windows | `%USERPROFILE%\.android\adbkey` |
| Linux / macOS | `~/.android/adbkey` |

### 5.2 本应用支持的格式

| 项目 | 要求 |
| --- | --- |
| 文件内容 | PEM 文本（不是 DER 二进制，也不是 `adbkey.pub` 公钥） |
| 私钥类型 | **RSA 2048 位**（其他长度会被拒绝，adbd 的 android_pubkey 上限就是 2048 位） |
| 支持编码 | PKCS#8：`-----BEGIN PRIVATE KEY-----`（adb 默认格式）<br>PKCS#1：`-----BEGIN RSA PRIVATE KEY-----`（自动转换为 PKCS#8 保存） |
| 不支持 | 加密私钥（`BEGIN ENCRYPTED PRIVATE KEY` / `Proc-Type: 4,ENCRYPTED`）、非 RSA 密钥、DER 格式 |
| App 内保存位置 | 应用私有目录 `filesDir/adbkey.pem`（导入后以 PKCS#8 重新保存，其他应用不可读） |
| 指纹显示 | 公钥模数 SHA-256 的前 8 字节，形如 `SHA256:ab12cd34ef567890`，用于确认导入的是哪把 key |

### 5.3 导出 / 生成 adbkey

- **已有电脑端 adbkey**（最常见）：直接运行 `tools/export-adbkey.ps1`，或手动复制 `%USERPROFILE%\.android\adbkey` 到 `dist\adbkey.pem`；
- **电脑上没有 adbkey**：先执行一次 `adb devices`（adb 会自动生成），或执行 `adb keygen "%USERPROFILE%\.android\adbkey"`；
- **想用全新密钥**：删除 `%USERPROFILE%\.android\adbkey` 与 `.pub` 后重新生成（注意：已有设备需要重新授权），再把新 key 导入 App。

### 5.4 安全提醒（重要）

- `adbkey.pem` 是**私钥**，持有它就能通过 adbd 认证，等同于获得设备的 adb 调试权限（可执行 shell、安装/卸载应用、读取部分数据）；
- **不要**上传到网盘公开链接、聊天群、代码仓库，`dist/` 目录不要提交到 Git；
- 建议只在**自己的测试设备**上使用，配置完成后可删除 `dist\adbkey.pem` 与手机上的副本；
- 不要在公共电脑上导出；导出后如怀疑泄露，删除电脑端 adbkey 并重新生成（设备重新授权）；
- App 只在 ADB 模式下使用该私钥做本地认证，不联网、不上传。

---

## 6. 常见错误排查

### 6.1 电脑端 `adb devices` 显示 `unauthorized`

**现象**

```text
List of devices attached
XXXXXXXX    unauthorized
```

**原因**：手机没有确认「允许 USB 调试」弹窗，或确认的不是本机电脑的公钥。

**解决**

1. 拔插数据线，在手机上点「允许」（勾选「一律允许使用这台计算机进行调试」）；
2. 仍不行：开发者选项 → **撤销 USB 调试授权** → 重新插线 → 重新允许；
3. 电脑端重启 adb：`adb kill-server` 后 `adb start-server`，再 `adb devices`；
4. 检查数据线/接口是否仅充电。

### 6.2 App 提示 `ADB 连接失败：Connection refused`

**现象**：App 连接 `127.0.0.1:5555` 失败，日志/提示里含 `Connection refused`。

**原因**：adbd 没有监听 5555——通常是从未执行 `adb tcpip 5555`，或手机重启、adbd 重启后恢复 USB 模式。

**解决**

1. 手机用 USB 连电脑，执行 `adb devices` 确认为 `device`；
2. 重新执行 `adb tcpip 5555`（或 `tools/adb-tcpip.ps1`）；
3. 确认 App 内主机是 `127.0.0.1`、端口 `5555`（不是电脑 IP、不是 5037）；
4. 若手机已 root，可在电脑执行 `adb shell getprop service.adb.tcp.port` 确认是否为 5555。

### 6.3 App 提示 `adbkey 未被授权，请在电脑上确认或重新 adb tcpip`

**现象**：握手阶段设备再次下发 `AUTH(TOKEN)`，App 报认证被拒。

**原因**：导入的 adbkey 不是该设备已授权的 key；或手机弹出了授权弹窗但没人点。

**解决**

1. **最可靠的做法**：在电脑上确认这把 key 已被设备授权——`adb devices` 里该设备为 `device` 状态，说明电脑端 adbkey 已授权；然后用 `tools/export-adbkey.ps1` 导出**同一把** key 给 App；
2. 若手机出现「是否允许 USB 调试」弹窗（App 无法自动点确认），手动在手机上点「允许」，再回到 App 点「连接」重试；
3. 删除 App 内已导入的 key（清除应用数据）后重新导入，避免误导入旧文件；
4. 确认导入的是私钥 `adbkey`，而不是公钥 `adbkey.pub`。

### 6.4 导入时的格式类错误

| 提示 | 原因 | 解决 |
| --- | --- | --- |
| `无法识别的 adbkey 格式（需要 PKCS#8 … 或 PKCS#1 …）` | 文件不是 PEM、是 DER，或误选了 `adbkey.pub` | 选择 `%USERPROFILE%\.android\adbkey`（无扩展名）或导出的 `adbkey.pem` |
| `不支持加密的 adbkey，请导出未加密的 PEM 私钥` | 私钥带 passphrase | 用 `openssl pkcs8 -topk8 -nocrypt -in 原文件 -out adbkey.pem` 去密码；或直接用默认 adbkey |
| `adbkey 必须为 2048 位 RSA 私钥（当前 XXXX 位）` | key 不是 2048 位 | 用 adb 默认生成的 key（`adb keygen` / 首次 `adb devices` 生成） |
| `adbkey 解析失败：…` | 文件被截断/编码损坏 | 重新复制原文件，确认首尾包含 `-----BEGIN …-----` 与 `-----END …-----` |
| `未导入 adbkey，请先导入电脑上的 adbkey 私钥` | 尚未导入就点了连接 | 先「导入 adbkey」再连接 |

### 6.5 `设备要求 ADB TLS 加密通道` / 无线调试连不上

**原因**：Android 11+ 的「无线调试」使用 `adb pair` 的 TLS 配对通道，本应用只支持经典 RSA 认证。

**解决**：不要用「无线调试」的配对端口；改用 USB 数据线 + `adb tcpip 5555` 的经典模式。

### 6.6 连接成功但点击无效

| 可能原因 | 处理 |
| --- | --- |
| 屏幕锁定 / 处于锁屏界面 | 先解锁并保持亮屏 |
| 目标界面需要更高权限（安全键盘、支付界面） | `input` 同样会被拦截，换其他方案 |
| 间隔过短，命令堆积 | 加大点击间隔（≥ 50 ms，建议 80–150 ms） |
| 常驻 shell 失效，回退模式执行失败 | 断开后重新连接；查看 App 统计区「最近事件」 |
| ROM 限制 `input` | 部分定制系统会限制 shell 注入，改用无障碍或 Root |

### 6.7 其他提示

| 提示 | 含义 | 处理 |
| --- | --- | --- |
| `ADB 未连接，请先在「ADB 调试」中连接设备` | 引擎为 ADB 但未连接 | 打开 ADB 对话框连接 |
| `ADB 连接已断开：…` | 运行中 adbd 重启/网络异常 | 重新 `adb tcpip 5555` 后在 App 内重连 |
| `ADB 主机地址为空` / `ADB 端口无效` | 主机或端口填写错误 | 主机 `127.0.0.1`，端口 1–65535，默认 5555 |
| `ADB 命令队列已满` | 回退模式命令执行过慢 | 降低点击频率、重新连接 |

---

## 7. 配置完成后的恢复与清理

| 操作 | 命令 / 方式 |
| --- | --- |
| 恢复 USB 调试模式 | 电脑执行 `adb usb` |
| 断开 App 连接 | App「ADB 调试」对话框 →「关闭」；或切换引擎 |
| 删除导出的私钥 | 删除 `E:\AutoClicker\dist\adbkey.pem` 及手机上的副本 |
| 清除 App 内 key | 系统设置 → 应用 → 自动连点器 → 存储 → 清除数据 |
| 撤销设备端授权 | 开发者选项 → 撤销 USB 调试授权（会同时影响电脑端） |

---

## 8. 命令速查

```powershell
# 设备与授权
adb devices -l
adb kill-server
adb start-server

# 切换 adbd 监听方式
adb tcpip 5555          # adbd 监听 TCP 5555（USB 会断开，属正常）
adb usb                 # 恢复 USB 模式

# 记录手机 IP（可选）
adb shell ip -f inet addr show wlan0

# 导出 adbkey
Copy-Item "$env:USERPROFILE\.android\adbkey" "E:\AutoClicker\dist\adbkey.pem" -Force

# 验证 TCP 连接（可选）
adb connect 127.0.0.1:5555
adb disconnect 127.0.0.1:5555

# 生成新 key（可选）
adb keygen "$env:USERPROFILE\.android\adbkey"
```

App 内对应操作：点「ADB 调试」行 →「导入 adbkey」（选择 `adbkey.pem`）→ 主机 `127.0.0.1` / 端口 `5555` →「连接」。

---

## 9. 相关文档

- [项目 README](../README.md) — 项目简介、构建、安装、引擎对比；
- [使用说明](使用说明.md) — 界面操作、参数、点位编辑、常见问题；
- [ADB 协议实现笔记](adb-protocol-notes.md) — 报文结构、握手细节与单测说明；
- [docs/SPEC.md](SPEC.md) — 项目规范与 ADB 引擎接口契约。

> 再次提醒：`adbkey` 私钥等同于设备调试权限，请仅在自己的测试设备上使用，妥善保管、用完即删。
