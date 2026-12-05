# ADB 引擎协议笔记（com.autoclick.app.engine.adb）

> 作者：adb-engineer。范围仅限本包与本文档，不改包外文件、不运行 gradle。
> 目标：手机 App 通过 TCP 直连本机 adbd（设备先执行 `adb tcpip 5555`），
> 用导入的电脑端 adbkey 私钥完成 RSA 认证，再通过 shell 流注入 `input tap x y`。

## 1. 文件清单

| 文件 | 职责 |
| --- | --- |
| `AdbPacket.java` | 24 字节包头编解码、magic 校验、checksum（纯函数，零 IO） |
| `AdbKeyParser.java` | adbkey PEM 解析（PKCS#8 / PKCS#1）、PKCS#1→PKCS#8 DER 包装、指纹、Android 公钥结构编码 |
| `AdbAuthException.java` | 认证失败（adbkey 未授权 / 未导入）专用 IOException |
| `AdbStream.java` | 一条 ADB 数据流：OKAY 建立、WRTE 收发、CLSE、阻塞读取、常驻流丢弃回显 |
| `AdbConnection.java` | TCP 连接、CNXN/AUTH 握手、读线程、报文分发、OPEN/exec、流表与关闭 |
| `AdbEngine.java` | `ClickEngine` 实现：连接管理、密钥导入/指纹、动作→命令映射、常驻/回退两种下发方式 |

## 2. 报文格式（协议基础）

包头固定 **24 字节，全部小端序**：

| 偏移 | 字段 | 说明 |
| --- | --- | --- |
| 0 | `command` | uint32，命令常量（见下表） |
| 4 | `arg0` | uint32，命令参数 0 |
| 8 | `arg1` | uint32，命令参数 1 |
| 12 | `data_length` | uint32，数据体长度 |
| 16 | `data_crc32` | uint32，数据体校验和：逐字节按无符号累加（32 位回绕） |
| 20 | `magic` | uint32，`command ^ 0xFFFFFFFF`，接收时必须校验 |

命令常量（`AdbPacket` 中为大端书写值，落线时按小端序列化）：

| 名称 | 常量 | 方向 | 说明 |
| --- | --- | --- | --- |
| CNXN | `0x4E584E43` | 双向 | 建立连接。host 数据体 `"host::\0"`，arg0=version(`0x01000001`)，arg1=maxdata(256KB) |
| AUTH | `0x41555448` | 双向 | arg0=`1 TOKEN`（设备下发 20 字节随机数）/`2 SIGNATURE`/`3 RSAPUBLICKEY` |
| OPEN | `0x4F50454E` | host→device | arg0=本地流 id，arg1=0，数据体 `"shell:\0"` 或 `"shell:input tap 1 2\0"` |
| OKAY | `0x4F4B4159` | 双向 | 流建立确认；也是 WRTE 的流控应答。arg0=发送方本地 id，arg1=对方 id |
| WRTE | `0x57525445` | 双向 | arg0=本地流 id，arg1=对方流 id，数据体为实际字节 |
| CLSE | `0x434C5345` | 双向 | 关闭流，语义同上 |
| STLS | `0x53544C53` | 设备→host | 要求升级 TLS 通道；本实现不支持，收到即报错 |

实现约定：

- 接收时**只强制校验 magic 与长度合理性**，不强制校验 `data_crc32`（新版本 adb 可能发 0，宽松处理兼容性更好）；
- 单包数据上限 `MAX_PACKET_DATA = 1MB`，防止异常长度耗尽内存；
- 每条流收到 WRTE 后立刻回 OKAY（流控应答），否则设备会认为窗口未释放。

## 3. 连接与认证时序

```
host                                   device(adbd)
CNXN "host::\0" version=0x01000001  ───────▶
                                       ◀───────  AUTH(TOKEN) + 20 字节 token
（用 adbkey 私钥做 SHA1withRSA 签名）
AUTH(SIGNATURE) + 256 字节签名       ───────▶
                                       ◀───────  CNXN（认证通过，arg1=设备 maxdata）
OPEN "shell:\0"                       ───────▶
                                       ◀───────  OKAY（常驻 shell 流建立）
WRTE "input tap 100 200\n"            ───────▶
                                       ◀───────  OKAY（流控应答）
                                       ◀───────  WRTE（shell 回显，常驻流丢弃）
CLSE（断开/停止时）                     ───────▶
```

认证分支（`AdbConnection.handshake`）：

