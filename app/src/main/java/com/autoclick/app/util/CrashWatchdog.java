package com.autoclick.app.util;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.util.List;

/**
 * 卡死急救：强杀本应用的所有进程。
 *
 * <p>卡死通常是主线程被阻塞（无障碍手势 / ADB 写 socket / Root shell IO），此时
 * {@code finish()}、{@code stopService()}、广播等"温和"手段都可能无法执行，
 * 只有 {@link Process#killProcess(int)} 能立刻终止进程。</p>
 *
 * <p>顺序：先尝试所有进程自杀，再由监听方（无障碍服务 / 独立的常驻进程）调用
 * {@link #killAll(Context)} 把本包名下的进程全部干掉，最后 {@link #halt()} 兜底。</p>
 */
public final class CrashWatchdog {

    private static final String TAG = "AutoClickerKill";

    private CrashWatchdog() {
    }

    /** 杀掉当前进程（最可靠，跨进程可用）。 */
    public static void killSelf() {
        try {
            Process.killProcess(Process.myPid());
        } catch (Throwable t) {
            Log.e(TAG, "killSelf failed", t);
        }
        halt();
    }

    /** 强杀本应用（当前 UID）下的全部进程，包括主进程与各服务进程。 */
    public static void killAll(Context context) {
        int myUid = Process.myUid();
        // 1) 先结束所有 Service / 移除前台通知（尽力而为，卡死时可能无效）
        try {
            if (context != null) {
                context.stopService(new android.content.Intent(context,
                        com.autoclick.app.service.ClickerService.class));
            }
        } catch (Throwable ignored) {
        }
        // 2) 列出本 UID 的所有进程并逐个 kill
        try {
            if (context != null) {
                ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                    if (procs != null) {
                        for (ActivityManager.RunningAppProcessInfo info : procs) {
                            if (info.uid == myUid) {
                                Log.w(TAG, "killProcess pid=" + info.pid + " name=" + info.processName);
                                Process.killProcess(info.pid);
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "killAll failed", t);
        }
        // 3) 兜底：当前进程自杀 + 立即退出
        killSelf();
    }

    /** 不依赖任何组件的最后手段。 */
    public static void halt() {
        try {
            Runtime.getRuntime().halt(0);
        } catch (Throwable ignored) {
        }
        try {
            System.exit(0);
        } catch (Throwable ignored) {
        }
    }

    /** 是否处于独立进程（例如无障碍服务单独进程）。 */
    public static boolean isSeparateProcess() {
        return Build.VERSION.SDK_INT >= 28 && Process.isIsolated();
    }
}
