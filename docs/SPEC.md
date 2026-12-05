# 自动连点器 (AutoClicker) — 项目规范 / 协作契约 v1.0

> 这是唯一权威契约。所有协作 Agent 必须严格遵守本文件的文件名、类名、资源 ID、接口签名。
> 项目根目录（Windows）：E:\AutoClicker   （bash 路径 /e/AutoClicker）
> 所有文件必须放在 E 盘项目内，不得写到 C 盘项目目录。

## 1. 环境
- Android SDK: C:\Users\ASUS1\AppData\Local\Android\Sdk （platform android-36, build-tools 36.0.0）
- Gradle 9.1.0（wrapper 已就绪，dist 已缓存）+ AGP 9.0.1（已缓存），JDK 17
- 构建命令（仅 lead 执行，其他 Agent 禁止运行 gradle，避免锁冲突）：
  `cd /e/AutoClicker && export JAVA_HOME="C:/Program Files/Eclipse Adoptium/jdk-17.0.21.9-hotspot" && cmd //c "gradlew.bat :app:assembleDebug --console=plain"`
- 应用包名 / namespace: com.autoclick.app，minSdk 26，targetSdk 36，Java 17，仅 Java（禁止 Kotlin）。
- 禁止新增 Gradle 依赖（现有：appcompat 1.7.0, material 1.12.0, constraintlayout 2.1.4, recyclerview 1.3.2, core 1.13.1, junit 4.13.2 test）。
- 应用为深色主题中文 UI。文案用中文。

## 2. 产品功能（已定稿，不要扩权）
自动连点器：支持三种执行引擎（无障碍 / Root / ADB），支持多点位序列循环点击、滑动、长按、等待，
支持悬浮窗控制面板、点位可视化编辑、参数调节（间隔/按压时长/随机偏移/随机抖动/循环次数）、前台服务保持运行。

