package com.autoclick.app.model;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 点位集合的持久化（独立 SharedPreferences，与主方案解耦）。 */
public final class GroupStore {

    private static final String PREF = "autoclicker_groups";
    private static final String KEY_GROUPS = "groups";

    private GroupStore() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static List<ActionGroup> load(Context context) {
        List<ActionGroup> out = new ArrayList<>();
        String json = prefs(context).getString(KEY_GROUPS, null);
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                ActionGroup g = ActionGroup.fromJsonObject(arr.optJSONObject(i));
                if (g != null && !g.actions.isEmpty()) out.add(g);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    public static void save(Context context, List<ActionGroup> groups) {
        if (groups == null) return;
        JSONArray arr = new JSONArray();
        for (ActionGroup g : groups) {
            try {
                arr.put(g.toJsonObject());
            } catch (JSONException ignored) {
            }
        }
        try {
            prefs(context).edit().putString(KEY_GROUPS, arr.toString()).commit();
        } catch (Exception ignored) {
        }
    }

    public static void add(Context context, ActionGroup group) {
        if (group == null) return;
        List<ActionGroup> list = load(context);
        list.add(0, group);
        save(context, list);
    }

    public static void remove(Context context, String groupId) {
        List<ActionGroup> list = load(context);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id.equals(groupId)) {
                list.remove(i);
            }
        }
        save(context, list);
    }
}
