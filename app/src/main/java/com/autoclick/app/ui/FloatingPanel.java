package com.autoclick.app.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.PixelFormat;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;

import com.autoclick.app.R;
import com.autoclick.app.model.Profile;
import com.autoclick.app.model.Store;
import com.autoclick.app.service.ClickerRuntime;
import com.autoclick.app.service.ClickerService;
import com.autoclick.app.util.Utils;

/**
 * 悬浮控制面板：在其他应用上方显示播放/暂停/停止/设置按钮，可拖动。
 *
 * <p>按钮触摸处理原则：</p>
 * <ul>
 *   <li>按钮自身不挂拖动监听，触摸完全由按钮的 Click 逻辑消费；</li>
 *   <li>只有「非按钮区域」（标题栏、状态行、面板空白处）才处理拖动；</li>
 *   <li>按下即记录按钮 id 并做短按/滑动判定，手指移出按钮范围则取消点击，避免"滑过按钮误触发"；</li>
 *   <li>按钮可用性由 {@link PanelStateResolver} 统一决策，避免播放/暂停语义打架。</li>
 * </ul>
 */
public class FloatingPanel {

    private static final String TAG = "AutoClickerPanel";
    private static final int DRAG_SLOP_DP = 6;

    public interface Controller {
        void onPanelStart();

        void onPanelPauseToggle();

        void onPanelStop();

        void onPanelSettings();

        void onPanelClose();

        Profile currentProfile();
    }

    private final Activity activity;
    private final Controller controller;
    private final ClickerRuntime.Listener runtimeListener = this::update;

    private WindowManager windowManager;
    private WindowManager.LayoutParams params;
    private View view;
    private TextView stateView;
    private TextView countView;
    private TextView titleView;
    private ImageButton playButton;
    private ImageButton pauseButton;
    private ImageButton stopButton;
    private ImageButton settingsButton;
    private ImageView closeButton;
    private boolean shown = false;
    private int dragSlopPx;

    public FloatingPanel(Activity activity, Controller controller) {
        this.activity = activity;
        this.controller = controller;
        this.dragSlopPx = Utils.dp(activity, DRAG_SLOP_DP);
    }

    public boolean isShown() {
        return shown && view != null;
    }

