package com.autoclick.app.service;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.CopyOnWriteArrayList;

/** 连点运行时的全局状态（单例），供前台服务写入、UI 与悬浮窗读取。 */
public final class ClickerRuntime {

    public enum State {IDLE, RUNNING, PAUSED, ERROR}

    public interface Listener {
        void onRuntimeChanged();
    }

    private static final ClickerRuntime INSTANCE = new ClickerRuntime();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile State state = State.IDLE;
    private volatile int clickCount = 0;
    private volatile long startedAt = 0L;
    private volatile String lastMessage = "就绪";
    private volatile int currentIndex = -1;
    private volatile long lastNotifyAt = 0L;

    private ClickerRuntime() {
    }

    public static ClickerRuntime get() {
        return INSTANCE;
    }

    public State getState() {
        return state;
    }

    public int getClickCount() {
        return clickCount;
    }

    public long getStartedAt() {
        return startedAt;
    }

    public String getLastMessage() {
        return lastMessage;
    }

    public int getCurrentIndex() {
        return currentIndex;
    }

    public void setState(State s) {
        state = s;
        notifyChanged();
    }

    public void setClickCount(int count) {
        clickCount = count;
        notifyThrottled();
    }

    public void setStartedAt(long t) {
        startedAt = t;
    }

    public void setCurrentIndex(int index) {
        currentIndex = index;
    }

    public void log(String message) {
        if (message == null) return;
        lastMessage = message;
        notifyChanged();
    }

    public void reset() {
        state = State.IDLE;
        clickCount = 0;
        startedAt = 0L;
        currentIndex = -1;
        lastMessage = "就绪";
        notifyChanged();
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void notifyThrottled() {
        long now = SystemClock.uptimeMillis();
        if (now - lastNotifyAt < 80L) return;
        lastNotifyAt = now;
        notifyChanged();
    }

    private void notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispatchListeners();
        } else {
            main.post(this::dispatchListeners);
        }
    }

    private void dispatchListeners() {
        for (Listener l : listeners) {
            try {
                l.onRuntimeChanged();
            } catch (Exception ignored) {
            }
        }
    }
}
