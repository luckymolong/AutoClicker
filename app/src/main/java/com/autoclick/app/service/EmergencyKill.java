package com.autoclick.app.service;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.util.Log;
import android.view.KeyEvent;

import com.autoclick.app.util.CrashWatchdog;
import com.autoclick.app.util.KillGestureDetector;

/**
 * 卡死急救监听（无障碍服务内）：用户连按 4 下音量键即强杀本应用全部进程。
 *
 * <p>为什么放在无障碍服务里：无障碍服务运行在独立进程、且由系统进程直接驱动，
 * 即使 App 主进程卡死（主线程被阻塞），这里的 {@code onKeyEvent} 仍然能收到按键事件，
 * 并用 {@link Process#killProcess} 绕过被卡住的线程把进程干掉。</p>
 *
 * <p>需要无障碍服务声明 {@code flagRequestFilterKeyEvents}（见 accessibility_service_config.xml）。</p>
 */
public final class EmergencyKill {

    private static final String TAG = "AutoClickerKill";
    private static volatile KillGestureDetector detector = new KillGestureDetector();

    private EmergencyKill() {
    }

    public static void install() {
        detector = new KillGestureDetector();
        Log.i(TAG, "emergency kill armed: " + detector.getRequiredPresses()
                + " volume presses within " + detector.getWindowMs() + "ms");
    }

    /** 在无障碍服务的 onKeyEvent 中调用。 */
    public static boolean onKeyEvent(AccessibilityService service, KeyEvent event) {
        if (event == null) return false;
        try {
            boolean trigger = detector.onKey(
                    event.getKeyCode(),
                    event.getAction() == KeyEvent.ACTION_DOWN,
                    event.getRepeatCount() > 0,
                    event.getEventTime());
            if (trigger) {
                Log.w(TAG, "emergency kill triggered by volume keys");
                Context context = service == null ? null : service.getApplicationContext();
                CrashWatchdog.killAll(context);
                return true;
            }
        } catch (Throwable t) {
            Log.e(TAG, "onKeyEvent failed", t);
        }
        return false;
    }

    /** 在 Activity 的 onKeyDown/onKeyUp 中调用（前台时的兜底通道）。 */
    public static boolean onActivityKey(Context context, KeyEvent event) {
        if (event == null) return false;
        try {
            boolean trigger = detector.onKey(
                    event.getKeyCode(),
                    event.getAction() == KeyEvent.ACTION_DOWN,
                    event.getRepeatCount() > 0,
                    event.getEventTime());
            if (trigger) {
                Log.w(TAG, "emergency kill triggered from activity");
                CrashWatchdog.killAll(context);
                return true;
            }
        } catch (Throwable t) {
            Log.e(TAG, "activity key failed", t);
        }
        return false;
    }
}
