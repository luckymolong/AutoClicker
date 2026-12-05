package com.autoclick.app.util;

import android.content.Context;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.WindowManager;
import android.widget.Toast;

import com.autoclick.app.model.ClickAction;
import com.autoclick.app.model.Profile;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public final class Utils {

    private Utils() {
    }

    public static int dp(Context context, float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    public static void toast(Context context, String text) {
        if (context == null || text == null) return;
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show();
    }

    public static String readText(Context context, Uri uri) {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static String formatDuration(long millis) {
        long totalSec = millis / 1000L;
        long h = totalSec / 3600L;
        long m = (totalSec % 3600L) / 60L;
        long s = totalSec % 60L;
        if (h > 0) return String.format(java.util.Locale.CHINA, "%d:%02d:%02d", h, m, s);
        return String.format(java.util.Locale.CHINA, "%d:%02d", m, s);
    }

    /** 真实屏幕像素尺寸（含状态栏/导航栏；兼容 API 30+ WindowMetrics）。 */
    public static int[] screenSize(Context context) {
        if (context != null) {
            try {
                WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
                        if (bounds.width() > 0 && bounds.height() > 0) {
                            return new int[]{bounds.width(), bounds.height()};
                        }
                    } else {
                        DisplayMetrics dm = new DisplayMetrics();
                        wm.getDefaultDisplay().getRealMetrics(dm);
                        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                            return new int[]{dm.widthPixels, dm.heightPixels};
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            DisplayMetrics dm = context.getResources().getDisplayMetrics();
            return new int[]{dm.widthPixels, dm.heightPixels};
        }
        return new int[]{1080, 1920};
    }

    /** 屏幕旋转角度（0/90/180/270），失败返回 0。 */
    public static int displayRotation(Context context) {
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) return wm.getDefaultDisplay().getRotation();
        } catch (Exception ignored) {
        }
        return 0;
    }

    /**
     * 若方案记录的分辨率与当前屏幕不一致（换机 / 分辨率变化 / 分屏），按比例缩放所有坐标。
     * 同时把方案的屏幕元数据刷新为当前值。
     */
    public static void adaptProfileToScreen(Context context, Profile profile) {
        if (profile == null) return;
        int[] size = screenSize(context);
        int oldW = profile.screenW;
        int oldH = profile.screenH;
        if (oldW > 0 && oldH > 0
                && (Math.abs(oldW - size[0]) > 8 || Math.abs(oldH - size[1]) > 8)) {
            float scaleX = size[0] / (float) oldW;
            float scaleY = size[1] / (float) oldH;
            for (ClickAction action : profile.actions) {
                action.x = clamp(Math.round(action.x * scaleX), size[0]);
                action.y = clamp(Math.round(action.y * scaleY), size[1]);
                action.x2 = clamp(Math.round(action.x2 * scaleX), size[0]);
                action.y2 = clamp(Math.round(action.y2 * scaleY), size[1]);
            }
        }
        profile.screenW = size[0];
        profile.screenH = size[1];
    }

    private static int clamp(int value, int max) {
        if (max <= 0) return Math.max(0, value);
        return Math.max(0, Math.min(value, max - 1));
    }
}
