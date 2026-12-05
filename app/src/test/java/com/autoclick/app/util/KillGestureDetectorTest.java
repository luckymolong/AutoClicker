package com.autoclick.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class KillGestureDetectorTest {

    private static final int UP = android.view.KeyEvent.KEYCODE_VOLUME_UP;
    private static final int DOWN = android.view.KeyEvent.KEYCODE_VOLUME_DOWN;
    private static final int POWER = android.view.KeyEvent.KEYCODE_POWER;

    @Test
    public void defaults_areFourPressesIn1500ms() {
        KillGestureDetector d = new KillGestureDetector();
        assertEquals(4, d.getRequiredPresses());
        assertEquals(1500L, d.getWindowMs());
    }

    @Test
    public void fourPressesWithinWindow_triggers() {
        KillGestureDetector d = new KillGestureDetector();
        assertFalse(d.onKey(UP, true, false, 1000L));
        assertFalse(d.onKey(UP, true, false, 1100L));
        assertFalse(d.onKey(UP, true, false, 1200L));
        assertTrue(d.onKey(UP, true, false, 1300L));
    }

    @Test
    public void mixedUpAndDown_counts() {
        KillGestureDetector d = new KillGestureDetector();
        assertFalse(d.onKey(UP, true, false, 0L));
        assertFalse(d.onKey(DOWN, true, false, 100L));
        assertFalse(d.onKey(UP, true, false, 200L));
        assertTrue(d.onKey(DOWN, true, false, 300L));
    }

    @Test
    public void fourthPressAtExactWindowEdge_triggers() {
        KillGestureDetector d = new KillGestureDetector();
        d.onKey(UP, true, false, 1000L);
        d.onKey(UP, true, false, 1200L);
        d.onKey(UP, true, false, 1400L);
        // 距第一次恰好 1500ms，仍在窗口内
        assertTrue(d.onKey(UP, true, false, 2500L));
    }

    @Test
    public void slowPresses_neverTrigger() {
        KillGestureDetector d = new KillGestureDetector();
        // 每隔 1 秒按一次：窗口每次都会溢出重置，计数在 1 和 2 之间来回，永远到不了 4
        assertFalse(d.onKey(UP, true, false, 1000L));
        assertEquals(1, d.getCount());
        assertFalse(d.onKey(UP, true, false, 2000L));
        assertEquals(2, d.getCount());
        assertFalse(d.onKey(UP, true, false, 3000L));
        assertEquals(1, d.getCount());
        assertFalse(d.onKey(UP, true, false, 4000L));
        assertEquals(2, d.getCount());
    }

    @Test
    public void windowOverflow_restartsCount() {
        KillGestureDetector d = new KillGestureDetector();
        d.onKey(UP, true, false, 1000L);
        d.onKey(UP, true, false, 1100L);
        d.onKey(UP, true, false, 1200L);
        // 距第一次已超过 1500ms：重新计数，需要再按 4 下
        assertFalse(d.onKey(UP, true, false, 3000L));
        assertEquals(1, d.getCount());
        assertFalse(d.onKey(UP, true, false, 3100L));
        assertFalse(d.onKey(UP, true, false, 3200L));
        assertTrue(d.onKey(UP, true, false, 3300L));
    }

    @Test
    public void nonVolumeKey_resetsSequence() {
        KillGestureDetector d = new KillGestureDetector();
        d.onKey(UP, true, false, 100L);
        d.onKey(UP, true, false, 200L);
        d.onKey(UP, true, false, 300L);
        assertFalse(d.onKey(POWER, true, false, 400L));
        assertEquals(0, d.getCount());
        assertFalse(d.onKey(UP, true, false, 500L));
    }

    @Test
    public void keyUpEvents_areIgnored() {
        KillGestureDetector d = new KillGestureDetector();
        assertFalse(d.onKey(UP, false, false, 100L));
        assertFalse(d.onKey(UP, false, false, 200L));
        assertFalse(d.onKey(UP, false, false, 300L));
        assertFalse(d.onKey(UP, false, false, 400L));
        assertEquals(0, d.getCount());
    }

    @Test
    public void longPressRepeats_areIgnored() {
        KillGestureDetector d = new KillGestureDetector();
        assertFalse(d.onKey(UP, true, true, 100L));
        assertFalse(d.onKey(UP, true, true, 150L));
        assertFalse(d.onKey(UP, true, true, 200L));
        assertFalse(d.onKey(UP, true, true, 250L));
        assertEquals(0, d.getCount());
    }

    @Test
    public void timeGoingBackwards_restartsCount() {
        KillGestureDetector d = new KillGestureDetector();
        d.onKey(UP, true, false, 5000L);
        d.onKey(UP, true, false, 5100L);
        assertFalse(d.onKey(UP, true, false, 4000L));
        assertEquals(1, d.getCount());
    }

    @Test
    public void triggerResetsDetector() {
        KillGestureDetector d = new KillGestureDetector();
        d.onKey(UP, true, false, 100L);
        d.onKey(UP, true, false, 200L);
        d.onKey(UP, true, false, 300L);
        assertTrue(d.onKey(UP, true, false, 400L));
        assertEquals(0, d.getCount());
        // 触发后需要重新按满 4 下
        assertFalse(d.onKey(UP, true, false, 500L));
        assertFalse(d.onKey(UP, true, false, 600L));
        assertFalse(d.onKey(UP, true, false, 700L));
        assertTrue(d.onKey(UP, true, false, 800L));
    }

    @Test
    public void negativeTimestamp_fallsBackToWallClock() {
        KillGestureDetector d = new KillGestureDetector();
        // eventTime < 0 时用系统时间，快速连按应能触发
        assertFalse(d.onKey(UP, true, false, -1L));
        assertFalse(d.onKey(UP, true, false, -1L));
        assertFalse(d.onKey(UP, true, false, -1L));
        assertTrue(d.onKey(UP, true, false, -1L));
    }

    @Test
    public void zeroTimestamp_isTreatedAsValid() {
        KillGestureDetector d = new KillGestureDetector();
        assertFalse(d.onKey(UP, true, false, 0L));
        assertFalse(d.onKey(UP, true, false, 100L));
        assertFalse(d.onKey(UP, true, false, 200L));
        assertTrue(d.onKey(UP, true, false, 300L));
    }

    @Test
    public void customThreshold_isHonored() {
        KillGestureDetector d = new KillGestureDetector(2, 500L);
        assertEquals(2, d.getRequiredPresses());
        assertFalse(d.onKey(UP, true, false, 100L));
        assertTrue(d.onKey(UP, true, false, 200L));
    }

    @Test
    public void invalidConstructorArgs_areClamped() {
        KillGestureDetector d = new KillGestureDetector(1, 0L);
        assertEquals(2, d.getRequiredPresses());
        assertEquals(1L, d.getWindowMs());
    }

    @Test
    public void isVolumeKey() {
        assertTrue(KillGestureDetector.isVolumeKey(UP));
        assertTrue(KillGestureDetector.isVolumeKey(DOWN));
        assertFalse(KillGestureDetector.isVolumeKey(POWER));
        assertFalse(KillGestureDetector.isVolumeKey(android.view.KeyEvent.KEYCODE_HOME));
    }
}