1. 设备下发 `AUTH(TOKEN)` → 用私钥 `SHA1withRSA` 签名 20 字节 token，回 `AUTH(SIGNATURE)`；
2. 若设备再次下发 `AUTH(TOKEN)`（说明签名未被接受）→ 再发一次 `AUTH(RSAPUBLICKEY)`
   （格式见第 4 节），设备可能弹出「允许 USB 调试」授权框；
3. 若收到第三次 `AUTH(TOKEN)`（或公钥发出后超时/断开）→ 抛 `AdbAuthException`，
   对外错误文案固定为：
   > `adbkey 未被授权，请在电脑上确认或重新 adb tcpip`
4. 设备直接回 `CNXN` 则跳过签名（已认证）；
5. 收到 `AUTH` 但 arg0 非 TOKEN、token 非 20 字节、或握手阶段出现其它报文 → 抛 `IOException`。

超时（`AdbEngine` 常量）：TCP 连接 8s；握手（含设备授权弹窗等待）20s；打开常驻 shell 5s；一次性命令 8s。

## 4. adbkey 与公钥格式

### 4.1 私钥 PEM

- `-----BEGIN PRIVATE KEY-----`：PKCS#8，直接 base64 解码后用 `PKCS8EncodedKeySpec` 加载；
- `-----BEGIN RSA PRIVATE KEY-----`：PKCS#1，手工包一层 PKCS#8 DER 头再加载：

```
SEQUENCE {                      // 30 <len>
  INTEGER 0                     // 02 01 00
  SEQUENCE {                    // 30 0D
    OID 1.2.840.113549.1.1.1    // 06 09 2A 86 48 86 F7 0D 01 01 01
    NULL                        // 05 00
  }
  OCTET STRING { <PKCS#1 DER> } // 04 <len> ...
}
```

- 加密 PEM（`BEGIN ENCRYPTED PRIVATE KEY` / `Proc-Type: 4,ENCRYPTED`）明确拒绝；
- 只接受 **2048 位 RSA**（Android adbd 的 `android_pubkey` 只支持到 2048 位），否则导入/连接时报错；
- 使用 `java.util.Base64`（不用 `android.util.Base64`），base64 解码前先去掉所有空白，兼容 CRLF。

### 4.2 Android adb 公钥结构（AUTH RSAPUBLICKEY 与 adbkey.pub 的 base64 内容）

```
uint32 LE  len        // 模长的 32 位字数，2048 位 RSA = 64
uint32 LE  n0inv      // -1 / n[0] mod 2^32（Montgomery 参数）
uint8[]    n          // 模数，按 len 个 32 位小端字序列化（共 len*4 字节）
uint8[]    rr         // R^2 mod n，R = 2^(32*len)，同样小端字序列化
uint32 LE  exponent   // 公钥指数，通常 65537
```

- 2048 位 RSA 时总长 = 4 + 4 + 256 + 256 + 4 = **524 字节**；
- AUTH(RSAPUBLICKEY) 数据体 = `base64(上述 524 字节)` + 空格 + `user@host` + **结尾 NUL**；
- `adbkey.pub` 文件内容 = 同样的 base64 + 空格 + user@host。

**实测验证**：用本机真实 `~/.android/adbkey`（PKCS#8）按上述算法编码，得到的 700 字符 base64
与真实 `~/.android/adbkey.pub` 的 base64 部分**逐字节完全一致**（n/n0inv/rr/exponent 全部匹配），
说明公钥结构与端序实现正确。指纹示例：`SHA256:28648d6ac143d1fb`。

### 4.3 指纹

`keyFingerprint()` = `"SHA256:" + SHA-256(模数无符号大端字节) 的前 8 字节 hex`（16 位小写十六进制），
例如 `SHA256:ab12cd34ef567890`。未导入或解析失败时返回空串。

### 4.4 存储

`importKeyPem(pem)` 成功后统一转成 PKCS#8 PEM，写入 `context.getFilesDir()/adbkey.pem`，
并尽量收紧权限（仅 owner 可读：`setReadable(false,false)` + `setReadable(true,true)`）。
单测用包内 `AdbEngine(File keyFile)` 构造器直接指定路径，不需要 Android Context。

## 5. shell 与点击命令

### 5.1 常驻流（优先）

