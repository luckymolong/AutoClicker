package com.autoclick.app.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 一套完整的连点方案：引擎、参数、点位列表。 */
public class Profile {

    public static final String ENGINE_ACCESSIBILITY = "accessibility";
    public static final String ENGINE_ROOT = "root";
    public static final String ENGINE_ADB = "adb";

    public String name = "默认方案";
    public String engineId = ENGINE_ACCESSIBILITY;

    /** 全局点击间隔（毫秒） */
    public int intervalMs = 100;
    /** 按压时长（毫秒） */
    public int tapDurationMs = 60;
    /** 点击坐标随机偏移 ±px */
    public int randomOffsetPx = 0;
    /** 间隔随机抖动 ±ms */
    public int randomJitterMs = 0;
    /** 循环次数，0 = 无限 */
    public int loopCount = 0;
    /** 开始前倒计时（毫秒） */
    public int startDelayMs = 1500;

    public boolean vibrate = true;
    public boolean keepScreenOn = true;
    public boolean showFloatingPanel = true;

    public String adbHost = "127.0.0.1";
    public int adbPort = 5555;

    /** 保存点位时的屏幕像素尺寸，用于换机/分辨率变化时按比例换算坐标 */
    public int screenW = 0;
    public int screenH = 0;

    public final List<ClickAction> actions = new ArrayList<>();

    public Profile copy() {
        Profile p = new Profile();
        p.name = name;
        p.engineId = engineId;
        p.intervalMs = intervalMs;
        p.tapDurationMs = tapDurationMs;
        p.randomOffsetPx = randomOffsetPx;
        p.randomJitterMs = randomJitterMs;
        p.loopCount = loopCount;
        p.startDelayMs = startDelayMs;
        p.vibrate = vibrate;
        p.keepScreenOn = keepScreenOn;
        p.showFloatingPanel = showFloatingPanel;
        p.adbHost = adbHost;
        p.adbPort = adbPort;
        p.screenW = screenW;
        p.screenH = screenH;
        for (ClickAction a : actions) p.actions.add(a.copy());
        return p;
    }

    public List<ClickAction> enabledActions() {
        List<ClickAction> out = new ArrayList<>();
        for (ClickAction a : actions) {
            if (a.enabled) out.add(a);
        }
        return out;
    }

    public int nextId() {
        int max = 0;
        for (ClickAction a : actions) max = Math.max(max, a.id);
        return max + 1;
    }

    public void normalize() {
        if (engineId == null) engineId = ENGINE_ACCESSIBILITY;
        if (!ENGINE_ROOT.equals(engineId) && !ENGINE_ADB.equals(engineId)) {
            engineId = ENGINE_ACCESSIBILITY;
        }
        intervalMs = clamp(intervalMs, 10, 600000);
        tapDurationMs = clamp(tapDurationMs, 1, 60000);
        randomOffsetPx = clamp(randomOffsetPx, 0, 500);
        randomJitterMs = clamp(randomJitterMs, 0, 5000);
        loopCount = clamp(loopCount, 0, 1000000);
        startDelayMs = clamp(startDelayMs, 0, 600000);
        if (adbPort <= 0 || adbPort > 65535) adbPort = 5555;
        if (adbHost == null || adbHost.trim().isEmpty()) adbHost = "127.0.0.1";
        if (name == null) name = "默认方案";
        for (ClickAction a : actions) {
            if (a == null) continue;
            // 越界 type 统一按单击处理
            if (a.type < ClickAction.TYPE_TAP || a.type > ClickAction.TYPE_WAIT) {
                a.type = ClickAction.TYPE_TAP;
            }
            if (a.delayMs < 0) a.delayMs = 0;
            if (a.type == ClickAction.TYPE_WAIT) {
                if (a.durationMs < 1) a.durationMs = 1000;
            } else if (a.type == ClickAction.TYPE_LONG_PRESS) {
                if (a.durationMs < 300) a.durationMs = 800;
            } else if (a.durationMs < 1) {
                a.durationMs = tapDurationMs;
            }
        }
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    public String toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("engine", engineId);
            o.put("interval", intervalMs);
            o.put("tapDuration", tapDurationMs);
            o.put("offset", randomOffsetPx);
            o.put("jitter", randomJitterMs);
            o.put("loop", loopCount);
            o.put("startDelay", startDelayMs);
            o.put("vibrate", vibrate);
            o.put("keepScreenOn", keepScreenOn);
            o.put("showPanel", showFloatingPanel);
            o.put("adbHost", adbHost);
            o.put("adbPort", adbPort);
            o.put("screenW", screenW);
            o.put("screenH", screenH);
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
        } catch (JSONException e) {
            // 序列化失败时不要写入半截数据
            return null;
        }
        return o.toString();
    }

    /** 把动作列表序列化为 JSON 数组字符串（失败返回 null）。 */
    public static String actionsToJson(List<ClickAction> actions) {
        if (actions == null) return null;
        try {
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
            return arr.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    /** 解析 JSON 数组字符串为动作列表（失败返回空列表）。 */
    public static List<ClickAction> actionsFromJson(String json) {
        List<ClickAction> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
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
                out.add(a);
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    public static Profile fromJson(String json) {
        Profile p = new Profile();
        if (json == null || json.trim().isEmpty()) return p;
        try {
            JSONObject o = new JSONObject(json);
            p.name = o.optString("name", p.name);
            p.engineId = o.optString("engine", p.engineId);
            p.intervalMs = o.optInt("interval", p.intervalMs);
            p.tapDurationMs = o.optInt("tapDuration", p.tapDurationMs);
            p.randomOffsetPx = o.optInt("offset", p.randomOffsetPx);
            p.randomJitterMs = o.optInt("jitter", p.randomJitterMs);
            p.loopCount = o.optInt("loop", p.loopCount);
            p.startDelayMs = o.optInt("startDelay", p.startDelayMs);
            p.vibrate = o.optBoolean("vibrate", p.vibrate);
            p.keepScreenOn = o.optBoolean("keepScreenOn", p.keepScreenOn);
            p.showFloatingPanel = o.optBoolean("showPanel", p.showFloatingPanel);
            p.adbHost = o.optString("adbHost", p.adbHost);
            p.adbPort = o.optInt("adbPort", p.adbPort);
            p.screenW = o.optInt("screenW", 0);
            p.screenH = o.optInt("screenH", 0);
            JSONArray arr = o.optJSONArray("actions");
            p.actions.clear();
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
                    a.durationMs = j.optInt("duration", p.tapDurationMs);
                    a.delayMs = j.optInt("delay", 0);
                    a.enabled = j.optBoolean("enabled", true);
                    p.actions.add(a);
                }
            }
        } catch (JSONException ignored) {
        }
        p.normalize();
        return p;
    }
}
