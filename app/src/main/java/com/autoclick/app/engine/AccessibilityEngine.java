package com.autoclick.app.engine;

import android.content.Context;

import com.autoclick.app.model.ClickAction;
import com.autoclick.app.service.AutoClickAccessibilityService;
import com.autoclick.app.util.Randomizer;

import java.util.Random;

/** 无障碍模式：通过 AccessibilityService.dispatchGesture 注入手势，无需 Root，兼容性最好。 */
public class AccessibilityEngine implements ClickEngine {

    public static final String ID = "accessibility";
    private final Random random = new Random();

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "无障碍模式";
    }

    @Override
    public boolean isAvailable(Context context) {
        return AutoClickAccessibilityService.isReady()
                || AutoClickAccessibilityService.isServiceEnabled(context);
    }

    @Override
    public String statusText(Context context) {
        if (AutoClickAccessibilityService.isReady()) return "服务已开启";
        if (AutoClickAccessibilityService.isServiceEnabled(context)) return "已开启（连接中…）";
        return "未开启";
    }

    @Override
    public boolean dispatch(ClickAction action, int randomOffsetPx) {
        if (action == null) return false;
        if (action.type == ClickAction.TYPE_WAIT) return true;
        AutoClickAccessibilityService service = AutoClickAccessibilityService.get();
        if (service == null) return false;
        switch (action.type) {
            case ClickAction.TYPE_SWIPE:
                return service.swipeSync(action.x, action.y, action.x2, action.y2, action.durationMs);
            case ClickAction.TYPE_LONG_PRESS:
                return service.longPressSync(
                        Randomizer.coordinate(random, action.x, randomOffsetPx),
                        Randomizer.coordinate(random, action.y, randomOffsetPx),
                        Math.max(300, action.durationMs));
            case ClickAction.TYPE_TAP:
            default:
                return service.tapSync(
                        Randomizer.coordinate(random, action.x, randomOffsetPx),
                        Randomizer.coordinate(random, action.y, randomOffsetPx),
                        action.durationMs);
        }
    }

    @Override
    public void release() {
        // 无障碍服务由系统管理，无需释放
    }
}