1. 连接成功后立刻 `OPEN "shell:\0"`，收到 OKAY 即建立常驻交互 shell；
2. `dispatch` 把命令文本 + `\n` 通过一条 WRTE 写入（命令都很短，一次写一个 WRTE）；
3. 读线程把设备回显丢弃（只回 OKAY 做流控），保证长时间运行内存不膨胀；
4. 常驻流意外关闭时，后台单线程尝试重建；重建失败则走一次性命令回退。

### 5.2 一次性命令（回退）

`OPEN "shell:<命令>\0"`（命令直接放在服务串里，和 `adb shell <命令>` 等价），
等待 OKAY，读取回显直到设备发送 CLSE，再在本地清理流（不额外回 CLSE）。
该路径在 `adb-engine-command` 单线程池里异步执行，不阻塞 `dispatch`。

### 5.3 动作映射

| ClickAction.type | 下发命令 |
| --- | --- |
| `TYPE_TAP` | `input tap x y`（x/y 叠加 ±randomOffsetPx 随机偏移） |
| `TYPE_LONG_PRESS` | `input swipe x y x y durationMs`（x/y 叠加随机偏移） |
| `TYPE_SWIPE` | `input swipe x1 y1 x2 y2 durationMs`（不叠加偏移） |
| `TYPE_WAIT` | 不发命令，直接返回 true（调度器负责等待） |
| 其它/未知 | 按 TAP 处理（与 RootEngine 行为一致） |

注意：`TYPE_LONG_PRESS` 直接使用 `action.durationMs`；Android 长按阈值通常约 500ms，
若用户把按住时长设得过短（如 60ms），实际会被识别成轻扫，需要 UI 侧给出默认值建议（本包不越权处理）。

## 6. 线程模型与性能

- `connect(host, port)`：**阻塞**（TCP + 握手 + 打开常驻 shell），必须在工作线程调用；
- `dispatch(action, offsetPx)`：常驻流路径只有一次 `OutputStream.write + flush`（TCP_NODELAY 已开启），
  正常在毫秒级返回；回退路径只把任务投递给后台线程后立即返回。全程不触碰 Android 主线程/UI；
- `AdbConnection` 内部读线程 `adb-reader`（daemon）统一读包，按 `arg1`（本地流 id）分发；
- 写操作由 `writeLock` 串行化；流状态/缓冲区由每流一把锁保护；
- `connect`/`disconnect` 由 `AdbEngine.lock` 串行化，`dispatch` 只读 `volatile connection`，不会被连接操作阻塞；
- 常驻流缓冲区大小为 0（丢弃模式），一次性命令回显上限 512KB；
- 所有网络异常都转成 `lastError` 文案，不向上抛给调用方（`ClickEngine` 契约）。

## 7. 错误文案 / 状态

| 场景 | `getLastError()` / `statusText()` |
| --- | --- |
| 未导入 adbkey | `未导入 adbkey，请先导入电脑上的 adbkey 私钥（~/.android/adbkey）` |
| 设备拒绝认证 | `adbkey 未被授权，请在电脑上确认或重新 adb tcpip` |
| TCP 连不上 | `ADB 连接失败：<原因>` |
| 未连接时 dispatch | `ADB 未连接，请先在「ADB 调试」中连接设备` |
| 连接中途断开 | `ADB 连接已断开：<原因>` |
| 已连接 | `已连接 127.0.0.1:5555` |
| 未连接（已导入 key） | `未连接（已导入 adbkey）` |

## 8. 单元测试（离线 JVM，junit 4.13.2）

`app/src/test/java/com/autoclick/app/engine/adb/`：

| 文件 | 覆盖点 |
| --- | --- |
| `AdbPacketTest`（11 个用例） | 24 字节包头长度/小端序/各字段位置、magic=command^0xFFFFFFFF 且被校验、坏 magic/短包头/负长度报错、checksum 无符号累加与区间校验、完整报文编码、命令名 |
| `AdbKeyParserTest`（11 个用例） | 生成 RSA-2048 → PKCS#8 / PKCS#1 PEM → 解析回私钥 → 用原公钥 SHA1withRSA 验签；CRLF/空白容错；非法/加密/非 RSA 输入拒绝；1024 位拒绝；指纹格式与稳定性；Android 公钥 524 字节结构与 n/n0inv/rr/exponent；AUTH 公钥 payload 末尾 NUL |
| `AdbEngineHandshakeTest`（8 个用例） | 本地 `ServerSocket` 假 adbd（`FakeAdbd`）完成 CNXN→AUTH(TOKEN)→AUTH(SIGNATURE，假设备用公钥真实验签)→CNXN→OPEN/OKAY/WRTE/CLSE；断言 `AdbEngine.connect` 成功、`dispatch` 发出 `"input tap 100 200\n"`；swipe/long-press/wait 映射与随机偏移范围；常驻 shell 不可用时回退 `shell:input tap 7 9`；设备重复下发 TOKEN 时连接失败且文案含「未被授权」并检查 SIGNATURE→RSAPUBLICKEY 顺序；未导入 key 快速失败；端口拒绝；importKeyPem 统一保存 PKCS#8 + 指纹；未连接时 dispatch=false、WAIT=true |

