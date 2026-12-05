package com.autoclick.app;

import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.autoclick.app.model.ClickAction;
import com.autoclick.app.model.Profile;
import com.autoclick.app.ui.PointEditorView;
import com.google.android.material.button.MaterialButton;

/** 透明全屏的点位编辑页：编辑完成后把方案 JSON 返回给主界面。 */
public class PointEditorActivity extends AppCompatActivity {

    public static final String EXTRA_PROFILE = "extra_profile";
    public static final String RESULT_PROFILE = "result_profile";
    public static final String EXTRA_PICK = "extra_pick";
    public static final String EXTRA_ACTION_TYPE = "extra_action_type";
    public static final String EXTRA_AUTO_FINISH = "extra_auto_finish";

    private Profile profile;
    private PointEditorView editorView;
    private TextView hintView;
    private boolean pickMode;
    private int actionType = ClickAction.TYPE_TAP;
    private boolean autoFinish;
    private boolean addedInPickMode;
    private ClickAction pendingSwipe;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 全屏显示，保证编辑视图坐标 = 屏幕绝对坐标（无障碍 / input 注入都用绝对坐标）
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_point_editor);
        androidx.core.view.WindowInsetsControllerCompat controller =
                androidx.core.view.WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars());
            controller.setSystemBarsBehavior(
                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        profile = Profile.fromJson(getIntent().getStringExtra(EXTRA_PROFILE));
        pickMode = getIntent().getBooleanExtra(EXTRA_PICK, false);
        actionType = getIntent().getIntExtra(EXTRA_ACTION_TYPE, ClickAction.TYPE_TAP);
        autoFinish = getIntent().getBooleanExtra(EXTRA_AUTO_FINISH, false);

        editorView = findViewById(R.id.point_editor_view);
        hintView = findViewById(R.id.txt_editor_hint);
        MaterialButton done = findViewById(R.id.btn_editor_done);
        MaterialButton clear = findViewById(R.id.btn_editor_clear);
        MaterialButton cancel = findViewById(R.id.btn_editor_cancel);

        editorView.setActions(profile.actions);
        editorView.setPickOnly(pickMode);
        updateHint();
        installBackHandler();
        editorView.setListener(new PointEditorView.Listener() {
            @Override
            public void onAdd(int x, int y) {
                if (pendingSwipe != null) {
                    pendingSwipe.x2 = x;
                    pendingSwipe.y2 = y;
                    editorView.setActions(profile.actions);
                    finishWithResult();
                    return;
                }
                ClickAction a = new ClickAction(profile.nextId(), actionType, x, y);
                applyDefaults(a);
                profile.actions.add(a);
                if (pickMode) addedInPickMode = true;
                editorView.setActions(profile.actions);
                if (actionType == ClickAction.TYPE_SWIPE) {
                    pendingSwipe = a;
                    updateHint();
                    return;
                }
                if (autoFinish || pickMode) {
                    finishWithResult();
                }
            }

            @Override
            public void onMove(ClickAction action) {
                profile.normalize();
                // 立即落盘，避免用户习惯性按返回键丢失拖动结果
                com.autoclick.app.model.Store.save(PointEditorActivity.this, profile);
            }

            @Override
            public void onDelete(ClickAction action) {
                profile.actions.remove(action);
                if (action == pendingSwipe) pendingSwipe = null;
                editorView.setActions(profile.actions);
                updateHint();
            }
        });

        done.setOnClickListener(v -> {
            if (pickMode && !addedInPickMode) {
                setResult(RESULT_CANCELED);
                finish();
            } else {
                finishWithResult();
            }
        });
        cancel.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        clear.setOnClickListener(v -> new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("清空全部点位")
                .setMessage("将删除当前 " + profile.actions.size() + " 个点位，确定吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", (d, w) -> {
                    profile.actions.clear();
                    pendingSwipe = null;
                    editorView.setActions(profile.actions);
                    updateHint();
                    android.widget.Toast.makeText(this, "已清空全部点位", android.widget.Toast.LENGTH_SHORT).show();
                })
                .show());
    }

    /** 系统返回手势等同于「完成」：保存本次编辑，而不是丢弃。 */
    private void installBackHandler() {
        getOnBackPressedDispatcher().addCallback(this,
                new androidx.activity.OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        if (pickMode && !addedInPickMode) {
                            setResult(RESULT_CANCELED);
                            finish();
                        } else {
                            finishWithResult();
                        }
                    }
                });
    }

    private void applyDefaults(ClickAction a) {
        switch (a.type) {
            case ClickAction.TYPE_LONG_PRESS:
                a.durationMs = 800;
                break;
            case ClickAction.TYPE_SWIPE:
                a.durationMs = 300;
                a.x2 = a.x;
                a.y2 = a.y;
                break;
            case ClickAction.TYPE_WAIT:
                a.durationMs = 1000;
                break;
            case ClickAction.TYPE_TAP:
            default:
                a.durationMs = profile.tapDurationMs;
                break;
        }
    }

    private void updateHint() {
        if (hintView == null) return;
        if (pendingSwipe != null) {
            hintView.setText("已选起点，点击终点完成滑动");
        } else if (actionType == ClickAction.TYPE_SWIPE) {
            hintView.setText("第一次点击选择起点，第二次点击选择终点");
        } else if (actionType == ClickAction.TYPE_LONG_PRESS) {
            hintView.setText("点击目标位置放置长按点位");
        } else if (pickMode) {
            hintView.setText("点击目标位置完成选点");
        } else {
            hintView.setText("轻点屏幕落点 · 拖动圆点移动 · 双击圆点删除");
        }
    }

    private void finishWithResult() {
        Intent data = new Intent();
        data.putExtra(RESULT_PROFILE, profile.toJson());
        setResult(RESULT_OK, data);
        finish();
    }
}
