package com.autoclick.app.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 点位集合：一组可复用的动作序列，点击即可直接运行。 */
public class ActionGroup {

    public String id = "";
    public String name = "集合";
    public long createdAt;
    public final List<ClickAction> actions = new ArrayList<>();

    public ActionGroup() {
    }

    public ActionGroup(String id, String name, long createdAt) {
        this.id = id;
        this.name = name;
        this.createdAt = createdAt;
    }

    public int size() {
        return actions.size();
    }

    /** 深拷贝一份动作列表（运行集合时不影响集合本身）。 */
    public List<ClickAction> copyActions() {
        List<ClickAction> out = new ArrayList<>();
        for (ClickAction a : actions) out.add(a.copy());
        return out;
    }

    /** 概要，例如 "3 个动作 · 单击×2 · 滑动×1"。 */
    public String summary() {
        int tap = 0, swipe = 0, longPress = 0, wait = 0;
        for (ClickAction a : actions) {
            switch (a.type) {
                case ClickAction.TYPE_SWIPE: swipe++; break;
                case ClickAction.TYPE_LONG_PRESS: longPress++; break;
                case ClickAction.TYPE_WAIT: wait++; break;
                default: tap++; break;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(actions.size()).append(" 个动作");
        if (tap > 0) sb.append(" · 单击×").append(tap);
        if (longPress > 0) sb.append(" · 长按×").append(longPress);
        if (swipe > 0) sb.append(" · 滑动×").append(swipe);
        if (wait > 0) sb.append(" · 等待×").append(wait);
        return sb.toString();
    }

    public JSONObject toJsonObject() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("createdAt", createdAt);
        JSONArray arr = new JSONArray();
        for (ClickAction a : actions) {
            JSONObject j = new JSONObject();
            j.put("id", a.id);
            j.put("type", a.type);
            j.put("label", a.label == null ? "" : a.label);
            j.put("x", a.x);
            j.put("y", a.y);
            j.put("x2", a.x2);
            j.put("y2", a.y2);
            j.put("duration", a.durationMs);
            j.put("delay", a.delayMs);
            j.put("enabled", a.enabled);
            arr.put(j);
        }
        o.put("actions", arr);
        return o;
    }

    public static ActionGroup fromJsonObject(JSONObject o) {
        if (o == null) return null;
        ActionGroup g = new ActionGroup();
        g.id = o.optString("id", "");
        g.name = o.optString("name", "集合");
        g.createdAt = o.optLong("createdAt", 0L);
        JSONArray arr = o.optJSONArray("actions");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject j = arr.optJSONObject(i);
                if (j == null) continue;
                ClickAction a = new ClickAction();
                a.id = j.optInt("id", i + 1);
                a.type = j.optInt("type", ClickAction.TYPE_TAP);
                a.label = j.optString("label", "");
                a.x = j.optInt("x", 0);
                a.y = j.optInt("y", 0);
                a.x2 = j.optInt("x2", 0);
                a.y2 = j.optInt("y2", 0);
                a.durationMs = j.optInt("duration", 60);
                a.delayMs = j.optInt("delay", 0);
                a.enabled = j.optBoolean("enabled", true);
                g.actions.add(a);
            }
        }
        if (g.id.isEmpty()) g.id = "g" + g.createdAt + "-" + g.actions.size();
        if (g.name.trim().isEmpty()) g.name = "集合";
        return g;
    }
}
