# AutoClicker 代码审查报告（运行时缺陷与安全风险）

- 审查对象：E:/AutoClicker（Java / AGP 9.0.1 / minSdk 26 / targetSdk 36 / compileSdk 36）
- 审查范围：app/src/main/java/**（23 个源文件，约 4500 行）、app/src/main/AndroidManifest.xml、res/layout 全部 6 个布局、res/values（colors/dimens/strings/themes）、res/xml、app/build.gradle.kts、根 build.gradle.kts/gradle.properties/settings.gradle.kts、docs/SPEC.md
- 审查方式：只读静态审查 + 全量资源引用交叉核对 + 构建产物核对（verify.log: BUILD SUCCESSFUL，仅 deprecation 警告）。未修改任何源码，未运行 gradle。
- 结论摘要：未发现 findViewById 类型不匹配 / 缺失 R.id / 明显 ClassCastException；未发现主线程 Root、ADB 阻塞（均已异步化）；ADB 协议字节序、magic、checksum、AUTH 流程、mincrypt 公钥结构实现正确。**最高风险集中在 ClickerService 的前台服务契约（有必崩路径）与三引擎"假成功"导致的空转/漏点，其次是坐标跨分辨率、targetSdk 36 大屏旋转与 edge-to-edge。**
- 分级：P0 必崩/必败；P1 明显功能缺陷；P2 健壮性/体验。

---

## P0（必崩 / 必败）

### P0-1 空点位时未调用 startForeground 就 stopSelf → 系统抛 RemoteServiceException（崩溃）
- 位置：app/src/main/java/com/autoclick/app/service/ClickerService.java:112-120（startClicking 的空动作分支）、配合 :138、:348-354；调用方 MainActivity.java:512-519（ContextCompat.startForegroundService）
- 问题：ACTION_START 走到 ClickerService.onStartCommand:87-90 后，若 profile.actions 为空，代码执行 ClickerRuntime.setState(ERROR) 后直接 stopSelf() 返回，**从未调用 startForeground()**。该服务是用 startForegroundService() 拉起的，Android 在服务被销毁时会校验"是否调用过 startForeground"，未调用则抛出 RuntimeException: Context.startForegroundService() did not then call Service.startForeground()（Android 12+ 为 ForegroundServiceDidNotStartInTimeException / RemoteServiceException），应用进程崩溃。
- 触发路径：MainActivity.startClicking 在 :481-485 先判断 actions 非空，但从判断到服务 onStartCommand 之间用户可删除全部点位（删除按钮/编辑页返回后清空/切换方案）；也存在于任何以空 profile 调 ACTION_START 的入口（悬浮面板 onPanelStart、通知/外部 Intent）。
- 修复建议：① onStartCommand 收到 ACTION_START 后**立即** startForeground（可用"正在启动"通知），再做参数校验与错误分支；② ERROR 分支也先 startForegroundSafe(...) 再 stopSelf；③ startClicking 入口对 null/空 actions 统一走"startForeground → 写 ERROR 状态 → stopSelf"路径。
- 影响：必崩（系统级异常，用户看到应用闪退，且被系统计入崩溃统计）。

### P0-2 startForeground 异常被完全吞掉，服务在无前台状态下继续运行 → 5 秒后同样必崩
- 位置：ClickerService.java:333-346（startForegroundSafe 双重 catch 只写日志）、:348-354（startForegroundSafely）
- 问题：startForegroundSafe 第一次失败后重试的仍是同一个调用（注释以为"个别 ROM 不接受 vector 图标"，但 ic_play 是合法小图标，真正失败原因通常是类型/权限/渠道），两次都失败时只写 ClickerRuntime 日志；此时 active=true、sRunning=true、调度循环照常运行，但服务没有前台状态，系统 5 秒后抛 "did not then call Service.startForeground" 崩溃。且用户界面仍显示"运行中"，无法感知。
- 修复建议：失败分支必须 active=false、ClickerRuntime.setState(ERROR) + 可见错误提示、stopSelf()，并临时降低为 START_NOT_STICKY；API 34+ 改用 ServiceCompat.startForeground(this, id, notif, type)；同时把异常类型与 reason 打到 lastMessage 便于定位。
- 影响：必崩（部分 ROM/权限异常场景），且当前实现让问题静默化。

---

## P1（明显功能缺陷）

### P1-1 重复 ACTION_START 产生多条 tick 链，点击频率翻倍
- 位置：ClickerService.java:128-146、:216（worker.postDelayed 前没有清理旧回调）
- 问题：startClicking 没有先 worker.removeCallbacksAndMessages(null) 也没有 active 的 CAS 防重入。快速双击"开始连点"（按钮状态在 onStartCommand 之前仍是 IDLE，MainActivity.java:367-374 会重复下发 START）、或面板/通知同时触发 START 时，会启动两条（或多条）tick 循环，点击频率成倍增加，clickCount/loopCount 统计错乱。
- 修复建议：startClicking 开头用 synchronized + active 判断（或在 onStartCommand 里 ACTION_START 时若已 active 直接忽略/先 reset）；无条件先 removeCallbacksAndMessages(null) 再 post。
- 影响：用户可感知的"点了两倍""循环次数不对"。

### P1-2 循环次数统计依赖"下一次索引为 0"，禁用项/等待动作下会误判
- 位置：ClickerService.java:197-204、:225-238
- 问题：wrapped = (actionIndex == 0) 只在"每次下一目标恰好是 0 号"时判定一轮结束。若存在禁用动作（nextEnabledAction 会跳跃）或列表首位被禁用，wrapped 判定会提前/延后，loopCount 把"多执行一个动作"当成一轮，循环少点/多点；若全部动作被禁用则直接停止（合理），但部分禁用时轮次语义错误。
- 修复建议：维护"本轮已执行启用动作数"与"启用动作总数"，达到总数时轮次 +1；或按 enabledActions() 的索引计数。
- 影响：循环次数（有限循环）不准确，属核心功能缺陷。

### P1-3 无障碍引擎异步 dispatch 后无条件 return true，失败/取消永不可知，且不串行
- 位置：AutoClickAccessibilityService.java:109-128（非主线程 post 后 return true）、AccessibilityEngine.java:41-61、ClickerService.java:169-195（失败计数依赖 dispatch 返回值）
- 问题：worker 线程调用 tap/longPress/swipe 时，dispatch() 把 dispatchGesture 投递到主线程就立即返回 true，dispatchGesture 的真实返回值、GestureResultCallback 的 onCancelled 全被丢弃。后果：① failStreak 永不触发（:180-187），无障碍服务被系统关闭/手势被拦截时仍显示"运行中、已点击 N 次"；② refs/research.md 已指出"上一手势未结束就下发新的会被取消"，而间隔下限 10ms（MainActivity.java:260）远小于按住时长 60ms，高频下大量手势被取消 = 漏点；③ 主线程 Runnable 无上限排队。
- 修复建议：dispatchGesture 传入 GestureResultCallback，用 onCompleted/onCancelled 驱动下一次调度（串行队列）；至少在主线程同步调用并返回真实 boolean，把失败写入 ClickerRuntime.log。
- 影响：免 Root 主引擎"点了没反应"且用户无任何错误提示，属最关键的用户体验/功能缺陷。

### P1-4 服务被系统杀死/任务划掉后 ClickerRuntime 状态不复位，UI 永久显示"运行中"
- 位置：ClickerService.java:100-108（onDestroy 只清 active/sRunning）、未实现 onTaskRemoved
- 问题：onDestroy 不 setState(IDLE)、不清 startedAt/clickCount；进程仍在时（例如 ROM 回收服务、stopService），UI/悬浮面板继续显示运行中、开始按钮显示"停止连点"，用户必须先点停止再开始；点击计数与 elapsed 也停在旧值。
- 修复建议：onDestroy 里 ClickerRuntime.get().setState(IDLE)、log("服务已结束")；重写 onTaskRemoved 明确策略（停止并提示，或保活）。
- 影响：状态机与服务实际脱节，用户误判"还在点"。

### P1-5 非 active 状态下 ACTION_STOP 不 stopSelf，服务与资源常驻空转
- 位置：ClickerService.java:256-279（:276-278 仅在 wasActive 时 stopSelf）
- 问题：面板/通知在空闲时点停止（或 ACTION_STOP 在服务已停止后到达），onStartCommand 会把服务拉起来执行 stopClicking，wasActive=false → 不 stopSelf，于是 HandlerThread、Root 常驻 su、ADB 连接一直存活；结合 :524（MainActivity.stopClicking 用 startService）在后台可能抛异常被 catch 吞掉，行为不确定。
- 修复建议：ACTION_STOP 分支无条件 stopSelf()（或 stopSelfResult(startId)）；MainActivity.stopClicking 对"服务本就没运行"直接返回。
- 影响：后台常驻、耗电、Root/ADB 权限会话残留。

### P1-6 调度间隔未扣除/兼容手势时长，无障碍高频必然手势覆盖
- 位置：ClickerService.java:206-216、Randomizer.nextDelayMs（util/Randomizer.java:24-29）、MainActivity.java:256-264
- 问题：除 swipe/long-press 外，tap 的 delay 只按 interval+actionDelay+jitter 计算，没考虑 tapDurationMs/手势取消；interval 下限 10ms 而默认按住 60ms，无障碍引擎会持续下发互相覆盖的手势。Root/ADB 的 input 进程本身 100-700ms（research.md 实测），10ms 间隔只会让命令无限积压（见 P1-9/P1-10）。
- 修复建议：对所有引擎 delay = max(delay, action.durationMs + 20)；UI 对 interval 给出按引擎的建议下限（无障碍≥按住时长+20ms，ADB≥150ms）并提示；ADB 回退路径限制在途命令数。
- 影响：核心点击节拍失真、漏点、命令队列膨胀。

### P1-7 Root 常驻 shell 只写不校验，失败静默；回退路径同步阻塞 6 秒
- 位置：RootEngine.java:87-110、:204-235
- 问题：常驻 shell 路径 write 成功即 return true，不判断 input 是否真正执行（su 被撤销、SELinux/ROM 拦截都静默成功），failStreak 无法触发；回退路径 execSu(cmd, 6000) 在调度线程同步等待，最长 6 秒/次，点击节奏完全失真且与 release() 的锁语义不一致（fallback 不在 lock 内）。
- 修复建议：常驻 shell 每次命令追加哨兵（如 "input tap x y; echo __OK$?"）并读取结果（或至少异步读取 lastOutput 并校验）；回退路径投递到独立有界线程池，调度线程不阻塞。
- 影响：Root 模式"显示成功但没点"，且循环严重卡顿。

### P1-8 Root 可用性永久缓存，撤销 root 后仍显示"已授权 root"
- 位置：RootEngine.java:27-28、:66-84
- 问题：rootAvailable 检测一次后永久缓存，无失效/重检；root 被 Magisk 撤销或 shell 失效后 UI 仍是"已授权 root"，主界面 :496-501 只依赖 hasRootCached 放行，用户看到成功状态却点不动。
- 修复建议：dispatch 写失败/进程退出时清空缓存并异步重检；状态文案区分"已授权/检测中/已失效"。

### P1-9 ADB 常驻流只写 socket 就返回成功，无 OKAY 流控与结果校验
- 位置：AdbEngine.java:116-156、AdbConnection.java:270-284、AdbStream.java:167-183
- 问题：写 WRTE 后不等待 OKAY（协议流控应答）就 return true；input 执行失败（小米未开"USB 调试（安全设置）"→ INJECT_EVENTS 被拒、ROM 精简 input）不可知；高频写入依赖内核缓冲，且没有"写入窗口"概念。ADR 协议本身允许不等待 OKAY，但 adbd 的接收窗口语义在长时间高频下会失去反馈。
- 修复建议：常驻流按 OKAY 节流（收到上一次 OKAY 再发下一条，带超时）；周期性执行 echo 探活；失败时置 lastError 并让 dispatch 返回 false。
- 影响：ADB 引擎静默空转；失败原因只能靠猜。

### P1-10 ADB 回退路径使用无界队列，RejectedExecutionException 分支是死代码
- 位置：AdbEngine.java:55-59（newSingleThreadExecutor = 无界 LinkedBlockingQueue）、:408-422、:424-441
- 问题：每次命令回退只投递线程池，dispatch 立即返回 true；ADB 每条命令 100-700ms，若常驻流失效/变慢，队列无限增长（内存 + 延迟无上限），"ADB 命令队列已满"永远不会触发；scheduleShellReopen 与命令回退共用同一单线程，重建流时所有命令被阻塞。
- 修复建议：改为有界队列（如 32），满时丢弃并计失败/自动降频；流重建使用独立线程；回退路径同时更新 ClickerRuntime 状态。
- 影响：ADB 模式在异常场景内存/延迟失控。

### P1-11 ADB 连接线程持有 Activity 引用，回调可能在 Activity 销毁后触碰已失效视图
- 位置：MainActivity.java:598-633（connectAdb 里 new Thread 使用 MainActivity.this；runOnUiThread 回调 updateAdbKeyState/refreshStatus/Toast）
- 问题：连接最长 8s TCP + 20s 握手 + 5s shell，期间用户退出 Activity 或对话框已被替换，回调仍会执行：操作已 dismiss 的 adbKeyStateView、向已销毁 Activity 弹 Toast（低概率 NPE/WindowLeaked）。无线程取消。
- 修复建议：用 EngineManager（applicationContext）获取引擎；回调前 isFinishing()/isDestroyed() 判断；用局部 final 视图引用而不是 Activity 字段。
- 影响：生命周期竞态、日志/崩溃上报噪音。

### P1-12 坐标只在编辑保存时按 DisplayMetrics 做一次 clamp，加载/下发不校验；旋转与多分辨率必偏
- 位置：ClickAction.java:91-101、MainActivity.java:660-669（sanitize 用 getResources().getDisplayMetrics）、Profile.java:135-177（fromJson 不做坐标清洗）、ClickerService.java:220-223（只 sanitize duration）
- 问题：点位是屏幕绝对像素，存盘时没有记录分辨率/方向；sanitize 的 max 来自 getResources().getDisplayMetrics()，在分屏/多窗口/targetSdk 36 平板下并不等于真实屏幕像素；加载后与下发前不做任何校验。换机、旋转（Android 16 对 sw≥600dp 大屏忽略 screenOrientation=portrait，见 P1-13）、导航栏模式变化后，坐标越界或偏移；dispatchGesture/input 对越界坐标直接失败或点到别处。
- 修复建议：ClickAction/Profile 增加 screenW/screenH/rotation 元数据，加载时按比例换算并 UI 提示"检测到分辨率变化，建议重新落点"；下发前用 WindowMetrics 真实屏幕尺寸 clamp；sanitize 不要用 DisplayMetrics。
- 影响：核心点位功能在常见设备/场景下失效（点错位置）。

### P1-13 targetSdk 36 大屏忽略 screenOrientation，旋转后点位/悬浮窗坐标失效
- 位置：AndroidManifest.xml:24-41（screenOrientation="portrait"）、MainActivity 无 onConfigurationChanged 处理、FloatingPanel.java:32-39
- 问题：Android 16 对 targetSdk 36 的大屏（sw≥600dp：平板/折叠屏展开）忽略方向限制，Activity 会旋转；点位为竖屏绝对坐标、悬浮窗位置也是绝对像素且无边界 clamp，旋转后按钮布局与坐标全部错位。
- 修复建议：资源加 layout-land 或自适应；坐标使用归一化比例或记录 rotation；悬浮窗位置按屏幕尺寸 clamp 并支持贴边。
- 影响：平板/折叠屏上页面错乱、点位点空。

### P1-14 Release 签名密钥与口令硬编码在仓库
- 位置：app/build.gradle.kts:17-23、keystore/autoclicker.jks（仓库内）
- 问题：storePassword/keyPassword 明文、keystore 文件入库；任何拿到仓库的人都能签发出可升级覆盖的 release APK；口令弱。
- **已修复（v1.2.0 之后）**：签名信息改由根目录 `keystore.properties` 或环境变量 `KEYSTORE_*` 读取，`keystore/` 与 `*.jks` 已加入 `.gitignore`，仓库不再包含任何密钥或口令。
- 修复建议：口令改从环境变量/CI secret 注入，keystore 不入库（或加密存储），改用强口令并轮换；发布构建增加签名校验。
- 影响：供应链/分发安全（高风险，虽非运行时缺陷）。

### P1-15 targetSdk 36 强制 edge-to-edge，主界面仅靠 fitsSystemWindows 未做 insets 适配
- 位置：res/layout/activity_main.xml:2-8（fitsSystemWindows=true）、:551-560（bottom_bar paddingBottom=24dp）、res/values/themes.xml:19-20（statusBarColor/navigationBarColor 在 35+ 已废弃无效）
- 问题：targetSdk ≥ 35/36 强制 edge-to-edge 后，系统栏颜色属性失效，若根布局的 fitsSystemWindows 未按 WindowInsets 生效，底部按钮会被手势导航栏遮挡/压住；顶部标题可能顶到状态栏。需真机验证（Pixel/小米手势导航）。
- 修复建议：使用 WindowCompat.setDecorFitsSystemWindows(window,false) + ViewCompat.setOnApplyWindowInsetsListener 给根布局/底部栏加 padding；删除无效的 statusBarColor 依赖。
- 影响：主操作按钮被系统栏遮挡（无法点击开始）。

---

## P2（健壮性 / 体验）

1. res/xml/accessibility_service_config.xml 与 AutoClickAccessibilityService.java:58-64：在 onServiceConnected 里改 getServiceInfo() 副本的 flags 但从未 setServiceInfo()，FLAG_REQUEST_FILTER_KEY_EVENTS 实际无效；config 也未声明 canRequestFilterKeyEvents。建议删除或正确 setServiceInfo。
2. AccessibilityEngine.java:28-31 / AutoClickAccessibilityService.java:34-52：服务"已开启但未连接"也被判为可用，开始后 5 次失败才停。建议 isAvailable 区分"已开启/连接中/未开启"，start 前提示。
3. AutoClickAccessibilityService.java:78-88：服务被系统关闭/重建后无 UI 通知与自动恢复；运行中点击应感知 onUnbind 并暂停调度（当前靠连续失败兜底）。
4. ClickerService.java:297-310：SCREEN_DIM_WAKE_LOCK 已废弃且固定 6 小时后失效；到期后屏幕熄灭、注入被拦截。建议改用 setKeepScreenOn 或 PARTIAL_WAKE_LOCK + 到期重取 + 状态提示。
5. ClickerService.java:380-398：worker 线程每 500ms Notify 一次（频率偏高）；lastNotifyAt 节流与 1s tick 不一致，可只在计数变化时更新。
6. ClickerService.java:219-223：只 sanitize duration，未 clamp 坐标（来自被篡改 prefs 时 input/手势越界失败）。建议下发前 clamp 到真实屏幕。
7. ClickerService.java:337-345：startForeground 失败回退到系统图标的思路错误（vector 小图标 API 26+ 完全支持），真正原因被掩盖。
8. ClickerService.java:45、:65-67、:51：sRunning/isRunning() 只写不读、mainHandler 未使用，属死代码（易误导后续维护）。
9. ClickerService.java 与 SPEC 第 5 节差异：SPEC 要求 stop 时 engine.release()，当前有意不释放（:263-264 注释），导致 Root su shell/ADB socket 常驻到进程结束，后台耗电与权限会话残留。建议空闲超时后释放或提供"断开"入口。
10. FloatingPanel.java:70-80、:106-134：FLAG_LAYOUT_NO_LIMITS + 保存坐标无边界 clamp，旋转/分辨率变化后面板可完全跑到屏幕外，用户再也找不到；建议按屏幕尺寸 clamp 并吸附边缘。
11. FloatingPanel.java:150-160 + MainActivity.java:151-157：面板在 MainActivity.onDestroy 才 hide，任务被划掉/Activity 被回收时会话面板消失而服务仍在，只剩通知可停；建议面板改由服务或独立 WindowManager 持有，并与 Activity 解耦。
12. FloatingPanel.java:60-91：使用 Activity 作为 overlay 的 Context，Activity 销毁前没 hide 会泄漏 Window；虽然 onDestroy 兜底，仍建议 applicationContext + 独立管理。
13. MainActivity.java:91-95、:151-157：adbDialog 未在 onDestroy dismiss，adbHostEdit/adbKeyStateView 指向旧 Activity 的 View（WindowLeaked 警告 + 回调写旧视图）。
14. MainActivity.java:207-230：pick 模式若返回的 actions 为空（用户清空后"完成"），仍提示"坐标已更新"；pickingForAction/编辑状态未进 onSaveInstanceState，进程回收后丢失（profile 已 onPause 存盘，可接受）。
15. MainActivity.java:410-425：seekInterval 上限 2000（+10=2010ms）而 Profile.intervalMs 上限 600000，加载 >2010 的方案会被静默截断并覆盖保存；seekDuration 上限 1000 与 Profile 60000 不一致；seekOffset 上限 200 与 Profile 500 不一致。
16. MainActivity.java:496-501：用中文字符串 "检测中…" 比较 statusText 判断状态，脆弱；建议 RootEngine 暴露枚举状态。
17. MainActivity.java:285-303 与 :735-742：etLoopCount 的 TextWatcher 已维护 loopCount，saveProfileFromUi 又解析一次；输入非法时 loopCount 被重置为 0（用户输入 "12a" 会变成无限循环）——建议 inputType/number 校验并提示非法。
18. MainActivity.java:552-568：悬浮窗权限跳转返回后仅靠 onResume 刷新，未判断用户是否真的授权成功（canDrawOverlays 二次校验已在 panel.show 内，可接受）；未处理 ROM 跳转失败兜底到应用详情页（research.md 第 5 节坑 9 同类）。
19. Profile.java:75-92：normalize() 对 WAIT 动作 durationMs<=0 会用 tapDurationMs 覆盖（等待 60ms 而非 1000ms）；未校验 action.type 范围（越界值在引擎 default 分支按 TAP 执行）；建议按类型给默认值并 clamp type。
20. Profile.java:98-133、:135-177：toJson 忽略 JSONException 后仍返回可能不完整的 JSON；fromJson 只捕获 JSONException，动作 type 越界不校验。建议写失败返回 null 并记录/提示，解析后统一 sanitize。
21. Store.java:26-30：apply() 异步，MainActivity.onPause 保存后进程若立即被杀可能丢最后一次修改（点位/参数）；建议生命周期关键保存用 commit()（数据量小），或集中到单写线程。当前未发现跨线程写（服务不写 Store），但后续勿在 Service 里直接写。
22. PointEditorActivity.java:31-47：使用已废弃的 setSystemUiVisibility（targetSdk 36 上沉浸式行为不保证），建议 WindowInsetsControllerCompat；坐标本身仍全屏绝对（decorFitsSystemWindows=false），该点是正确的。
23. PointEditorActivity.java:57-79：pick 模式下若点击位置靠近已有点，会被 PointEditorView 先判为"选中/双击删除"而不触发 onAdd，无法在已有点附近重新选点；"清空全部"（:100-106）无二次确认，误触后点"完成"即覆盖主界面方案。
24. PointEditorActivity.java:82-84：onMove 回调只是 profile.normalize()，没有即时持久化；依赖"完成"返回——用户习惯性按返回键会丢失拖动结果（未处理 onBackPressed）。
25. ActionAdapter.java:63-68：在 CheckedChange 回调里立即 notifyItemChanged(pos)，极端情况下与 RecyclerView 布局计算同帧（"Cannot call this method while RecyclerView is computing a layout"）；建议 post 到下一帧。
26. MainActivity.java:427-435：refreshPointList 用 notifyDataSetChanged 全量刷新（列表通常不大，可接受）；但 actions 为可变共享列表，编辑对话框直接改对象，建议 copy-on-edit。
27. AndroidManifest.xml:14-22：allowBackup=true；backup_rules.xml/data_extraction_rules.xml 仅 include sharedpref，因此 filesDir/adbkey.pem 不会被云备份/迁移带出（该点是正确的）；usesCleartextTraffic=true 对原始 socket 无影响，可删除以减少误读。
28. build.gradle.kts:46-49：lint abortOnError=false、checkReleaseBuilds=false，会放过 NewApi/权限类问题（例如未来在低版本调用 34+ API）；建议至少 checkReleaseBuilds=true + baseline。
29. AdbConnection.java:202-255：握手总超时 20s，但"允许 USB 调试"系统弹窗常需用户手工确认 >20s → 误报认证失败；建议放宽（如 60s）或分阶段提示"请在手机上点允许"。
30. AdbConnection.java:224-226：不支持 A_STLS。Android 11+「无线调试」配对（TLS）必然失败，只能走 adb tcpip 5555；错误文案需明确引导（当前已提示，可补充文档链接）。
31. AdbConnection.java:144-159、:93-127：connect 持 stateLock 做最长 ~28s 的阻塞握手，期间 disconnect()/重复 connect 被阻塞；目前调用方均在工作线程，未造成 ANR，但建议握手移出锁或先关旧连接再在锁外握手（避免未来在 UI 线程误用）。
32. AdbEngine.java:196-216：connect 成功但 openPersistentShell 失败时 lastError 被清空且返回 true，UI 显示"已连接"但 command 全走慢回退；建议在 statusText 标注"已连接（回退模式）"。
33. AdbEngine.java:320-334、:363-381：keyFingerprint 在 MainActivity 主线程（showAdbDialog）触发 loadKey（PEM 解析 + RSA 构造），文件 IO/解析在 UI 线程；数据量小但建议移到后台。
34. MainActivity.java:479-520：POST_NOTIFICATIONS 请求与 startForegroundService 同一帧发起，首次运行时前台通知不会显示（权限未决）；建议先请求授权，在 ActivityResult 回调里再启动，或至少提示"通知被拒不影响运行"。
35. ClickerService.java:413（execFallback/updateNotification）与 :390-391 的异常 catch 全部静默，建议记录 lastError 便于用户反馈。

---

## 明确核对通过的项（避免误报 / 供回归参考）

1. **资源 ID / 类型**：对 23 个 Java 文件提取全部 R.id（63 个）、R.layout（6）、R.color（8）、R.string（6）、R.drawable 引用，与 res/layout 内 @+id 全量交叉比对——**全部存在、无缺失**。MainActivity 的 MaterialButton/MaterialSwitch/TextInputEditText、ActionAdapter 的 MaterialSwitch、FloatingPanel 的 ImageButton/ImageView、PointEditorView 自定义 View 与布局声明类型**完全匹配**，未发现 ClassCastException。
   - 注意：SPEC 第 6 节原文写的是 "SwitchMaterial"，而实际布局用的是 com.google.android.material.materialswitch.MaterialSwitch，代码 import 的也是 MaterialSwitch——三者当前一致；**若后续把布局改回 SwitchMaterial（androidx.appcompat.widget）而代码不跟着改，MainActivity.java:173-174 与 ActionAdapter.java:99 会立即 ClassCastException**，这是本项目最容易被改坏的耦合点。
2. **构建**：verify.log 显示 BUILD SUCCESSFUL（debug 单测 + release assemble），仅 deprecation 警告；R 类完整，无资源链接错误。
3. **ADB 协议实现**：24 字节小端包头、magic=command^0xFFFFFFFF 且接收强校验、checksum 为逐字节无符号累加（与 adb apacket checksum 一致，字段虽名 crc32）、OKAY/WRTE/CLSE 的 arg0=本地 id / arg1=对端 id 语义、AUTH(TOKEN)→SIGNATURE→(再 TOKEN)→RSAPUBLICKEY 流程、SHA1withRSA 签名、mincrypt RSAPublicKey 结构（len/n0inv/n/rr/exponent 小端）与指纹——逐项核对**正确**；adb-protocol-notes.md 记录已与真实 adbkey.pub 逐字节比对通过。
4. **命令注入**：Root/ADB 的 input 命令只拼接 int 坐标（ClickAction 字段为 int，JSON 用 optInt），没有外部可控字符串进入 shell；host 仅作为 InetSocketAddress 参数——**无命令注入面**。
5. **主线程阻塞**：Root 检测走 EngineManager 的 engine-check 单线程（MainActivity.java:361、:395 → EngineManager.java:58-60），ADB connect 走 "adb-connect" 线程（MainActivity.java:616），未发现主线程网络/root/长循环阻塞。
6. **前台服务声明**：manifest 的 specialUse + FOREGROUND_SERVICE_SPECIAL_USE + PROPERTY_SPECIAL_USE_FGS_SUBTYPE、API≥34 的 startForeground(type)、通知渠道创建、PendingIntent FLAG_IMMUTABLE|UPDATE_CURRENT、通知"暂停/停止"动作——**声明与用法正确**，问题只在 P0 的调用时机/失败处理。
7. **密钥存储**：adbkey.pem 在 filesDir，backup 规则只 include sharedpref（不会被云备份/换机迁移带出），setReadable 收紧到 owner——符合要求；allowBackup=true 对 profile 的备份风险低。
8. **数据层**：Store 只在主线程写入（MainActivity/FloatingPanel），未发现多线程写 SharedPreferences；Profile.fromJson **永不返回 null**，MainActivity.onPointEditorResult 的 edited 无 NPE 风险；JSON 解析异常已捕获。

---

## 建议修复顺序（先做 P0/P1 前 5 项）

1. P0-1 / P0-2：重构 ClickerService 的 startForeground 契约（onStartCommand 第一件事就是 startForeground；任何错误分支先 startForeground 再 stopSelf；失败必须停服务并可见报错）。
2. P1-1 / P1-2：startClicking 防重入 + 循环计数按启用动作数重写。
3. P1-3：无障碍 dispatchGesture 改为回调驱动/串行 + 真实返回值。
4. P1-4 / P1-5：onDestroy 复位运行时状态 + ACTION_STOP 无条件 stopSelf + onTaskRemoved。
5. P1-12 / P1-13 / P1-15：坐标元数据（分辨率+方向）+ 旋转/大屏适配 + insets 适配（targetSdk 36 必做）。
6. P1-14：签名口令/keystore 移出仓库（发布前必做）。

**建议真机回归矩阵**：Pixel Android 15/16（edge-to-edge + FGS 类型 + 大屏）、小米 Android 14（USB 调试安全设置 / MILI 后台限制）、折叠屏展开（rotation 忽略）、手势导航栏机型（insets）、锁屏/息屏、无障碍被系统关闭后恢复、ADB 常驻流断开回退、连续快速双击开始。
