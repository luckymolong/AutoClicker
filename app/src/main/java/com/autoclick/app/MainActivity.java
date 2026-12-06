package com.autoclick.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.autoclick.app.engine.EngineManager;
import com.autoclick.app.engine.adb.AdbEngine;
import com.autoclick.app.engine.adb.shizuku.ShizukuUtil;
import com.autoclick.app.model.ActionGroup;
import com.autoclick.app.model.ClickAction;
import com.autoclick.app.model.GroupStore;
import com.autoclick.app.model.Profile;
import com.autoclick.app.model.Store;
import com.autoclick.app.service.ClickerRuntime;
import com.autoclick.app.service.ClickerService;
import com.autoclick.app.ui.ActionAdapter;
import com.autoclick.app.ui.FloatingPanel;
import com.autoclick.app.ui.GroupAdapter;
import com.autoclick.app.ui.GroupPickAdapter;
import com.autoclick.app.util.Utils;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.Locale;

/** 主界面：权限状态、引擎选择、参数调节、点位列表、开始/停止、悬浮窗。 */
public class MainActivity extends AppCompatActivity implements FloatingPanel.Controller {

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private Profile profile;
    private ActionAdapter adapter;
    private GroupAdapter groupAdapter;
    private java.util.List<ActionGroup> groups = new java.util.ArrayList<>();
    private RecyclerView rvGroups;
    private TextView txtGroupsEmpty;
    private String runningGroupId;

    private RecyclerView recyclerView;
    private TextView txtInterval;
    private TextView txtDuration;
    private TextView txtOffset;
    private TextView txtStats;
    private TextView txtLastEvent;
    private TextView txtEmptyHint;
    private SeekBar seekInterval;
    private SeekBar seekDuration;
    private SeekBar seekOffset;
    private EditText etLoopCount;
    private MaterialSwitch switchVibrate;
    private MaterialSwitch switchKeepScreen;
    private MaterialButton btnStart;
    private MaterialButton btnStop;
    private MaterialButton btnOverlay;
    private MaterialButtonToggleGroup engineToggle;
    private View rowAccessibility;
    private View rowRoot;
    private View rowAdb;
    private View dotAccessibility;
    private View dotRoot;
    private View dotAdb;
    private TextView txtAccessibilityState;
    private TextView txtRootState;
    private TextView txtAdbState;

    private FloatingPanel panel;
    private boolean suppressEngineCallback = false;
    private boolean rootCheckRequested = false;
    /** 悬浮窗曾因系统拒绝/异常显示失败时，停止自动重试，避免每次恢复前台都重复报错 */
    private boolean panelAutoShowDisabled = false;
    private boolean statsTickerRunning = false;

    private ActivityResultLauncher<Intent> overlayLauncher;
    private ActivityResultLauncher<Intent> pointEditorLauncher;
    private ActivityResultLauncher<String[]> keyImportLauncher;
    private ActivityResultLauncher<String> notificationLauncher;

    private AlertDialog adbDialog;
    private EditText adbHostEdit;
    private EditText adbPortEdit;
    private TextView adbKeyStateView;
    private TextView txtShizukuState;
    private com.google.android.material.button.MaterialButton btnShizukuRequest;
    private ClickAction pickingForAction;

    private final ClickerRuntime.Listener runtimeListener = this::refreshRuntimeUi;

