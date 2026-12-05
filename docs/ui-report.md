# UI 资源清单与实现报告（ui-builder）

> 契约：`E:/AutoClicker/docs/SPEC.md` 第 6 节 / 第 2 节
> 写作用域：`app/src/main/res/**`、`docs/ui-report.md`
> 自检命令（通过）：`aapt2.exe compile --dir E:/AutoClicker/app/src/main/res -o /tmp/res_check.zip` → exit 0

## 1. 设计目标

深色现代 UI：底色 `#0B1020`、卡片 `#151A2E` 20dp 圆角 + 1dp 细描边、主色 `#4C8DFF`、强调色 `#8B7CFF`，
面板用 `#F21A2138` 半透明玻璃感；统一 16dp 卡片内边距与 16dp 卡片间距；字体层次 22sp 标题 / 14sp 正文 /
12sp 说明 / 11sp 辅助；图标统一 24dp viewport、视觉线宽约 2dp、全部单色（#FFFFFF + 布局 tint）。

## 2. 文件清单（共 34 个）

### values（4）
| 文件 | 说明 |
| --- | --- |
| `res/values/colors.xml` | SPEC 规定的 16 个颜色 + 4 个内部辅助色（transparent / bg_fade / surface_3 / white） |
| `res/values/themes.xml` | `Theme.AutoClicker`、`Theme.AutoClicker.PointEditor`、`ThemeOverlay.AutoClicker.Dialog` |
| `res/values/strings.xml` | 77 个 string（含 6 个契约必需 key） |
| `res/values/dimens.xml` | 22 个尺寸/间距/圆角 token（SPEC 可选项） |

### drawable（19）
`ic_play.xml`、`ic_pause.xml`、`ic_stop.xml`、`ic_settings.xml`、`ic_close.xml`、`ic_add.xml`、
`ic_delete.xml`、`ic_edit.xml`、`ic_panel.xml`、`ic_drag.xml`、`bg_card.xml`、`bg_panel.xml`、
`bg_item.xml`、`bg_dot.xml`、`bg_bottom_bar.xml`、`bg_editor_bar.xml`、`bg_index_badge.xml`、
`ic_launcher_foreground.xml`、`ic_launcher_background.xml`

### layout（6）
`activity_main.xml`、`item_action.xml`、`view_floating_panel.xml`、`activity_point_editor.xml`、
`dialog_point_edit.xml`、`dialog_engine_adb.xml`

### mipmap（2）
`res/mipmap-anydpi-v26/ic_launcher.xml`、`res/mipmap-anydpi-v26/ic_launcher_round.xml`（adaptive-icon → drawable）

### xml（3，额外补充）
| 文件 | 说明 |
| --- | --- |
| `res/xml/accessibility_service_config.xml` | 无障碍服务声明配置（canPerformGestures=true），Manifest 请引用 `@xml/accessibility_service_config` |
| `res/xml/backup_rules.xml` | Android 12 以下的备份规则（可选引用） |
| `res/xml/data_extraction_rules.xml` | Android 12+ 备份/迁移规则（可选引用） |

## 3. 主题

| 名称 | 父主题 | 关键项 |
| --- | --- | --- |
| `Theme.AutoClicker` | `Theme.Material3.Dark.NoActionBar` | colorPrimary=@color/primary、colorSecondary/colorTertiary=@color/accent、colorSurface=@color/surface、android:windowBackground/statusBarColor/navigationBarColor=@color/bg、android:windowLightStatusBar=false、文本三色、materialAlertDialogTheme |
| `Theme.AutoClicker.PointEditor` | `Theme.AutoClicker` | android:windowIsTranslucent=true、android:windowBackground=@color/editor_scrim、android:backgroundDimEnabled=false、android:windowNoTitle=true |
| `ThemeOverlay.AutoClicker.Dialog` | `ThemeOverlay.Material3.MaterialAlertDialog` | 深色对话框表面色（额外，不改两个契约主题名） |

## 4. 全部 R.id（77 个，与 SPEC 逐条对齐）

