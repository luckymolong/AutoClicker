package com.autoclick.app.service;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;

import java.util.List;

/**
 * 无障碍点击注入服务：通过 dispatchGesture 在屏幕任意位置产生点击/滑动/长按。
 * 用户需在系统设置中手动开启本服务。
 */
public class AutoClickAccessibilityService extends AccessibilityService {

    private static volatile AutoClickAccessibilityService instance;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static AutoClickAccessibilityService get() {
        return instance;
    }

    public static boolean isReady() {
        return instance != null;
    }

    /** 通过 AccessibilityManager 查询服务是否已被系统启用（不依赖实例）。 */
    public static boolean isServiceEnabled(Context context) {
        if (instance != null) return true;
        if (context == null) return false;
        try {
            AccessibilityManager am = (AccessibilityManager) context.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            String target = context.getPackageName() + "/" + AutoClickAccessibilityService.class.getName();
            for (AccessibilityServiceInfo info : list) {
                if (info == null || info.getResolveInfo() == null || info.getResolveInfo().serviceInfo == null) continue;
                android.content.pm.ServiceInfo si = info.getResolveInfo().serviceInfo;
                String id = si.packageName + "/" + si.name;
                if (target.equals(id)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        ClickerRuntime.get().log("无障碍服务已连接");
        // 武装「连按 4 下音量键强杀」急救通道（主进程卡死时仍可响应）
        EmergencyKill.install();
    }

    /**
     * 接收按键事件（需 flagRequestFilterKeyEvents）。
     * 返回 false 表示不拦截，按键照常交给系统（音量键仍可正常调音量）。
     */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        EmergencyKill.onKeyEvent(this, event);
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 本服务只用于手势注入，不处理事件
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        ClickerRuntime.get().log("无障碍服务已断开（被系统关闭或用户关闭）");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    // ---------------- 同步接口（供连点服务工作线程调用，拿到 dispatchGesture 真实返回值） ----------------

    public boolean tapSync(int x, int y, int durationMs) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatchSync(path, Math.max(1, durationMs));
    }

    public boolean longPressSync(int x, int y, int durationMs) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatchSync(path, Math.max(300, durationMs));
    }

    public boolean swipeSync(int x1, int y1, int x2, int y2, int durationMs) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        return dispatchSync(path, Math.max(1, durationMs));
    }

    /**
     * 在调用线程同步等待主线程 dispatchGesture 的返回值（最多 1 秒）。
     * dispatchGesture 必须在主线程调用，而连点调度在 HandlerThread 上，故做一次跨线程等待。
     */
    private boolean dispatchSync(Path path, int durationMs) {
        if (instance == null) return false;
        final GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, durationMs);
        final GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return dispatchGesture(gesture, null, null);
            } catch (Exception e) {
                return false;
            }
        }
        final boolean[] result = new boolean[]{false};
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                result[0] = dispatchGesture(gesture, null, null);
            } catch (Exception e) {
                result[0] = false;
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(1000, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return result[0];
    }

    public boolean tap(int x, int y, int durationMs) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatch(path, Math.max(1, durationMs));
    }

    public boolean longPress(int x, int y, int durationMs) {
        Path path = new Path();
        path.moveTo(x, y);
        return dispatch(path, Math.max(300, durationMs));
    }

    public boolean swipe(int x1, int y1, int x2, int y2, int durationMs) {
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        return dispatch(path, Math.max(1, durationMs));
    }

    private boolean dispatch(Path path, int durationMs) {
        if (instance == null) return false;
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, durationMs);
        final GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return dispatchGesture(gesture, null, null);
            } catch (Exception e) {
                return false;
            }
        }
        mainHandler.post(() -> {
            try {
                dispatchGesture(gesture, null, null);
            } catch (Exception ignored) {
            }
        });
        return true;
    }
}
