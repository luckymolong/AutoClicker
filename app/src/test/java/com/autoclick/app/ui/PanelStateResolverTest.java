package com.autoclick.app.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.autoclick.app.ui.PanelStateResolver.Action;
import com.autoclick.app.ui.PanelStateResolver.Effective;
import com.autoclick.app.ui.PanelStateResolver.RuntimeState;

public class PanelStateResolverTest {

    // ---------- effective ----------

    @Test
    public void effective_mapsRuntimeState() {
        assertEquals(Effective.IDLE, PanelStateResolver.effective(RuntimeState.IDLE, true));
        assertEquals(Effective.RUNNING, PanelStateResolver.effective(RuntimeState.RUNNING, true));
        assertEquals(Effective.PAUSED, PanelStateResolver.effective(RuntimeState.PAUSED, true));
        assertEquals(Effective.IDLE, PanelStateResolver.effective(RuntimeState.ERROR, true));
    }

    @Test
    public void effective_serviceDead_alwaysIdle() {
        assertEquals(Effective.IDLE, PanelStateResolver.effective(RuntimeState.RUNNING, false));
        assertEquals(Effective.IDLE, PanelStateResolver.effective(RuntimeState.PAUSED, false));
        assertEquals(Effective.IDLE, PanelStateResolver.effective(RuntimeState.IDLE, false));
    }

    // ---------- play ----------

    @Test
    public void play_idle_starts() {
        assertEquals(Action.START, PanelStateResolver.onPlay(RuntimeState.IDLE, true));
        assertEquals(Action.START, PanelStateResolver.onPlay(RuntimeState.ERROR, true));
    }

    @Test
    public void play_paused_resumes() {
        assertEquals(Action.RESUME, PanelStateResolver.onPlay(RuntimeState.PAUSED, true));
    }

    @Test
    public void play_running_doesNothing() {
        assertEquals(Action.NONE, PanelStateResolver.onPlay(RuntimeState.RUNNING, true));
    }

    @Test
    public void play_serviceDead_startsInsteadOfResuming() {
        assertEquals(Action.START, PanelStateResolver.onPlay(RuntimeState.PAUSED, false));
        assertEquals(Action.START, PanelStateResolver.onPlay(RuntimeState.RUNNING, false));
    }

    // ---------- pause ----------

    @Test
    public void pause_onlyPauses_neverResumes() {
        assertEquals(Action.PAUSE, PanelStateResolver.onPause(RuntimeState.RUNNING, true));
        assertEquals(Action.NONE, PanelStateResolver.onPause(RuntimeState.PAUSED, true));
        assertEquals(Action.NONE, PanelStateResolver.onPause(RuntimeState.IDLE, true));
        assertEquals(Action.NONE, PanelStateResolver.onPause(RuntimeState.RUNNING, false));
    }

    // ---------- stop ----------

    @Test
    public void stop_worksWhileRunningAndPaused() {
        assertEquals(Action.STOP, PanelStateResolver.onStop(RuntimeState.RUNNING, true));
        assertEquals(Action.STOP, PanelStateResolver.onStop(RuntimeState.PAUSED, true));
    }

    @Test
    public void stop_idleOrDead_noop() {
        assertEquals(Action.NONE, PanelStateResolver.onStop(RuntimeState.IDLE, true));
        assertEquals(Action.NONE, PanelStateResolver.onStop(RuntimeState.ERROR, true));
        assertEquals(Action.NONE, PanelStateResolver.onStop(RuntimeState.RUNNING, false));
    }

    // ---------- enabled flags ----------

    @Test
    public void enabled_flags_matchState() {
        assertTrue(PanelStateResolver.playEnabled(RuntimeState.IDLE, true));
        assertTrue(PanelStateResolver.playEnabled(RuntimeState.PAUSED, true));
        assertFalse(PanelStateResolver.playEnabled(RuntimeState.RUNNING, true));

        assertTrue(PanelStateResolver.pauseEnabled(RuntimeState.RUNNING, true));
        assertFalse(PanelStateResolver.pauseEnabled(RuntimeState.PAUSED, true));
        assertFalse(PanelStateResolver.pauseEnabled(RuntimeState.IDLE, true));

        assertTrue(PanelStateResolver.stopEnabled(RuntimeState.RUNNING, true));
        assertTrue(PanelStateResolver.stopEnabled(RuntimeState.PAUSED, true));
        assertFalse(PanelStateResolver.stopEnabled(RuntimeState.IDLE, true));
        assertFalse(PanelStateResolver.stopEnabled(RuntimeState.RUNNING, false));
    }

    // ---------- 回归：暂停后再点暂停不能恢复 ----------

    @Test
    public void regression_pauseTwice_neverResumes() {
        RuntimeState state = RuntimeState.RUNNING;
        Action first = PanelStateResolver.onPause(state, true);
        assertEquals(Action.PAUSE, first);
        state = RuntimeState.PAUSED; // 服务已暂停
        Action second = PanelStateResolver.onPause(state, true);
        assertEquals(Action.NONE, second);
    }

    @Test
    public void regression_pauseThenPlay_resumes() {
        Action a = PanelStateResolver.onPlay(RuntimeState.PAUSED, true);
        assertEquals(Action.RESUME, a);
    }

    @Test
    public void regression_playWhileRunning_neverPauses() {
        assertEquals(Action.NONE, PanelStateResolver.onPlay(RuntimeState.RUNNING, true));
    }
}