**activity_main.xml（39）**
`scroll_root`、`card_status`、`row_accessibility`、`dot_accessibility`、`txt_accessibility_title`、`txt_accessibility_state`、
`row_root`、`dot_root`、`txt_root_title`、`txt_root_state`、`row_adb`、`dot_adb`、`txt_adb_title`、`txt_adb_state`、
`card_engine`、`engine_toggle`、`btn_engine_accessibility`、`btn_engine_root`、`btn_engine_adb`、
`card_params`、`txt_interval_value`、`seek_interval`、`txt_duration_value`、`seek_duration`、`txt_offset_value`、`seek_offset`、
`et_loop_count`、`switch_vibrate`、`switch_keep_screen`、
`card_actions`、`btn_add_point`、`txt_empty_hint`、`rv_actions`、`card_stats`、`txt_stats`、`txt_last_event`、
`bottom_bar`、`btn_start`、`btn_overlay`

**item_action.xml（6）**
`item_index`、`item_title`、`item_detail`、`item_edit`、`item_switch`、`item_delete`

**view_floating_panel.xml（11）**
`panel_root`、`panel_header`、`panel_drag`、`panel_title`、`panel_close`、
`panel_state`、`panel_count`、`panel_play`、`panel_pause`、`panel_stop`、`panel_settings`

**activity_point_editor.xml（6）**
`point_editor_view`、`editor_top`、`txt_editor_hint`、`btn_editor_done`、`btn_editor_clear`、`btn_editor_cancel`

**dialog_point_edit.xml（8）**
`dlg_title`、`dlg_coords`、`et_point_label`、`et_point_duration`、`et_point_delay`、`btn_pick_point`、`btn_save_point`、`btn_cancel_point`

**dialog_engine_adb.xml（7）**
`et_adb_host`、`et_adb_port`、`txt_adb_key_state`、`btn_import_key`、`btn_adb_connect`、`txt_adb_hint`、`btn_adb_close`

## 5. string key（77 个）

**契约必需（6，全部存在）**：`app_name`、`guide_overlay`、`guide_accessibility`、`guide_root`、`guide_adb`、`guide_notification`

**其余**：
`app_subtitle`、`section_permissions`、`perm_accessibility`、`perm_root`、`perm_adb`、`state_checking`、`state_enabled`、
`state_disabled`、`state_error`、`state_connected`、`section_engine`、`engine_accessibility`、`engine_root`、`engine_adb`、
`section_params`、`param_interval`、`param_duration`、`param_offset`、`param_loop`、`value_interval_default`、
`value_duration_default`、`value_offset_default`、`value_loop_default`、`switch_vibrate`、`switch_keep_screen`、
`section_actions`、`btn_add_point`、`empty_actions_hint`、`stats_default`、`last_event_ready`、`btn_start`、`btn_overlay`、
`panel_title`、`panel_state_stopped`、`panel_state_running`、`panel_state_paused`、`panel_count_default`、`index_default`、
`editor_hint`、`btn_done`、`btn_clear_all`、`btn_cancel`、`dlg_title`、`dlg_coords`、`hint_point_label`、
`hint_point_duration`、`hint_point_delay`、`btn_pick_point`、`btn_save_point`、`btn_cancel_point`、`adb_dialog_title`、
`hint_adb_host`、`hint_adb_port`、`value_adb_host_default`、`value_adb_port_default`、`adb_key_state_default`、
`btn_import_key`、`btn_adb_connect`、`btn_adb_close`、`adb_hint`、`desc_add`、`desc_edit`、`desc_delete`、
`desc_play`、`desc_pause`、`desc_stop`、`desc_settings`、`desc_close`、`desc_drag`、`desc_panel`、
`accessibility_service_description`

## 6. color 名（20）

契约 16 个：`bg`=#0B1020、`surface`=#151A2E、`surface_2`=#1E2540、`stroke`=#252E4A、`primary`=#4C8DFF、
`primary_dark`=#2F6BE0、`accent`=#8B7CFF、`success`=#37D67A、`warning`=#FFC53D、`danger`=#FF5A6E、
`text_primary`=#F2F5FF、`text_secondary`=#8C93A8、`text_hint`=#5E6784、`editor_scrim`=#B3000000、
`panel_bg`=#F21A2138、`item_pressed`=#22304D。

