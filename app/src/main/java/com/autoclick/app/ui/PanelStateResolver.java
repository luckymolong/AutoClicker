package com.autoclick.app.ui;

/**
 * 悬浮窗按钮的决策逻辑（纯函数，无 Android 依赖，便于 JVM 单测）。
 *
 * <p>解决的问题：</p>
 * <ul>
 *   <li>「暂停」键以前是 toggle，暂停后再点它会意外恢复运行；</li>
 *   <li>运行时状态可能与服务实际状态不一致（服务被杀 / 被系统回收），
 *       以前只看 ClickerRuntime 会导致「播放」键点了没反应。</li>
 * </ul>
 */
public final class PanelStateResolver {

    /** 与 ClickerRuntime.State 一一对应，但不强依赖 Android 运行时。 */
    public enum RuntimeState {IDLE, RUNNING, PAUSED, ERROR}

    /** 面板实际应处的状态（已与服务存活情况对齐）。 */
    public enum Effective {IDLE, RUNNING, PAUSED}

    /** 按钮点击后应执行的动作。 */
    public enum Action {START, RESUME, PAUSE, STOP, NONE}

    private PanelStateResolver() {
    }

    /** 服务进程不在时一律视为空闲，避免按钮对着"僵尸状态"空转。 */
    public static Effective effective(RuntimeState state, boolean serviceRunning) {
        if (!serviceRunning) return Effective.IDLE;
        if (state == RuntimeState.RUNNING) return Effective.RUNNING;
        if (state == RuntimeState.PAUSED) return Effective.PAUSED;
        return Effective.IDLE;
    }

    /** 播放键：空闲→开始；已暂停→继续；运行中→无操作（避免误触打断连点）。 */
    public static Action onPlay(RuntimeState state, boolean serviceRunning) {
        switch (effective(state, serviceRunning)) {
            case RUNNING:
                return Action.NONE;
            case PAUSED:
                return Action.RESUME;
            case IDLE:
            default:
                return Action.START;
        }
    }

    /** 暂停键：只负责暂停，绝不恢复（恢复交给播放键）。 */
    public static Action onPause(RuntimeState state, boolean serviceRunning) {
        return effective(state, serviceRunning) == Effective.RUNNING ? Action.PAUSE : Action.NONE;
    }

    /** 停止键：运行中 / 已暂停都可停止。 */
    public static Action onStop(RuntimeState state, boolean serviceRunning) {
        Effective e = effective(state, serviceRunning);
        return e == Effective.IDLE ? Action.NONE : Action.STOP;
    }

    /** 该状态下按钮是否可用（不可用时置灰，且不拦截触摸，方便拖动面板）。 */
    public static boolean playEnabled(RuntimeState state, boolean serviceRunning) {
        return effective(state, serviceRunning) != Effective.RUNNING;
    }

    public static boolean pauseEnabled(RuntimeState state, boolean serviceRunning) {
        return effective(state, serviceRunning) == Effective.RUNNING;
    }

    public static boolean stopEnabled(RuntimeState state, boolean serviceRunning) {
        return effective(state, serviceRunning) != Effective.IDLE;
    }
}
