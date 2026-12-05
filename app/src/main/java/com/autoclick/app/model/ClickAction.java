package com.autoclick.app.model;

import java.util.Locale;

/** 一个可执行的点击动作（点位/滑动/长按/等待）。坐标均为屏幕绝对像素。 */
public class ClickAction {

    public static final int TYPE_TAP = 0;
    public static final int TYPE_SWIPE = 1;
    public static final int TYPE_LONG_PRESS = 2;
    public static final int TYPE_WAIT = 3;

    public int id;
    public int type = TYPE_TAP;
    public String label = "";
    public int x;
    public int y;
    public int x2;
    public int y2;
    /** 点击按住时长 / 长按时长 / 滑动时长（毫秒） */
    public int durationMs = 60;
    /** 本动作执行后的额外延迟（毫秒），叠加在全局间隔之上 */
    public int delayMs = 0;
    public boolean enabled = true;

    public ClickAction() {
    }

    public ClickAction(int id, int type, int x, int y) {
        this.id = id;
        this.type = type;
        this.x = x;
        this.y = y;
    }

    public boolean isGesture() {
        return type == TYPE_TAP || type == TYPE_SWIPE || type == TYPE_LONG_PRESS;
    }

    public ClickAction copy() {
        ClickAction c = new ClickAction();
        c.id = id;
        c.type = type;
        c.label = label;
        c.x = x;
        c.y = y;
        c.x2 = x2;
        c.y2 = y2;
        c.durationMs = durationMs;
        c.delayMs = delayMs;
        c.enabled = enabled;
        return c;
    }

    public static String typeName(int type) {
        switch (type) {
            case TYPE_TAP: return "单击";
            case TYPE_SWIPE: return "滑动";
            case TYPE_LONG_PRESS: return "长按";
            case TYPE_WAIT: return "等待";
            default: return "未知";
        }
    }

    /** 列表标题，例如：点击 (540, 1200) */
    public String title() {
        if (label != null && !label.trim().isEmpty()) {
            return label.trim();
        }
        switch (type) {
            case TYPE_SWIPE:
                return String.format(Locale.CHINA, "滑动 (%d, %d) → (%d, %d)", x, y, x2, y2);
            case TYPE_LONG_PRESS:
                return String.format(Locale.CHINA, "长按 (%d, %d)", x, y);
            case TYPE_WAIT:
                return "等待";
            case TYPE_TAP:
            default:
                return String.format(Locale.CHINA, "点击 (%d, %d)", x, y);
        }
    }

    /** 列表副标题，例如：按住 60ms · 延迟 0ms */
    public String summary() {
        if (type == TYPE_WAIT) {
            return "等待 " + durationMs + "ms";
        }
        return "按住 " + durationMs + "ms · 延迟 " + delayMs + "ms";
    }

    public void sanitize(int screenW, int screenH) {
        if (durationMs < 1) durationMs = 1;
        if (durationMs > 60000) durationMs = 60000;
        if (delayMs < 0) delayMs = 0;
        if (delayMs > 600000) delayMs = 600000;
        x = clamp(x, 0, Math.max(0, screenW - 1));
        y = clamp(y, 0, Math.max(0, screenH - 1));
        x2 = clamp(x2, 0, Math.max(0, screenW - 1));
        y2 = clamp(y2, 0, Math.max(0, screenH - 1));
        if (label == null) label = "";
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }
}