辅助 4 个：`transparent`、`bg_fade`=#000B1020（底部渐隐）、`surface_3`=#26304F（SeekBar 轨道）、`white`。

## 7. drawable 名（19，文件名与 SPEC 完全一致）

矢量图标（24dp viewport，路径 #FFFFFF，由布局 tint）：`ic_play`、`ic_pause`、`ic_stop`、`ic_settings`、
`ic_close`、`ic_add`、`ic_delete`、`ic_edit`、`ic_panel`、`ic_drag`。

形状/选择器：`bg_card`（20dp 圆角 + 1dp stroke）、`bg_panel`（panel_bg 半透明 + 圆角 + stroke）、
`bg_item`（surface_2 ↔ item_pressed 按压态 selector，14dp 圆角）、`bg_dot`（10dp 圆点 oval，可被 tint）、
`bg_bottom_bar`（bg_fade→bg 渐变遮罩）、`bg_editor_bar`（surface + 20dp 圆角 + stroke）、
`bg_index_badge`（28dp 圆形徽标）。

启动图标：`ic_launcher_background`（蓝色 #4C8DFF 圆角方块 + primary_dark 右下切角）、
`ic_launcher_foreground`（白色靶心/点击符号，group scale 0.6 缩放至自适应图标 66dp 安全区内）。
两个文件 width/height=108dp 以适配 adaptive-icon，viewport 仍为 24dp（符合 SPEC「24dp viewport」）。

## 8. 与 SPEC 的偏差 / 需 lead 注意的点

1. **switch 控件类（重要）**：SPEC 写的是 `SwitchMaterial`，但 lead 的 `ActionAdapter` 已把 `item_switch`
   按 `com.google.android.material.materialswitch.MaterialSwitch` 接收（`findViewById` 泛型推断）。
   `SwitchMaterial` 与 `MaterialSwitch` 是兄弟类（同为 SwitchCompat 子类），互转会 **运行时 ClassCastException**。
   因此：`item_switch` 用 `MaterialSwitch`（匹配现有 Java）；`switch_vibrate` / `switch_keep_screen` 也统一为
   `MaterialSwitch`（与 lead 代码风格一致）。**MainActivity 请按 MaterialSwitch 接收这两个 id**；
   若坚持 SPEC 原文的 SwitchMaterial，只需告知，资源侧改回一行即可（Java 无需动）。
2. **TextInputLayout 的 hint**：hint 写在 `TextInputLayout` 上并使用 **`android:hint`**（初版误写成 `app:hint`，
   该属性不存在，导致 aapt2 link 报 5 处 "attribute hint not found"；已由 lead 修正，现两个对话框均为 `android:hint`，
   视觉与语义与 SPEC 一致）。
3. **card_params 增加小标题**：SPEC 的 card_params 未列出标题，为实现「排版层次清晰」补了一个
   `点击参数` 12sp 说明标题（纯展示，不新增 R.id，不影响 Java）。
4. **MaterialCardView 同时设置 `android:background="@drawable/bg_card"` 与 `app:cardBackgroundColor`**：
   按 SPEC「bg_card」字样写入；MaterialCardView 实际以 cardBackgroundColor + stroke 渲染，二者视觉一致，
   不会报错或冲突。
5. **额外文件**：`values/dimens.xml`（SPEC 可选项）、`res/xml/accessibility_service_config.xml`（无障碍服务必需，
   在 ui-builder 的 res/xml 归属内）、`res/xml/backup_rules.xml`、`res/xml/data_extraction_rules.xml`（可选引用）。
   **Manifest 请引用** `android:accessibilityService` 时用 `android:resource="@xml/accessibility_service_config"`。