结果：**3 个测试类共 30 个用例全部通过**（JUnit 4.13.2，纯 JVM，无网络/无真机），
且连续执行 5 轮无偶发失败。带构建环境时由 lead 执行
`gradlew.bat :app:testDebugUnitTest` 即可（本 agent 不运行 gradle）。

离线手工验证方式（本次自检所用，classpath 指向 SDK android.jar + junit/hamcrest）：

```bash
javac -encoding UTF-8 -d out -cp android.jar \
  app/src/main/java/com/autoclick/app/{engine/ClickEngine.java,model/ClickAction.java,util/Randomizer.java} \
  app/src/main/java/com/autoclick/app/engine/adb/*.java
javac -encoding UTF-8 -d testOut -cp "out;android.jar;junit.jar;hamcrest.jar" \
  app/src/test/java/com/autoclick/app/engine/adb/*.java
java -cp "out;testOut;android.jar;junit.jar;hamcrest.jar" org.junit.runner.JUnitCore \
  com.autoclick.app.engine.adb.AdbEngineHandshakeTest
```

## 9. 使用步骤（端到端）

1. 手机：开启「开发者选项」与「USB 调试」；
2. 电脑：数据线连接手机并允许 USB 调试授权，执行 `adb tcpip 5555`（adbd 开始监听 5555）；
3. App：在「ADB 调试」对话框里导入电脑上的 adbkey 私钥文件（`~/.android/adbkey`，PEM 文本）；
   - 前提是该电脑的公钥此前已被这台设备授权（USB 调试弹窗勾选过「一律允许」），
     否则设备会弹授权框，或直接拒绝（见第 3 节错误文案）；
4. App：主机 `127.0.0.1`、端口 `5555`，点「连接」；连接成功后 `statusText` 显示「已连接 127.0.0.1:5555」；
5. 选择 ADB 引擎开始连点，`dispatch` 通过常驻 shell 下发 `input tap/swipe`。

## 10. 已知限制与风险

1. **不支持 ADB TLS**：收到 `A_STLS` 直接报错。经典 `adb tcpip 5555` + RSA 认证路径可用；
   Android 11+ 的「无线调试」（pairing/TLS）不走本实现。若设备 adbd 强制 TLS 则连接失败。
2. **只支持 2048 位 RSA adbkey**；4096 位等会提示位数不支持。
3. **依赖「电脑公钥已授权」**：adbkey 私钥导入正确但设备未授权时，只能触发设备端授权弹窗
   （等待上限 20s）或报「未被授权」。真机排查顺序：USB 重新授权 → `adb tcpip 5555` → 重连。
4. **release() 是断开连接**（SPEC 要求）：`ClickerService` 停止/销毁时会调用 `engine.release()`，
   下次开始连点前需要重新 `connect`（集成侧需处理，见与 lead 的沟通）。
5. **常驻 shell 偶发失效**：adb 侧可能关闭交互 shell，此时自动回退为「每条命令单独 OPEN」，
   延迟略高；后台会尝试重建常驻流。
6. **设备重启后 `adb tcpip 5555` 失效**，需要重新在电脑上执行该命令。
7. **`input` 命令**由 shell（uid=2000）执行，个别 ROM 精简掉 `input` 或对后台注入有限制时命令无效；
   本引擎只负责下发，不校验执行结果（常驻流不读回显）。
8. **私有目录密钥安全**：adbkey 私钥等同 shell 级注入能力，仅保存在 App 私有目录；
   App 被 root/备份泄露时存在风险，产品侧需提示用户。
9. 设备端 adbd 监听在本机 5555 端口，App 从 127.0.0.1 连接；部分定制 ROM 对 loopback 连接或
   adbd socket 有额外 SELinux 限制，属于设备侧不可控因素。
