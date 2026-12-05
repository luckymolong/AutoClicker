package com.autoclick.app.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

public class ActionGroupTest {

    @Test
    public void copyActions_isDeep() {
        ActionGroup g = new ActionGroup("g1", "签到", 1L);
        ClickAction a = new ClickAction(1, ClickAction.TYPE_TAP, 100, 200);
        a.label = "按钮";
        g.actions.add(a);

        List<ClickAction> copy = g.copyActions();
        assertEquals(1, copy.size());
        copy.get(0).x = 999;
        copy.get(0).label = "改";
        assertEquals(100, g.actions.get(0).x);
        assertEquals("按钮", g.actions.get(0).label);
    }

    @Test
    public void summary_countsByType() {
        ActionGroup g = new ActionGroup("g2", "混合", 2L);
        g.actions.add(new ClickAction(1, ClickAction.TYPE_TAP, 0, 0));
        g.actions.add(new ClickAction(2, ClickAction.TYPE_TAP, 1, 1));
        g.actions.add(new ClickAction(3, ClickAction.TYPE_SWIPE, 2, 2));
        g.actions.add(new ClickAction(4, ClickAction.TYPE_LONG_PRESS, 3, 3));
        g.actions.add(new ClickAction(5, ClickAction.TYPE_WAIT, 0, 0));

        String s = g.summary();
        assertTrue(s.contains("5 个动作"));
        assertTrue(s.contains("单击×2"));
        assertTrue(s.contains("滑动×1"));
        assertTrue(s.contains("长按×1"));
        assertTrue(s.contains("等待×1"));
    }

    @Test
    public void json_roundTrip() throws Exception {
        ActionGroup g = new ActionGroup("g3", "测试", 123L);
        ClickAction tap = new ClickAction(1, ClickAction.TYPE_TAP, 10, 20);
        tap.durationMs = 80;
        tap.delayMs = 15;
        tap.label = "A";
        ClickAction swipe = new ClickAction(2, ClickAction.TYPE_SWIPE, 30, 40);
        swipe.x2 = 50;
        swipe.y2 = 60;
        swipe.durationMs = 300;
        swipe.enabled = false;
        g.actions.add(tap);
        g.actions.add(swipe);

        JSONObject o = g.toJsonObject();
        ActionGroup back = ActionGroup.fromJsonObject(o);

        assertNotNull(back);
        assertEquals("g3", back.id);
        assertEquals("测试", back.name);
        assertEquals(123L, back.createdAt);
        assertEquals(2, back.actions.size());
        assertEquals(10, back.actions.get(0).x);
        assertEquals(80, back.actions.get(0).durationMs);
        assertEquals(15, back.actions.get(0).delayMs);
        assertEquals("A", back.actions.get(0).label);
        assertEquals(ClickAction.TYPE_SWIPE, back.actions.get(1).type);
        assertEquals(50, back.actions.get(1).x2);
        assertFalse(back.actions.get(1).enabled);
    }

    @Test
    public void fromJson_nullOrEmpty() {
        assertNull(ActionGroup.fromJsonObject(null));
        ActionGroup g = ActionGroup.fromJsonObject(new JSONObject());
        assertNotNull(g);
        assertEquals(0, g.actions.size());
        assertEquals("集合", g.name);
        assertFalse(g.id.isEmpty());
    }

    @Test
    public void fromJson_blankNameGetsDefault() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", "gx");
        o.put("name", "   ");
        ActionGroup g = ActionGroup.fromJsonObject(o);
        assertEquals("集合", g.name);
    }

    @Test
    public void profileActionsCodec_roundTrip() {
        Profile p = new Profile();
        p.actions.add(new ClickAction(1, ClickAction.TYPE_TAP, 5, 6));
        p.actions.add(new ClickAction(2, ClickAction.TYPE_LONG_PRESS, 7, 8));

        String json = Profile.actionsToJson(p.actions);
        assertNotNull(json);
        List<ClickAction> back = Profile.actionsFromJson(json);
        assertEquals(2, back.size());
        assertEquals(5, back.get(0).x);
        assertEquals(ClickAction.TYPE_LONG_PRESS, back.get(1).type);
    }

    @Test
    public void profileActionsCodec_invalidJsonGivesEmpty() {
        assertEquals(0, Profile.actionsFromJson("not-json").size());
        assertEquals(0, Profile.actionsFromJson(null).size());
        assertEquals(0, Profile.actionsFromJson("").size());
    }
}
