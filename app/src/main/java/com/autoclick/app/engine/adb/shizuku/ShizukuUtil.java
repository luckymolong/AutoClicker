package com.autoclick.app.engine.adb.shizuku;

import android.content.pm.PackageManager;
import android.util.Log;

import rikka.shizuku.Shizuku;

/**
 * Shizuku 可用性 / 权限封装。
 *
 * <p>Shizuku 是一个「ADB 权限代理」：用户安装 Shizuku 并通过无线调试配对（或 Root）启动它之后，
 * 普通应用就能以 shell UID 执行命令 —— 等价于 adb shell input tap，
 * 因此可以完全替代本应用自己实现 SPAKE2 配对的方案。</p>
 *
 * <p>本类只做状态查询与权限申请，实际命令执行见 {@link ShizukuShell}。</p>
 */
public final class ShizukuUtil {

    private static final String TAG = "AutoClickerShizuku";

    /** Shizuku 权限申请请求码（必须与监听方一致） */
    public static final int REQUEST_CODE = 0x5A1C;

    /** 状态枚举，供 UI 展示。 */
    public enum State {
        /** 未安装或未启动 Shizuku */
        NOT_RUNNING,
        /** Shizuku 在运行，但本应用还没有权限 */
        NO_PERMISSION,
        /** 已授权，可用 */
        READY,
    }

    private ShizukuUtil() {
    }

    /** Shizuku 服务是否已启动（binder 可用）。 */
    public static boolean isBinderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 是否已获得 Shizuku 授权。 */
    public static boolean hasPermission() {
        try {
            if (!Shizuku.pingBinder()) return false;
            // Android 11+ 使用运行时权限模型；更早版本默认已授权
            if (Shizuku.isPreV11()) return true;
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            Log.w(TAG, "check permission failed", t);
            return false;
        }
    }

    public static State getState() {
        if (!isBinderAlive()) return State.NOT_RUNNING;
        return hasPermission() ? State.READY : State.NO_PERMISSION;
    }

    /** 已就绪：binder 活着且已授权。 */
    public static boolean isReady() {
        return getState() == State.READY;
    }

    /**
     * 申请权限（需在主线程调用；结果通过 Shizuku 的
     * OnRequestPermissionResultListener 回调）。
     *
     * @return 是否已发起申请（或已经有权限）
     */
    public static boolean requestPermission() {
        try {
            if (!Shizuku.pingBinder()) return false;
            if (Shizuku.isPreV11()) return hasPermission();
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true;
            Shizuku.requestPermission(REQUEST_CODE);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "request permission failed", t);
            return false;
        }
    }

    /** 面向用户的简要状态文案。 */
    public static String statusText() {
        switch (getState()) {
            case READY:
                return "Shizuku 已授权（ADB 权限）";
            case NO_PERMISSION:
                return "Shizuku 已运行，待授权（点此申请）";
            case NOT_RUNNING:
            default:
                return "Shizuku 未运行（需先安装并启动 Shizuku）";
        }
    }

    /** 诊断用：Shizuku 版本号。 */
    public static int getVersion() {
        try {
            return Shizuku.getVersion();
        } catch (Throwable t) {
            return -1;
        }
    }
}
