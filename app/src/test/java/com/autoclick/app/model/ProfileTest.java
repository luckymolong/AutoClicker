package com.autoclick.app.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ProfileTest {

    @Test
    public void normalize_clampsRanges() {
        Profile p = new Profile();
        p.intervalMs = 0;
        p.tapDurationMs = 0;
        p.randomOffsetPx = -3;
        p.randomJitterMs = -10;
        p.loopCount = -1;
        p.adbPort = 0;
        p.normalize();
        assertEquals(10, p.intervalMs);
        assertEquals(1, p.tapDurationMs);
        assertEquals(0, p.randomOffsetPx);
        assertEquals(0, p.randomJitterMs);
        assertEquals(0, p.loopCount);
        assertEquals(5555, p.adbPort);
    }

    @Test
    public void normalize_fixesUnknownEngine() {
        Profile p = new Profile();
        p.engineId = "bogus";
        p.normalize();
        assertEquals(Profile.ENGINE_ACCESSIBILITY, p.engineId);
        p.engineId = Profile.ENGINE_ROOT;
        p.normalize();
        assertEquals(Profile.ENGINE_ROOT, p.engineId);
    }

    @Test
    public void nextId_incrementsFromMax() {
        Profile p = new Profile();
        p.actions.add(new ClickAction(3, ClickAction.TYPE_TAP, 0, 0));
        p.actions.add(new ClickAction(7, ClickAction.TYPE_TAP, 0, 0));
        assertEquals(8, p.nextId());
        assertEquals(1, new Profile().nextId());
    }

    @Test
    public void enabledActions_filter() {
        Profile p = new Profile();
        ClickAction a = new ClickAction(1, ClickAction.TYPE_TAP, 0, 0);
        ClickAction b = new ClickAction(2, ClickAction.TYPE_TAP, 0, 0);
        b.enabled = false;
        p.actions.add(a);
        p.actions.add(b);
        assertEquals(1, p.enabledActions().size());
    }

    @Test
    public void copy_isDeep() {
        Profile p = new Profile();
        p.actions.add(new ClickAction(1, ClickAction.TYPE_TAP, 10, 10));
        Profile q = p.copy();
        q.actions.get(0).x = 999;
        q.engineId = Profile.ENGINE_ROOT;
        assertEquals(10, p.actions.get(0).x);
        assertEquals(Profile.ENGINE_ACCESSIBILITY, p.engineId);
    }

    @Test
    public void json_roundTrip() {
        Profile p = new Profile();
        p.engineId = Profile.ENGINE_ADB;
        p.intervalMs = 250;
        p.randomOffsetPx = 12;
        p.loopCount = 3;
        p.adbHost = "192.168.1.5";
        p.adbPort = 5555;
        ClickAction a = new ClickAction(1, ClickAction.TYPE_SWIPE, 100, 200);
        a.x2 = 300;
        a.y2 = 400;
        a.durationMs = 320;
        a.delayMs = 50;
        p.actions.add(a);

        Profile q = Profile.fromJson(p.toJson());
        assertEquals(Profile.ENGINE_ADB, q.engineId);
        assertEquals(250, q.intervalMs);
        assertEquals(12, q.randomOffsetPx);
        assertEquals(3, q.loopCount);
        assertEquals("192.168.1.5", q.adbHost);
        assertEquals(1, q.actions.size());
        assertEquals(100, q.actions.get(0).x);
        assertEquals(300, q.actions.get(0).x2);
        assertEquals(320, q.actions.get(0).durationMs);
        assertTrue(q.actions.get(0).enabled);
    }

    @Test
    public void json_invalidFallsBackToDefaults() {
        Profile p = Profile.fromJson("not-json");
        assertEquals(Profile.ENGINE_ACCESSIBILITY, p.engineId);
        assertEquals(100, p.intervalMs);
        assertFalse(p.actions.size() > 0);
    }
}
