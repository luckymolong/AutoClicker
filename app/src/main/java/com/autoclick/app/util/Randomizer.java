package com.autoclick.app.util;

import java.util.Random;

/** 随机偏移 / 抖动计算（纯函数，便于单元测试）。 */
public final class Randomizer {

    private Randomizer() {
    }

    /** 返回 [-radius, radius] 的随机偏移；radius <= 0 时返回 0。 */
    public static int offset(Random random, int radius) {
        if (radius <= 0) return 0;
        return random.nextInt(radius * 2 + 1) - radius;
    }

    /** 在 base 上叠加偏移，并保证非负。 */
    public static int coordinate(Random random, int base, int radius) {
        int v = base + offset(random, radius);
        return Math.max(0, v);
    }

    /** 计算下一次调度延迟：全局间隔 + 动作后延迟 + 随机抖动，最小 1ms。 */
    public static long nextDelayMs(Random random, int intervalMs, int actionDelayMs, int jitterMs) {
        int base = Math.max(1, intervalMs) + Math.max(0, actionDelayMs);
        int jitter = jitterMs > 0 ? offset(random, jitterMs) : 0;
        long v = (long) base + jitter;
        return Math.max(1L, v);
    }
}