    /**
     * 显示悬浮面板。
     *
     * @return true 表示已显示；false 表示没有权限或系统拒绝添加窗口（调用方不要再自动重试）
     */
    public boolean show() {
        if (isShown()) {
            update();
            return true;
        }
        try {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
            if (!Settings.canDrawOverlays(activity)) return false;
            windowManager = (WindowManager) activity.getSystemService(Context.WINDOW_SERVICE);
            if (windowManager == null) return false;

            view = LayoutInflater.from(activity).inflate(R.layout.view_floating_panel, null);
            if (view == null) return false;

            int[] pos = Store.loadPanelPosition(activity, 24, 220);
            params = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            params.gravity = Gravity.TOP | Gravity.START;
            params.x = pos[0];
            params.y = pos[1];

            windowManager.addView(view, params);
            shown = true;
            bindViews();
            ClickerRuntime.get().addListener(runtimeListener);
            update();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "show floating panel failed", t);
            safeRemoveView();
            view = null;
            shown = false;
            return false;
        }
    }

    private void safeRemoveView() {
        try {
            if (windowManager != null && view != null) {
                windowManager.removeViewImmediate(view);
            }
        } catch (Throwable ignored) {
        }
    }

    private void bindViews() {
        stateView = view.findViewById(R.id.panel_state);
        countView = view.findViewById(R.id.panel_count);
        titleView = view.findViewById(R.id.panel_title);
        playButton = view.findViewById(R.id.panel_play);
        pauseButton = view.findViewById(R.id.panel_pause);
        stopButton = view.findViewById(R.id.panel_stop);
        settingsButton = view.findViewById(R.id.panel_settings);
        // 注意：panel_close / panel_drag 在布局里是 ImageView，不能按 ImageButton 取，否则 ClassCastException
        closeButton = view.findViewById(R.id.panel_close);
        ImageView drag = view.findViewById(R.id.panel_drag);
        View header = view.findViewById(R.id.panel_header);
        View statusRow = view.findViewById(R.id.panel_status_row);

        Profile p = controller == null ? null : controller.currentProfile();
        if (titleView != null) {
            titleView.setText(p == null ? "自动连点器" : "连点 · " + engineName(p.engineId));
        }

        // 只有非按钮区域处理拖动；按钮区域完全交给各自的点击逻辑
        attachDrag(header);
        attachDrag(drag);
        attachDrag(statusRow);
        attachDrag(view);

        // 按钮：统一走「按下即判定」的触摸处理，避免滑动误触与父容器拦截
        bindButton(playButton, () -> {
            PanelStateResolver.Action action = PanelStateResolver.onPlay(runtimeState(), serviceAlive());
            if (action == PanelStateResolver.Action.START) {
                controller.onPanelStart();
            } else if (action == PanelStateResolver.Action.RESUME) {
                controller.onPanelPauseToggle();
            } else {
                Log.d(TAG, "play ignored in current state");
            }
        });
        bindButton(pauseButton, () -> {
            if (PanelStateResolver.onPause(runtimeState(), serviceAlive())
                    == PanelStateResolver.Action.PAUSE) {
                controller.onPanelPauseToggle();
            }
        });
        bindButton(stopButton, () -> {
            if (PanelStateResolver.onStop(runtimeState(), serviceAlive())
                    == PanelStateResolver.Action.STOP) {
                controller.onPanelStop();
            }
        });
        bindButton(settingsButton, () -> controller.onPanelSettings());
        bindButton(closeButton, () -> controller.onPanelClose());
    }

    /** 绑定按钮：短按触发回调；手指移出按钮范围则取消，避免拖动面板时误触。 */
    private void bindButton(View button, Runnable action) {
        if (button == null) return;
        button.setClickable(true);
        button.setOnTouchListener(new View.OnTouchListener() {
            private boolean pressedInside;
            private float downX, downY;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        pressedInside = true;
                        v.setPressed(true);
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (!pressedInside) return true;
                        float slop = Math.max(dragSlopPx, ViewConfiguration.get(activity).getScaledTouchSlop());
                        if (Math.abs(event.getX() - downX) > slop
                                || Math.abs(event.getY() - downY) > slop) {
                            pressedInside = false;
                            v.setPressed(false);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        boolean fire = pressedInside;
                        v.setPressed(false);
                        pressedInside = false;
                        if (fire) {
                            try {
                                action.run();
                            } catch (Throwable t) {
                                Log.e(TAG, "panel button action failed", t);
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        pressedInside = false;
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    /** 给非按钮区域挂上「拖动面板」手势。 */
    private void attachDrag(View target) {
        if (target == null) return;
        target.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX, downRawY;
            private int startX, startY;
            private boolean moved;
            private boolean dragging;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (params == null || view == null) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startX = params.x;
                        startY = params.y;
                        moved = false;
                        dragging = true;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        if (!dragging) return false;
                        int dx = (int) (event.getRawX() - downRawX);
                        int dy = (int) (event.getRawY() - downRawY);
                        if (!moved && (Math.abs(dx) > dragSlopPx || Math.abs(dy) > dragSlopPx)) {
                            moved = true;
                        }
                        if (!moved) return true;
                        int[] screen = Utils.screenSize(activity);
                        int w = view.getWidth() > 0 ? view.getWidth() : 1;
                        int h = view.getHeight() > 0 ? view.getHeight() : 1;
                        params.x = clamp(startX + dx, 0, Math.max(0, screen[0] - w));
                        params.y = clamp(startY + dy, 0, Math.max(0, screen[1] - h));
                        try {
                            windowManager.updateViewLayout(view, params);
                        } catch (Throwable ignored) {
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        dragging = false;
                        if (moved) {
                            try {
                                Store.savePanelPosition(activity, params.x, params.y);
                            } catch (Throwable ignored) {
                            }
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        dragging = false;
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) return min;
        return Math.max(min, Math.min(value, max));
    }

    public void hide() {
        ClickerRuntime.get().removeListener(runtimeListener);
        safeRemoveView();
        view = null;
        shown = false;
    }

    public void update() {
        if (!shown || view == null) return;
        try {
            ClickerRuntime rt = ClickerRuntime.get();
            PanelStateResolver.RuntimeState state = runtimeState();
            boolean alive = serviceAlive();
            PanelStateResolver.Effective effective = PanelStateResolver.effective(state, alive);

            int stateText;
            switch (effective) {
                case RUNNING:
                    stateText = R.string.panel_state_running;
                    break;
                case PAUSED:
                    stateText = R.string.panel_state_paused;
                    break;
                default:
                    stateText = R.string.panel_state_stopped;
                    break;
            }
            if (stateView != null) stateView.setText(stateText);
            if (countView != null) countView.setText(rt.getClickCount() + " 次");

            // 播放键图标：运行中显示「暂停」图标（点击无操作），其余显示「播放」
            if (playButton != null) {
                playButton.setImageResource(effective == PanelStateResolver.Effective.RUNNING
                        ? R.drawable.ic_pause : R.drawable.ic_play);
                playButton.setAlpha(PanelStateResolver.playEnabled(state, alive) ? 1f : 0.4f);
            }
            if (pauseButton != null) {
                pauseButton.setAlpha(PanelStateResolver.pauseEnabled(state, alive) ? 1f : 0.4f);
            }
            if (stopButton != null) {
                stopButton.setAlpha(PanelStateResolver.stopEnabled(state, alive) ? 1f : 0.4f);
            }
            if (settingsButton != null) settingsButton.setAlpha(1f);
            if (closeButton != null) closeButton.setAlpha(1f);
        } catch (Throwable t) {
            Log.e(TAG, "update floating panel failed", t);
        }
    }

    private static PanelStateResolver.RuntimeState runtimeState() {
        ClickerRuntime.State state = ClickerRuntime.get().getState();
        switch (state) {
            case RUNNING:
                return PanelStateResolver.RuntimeState.RUNNING;
            case PAUSED:
                return PanelStateResolver.RuntimeState.PAUSED;
            case ERROR:
                return PanelStateResolver.RuntimeState.ERROR;
            default:
                return PanelStateResolver.RuntimeState.IDLE;
        }
    }

    private static boolean serviceAlive() {
        return ClickerService.isRunning();
    }

    private static String engineName(String engineId) {
        if (Profile.ENGINE_ROOT.equals(engineId)) return "Root";
        if (Profile.ENGINE_ADB.equals(engineId)) return "ADB";
        return "无障碍";
    }
}