## 3. 文件归属（谁写谁的文件，禁止越界写）
- lead：所有 java 除 engine/adb/**；AndroidManifest.xml；build 文件；集成与构建。
- ui-builder：仅 app/src/main/res/** 下所有资源（layout/drawable/values/mipmap/xml），不得写 java。
- adb-engineer：仅 app/src/main/java/com/autoclick/app/engine/adb/** 与 app/src/test/java/com/autoclick/app/engine/adb/**，以及 docs/adb-protocol-notes.md。
- researcher：仅 docs/research.md。
- doc-writer：仅 README.md / docs/使用说明.md / tools/**。

## 4. Java 公共契约（lead 已实现，其他 Agent 直接使用，不要修改）
### com.autoclick.app.engine.ClickEngine
```java
public interface ClickEngine {
    String id();
    String label();
    boolean isAvailable(Context context);
    String statusText(Context context);
    boolean dispatch(ClickAction action, int randomOffsetPx); // 同步返回是否已成功触发（无障碍为已下发）
    void release();
}
```
### com.autoclick.app.model.ClickAction
字段：int id; int type; String label; int x,y,x2,y2; int durationMs; int delayMs; boolean enabled;
常量：TYPE_TAP=0（单击）、TYPE_SWIPE=1（滑动）、TYPE_LONG_PRESS=2（长按）、TYPE_WAIT=3（等待）。
### com.autoclick.app.model.Profile
字段：String name, engineId("accessibility"|"root"|"adb"); int intervalMs=100, tapDurationMs=60, randomOffsetPx=0,
randomJitterMs=0, loopCount=0, startDelayMs=1500; boolean vibrate=true, showFloatingPanel=true;
List<ClickAction> actions; String adbHost="127.0.0.1"; int adbPort=5555;
### com.autoclick.app.service.ClickerRuntime（单例，UI 与 Service 通信）
```java
public static ClickerRuntime get();
public enum State { IDLE, RUNNING, PAUSED, ERROR }
public State getState(); public int getClickCount(); public long getStartedAt(); public String getLastMessage(); public int getCurrentIndex();
public void addListener(Listener l); public void removeListener(Listener l);
public interface Listener { void onRuntimeChanged(); }
public void log(String msg); // 同时更新 lastMessage 并通知监听者
```
### com.autoclick.app.service.ClickerService
Intent action 常量：ACTION_START="com.autoclick.app.START"（extra KEY_PROFILE=Profile JSON 字符串）、ACTION_STOP、ACTION_PAUSE、ACTION_RESUME、ACTION_TOGGLE。
### 引擎实现类（lead 实现 2 个，adb-engineer 实现 1 个）
- com.autoclick.app.engine.AccessibilityEngine（包无障碍服务 + 手势）
- com.autoclick.app.engine.RootEngine（su + input 命令）
- com.autoclick.app.engine.adb.AdbEngine（adb-engineer 实现）
### com.autoclick.app.service.AutoClickAccessibilityService
静态：get()、isServiceEnabled(Context)、isReady()；实例方法 tap(x,y,durationMs)、swipe(x1,y1,x2,y2,durationMs)、longPress(x,y,durationMs)。

## 5. ADB 引擎详细契约（adb-engineer 必读）
包 com.autoclick.app.engine.adb，必须实现：
```java
public class AdbEngine implements ClickEngine {
    public static final String ID = "adb";
    public AdbEngine(Context context);
    public boolean connect(String host, int port);   // 阻塞，可在工作线程调用；成功 true
    public void disconnect();
    public boolean isConnected();
    public String getLastError();
    public boolean hasKey();
    public boolean importKeyPem(String pemText);     // 支持 PKCS#8 "BEGIN PRIVATE KEY" 与 PKCS#1 "BEGIN RSA PRIVATE KEY"
    public String keyFingerprint();                  // 如 "SHA256:ab12cd34"（公钥模数 SHA-256 前 8 字节 hex）
    // ClickEngine: id()->"adb"; label()->"ADB 模式"; isAvailable(ctx)->isConnected();
    // statusText(ctx)-> 未连接/已连接 host:port/错误原因
    // dispatch(action, randomOffsetPx): TYPE_TAP → "input tap x y"；TYPE_LONG_PRESS → "input swipe x y x y duration"；
    //   TYPE_SWIPE → "input swipe x1 y1 x2 y2 duration"；TYPE_WAIT → 直接 true；失败返回 false 并设置 lastError。
    // release() 断开连接。
}
```
要求：
1. 纯 Java 实现 ADB 主机协议（CNXN/AUTH/OPEN/OKAY/WRTE/CLSE，magic 异或 0xFFFFFFFF，小端序，24 字节头）。
2. 认证：设备下发 AUTH(TOKEN)，使用导入的 RSA 私钥做 SHA1withRSA 签名后回 AUTH(SIGNATURE)；若设备直接 CNXN 则跳过。
3. 连接目标默认 127.0.0.1:5555（设备执行过 adb tcpip 5555 后 adbd 监听本机端口），支持 LAN IP。
4. 命令执行优先保持一个常驻 "shell:" 流（OPEN 一次，反复 WRTE 命令并读回显），失败时回退为每条命令单独 OPEN shell:<cmd>。
5. 密钥存储：context.getFilesDir()/adbkey.pem；不得依赖 android.util.Base64（用 java.util.Base64，便于 JVM 单测）。
6. 单测（app/src/test/java/com/autoclick/app/engine/adb/）：
   - AdbPacketTest：24 字节包头编码/解码、magic 校验、checksum 计算；
   - AdbKeyParserTest：程序生成 RSA 密钥对 → 转 PEM 两种格式 → 解析回私钥 → 用公钥验签；
   - AdbEngineHandshakeTest：本地 ServerSocket 假 adbd 完成 CNXN→AUTH(TOKEN)→AUTH(SIGNATURE)→CNXN→OPEN/OKAY/WRTE/CLSE，
     断言 AdbEngine 能连接并发送 "input tap 100 200\n"。
7. 不得修改本包之外的文件；不得运行 gradle 构建（编译由 lead 统一执行）。可用 javac 单独做语法自检（classpath 指向 SDK android.jar + 项目源码）。
8. 在线程安全上：connect/disconnect 加锁；dispatch 与 UI 线程隔离；不抛异常给调用方。

## 6. UI 资源契约（ui-builder 必读）
必须创建/覆盖以下资源（ID 与主题名不可改动，Java 代码已按此引用）。

### values/colors.xml
bg=#0B1020, surface=#151A2E, surface_2=#1E2540, stroke=#252E4A, primary=#4C8DFF, primary_dark=#2F6BE0,
accent=#8B7CFF, success=#37D67A, warning=#FFC53D, danger=#FF5A6E, text_primary=#F2F5FF,
text_secondary=#8C93A8, text_hint=#5E6784, editor_scrim=#B3000000, panel_bg=#F21A2138, item_pressed=#22304D。

### values/themes.xml
- Theme.AutoClicker（parent=Theme.Material3.Dark.NoActionBar）：colorPrimary/colorSecondary/colorSurface/android:windowBackground=@color/bg/android:statusBarColor=@color/bg/android:navigationBarColor=@color/bg/android:windowLightStatusBar=false
- Theme.AutoClicker.PointEditor（parent=Theme.AutoClicker）：android:windowIsTranslucent=true, android:windowBackground=@color/editor_scrim, android:backgroundDimEnabled=false, android:windowNoTitle=true
- 可另加 ThemeOverlay 但不得改名上面两个。

### values/strings.xml（必须包含且 key 精确）
app_name=自动连点器, guide_overlay, guide_accessibility, guide_root, guide_adb, guide_notification,
其余界面文案随意（中文）。
### values/dimens.xml 可选。

### drawable（文件名精确，Java 会按名引用）
ic_play.xml, ic_pause.xml, ic_stop.xml, ic_settings.xml, ic_close.xml, ic_add.xml, ic_delete.xml, ic_edit.xml,
ic_panel.xml, ic_drag.xml, bg_card.xml, bg_panel.xml, bg_item.xml, bg_dot.xml, bg_bottom_bar.xml, bg_editor_bar.xml, bg_index_badge.xml,
ic_launcher_foreground.xml, ic_launcher_background.xml（均 vector drawable，风格：蓝色圆角方块 + 白色点击/靶心符号）
mipmap-anydpi-v26/ic_launcher.xml 与 ic_launcher_round.xml（adaptive-icon，引用上面两个 drawable）。
所有 vector 必须 24dp viewport，颜色用 #FFFFFF 或引用 color（不要在 vector 里用 ?attr）。

### layout/activity_main.xml
根 FrameLayout(background=@color/bg)：
- androidx.core.widget.NestedScrollView id=scroll_root (match_parent, fillViewport=true, paddingBottom=140dp)
  - LinearLayout vertical padding=16dp
    - TextView 「自动连点器」大字（22sp bold text_primary），下方 TextView 副标题「免 Root · 无障碍 / Root / ADB 三引擎」
    - MaterialCardView id=card_status（bg_card, cardCornerRadius=20dp, cardElevation=0, strokeColor=@color/stroke, strokeWidth=1dp）
      - LinearLayout vertical padding=16dp：
        - TextView 「权限与引擎状态」小标题（12sp text_secondary, letterSpacing 0.08）
        - LinearLayout id=row_accessibility horizontal paddingV=10dp clickable focusable：
            View id=dot_accessibility 10dp x 10dp marginEnd=10dp background=@drawable/bg_dot
            TextView id=txt_accessibility_title 「无障碍服务」weight=1
            TextView id=txt_accessibility_state 「检测中…」
        - 同样结构 id=row_root(dot_root,txt_root_title「Root 权限」,txt_root_state)
        - 同样结构 id=row_adb(dot_adb,txt_adb_title「ADB 调试」,txt_adb_state)
    - MaterialCardView id=card_engine（同样卡片样式）：
      - LinearLayout vertical padding=16dp：TextView 「执行引擎」；com.google.android.material.button.MaterialButtonToggleGroup id=engine_toggle（singleSelection=true, selectionRequired=true）内三个 MaterialButton：id=btn_engine_accessibility 「无障碍」、id=btn_engine_root 「Root」、id=btn_engine_adb 「ADB」
    - MaterialCardView id=card_params：
      - LinearLayout vertical padding=16dp：
        - Row horizontal：TextView「点击间隔」weight1 + TextView id=txt_interval_value「100 ms」
        - SeekBar id=seek_interval max=2000 progress=100 marginBottom=8dp
        - Row：TextView「按压时长」weight1 + TextView id=txt_duration_value「60 ms」
        - SeekBar id=seek_duration max=1000 progress=60
        - Row：TextView「随机偏移」weight1 + TextView id=txt_offset_value「0 px」
        - SeekBar id=seek_offset max=200 progress=0
        - Row：TextView「循环次数（0=无限）」weight1 + EditText id=et_loop_count（number，width 80dp，text「0」，gravity end）
        - SwitchMaterial id=switch_vibrate「点击震动」textColor=text_primary
        - SwitchMaterial id=switch_keep_screen「保持屏幕常亮」
    - MaterialCardView id=card_actions：
      - LinearLayout vertical padding=16dp：
        - Row：TextView「点击点位」weight1 + MaterialButton id=btn_add_point「＋ 添加点位」(style outlined, small)
        - TextView id=txt_empty_hint「还没有点位，点「添加点位」后在屏幕上落点」
        - androidx.recyclerview.widget.RecyclerView id=rv_actions (wrap_content, nestedScrollingEnabled=false)
    - MaterialCardView id=card_stats：
      - LinearLayout vertical padding=16dp：TextView id=txt_stats「已点击 0 次 · 运行 0:00」；TextView id=txt_last_event「就绪」 (12sp text_secondary)
- FrameLayout id=bottom_bar (layout_gravity=bottom, background=@drawable/bg_bottom_bar, padding 16dp, paddingBottom 24dp)
  - LinearLayout horizontal：
    - MaterialButton id=btn_start「开始连点」weight=1 height=56dp textSize=16sp cornerRadius=18dp
    - MaterialButton id=btn_overlay「悬浮窗」width=110dp height=56dp（style outlined，icon=@drawable/ic_panel，iconGravity=textStart）

### layout/item_action.xml
根 LinearLayout horizontal（background=@drawable/bg_item, padding 12dp, gravity center_vertical, minHeight=64dp）：
- TextView id=item_index（28dp x 28dp 圆形背景 bg_index_badge, center, gravity center, textSize 12sp）
- LinearLayout vertical weight=1 marginStart=12dp：TextView id=item_title（14sp text_primary）；TextView id=item_detail（11sp text_secondary）
- ImageButton id=item_edit（32dp, ic_edit, background null）
- SwitchMaterial id=item_switch（marginStart=8dp）
- ImageButton id=item_delete（32dp, ic_delete）

### layout/view_floating_panel.xml
根 LinearLayout vertical id=panel_root（wrap_content, background=@drawable/bg_panel, padding 12dp, elevation 8dp）：
- LinearLayout horizontal id=panel_header（gravity center_vertical）：ImageView id=panel_drag（20dp, ic_drag）；TextView id=panel_title「自动连点器」weight=1 textSize 13sp；ImageView id=panel_close（20dp, ic_close）
- LinearLayout horizontal marginTop 6dp：TextView id=panel_state「已停止」weight=1 textSize 12sp text_secondary；TextView id=panel_count「0 次」textSize 12sp primary
- LinearLayout horizontal marginTop 8dp gravity center：ImageButton id=panel_play（40dp, ic_play）、ImageButton id=panel_pause（40dp, ic_pause）、ImageButton id=panel_stop（40dp, ic_stop）、ImageButton id=panel_settings（40dp, ic_settings）
  （按钮之间 marginStart 6dp，background 用 ?attr/selectableItemBackgroundBorderless，tint text_primary）

### layout/activity_point_editor.xml
根 FrameLayout(background=@color/editor_scrim)：
- com.autoclick.app.ui.PointEditorView id=point_editor_view (match_parent)
- 顶部 LinearLayout id=editor_top（horizontal, background=@drawable/bg_editor_bar, padding 12dp, margin 16dp, gravity center_vertical）：
    TextView id=txt_editor_hint「轻点屏幕落点 · 拖动圆点移动 · 双击圆点删除」weight=1 textSize 12sp
    MaterialButton id=btn_editor_done「完成」
- 底部 LinearLayout（horizontal, gravity center, margin 16dp, layout_gravity=bottom）：
    MaterialButton id=btn_editor_clear「清空全部」(outlined)、MaterialButton id=btn_editor_cancel「取消」marginStart 12dp

### layout/dialog_point_edit.xml
根 LinearLayout vertical padding=20dp：
- TextView id=dlg_title「编辑点位」18sp bold
- TextView id=dlg_coords「坐标 (0, 0)」12sp text_secondary marginTop 4dp
- TextInputLayout（style Widget.Material3.TextInputLayout.OutlinedBox）内 TextInputEditText id=et_point_label hint「备注（可选）」marginTop 12dp
- Row：TextInputLayout weight1（hint「按住时长 ms」）内 TextInputEditText id=et_point_duration（number）；TextInputLayout weight1 marginStart 12dp（hint「动作后延迟 ms」）内 TextInputEditText id=et_point_delay
- Row marginTop 16dp：MaterialButton id=btn_pick_point「重新选点」(outlined weight1)、MaterialButton id=btn_save_point「保存」(weight1 marginStart 12dp)、MaterialButton id=btn_cancel_point「取消」(text style weight1)

### layout/dialog_engine_adb.xml
根 LinearLayout vertical padding=20dp：
- TextView「连接 ADB（adb tcpip 5555）」16sp bold
- Row marginTop 12dp：TextInputLayout weight2（hint「主机」）内 TextInputEditText id=et_adb_host text=127.0.0.1；TextInputLayout weight1 marginStart 8dp（hint「端口」）内 TextInputEditText id=et_adb_port text=5555
- TextView id=txt_adb_key_state「未导入 adbkey」12sp text_secondary marginTop 8dp
- Row marginTop 8dp：MaterialButton id=btn_import_key「导入 adbkey」(outlined weight1)、MaterialButton id=btn_adb_connect「连接」(weight1 marginStart 12dp)
- TextView id=txt_adb_hint 帮助文字（11sp text_hint, lineSpacing 4dp）：「1) 手机开启开发者选项与无线调试 / USB 调试；2) 电脑执行 adb tcpip 5555；3) 把电脑上的 adbkey 私钥导入；4) 连接 127.0.0.1:5555。」
- MaterialButton id=btn_adb_close「关闭」(text style, gravity end)

### 其他
- 不允许硬编码颜色在 layout 里（用 @color）；文本可用 @string 或直接中文（若直接中文请确保可编译）。
- 所有 layout 必须能通过 aapt2 编译；不要使用不存在的 style/attr。
- 不要创建 java 文件、不要改 AndroidManifest、不要跑 gradle。
- 完成后写 docs/ui-report.md：列出创建的每个文件、所有 R.id、使用的 string key、drawable 名。
