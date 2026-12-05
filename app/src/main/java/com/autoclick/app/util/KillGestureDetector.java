package com.autoclick.app.util;

/**
 * 紧急强杀手势判定器（纯逻辑，无 Android 依赖，便于 JVM 单测）。
 *
 * <p>规则：在 {@link #windowMs} 时间窗内连续按下 {@link #requiredPresses} 次音量键即触发强杀；
 * 任何非音量键、超过时间窗、或时间倒退都会重置计数。</p>
 */
public final class KillGestureDetector {

    public static final int DEFAULT_REQUIRED_PRESSES = 4;
    public static final long DEFAULT_WINDOW_MS = 1500L;

    private final int requiredPresses;
    private final long windowMs;
    private int count;
    private long firstPressAt;
    private long lastPressAt;

    public KillGestureDetector() {
        this(DEFAULT_REQUIRED_PRESSES, DEFAULT_WINDOW_MS);
    }

    public KillGestureDetector(int requiredPresses, long windowMs) {
        this.requiredPresses = Math.max(2, requiredPresses);
        this.windowMs = Math.max(1L, windowMs);
    }

    public int getCount() {
        return count;
    }

    public long getWindowMs() {
        return windowMs;
    }

    public int getRequiredPresses() {
        return requiredPresses;
    }

    public void reset() {
        count = 0;
        firstPressAt = 0L;
        lastPressAt = 0L;
    }

    /**
     * 记录一次按键。
     *
     * @param keyCode    按键码（仅 KEYCODE_VOLUME_UP / KEYCODE_VOLUME_DOWN 计入）
     * @param isDown     是否为按下事件（抬起事件不计入）
     * @param isRepeat   是否为长按自动重复（不计入）
     * @param eventTime  事件时间戳（毫秒，单调递增）
     * @return 达到阈值返回 true，调用方应立即执行强杀
     */
    public boolean onKey(int keyCode, boolean isDown, boolean isRepeat, long eventTime) {
        if (!isVolumeKey(keyCode)) {
            // 任何非音量键都会打断连按序列，避免误触
            reset();
            return false;
        }
        if (!isDown || isRepeat) {
            return false;
        }
        long now = eventTime < 0L ? System.currentTimeMillis() : eventTime;
        // 时间倒退或超出时间窗：从这次按键重新计数
        if (count > 0 && (now < lastPressAt || now - firstPressAt > windowMs)) {
            count = 0;
        }
        if (count == 0) {
            firstPressAt = now;
        }
        lastPressAt = now;
        count++;
        if (count >= requiredPresses) {
            reset();
            return true;
        }
        return false;
    }

    public static boolean isVolumeKey(int keyCode) {
        return keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN;
    }
}
