package com.autoclick.app.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ClickActionTest {

    @Test
    public void defaults_areTap() {
        ClickAction a = new ClickAction();
        assertEquals(ClickAction.TYPE_TAP, a.type);
        assertTrue(a.enabled);
    }

    @Test
    public void copy_isIndependent() {
        ClickAction a = new ClickAction(1, ClickAction.TYPE_TAP, 10, 20);
        a.label = "x";
        ClickAction b = a.copy();
        b.x = 99;
        assertEquals(10, a.x);
        assertEquals(99, b.x);
        assertEquals("x", b.label);
    }

    @Test
    public void title_usesLabelWhenPresent() {
        ClickAction a = new ClickAction(1, ClickAction.TYPE_TAP, 5, 6);
        a.label = "  任务按钮  ";
        assertEquals("任务按钮", a.title());
    }

    @Test
    public void title_defaultFormats() {
        ClickAction tap = new ClickAction(1, ClickAction.TYPE_TAP, 540, 1200);
        assertEquals("点击 (540, 1200)", tap.title());
        ClickAction wait = new ClickAction(2, ClickAction.TYPE_WAIT, 0, 0);
        assertEquals("等待", wait.title());
    }

    @Test
    public void sanitize_clampsValues() {
        ClickAction a = new ClickAction(1, ClickAction.TYPE_TAP, -50, 5000);
        a.durationMs = 0;
        a.delayMs = -5;
        a.sanitize(1080, 2400);
        assertEquals(0, a.x);
        assertEquals(2399, a.y);
        assertEquals(1, a.durationMs);
        assertEquals(0, a.delayMs);
    }

    @Test
    public void isGesture() {
        assertTrue(new ClickAction(1, ClickAction.TYPE_SWIPE, 0, 0).isGesture());
        assertTrue(new ClickAction(1, ClickAction.TYPE_LONG_PRESS, 0, 0).isGesture());
        assertFalse(new ClickAction(1, ClickAction.TYPE_WAIT, 0, 0).isGesture());
    }

    @Test
    public void typeNames() {
        assertEquals("单击", ClickAction.typeName(ClickAction.TYPE_TAP));
        assertEquals("滑动", ClickAction.typeName(ClickAction.TYPE_SWIPE));
        assertEquals("长按", ClickAction.typeName(ClickAction.TYPE_LONG_PRESS));
        assertEquals("等待", ClickAction.typeName(ClickAction.TYPE_WAIT));
    }
}
