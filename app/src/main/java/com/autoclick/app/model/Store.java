package com.autoclick.app.model;

import android.content.Context;
import android.content.SharedPreferences;

/** SharedPreferences 持久化。 */
public final class Store {

    private static final String PREF = "autoclicker";
    private static final String KEY_PROFILE = "profile";
    private static final String KEY_PANEL_X = "panel_x";
    private static final String KEY_PANEL_Y = "panel_y";

    private Store() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static Profile load(Context context) {
        String json = prefs(context).getString(KEY_PROFILE, null);
        return Profile.fromJson(json);
    }

    /**
     * 保存方案。数据量很小（几十 KB 以内），使用 commit() 同步落盘，
     * 避免 onPause 之后进程立刻被杀导致最后一次修改丢失。
     */
    public static void save(Context context, Profile profile) {
        if (profile == null) return;
        profile.normalize();
        String json = profile.toJson();
        if (json == null || json.isEmpty()) return;
        try {
            prefs(context).edit().putString(KEY_PROFILE, json).commit();
        } catch (Exception ignored) {
        }
    }

    public static int[] loadPanelPosition(Context context, int defX, int defY) {
        SharedPreferences p = prefs(context);
        return new int[]{p.getInt(KEY_PANEL_X, defX), p.getInt(KEY_PANEL_Y, defY)};
    }

    public static void savePanelPosition(Context context, int x, int y) {
        prefs(context).edit().putInt(KEY_PANEL_X, x).putInt(KEY_PANEL_Y, y).apply();
    }
}