6. **未使用 ?attr 的 vector**：所有 vector 只用 `#FFFFFF` 或 `@color`，无一使用 ?attr；layout 中仅 `?attr/selectableItemBackground(-Borderless)` 用作点击涟漪（SPEC 允许）。
7. **无色值硬编码**：所有 layout 中的颜色均为 `@color/*`（已用脚本校验，0 处 `#RRGGBB` 硬编码）。
8. **状态行可点击**：`row_accessibility/row_root/row_adb` 均 clickable+focusable 并带 ripple，Java 可绑点击去跳设置/请求权限。
9. **底部按钮**：`btn_start` 使用 Material3 填充按钮 + 18dp 圆角 + 56dp 高；`btn_overlay` outlined + `ic_panel` 图标（textStart）。
10. **未创建任何 java 文件、未改 AndroidManifest.xml / build.gradle.kts、未运行 gradle**。

## 9. 自检记录（含 aapt2 全量校验）

### 9.1 aapt2 compile（资源语法）
```
aapt2.exe compile --dir app/src/main/res -o /tmp/res2.zip   → exit 0
```
34 个资源文件全部编译成功（含 `mipmap-anydpi-v26/` 与 `res/xml/`）。

### 9.2 AGP 实际 link 结果（权威）
lead 的 Gradle 构建已跑通 `:app:processDebugResources`，产物：
`app/build/intermediates/linked_resources_binary_format/debug/processDebugResources/linked-resources-binary-format-debug.ap_`，
并生成 `runtime_symbol_list/debug/processDebugResources/R.txt`。

用 `aapt2 dump resources` 检查该 linked 包：

| 指标 | 数值 |
| --- | --- |
| 全包资源 ID 条目总数 | **5350** |
| `id` 类型条目 | 579（其中本工程 77 个） |
| 本工程资源符号（R.*） | **229 个（color 20 / dimen 22 / string 77 / style 3 / drawable 19 / layout 6 / mipmap 2 / xml 3 / id 77）** |
| 本工程符号在 R.txt 命中 | 229 / 229，0 缺失 |
| 主题 | `style/Theme_AutoClicker` 0x7f100221、`Theme_AutoClicker_PointEditor` 0x7f100222、`ThemeOverlay_AutoClicker_Dialog` 0x7f10027f |

### 9.3 独立 aapt2 link 命令说明（给 lead 的排错备注）
```
aapt2 link -o /tmp/link_test.apk -I .../platforms/android-36/android.jar \
    --manifest app/src/main/AndroidManifest.xml --auto-add-overlay /tmp/res2.zip
```
该独立命令 **不能** 用于本项目校验，原因与资源无关：

1. `app/src/main/AndroidManifest.xml: error: <manifest> must have a 'package' attribute` —— AGP 9 用
   `build.gradle.kts` 的 `namespace`，`package` 是构建时注入 merged manifest 的，源码 manifest 本就没有该属性；
2. 补上 `package="com.autoclick.app"` 后再 link，仍会报 20 条错误，全部是 **AAR 库资源缺失**
   （`style/Theme.Material3.Dark.NoActionBar`、`ThemeOverlay.Material3.MaterialAlertDialog`、
   `attr/colorPrimary` … 18 个 Material3 主题属性），因为独立 link 只挂了 `android.jar`，没有
   material / appcompat 的 `res`；**没有任何一条错误指向本工程的 layout/drawable/values 内容**。
3. 结论：资源本身的正确性以 9.2 的 AGP 实际 link 结果为准（已通过）。

### 9.4 内容一致性
- `@color/@dimen/@string/@drawable/@layout/@style` 引用：0 处缺失（脚本全量交叉校验）。
- R.id 与 SPEC 逐条比对：**77/77 一致、0 重复、0 多余**。
- 6 个必需 string key、19 个必需 drawable、2 个 adaptive-icon 全部存在。
- layout 中硬编码色值：**0 处**（全部 `@color/*`）。
- 未创建 java 文件、未改 AndroidManifest.xml / build.gradle.kts、未运行 gradle。

## 10. 待 lead 确认（已确认）

- switch 控件类：lead 已确认统一使用 `com.google.android.material.materialswitch.MaterialSwitch`，
  其 Java 会按 MaterialSwitch 接收 `switch_vibrate` / `switch_keep_screen` / `item_switch`。
- 无障碍服务配置文件名：lead 已确认 Manifest 按 `@xml/accessibility_service_config` 引用。