    private final Runnable statsTicker = new Runnable() {
        @Override
        public void run() {
            ClickerRuntime.State state = ClickerRuntime.get().getState();
            if (state == ClickerRuntime.State.RUNNING) {
                updateStatsText();
                mainHandler.postDelayed(this, 1000L);
                statsTickerRunning = true;
            } else {
                statsTickerRunning = false;
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        profile = Store.load(this);
        // 换机 / 分辨率变化时按比例换算历史点位
        Utils.adaptProfileToScreen(this, profile);
        bindViews();
        setupLaunchers();
        setupShizukuPermissionListener();
        setupEngineToggle();
        setupSeekBars();
        setupSwitches();
        setupPointList();
        setupGroupList();
        setupStatusRows();
        setupButtons();
        panel = new FloatingPanel(this, this);
        applyProfileToUi();
        refreshRuntimeUi();
        ClickerRuntime.get().addListener(runtimeListener);
        refreshStatus();
    }

    /** 前台兜底通道：卡死时在界面里连按 4 下音量键同样触发强杀。 */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (com.autoclick.app.service.EmergencyKill.onActivityKey(this, event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ClickerRuntime.State state = ClickerRuntime.get().getState();
        if ((state == ClickerRuntime.State.RUNNING || state == ClickerRuntime.State.PAUSED)
                && !ClickerService.isRunning()) {
            // 服务进程已结束（被杀 / 停止），同步复位 UI 状态
            ClickerRuntime.get().reset();
        }
        refreshStatus();
        if (!panelAutoShowDisabled && profile.showFloatingPanel && Settings.canDrawOverlays(this)) {
            if (!panel.show()) {
                panelAutoShowDisabled = true;
                profile.showFloatingPanel = false;
                saveProfileFromUi();
            }
        }
        updateOverlayButton();
        refreshRuntimeUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        saveProfileFromUi();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        ClickerRuntime.get().removeListener(runtimeListener);
        if (adbDialog != null && adbDialog.isShowing()) {
            try {
                adbDialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        adbHostEdit = null;
        adbPortEdit = null;
        adbKeyStateView = null;
        txtShizukuState = null;
        btnShizukuRequest = null;
        try {
            rikka.shizuku.Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener);
        } catch (Throwable ignored) {
        }
        if (panel != null) panel.hide();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 初始化

    private void bindViews() {
        recyclerView = findViewById(R.id.rv_actions);
        txtInterval = findViewById(R.id.txt_interval_value);
        txtDuration = findViewById(R.id.txt_duration_value);
        txtOffset = findViewById(R.id.txt_offset_value);
        txtStats = findViewById(R.id.txt_stats);
        txtLastEvent = findViewById(R.id.txt_last_event);
        txtEmptyHint = findViewById(R.id.txt_empty_hint);
        seekInterval = findViewById(R.id.seek_interval);
        seekDuration = findViewById(R.id.seek_duration);
        seekOffset = findViewById(R.id.seek_offset);
        etLoopCount = findViewById(R.id.et_loop_count);
        switchVibrate = findViewById(R.id.switch_vibrate);
        switchKeepScreen = findViewById(R.id.switch_keep_screen);
        btnStart = findViewById(R.id.btn_start);
        btnStop = findViewById(R.id.btn_stop);
        btnOverlay = findViewById(R.id.btn_overlay);
        engineToggle = findViewById(R.id.engine_toggle);
        rowAccessibility = findViewById(R.id.row_accessibility);
        rowRoot = findViewById(R.id.row_root);
        rowAdb = findViewById(R.id.row_adb);
        dotAccessibility = findViewById(R.id.dot_accessibility);
        dotRoot = findViewById(R.id.dot_root);
        dotAdb = findViewById(R.id.dot_adb);
        txtAccessibilityState = findViewById(R.id.txt_accessibility_state);
        txtRootState = findViewById(R.id.txt_root_state);
        txtAdbState = findViewById(R.id.txt_adb_state);
        rvGroups = findViewById(R.id.rv_groups);
        txtGroupsEmpty = findViewById(R.id.txt_groups_empty);
    }

    private void setupLaunchers() {
        overlayLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    refreshStatus();
                    if (!panelAutoShowDisabled && Settings.canDrawOverlays(this)) {
                        if (!panel.show()) {
                            panelAutoShowDisabled = true;
                        }
                    }
                    updateOverlayButton();
                });
        pointEditorLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), this::onPointEditorResult);
        keyImportLauncher = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), this::onKeyFilePicked);
        notificationLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                });
    }

    // ------------------------------------------------------------------ Shizuku 权限

    private final rikka.shizuku.Shizuku.OnRequestPermissionResultListener shizukuPermissionListener =
            (requestCode, grantResult) -> {
                if (requestCode != ShizukuUtil.REQUEST_CODE) return;
                boolean granted = grantResult == PackageManager.PERMISSION_GRANTED;
                Utils.toast(this, granted
                        ? getString(R.string.shizuku_granted)
                        : getString(R.string.shizuku_denied));
                refreshShizukuState();
                refreshStatus();
            };

    private void setupShizukuPermissionListener() {
        try {
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(shizukuPermissionListener);
        } catch (Throwable ignored) {
        }
    }

    /** 刷新 ADB 对话框里的 Shizuku 授权状态。 */
    private void refreshShizukuState() {
        if (txtShizukuState == null || btnShizukuRequest == null) return;
        AdbEngine adb = EngineManager.get(this).adb();
        ShizukuUtil.State state = adb.getShizukuState();
        switch (state) {
            case READY:
                txtShizukuState.setText(R.string.shizuku_state_ready);
                txtShizukuState.setTextColor(ContextCompat.getColor(this, R.color.success));
                btnShizukuRequest.setEnabled(false);
                btnShizukuRequest.setText(R.string.shizuku_state_ready);
                break;
            case NO_PERMISSION:
                txtShizukuState.setText(R.string.shizuku_state_running);
                txtShizukuState.setTextColor(ContextCompat.getColor(this, R.color.warning));
                btnShizukuRequest.setEnabled(true);
                btnShizukuRequest.setText(R.string.btn_shizuku_request);
                break;
            case NOT_RUNNING:
            default:
                txtShizukuState.setText(R.string.shizuku_state_not_running);
                txtShizukuState.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
                btnShizukuRequest.setEnabled(true);
                btnShizukuRequest.setText(R.string.btn_shizuku_request);
                break;
        }
    }

    private void onPointEditorResult(ActivityResult result) {
        if (result.getResultCode() != RESULT_OK || result.getData() == null) {
            pickingForAction = null;
            return;
        }
        String json = result.getData().getStringExtra(PointEditorActivity.RESULT_PROFILE);
        Profile edited = Profile.fromJson(json);
        if (pickingForAction != null) {
            if (!edited.actions.isEmpty()) {
                ClickAction last = edited.actions.get(edited.actions.size() - 1);
                pickingForAction.x = last.x;
                pickingForAction.y = last.y;
                saveProfileFromUi();
                refreshPointList();
                Utils.toast(this, "坐标已更新");
            } else {
                Utils.toast(this, "未选择位置，坐标保持不变");
            }
            pickingForAction = null;
        } else {
            profile.actions.clear();
            profile.actions.addAll(edited.actions);
            saveProfileFromUi();
            refreshPointList();
            Utils.toast(this, "已保存 " + profile.actions.size() + " 个点位");
        }
    }

    private void onKeyFilePicked(Uri uri) {
        if (uri == null) return;
        String pem = Utils.readText(this, uri);
        if (pem == null || pem.trim().isEmpty()) {
            Utils.toast(this, "读取 adbkey 失败");
            return;
        }
        AdbEngine adb = EngineManager.get(this).adb();
        boolean ok = adb.importKeyPem(pem);
        updateAdbKeyState(adb);
        Utils.toast(this, ok ? "adbkey 导入成功" : "adbkey 解析失败：" + adb.getLastError());
    }

    private void setupEngineToggle() {
        engineToggle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked || suppressEngineCallback) return;
            profile.engineId = engineIdOf(checkedId);
            saveProfileFromUi();
            if (Profile.ENGINE_ADB.equals(profile.engineId) && !EngineManager.get(this).adb().isConnected()) {
                showAdbDialog();
            }
        });
    }

    private void setupSeekBars() {
        seekInterval.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int interval = progress + 10;
                profile.intervalMs = interval;
                txtInterval.setText(interval + " ms");
            }
        });
        seekDuration.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int duration = Math.max(1, progress);
                profile.tapDurationMs = duration;
                txtDuration.setText(duration + " ms");
            }
        });
        seekOffset.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                profile.randomOffsetPx = progress;
                txtOffset.setText(progress + " px");
            }
        });
    }

    private void setupSwitches() {
        switchVibrate.setOnCheckedChangeListener((buttonView, isChecked) -> profile.vibrate = isChecked);
        switchKeepScreen.setOnCheckedChangeListener((buttonView, isChecked) -> profile.keepScreenOn = isChecked);
        etLoopCount.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                try {
                    String text = s.toString().trim();
                    profile.loopCount = parseLoopCount(text);
                } catch (Exception ignored) {
                    profile.loopCount = 0;
                }
            }
        });
    }

    private void setupPointList() {
        adapter = new ActionAdapter(profile.actions, new ActionAdapter.Callback() {
            @Override
            public void onEdit(ClickAction action, int position) {
                showPointDialog(action);
            }

            @Override
            public void onDelete(ClickAction action, int position) {
                new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle("删除点位")
                        .setMessage("确定删除「" + action.title() + "」吗？")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (d, w) -> {
                            profile.actions.remove(action);
                            refreshPointList();
                            saveProfileFromUi();
                        })
                        .show();
            }

            @Override
            public void onToggle(ClickAction action, int position, boolean enabled) {
                action.enabled = enabled;
                saveProfileFromUi();
            }

            @Override
            public void onReorderRequested() {
                // 暂不支持拖拽排序
            }
        });
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setAdapter(adapter);
        recyclerView.setNestedScrollingEnabled(false);
        recyclerView.setItemAnimator(null);
    }

    // ------------------------------------------------------------------ 点位集合

    private void setupGroupList() {
        groups = GroupStore.load(this);
        groupAdapter = new GroupAdapter(groups, new GroupAdapter.Callback() {
            @Override
            public void onRun(ActionGroup group) {
                ClickerRuntime.State state = ClickerRuntime.get().getState();
                if (state == ClickerRuntime.State.RUNNING || state == ClickerRuntime.State.PAUSED) {
                    if (group.id.equals(runningGroupId)) {
                        // 正在运行的就是这个集合：再次点击视为停止
                        stopClicking();
                        return;
                    }
                    new MaterialAlertDialogBuilder(MainActivity.this)
                            .setTitle("切换集合")
                            .setMessage("当前正在连点，是否停止并运行集合「" + group.name + "」？")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("切换", (d, w) -> {
                                stopClicking();
                                mainHandler.postDelayed(() -> startClicking(group, group.name), 250L);
                            })
                            .show();
                    return;
                }
                startClicking(group, group.name);
            }

            @Override
            public void onRename(ActionGroup group) {
                showRenameGroupDialog(group);
            }

            @Override
            public void onDelete(ActionGroup group) {
                new MaterialAlertDialogBuilder(MainActivity.this)
                        .setTitle("删除集合")
                        .setMessage("确定删除集合「" + group.name + "」吗？（不会删除原有点位）")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除", (d, w) -> {
                            GroupStore.remove(MainActivity.this, group.id);
                            groups = GroupStore.load(MainActivity.this);
                            refreshGroupList();
                            Utils.toast(MainActivity.this, "已删除集合");
                        })
                        .show();
            }
        });
        rvGroups.setLayoutManager(new LinearLayoutManager(this));
        rvGroups.setAdapter(groupAdapter);
        rvGroups.setNestedScrollingEnabled(false);
        rvGroups.setItemAnimator(null);
        refreshGroupList();
    }

    private void refreshGroupList() {
        if (groupAdapter != null) groupAdapter.notifyDataSetChanged();
        boolean empty = groups == null || groups.isEmpty();
        if (txtGroupsEmpty != null) txtGroupsEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (rvGroups != null) rvGroups.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (groupAdapter != null) {
            groupAdapter.setRunningId(ClickerService.isRunning() ? runningGroupId : null);
        }
    }

    /** 打包集合：勾选若干点位 → 命名 → 保存。 */
    private void showCreateGroupDialog() {
        if (profile.actions.isEmpty()) {
            Utils.toast(this, "请先添加至少一个点位");
            launchPointEditor(false);
            return;
        }
        View view = getLayoutInflater().inflate(R.layout.dialog_create_group, null);
        TextView hint = view.findViewById(R.id.txt_group_dialog_hint);
        final android.widget.EditText nameEdit = view.findViewById(R.id.et_group_name);
        RecyclerView pickList = view.findViewById(R.id.rv_group_pick);
        hint.setText(getString(R.string.group_select_hint) + "（共 " + profile.actions.size() + " 个）");
        nameEdit.setText("集合 " + (groups.size() + 1));

        final boolean[] checked = new boolean[profile.actions.size()];
        final java.util.List<ClickAction> snapshot = new java.util.ArrayList<>();
        for (ClickAction a : profile.actions) snapshot.add(a.copy());
        final GroupPickAdapter pickAdapter = new GroupPickAdapter(snapshot, checked);
        pickList.setLayoutManager(new LinearLayoutManager(this));
        pickList.setAdapter(pickAdapter);

        new MaterialAlertDialogBuilder(this)
                .setView(view)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存集合", (d, w) -> {
                    java.util.List<ClickAction> picked = new java.util.ArrayList<>();
                    for (int i = 0; i < snapshot.size(); i++) {
                        if (checked[i]) picked.add(snapshot.get(i).copy());
                    }
                    if (picked.isEmpty()) {
                        Utils.toast(this, "请至少勾选一个点位");
                        return;
                    }
                    String name = nameEdit.getText() == null ? "" : nameEdit.getText().toString().trim();
                    if (name.isEmpty()) name = "集合 " + (groups.size() + 1);
                    ActionGroup group = new ActionGroup(
                            "g" + System.currentTimeMillis(), name, System.currentTimeMillis());
                    group.actions.addAll(picked);
                    GroupStore.add(this, group);
                    groups = GroupStore.load(this);
                    refreshGroupList();
                    Utils.toast(this, "已保存集合「" + name + "」（" + picked.size() + " 个点位）");
                })
                .show();
    }

    private void showRenameGroupDialog(ActionGroup group) {
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setText(group.name);
        input.setSingleLine(true);
        int pad = Utils.dp(this, 20);
        input.setPadding(pad, pad, pad, pad);
        new MaterialAlertDialogBuilder(this)
                .setTitle("重命名集合")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String name = input.getText() == null ? "" : input.getText().toString().trim();
                    if (name.isEmpty()) {
                        Utils.toast(this, "名称不能为空");
                        return;
                    }
                    for (ActionGroup g : groups) {
                        if (g.id.equals(group.id)) {
                            g.name = name;
                        }
                    }
                    GroupStore.save(this, groups);
                    refreshGroupList();
                })
                .show();
    }

    private void setupStatusRows() {
        rowAccessibility.setOnClickListener(v -> {
            if (EngineManager.get(this).accessibility().isAvailable(this)) {
                Utils.toast(this, "无障碍服务已开启");
            } else {
                showGuide(R.string.guide_accessibility, () -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Exception e) {
                        Utils.toast(this, "无法打开无障碍设置");
                    }
                });
            }
        });
        rowRoot.setOnClickListener(v -> {
            rootCheckRequested = false;
            Utils.toast(this, "正在检测 Root…");
            EngineManager.get(this).checkRootAsync(() -> runOnUiThread(this::refreshStatus));
        });
        rowAdb.setOnClickListener(v -> showAdbDialog());
    }

    private void setupButtons() {
        // 主按钮语义：空闲→开始；运行中→暂停；已暂停→继续（停止用独立按钮）
        btnStart.setOnClickListener(v -> {
            ClickerRuntime.State state = ClickerRuntime.get().getState();
            if (state == ClickerRuntime.State.RUNNING || state == ClickerRuntime.State.PAUSED) {
                togglePause();
            } else {
                startClicking();
            }
        });
        btnStop.setOnClickListener(v -> stopClicking());
        btnOverlay.setOnClickListener(v -> togglePanel());
        findViewById(R.id.btn_add_point).setOnClickListener(v -> showAddActionDialog());
        findViewById(R.id.btn_create_group).setOnClickListener(v -> showCreateGroupDialog());
    }

    /** 暂停 / 继续（通过服务 ACTION_TOGGLE，与悬浮窗、通知栏使用同一套状态）。 */
    private void togglePause() {
        if (!ClickerService.isRunning()) {
            // 服务已不在（被系统回收等），复位状态避免界面停留在运行中
            ClickerRuntime.get().reset();
            Utils.toast(this, "连点服务已结束");
            return;
        }
        try {
            startService(new Intent(this, ClickerService.class).setAction(ClickerService.ACTION_TOGGLE));
        } catch (Exception e) {
            Utils.toast(this, "操作失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 状态刷新

    private void refreshStatus() {
        EngineManager em = EngineManager.get(this);
        boolean accessibilityReady = em.accessibility().isAvailable(this);
        txtAccessibilityState.setText(em.accessibility().statusText(this));
        tintDot(dotAccessibility, accessibilityReady ? R.color.success : R.color.danger);

        String rootText = em.root().statusText(this);
        txtRootState.setText(rootText);
        if (em.root().getState() != com.autoclick.app.engine.RootEngine.State.UNKNOWN) {
            tintDot(dotRoot, em.root().isAvailable(this) ? R.color.success : R.color.danger);
            if (em.root().needsRecheck() && !rootCheckRequested) {
                rootCheckRequested = true;
                em.checkRootAsync(() -> runOnUiThread(() -> {
                    rootCheckRequested = false;
                    refreshStatus();
                }));
            }
        } else {
            tintDot(dotRoot, R.color.warning);
            if (!rootCheckRequested) {
                rootCheckRequested = true;
                em.checkRootAsync(() -> runOnUiThread(this::refreshStatus));
            }
        }

        AdbEngine adb = em.adb();
        boolean adbReady = adb.isConnected() || adb.isShizukuReady();
        txtAdbState.setText(adb.statusText(this));
        tintDot(dotAdb, adbReady ? R.color.success : R.color.danger);
    }

    private void tintDot(View dot, int colorRes) {
        if (dot == null) return;
        dot.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this, colorRes)));
    }

    private void applyProfileToUi() {
        suppressEngineCallback = true;
        engineToggle.check(engineButtonOf(profile.engineId));
        suppressEngineCallback = false;

        seekInterval.setProgress(Math.max(0, profile.intervalMs - 10));
        seekDuration.setProgress(Math.max(1, Math.min(seekDuration.getMax(), profile.tapDurationMs)));
        seekOffset.setProgress(Math.max(0, Math.min(seekOffset.getMax(), profile.randomOffsetPx)));
        txtInterval.setText(profile.intervalMs + " ms");
        txtDuration.setText(profile.tapDurationMs + " ms");
        txtOffset.setText(profile.randomOffsetPx + " px");
        etLoopCount.setText(String.valueOf(profile.loopCount));
        switchVibrate.setChecked(profile.vibrate);
        switchKeepScreen.setChecked(profile.keepScreenOn);
        refreshPointList();
    }

    private void refreshPointList() {
        if (adapter != null) adapter.notifyDataSetChanged();
        if (txtEmptyHint != null) {
            txtEmptyHint.setVisibility(profile.actions.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (recyclerView != null) {
            recyclerView.setVisibility(profile.actions.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void refreshRuntimeUi() {
        ClickerRuntime rt = ClickerRuntime.get();
        ClickerRuntime.State state = rt.getState();
        boolean active = state == ClickerRuntime.State.RUNNING || state == ClickerRuntime.State.PAUSED;
        boolean running = state == ClickerRuntime.State.RUNNING;
        // 主按钮：空闲→开始；运行中→暂停；已暂停→继续
        if (state == ClickerRuntime.State.PAUSED) {
            btnStart.setText("继续连点");
            btnStart.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.primary)));
        } else if (state == ClickerRuntime.State.RUNNING) {
            btnStart.setText("暂停");
            btnStart.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.warning)));
        } else {
            btnStart.setText(state == ClickerRuntime.State.ERROR ? "重新开始" : "开始连点");
            btnStart.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.primary)));
        }
        if (btnStop != null) {
            btnStop.setVisibility(active ? View.VISIBLE : View.GONE);
        }
        updateStatsText();
        txtLastEvent.setText(rt.getLastMessage());
        if (groupAdapter != null) {
            if (!active) runningGroupId = null;
            groupAdapter.setRunningId(active ? runningGroupId : null);
        }
        if (panel != null && panel.isShown()) panel.update();
        if (running && !statsTickerRunning) {
            statsTickerRunning = true;
            mainHandler.removeCallbacks(statsTicker);
            mainHandler.postDelayed(statsTicker, 1000L);
        }
    }

    private void updateStatsText() {
        ClickerRuntime rt = ClickerRuntime.get();
        ClickerRuntime.State state = rt.getState();
        if (state == ClickerRuntime.State.PAUSED) {
            txtStats.setText(String.format(Locale.CHINA, "已暂停 · 已点击 %d 次", rt.getClickCount()));
            return;
        }
        long elapsed = rt.getStartedAt() > 0 ? SystemClock.elapsedRealtime() - rt.getStartedAt() : 0L;
        String prefix = state == ClickerRuntime.State.RUNNING ? "连点中 · " : "";
        txtStats.setText(String.format(Locale.CHINA, "%s已点击 %d 次 · 运行 %s",
                prefix, rt.getClickCount(), Utils.formatDuration(elapsed)));
    }

    private void updateOverlayButton() {
        boolean shownNow = panel != null && panel.isShown();
        btnOverlay.setText(shownNow ? "隐藏悬浮窗" : "悬浮窗");
    }

    private void updateAdbKeyState(AdbEngine adb) {
        if (adbKeyStateView == null) return;
        if (adb.isShizukuReady()) {
            adbKeyStateView.setText(R.string.shizuku_state_ready);
            adbKeyStateView.setTextColor(ContextCompat.getColor(this, R.color.success));
            return;
        }
        if (adb.hasKey()) {
            adbKeyStateView.setText("adbkey 已导入 · " + adb.keyFingerprint());
            adbKeyStateView.setTextColor(ContextCompat.getColor(this, R.color.success));
        } else {
            adbKeyStateView.setText("未导入 adbkey（ADB 认证需要电脑端的 adbkey 私钥）");
            adbKeyStateView.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
        }
    }

    // ------------------------------------------------------------------ 开始 / 停止

    private void startClicking() {
        startClicking(null, null);
    }

    /** 运行一个点位集合（group 非空时用集合里的动作替换方案动作）。 */
    private void startClicking(ActionGroup group, String runName) {
        saveProfileFromUi();
        boolean useGroup = group != null && !group.actions.isEmpty();
        if (!useGroup && profile.actions.isEmpty()) {
            Utils.toast(this, "请先添加至少一个点位");
            launchPointEditor(false);
            return;
        }
        EngineManager em = EngineManager.get(this);
        if (Profile.ENGINE_ACCESSIBILITY.equals(profile.engineId) && !em.accessibility().isAvailable(this)) {
            showGuide(R.string.guide_accessibility, () -> {
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                } catch (Exception ignored) {
                }
            });
            return;
        }
        if (Profile.ENGINE_ROOT.equals(profile.engineId)
                && em.root().getState() == com.autoclick.app.engine.RootEngine.State.UNAVAILABLE) {
            showGuide(R.string.guide_root, () -> EngineManager.get(this)
                    .checkRootAsync(() -> runOnUiThread(this::refreshStatus)));
            return;
        }
        if (Profile.ENGINE_ADB.equals(profile.engineId)
                && !em.adb().isConnected()
                && !em.adb().isShizukuReady()) {
            Utils.toast(this, "ADB 尚未连接（可授权 Shizuku 或连接 ADB）");
            showAdbDialog();
            return;
        }
        // Shizuku 通道是异步绑定的：启动前先在后台准备，避免首轮点击丢失
        if (Profile.ENGINE_ADB.equals(profile.engineId) && em.adb().isShizukuReady()
                && !em.adb().isShizukuChannelBound()) {
            new Thread(() -> em.adb().prepareShizukuChannel(3000L), "shizuku-prepare").start();
        }
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
        Intent intent = new Intent(this, ClickerService.class)
                .setAction(ClickerService.ACTION_START)
                .putExtra(ClickerService.EXTRA_PROFILE, profile.toJson());
        if (useGroup) {
            String actionsJson = Profile.actionsToJson(group.copyActions());
            if (actionsJson == null) {
                Utils.toast(this, "集合数据异常，无法运行");
                return;
            }
            intent.putExtra(ClickerService.EXTRA_ACTIONS_JSON, actionsJson);
            intent.putExtra(ClickerService.EXTRA_RUN_NAME, runName == null ? group.name : runName);
            runningGroupId = group.id;
        } else {
            runningGroupId = null;
        }
        try {
            ContextCompat.startForegroundService(this, intent);
        } catch (Exception e) {
            // 启动失败时复位运行时状态，避免界面停留在"运行中"
            ClickerRuntime.get().reset();
            ClickerRuntime.get().log("启动失败：" + e.getMessage());
            Utils.toast(this, "启动失败：" + e.getMessage());
        }
    }

    private void stopClicking() {
        runningGroupId = null;
        if (groupAdapter != null) groupAdapter.setRunningId(null);
        try {
            startService(new Intent(this, ClickerService.class).setAction(ClickerService.ACTION_STOP));
        } catch (Exception ignored) {
        }
    }

    private void showGuide(int messageRes, Runnable onConfirm) {
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle("操作提示")
                .setMessage(messageRes)
                .setNegativeButton("知道了", null);
        if (onConfirm != null) {
            builder.setPositiveButton("去开启", (d, w) -> onConfirm.run());
        } else {
            builder.setPositiveButton("好的", null);
        }
        builder.show();
    }

    // ------------------------------------------------------------------ 悬浮窗

    private void togglePanel() {
        if (panel.isShown()) {
            panel.hide();
            profile.showFloatingPanel = false;
            saveProfileFromUi();
            updateOverlayButton();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            showGuide(R.string.guide_overlay, () -> {
                try {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    overlayLauncher.launch(intent);
                } catch (Exception e) {
                    Utils.toast(this, "无法打开悬浮窗权限设置");
                }
            });
            return;
        }
        if (!panel.show()) {
            Utils.toast(this, "悬浮窗显示失败，请检查「显示在其他应用上层」权限");
            updateOverlayButton();
            return;
        }
        panelAutoShowDisabled = false;
        profile.showFloatingPanel = true;
        saveProfileFromUi();
        updateOverlayButton();
    }

    // ------------------------------------------------------------------ ADB

    private void showAdbDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_engine_adb, null);
        adbHostEdit = view.findViewById(R.id.et_adb_host);
        adbPortEdit = view.findViewById(R.id.et_adb_port);
        adbKeyStateView = view.findViewById(R.id.txt_adb_key_state);
        txtShizukuState = view.findViewById(R.id.txt_shizuku_state);
        btnShizukuRequest = view.findViewById(R.id.btn_shizuku_request);
        adbHostEdit.setText(profile.adbHost);
        adbPortEdit.setText(String.valueOf(profile.adbPort));

        AdbEngine adb = EngineManager.get(this).adb();
        updateAdbKeyState(adb);
        refreshShizukuState();

        btnShizukuRequest.setOnClickListener(v -> {
            if (!ShizukuUtil.requestPermission()) {
                Utils.toast(this, getString(R.string.shizuku_state_not_running));
            }
        });

        view.findViewById(R.id.btn_import_key).setOnClickListener(v -> {
            try {
                keyImportLauncher.launch(new String[]{"*/*"});
            } catch (Exception e) {
                Utils.toast(this, "无法打开文件选择器");
            }
        });
        view.findViewById(R.id.btn_adb_connect).setOnClickListener(v -> connectAdb());
        view.findViewById(R.id.btn_adb_close).setOnClickListener(v -> {
            if (adbDialog != null) adbDialog.dismiss();
        });
        // 「无线调试」入口：配对码方式，无需电脑
        ((MaterialButton) view.findViewById(R.id.btn_adb_connect)).setText("USB/TCP 连接");
        if (view.findViewById(R.id.btn_import_key) instanceof MaterialButton) {
            ((MaterialButton) view.findViewById(R.id.btn_import_key)).setText("导入 adbkey");
        }
        MaterialButton wirelessButton = new MaterialButton(this);
        wirelessButton.setText(R.string.wireless_adb_row);
        wirelessButton.setAllCaps(false);
        ViewGroup parent = (ViewGroup) view;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Utils.dp(this, 8);
        wirelessButton.setLayoutParams(lp);
        wirelessButton.setOnClickListener(v -> {
            if (adbDialog != null) adbDialog.dismiss();
            showWirelessDialog();
        });
        parent.addView(wirelessButton);
        adbDialog = new MaterialAlertDialogBuilder(this).setView(view).create();
        adbDialog.show();
    }

    private void connectAdb() {
        if (adbHostEdit == null || adbPortEdit == null) return;
        final String host = adbHostEdit.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(adbPortEdit.getText().toString().trim());
        } catch (Exception e) {
            port = 5555;
        }
        if (host.isEmpty()) {
            Utils.toast(this, "请输入主机地址");
            return;
        }
        profile.adbHost = host;
        profile.adbPort = port;
        saveProfileFromUi();
        Utils.toast(this, "正在连接 " + host + ":" + port + " …");
        final int finalPort = port;
        new Thread(() -> {
            AdbEngine adb = EngineManager.get(MainActivity.this).adb();
            boolean ok = false;
            try {
                ok = adb.connect(host, finalPort);
            } catch (Exception e) {
                // 连接异常在 getLastError 中体现
            }
            final boolean success = ok;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                updateAdbKeyState(adb);
                refreshStatus();
                Utils.toast(MainActivity.this, success
                        ? "ADB 连接成功"
                        : "ADB 连接失败：" + (adb.getLastError() == null ? "未知错误" : adb.getLastError()));
            });
        }, "adb-connect").start();
    }

    // ------------------------------------------------------------------ 无线调试配对

    /** 无线调试配对对话框：填 IP / 配对端口 / 配对码 / 连接端口，一键配对并连接。 */
    private void showWirelessDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_wireless_pair, null);
        final EditText ipEdit = view.findViewById(R.id.et_wireless_ip);
        final EditText pairPortEdit = view.findViewById(R.id.et_wireless_pair_port);
        final EditText codeEdit = view.findViewById(R.id.et_wireless_code);
        final EditText connectPortEdit = view.findViewById(R.id.et_wireless_connect_port);
        final TextView statusView = view.findViewById(R.id.txt_wireless_status);
        final MaterialButton pairButton = view.findViewById(R.id.btn_wireless_pair_connect);

        ipEdit.setText(profile.adbHost);
        pairPortEdit.setText("");
        codeEdit.setText("");
        connectPortEdit.setText(String.valueOf(profile.adbPort));

        final AlertDialog dialog = new MaterialAlertDialogBuilder(this).setView(view).create();
        view.findViewById(R.id.btn_wireless_close).setOnClickListener(v -> dialog.dismiss());

        pairButton.setOnClickListener(v -> {
            final String host = ipEdit.getText() == null ? "" : ipEdit.getText().toString().trim();
            final String code = codeEdit.getText() == null ? "" : codeEdit.getText().toString().trim();
            final int pairPort = parseIntOr(pairPortEdit, 0);
            final int connectPort = parseIntOr(connectPortEdit, 0);
            if (host.isEmpty()) {
                Utils.toast(this, "请填写手机 IP");
                return;
            }
            if (pairPort <= 0) {
                Utils.toast(this, "请填写配对端口（配对弹窗里显示的端口）");
                return;
            }
            if (code.length() != 6) {
                Utils.toast(this, "配对码应为 6 位数字");
                return;
            }
            if (connectPort <= 0) {
                Utils.toast(this, getString(R.string.wireless_no_connect_port));
                return;
            }
            pairButton.setEnabled(false);
            statusView.setTextColor(ContextCompat.getColor(this, R.color.text_secondary));
            statusView.setText(R.string.wireless_pairing);
            new Thread(() -> {
                AdbEngine engine = EngineManager.get(MainActivity.this).adb();
                boolean paired;
                try {
                    paired = engine.pairWireless(host, pairPort, code);
                } catch (Exception e) {
                    paired = false;
                }
                final boolean pairedOk = paired;
                final String pairError = engine.getLastError();
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!pairedOk) {
                        pairButton.setEnabled(true);
                        statusView.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.danger));
                        statusView.setText(getString(R.string.wireless_pair_fail)
                                + (pairError == null || pairError.isEmpty() ? "未知错误" : pairError));
                        return;
                    }
                    statusView.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.success));
                    statusView.setText(R.string.wireless_pair_ok);
                    profile.adbHost = host;
                    profile.adbPort = connectPort;
                    saveProfileFromUi();
                    new Thread(() -> {
                        boolean connected;
                        try {
                            connected = engine.connectWireless(host, connectPort);
                        } catch (Exception e) {
                            connected = false;
                        }
                        final boolean ok = connected;
                        final String error = engine.getLastError();
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            pairButton.setEnabled(true);
                            refreshStatus();
                            if (ok) {
                                statusView.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.success));
                                statusView.setText(getString(R.string.wireless_connect_ok)
                                        + " " + host + ":" + connectPort);
                                Utils.toast(MainActivity.this, getString(R.string.wireless_connect_ok));
                                dialog.dismiss();
                            } else {
                                statusView.setTextColor(ContextCompat.getColor(MainActivity.this, R.color.danger));
                                statusView.setText(getString(R.string.wireless_connect_fail)
                                        + (error == null || error.isEmpty() ? "未知错误" : error));
                            }
                        });
                    }, "adb-wireless-connect").start();
                });
            }, "adb-wireless-pair").start();
        });
        dialog.show();
    }

    private static int parseIntOr(EditText editText, int fallback) {
        try {
            String text = editText.getText() == null ? "" : editText.getText().toString().trim();
            return text.isEmpty() ? fallback : Integer.parseInt(text);
        } catch (Exception e) {
            return fallback;
        }
    }

    // ------------------------------------------------------------------ 点位编辑对话框

    private void showPointDialog(ClickAction action) {
        View view = getLayoutInflater().inflate(R.layout.dialog_point_edit, null);
        TextView title = view.findViewById(R.id.dlg_title);
        final TextView coords = view.findViewById(R.id.dlg_coords);
        final EditText label = view.findViewById(R.id.et_point_label);
        final EditText duration = view.findViewById(R.id.et_point_duration);
        final EditText delay = view.findViewById(R.id.et_point_delay);
        MaterialButton pick = view.findViewById(R.id.btn_pick_point);
        MaterialButton save = view.findViewById(R.id.btn_save_point);
        MaterialButton cancel = view.findViewById(R.id.btn_cancel_point);

        boolean isWait = action.type == ClickAction.TYPE_WAIT;
        title.setText(isWait ? "编辑等待动作" : "编辑" + ClickAction.typeName(action.type) + "动作");
        coords.setText(isWait ? "等待时长（毫秒）"
                : String.format(Locale.CHINA, "坐标 (%d, %d)", action.x, action.y));
        if (isWait) {
            pick.setVisibility(View.GONE);
        }
        label.setText(action.label == null ? "" : action.label);
        duration.setText(String.valueOf(action.durationMs));
        delay.setText(String.valueOf(action.delayMs));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this).setView(view).create();
        save.setOnClickListener(v -> {
            action.label = label.getText().toString().trim();
            action.durationMs = Math.max(1, parseInt(duration, action.durationMs));
            action.delayMs = Math.max(0, parseInt(delay, action.delayMs));
            int[] size = Utils.screenSize(this);
            action.sanitize(size[0], size[1]);
            saveProfileFromUi();
            refreshPointList();
            dialog.dismiss();
        });
        cancel.setOnClickListener(v -> dialog.dismiss());
        pick.setOnClickListener(v -> {
            pickingForAction = action;
            dialog.dismiss();
            launchPointEditor(true);
        });
        dialog.show();
    }

    private void showAddActionDialog() {
        final String[] items = {"点击点位（单击）", "长按点位", "滑动（依次点起点、终点）", "等待动作"};
        new MaterialAlertDialogBuilder(this)
                .setTitle("添加动作")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            launchPointEditor(false);
                            break;
                        case 1:
                            launchEditor(ClickAction.TYPE_LONG_PRESS, true);
                            break;
                        case 2:
                            launchEditor(ClickAction.TYPE_SWIPE, false);
                            break;
                        case 3:
                            addWaitAction();
                            break;
                        default:
                            break;
                    }
                })
                .show();
    }

    private void addWaitAction() {
        ClickAction action = new ClickAction(profile.nextId(), ClickAction.TYPE_WAIT, 0, 0);
        action.durationMs = 1000;
        profile.actions.add(action);
        refreshPointList();
        saveProfileFromUi();
        showPointDialog(action);
    }

    private void launchPointEditor(boolean pick) {
        Intent intent = new Intent(this, PointEditorActivity.class);
        intent.putExtra(PointEditorActivity.EXTRA_PROFILE, profile.toJson());
        intent.putExtra(PointEditorActivity.EXTRA_PICK, pick);
        pointEditorLauncher.launch(intent);
    }

    private void launchEditor(int actionType, boolean autoFinish) {
        Intent intent = new Intent(this, PointEditorActivity.class);
        intent.putExtra(PointEditorActivity.EXTRA_PROFILE, profile.toJson());
        intent.putExtra(PointEditorActivity.EXTRA_ACTION_TYPE, actionType);
        intent.putExtra(PointEditorActivity.EXTRA_AUTO_FINISH, autoFinish);
        pointEditorLauncher.launch(intent);
    }

    // ------------------------------------------------------------------ 数据保存

    private void saveProfileFromUi() {
        if (profile == null) return;
        if (seekInterval != null) profile.intervalMs = Math.max(10, seekInterval.getProgress() + 10);
        if (seekDuration != null) profile.tapDurationMs = Math.max(1, seekDuration.getProgress());
        if (seekOffset != null) profile.randomOffsetPx = seekOffset.getProgress();
        if (etLoopCount != null) {
            try {
                String text = etLoopCount.getText().toString().trim();
                profile.loopCount = parseLoopCount(text);
            } catch (Exception e) {
                profile.loopCount = 0;
            }
        }
        if (switchVibrate != null) profile.vibrate = switchVibrate.isChecked();
        if (switchKeepScreen != null) profile.keepScreenOn = switchKeepScreen.isChecked();
        int[] size = Utils.screenSize(this);
        profile.screenW = size[0];
        profile.screenH = size[1];
        profile.normalize();
        Store.save(this, profile);
    }

    /** 循环次数解析：只取数字部分；空串 = 0（无限）；上限 1000000。 */
    private static int parseLoopCount(String raw) {
        if (raw == null) return 0;
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try {
            return Math.max(0, Math.min(1000000, Integer.parseInt(digits)));
        } catch (Exception e) {
            return 1000000;
        }
    }

    private static int parseInt(EditText editText, int def) {
        try {
            String text = editText.getText().toString().trim();
            return text.isEmpty() ? def : Integer.parseInt(text);
        } catch (Exception e) {
            return def;
        }
    }

    private static int engineButtonOf(String engineId) {
        if (Profile.ENGINE_ROOT.equals(engineId)) return R.id.btn_engine_root;
        if (Profile.ENGINE_ADB.equals(engineId)) return R.id.btn_engine_adb;
        return R.id.btn_engine_accessibility;
    }

    private static String engineIdOf(int checkedId) {
        if (checkedId == R.id.btn_engine_root) return Profile.ENGINE_ROOT;
        if (checkedId == R.id.btn_engine_adb) return Profile.ENGINE_ADB;
        return Profile.ENGINE_ACCESSIBILITY;
    }

    // ------------------------------------------------------------------ FloatingPanel.Controller

    @Override
    public void onPanelStart() {
        runOnUiThread(this::startClicking);
    }

    @Override
    public void onPanelPauseToggle() {
        ClickerRuntime.State state = ClickerRuntime.get().getState();
        if (state == ClickerRuntime.State.RUNNING || state == ClickerRuntime.State.PAUSED) {
            togglePause();
        } else {
            runOnUiThread(this::startClicking);
        }
    }

    @Override
    public void onPanelStop() {
        stopClicking();
    }

    @Override
    public void onPanelSettings() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onPanelClose() {
        profile.showFloatingPanel = false;
        saveProfileFromUi();
        if (panel != null) panel.hide();
        updateOverlayButton();
    }

    @Override
    public Profile currentProfile() {
        return profile;
    }

    /** SeekBar 监听器简化基类。 */
    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar seekBar) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar seekBar) {
        }
    }
}
