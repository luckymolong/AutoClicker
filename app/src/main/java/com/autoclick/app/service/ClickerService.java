package com.autoclick.app.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;

import androidx.core.app.NotificationCompat;

import com.autoclick.app.MainActivity;
import com.autoclick.app.R;
import com.autoclick.app.engine.ClickEngine;
import com.autoclick.app.engine.EngineManager;
import com.autoclick.app.model.ClickAction;
import com.autoclick.app.model.Profile;
import com.autoclick.app.util.Randomizer;
import com.autoclick.app.util.Utils;

import java.util.List;
import java.util.Random;

/**
 * 连点前台服务：持有调度循环，按方案顺序执行动作。
 * 通过通知栏 / 悬浮窗 / 主界面控制暂停、继续、停止。
 */
public class ClickerService extends Service {

    public static final String ACTION_START = "com.autoclick.app.action.START";
    public static final String ACTION_STOP = "com.autoclick.app.action.STOP";
    public static final String ACTION_TOGGLE = "com.autoclick.app.action.TOGGLE";
    public static final String EXTRA_PROFILE = "extra_profile";
    /** 可选：直接指定要执行的动作列表 JSON 数组（运行「点位集合」时使用），优先于方案里的动作 */
    public static final String EXTRA_ACTIONS_JSON = "extra_actions_json";
    /** 可选：本次运行的名称（集合名），用于通知与日志展示 */
    public static final String EXTRA_RUN_NAME = "extra_run_name";

    private static final String CHANNEL_ID = "clicker_channel";
    private static final int NOTIFICATION_ID = 0x1001;
    private static volatile boolean sRunning = false;

    private final Random random = new Random();

    private HandlerThread workerThread;
    private Handler worker;

    private volatile Profile profile;
    private ClickEngine engine;
    private volatile boolean active = false;
    private volatile boolean paused = false;

    /** 本轮启用的动作快照（避免运行中列表变化导致下标错乱） */
    private List<ClickAction> enabledActions;
    private int enabledPtr = 0;

    private int clickCount = 0;
    private int loopDone = 0;
    private int failStreak = 0;
    private int currentIndex = -1;
    private String runName;
    private long lastNotifyAt = 0L;
    private int lastNotifiedCount = -1;
    private boolean lastNotifiedPaused = false;
    private long lastWakeLockCheckAt = 0L;
    private PowerManager.WakeLock wakeLock;

    public static boolean isRunning() {
        return sRunning;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        workerThread = new HandlerThread("clicker-worker");
        workerThread.start();
        worker = new Handler(workerThread.getLooper());
        createNotificationChannel();
        ClickerRuntime.get().setState(ClickerRuntime.State.IDLE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        try {
            if (ACTION_STOP.equals(action)) {
                stopClicking("已停止");
            } else if (ACTION_TOGGLE.equals(action)) {
                if (active) {
                    togglePause();
                } else {
                    stopSelf();
                }
            } else if (ACTION_START.equals(action)) {
                String json = intent.getStringExtra(EXTRA_PROFILE);
                Profile p = Profile.fromJson(json);
                String actionsJson = intent.getStringExtra(EXTRA_ACTIONS_JSON);
                String runName = intent.getStringExtra(EXTRA_RUN_NAME);
                startClicking(p, Profile.actionsFromJson(actionsJson), runName);
            }
        } catch (Exception e) {
            ClickerRuntime.get().log("服务异常：" + e.getMessage());
            safeStopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        stopClicking("任务被移除，已停止");
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        active = false;
        paused = false;
        sRunning = false;
        if (worker != null) worker.removeCallbacksAndMessages(null);
        if (workerThread != null) workerThread.quitSafely();
        releaseWakeLock();
        ClickerRuntime rt = ClickerRuntime.get();
        if (rt.getState() != ClickerRuntime.State.IDLE) {
            rt.reset();
            rt.log("服务已结束");
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 控制

    private void startClicking(Profile p, List<ClickAction> overrideActions, String runName) {
        if (p == null) p = new Profile();
        p.normalize();
        // 重新开始前清掉上一轮遗留的调度，避免多条 tick 链叠加
        if (worker != null) worker.removeCallbacksAndMessages(null);

        // 运行集合时用集合里的动作快照替换方案动作（不改方案本身）
        if (overrideActions != null && !overrideActions.isEmpty()) {
            p.actions.clear();
            p.actions.addAll(overrideActions);
        }
        this.runName = runName;
        profile = p;
        engine = EngineManager.get(this).engine(p.engineId);
        enabledActions = p.enabledActions();
        enabledPtr = 0;
        clickCount = 0;
        loopDone = 0;
        failStreak = 0;
        currentIndex = -1;
        paused = false;
        active = true;
        sRunning = true;

        ClickerRuntime rt = ClickerRuntime.get();
        rt.reset();
        rt.setStartedAt(SystemClock.elapsedRealtime());
        rt.setState(ClickerRuntime.State.RUNNING);
        rt.log((runName == null || runName.isEmpty() ? "已启动" : "已启动集合「" + runName + "」")
                + " · " + engine.label() + " · 间隔 " + p.intervalMs + "ms");

        // 前台服务契约：必须在 5 秒内调用 startForeground（任何分支都不能例外）
        if (!startForegroundSafe(p)) {
            active = false;
            sRunning = false;
            rt.setState(ClickerRuntime.State.ERROR);
            rt.log("前台服务启动失败，已停止");
            safeStopSelf();
            return;
        }
        if (enabledActions.isEmpty()) {
            ClickerRuntime.get().log("没有启用的点位，请先添加点位");
            stopClicking("没有可执行的点位");
            return;
        }
        ClickerRuntime.get().log("执行 " + enabledActions.size() + " 个动作 · 引擎 " + engine.label());

        acquireWakeLock(p);
        long delay = Math.max(0, p.startDelayMs);
        worker.postDelayed(this::beginLoop, delay);
        if (delay > 0) {
            rt.log("倒计时 " + (delay / 1000f) + " 秒后开始");
        }
    }

    private void beginLoop() {
        if (!active) return;
        ClickerRuntime.get().log("开始执行序列");
        tick();
    }

    private void tick() {
        if (!active || paused) return;
        Profile p = profile;
        if (p == null || engine == null || enabledActions == null || enabledActions.isEmpty()) {
            stopClicking("方案为空，已停止");
            return;
        }
        ClickAction action = enabledActions.get(enabledPtr);
        enabledPtr = (enabledPtr + 1) % enabledActions.size();
        boolean wrapped = enabledPtr == 0;
        currentIndex = p.actions.indexOf(action);
        ClickerRuntime.get().setCurrentIndex(currentIndex);

        boolean ok = true;
        if (action.type != ClickAction.TYPE_WAIT) {
            sanitizeGesture(action);
            try {
                ok = engine.dispatch(action, p.randomOffsetPx);
            } catch (Exception e) {
                ok = false;
                ClickerRuntime.get().log("执行异常：" + e.getMessage());
            }
        }

        if (!ok) {
            failStreak++;
            ClickerRuntime rt = ClickerRuntime.get();
            rt.log("执行失败（" + failStreak + "/5）：" + engine.statusText(this));
            if (failStreak >= 5) {
                stopClicking("连续 5 次执行失败，已停止。请检查「" + engine.label() + "」是否可用");
                return;
            }
        } else {
            failStreak = 0;
            if (action.type != ClickAction.TYPE_WAIT) {
                clickCount++;
                ClickerRuntime.get().setClickCount(clickCount);
                vibrateIfNeeded(p);
            }
        }

        if (wrapped) {
            loopDone++;
            if (p.loopCount > 0 && loopDone >= p.loopCount) {
                stopClicking("已完成 " + loopDone + " 轮，共点击 " + clickCount + " 次");
                return;
            }
        }

        long delay;
        if (action.type == ClickAction.TYPE_WAIT) {
            delay = Math.max(1, action.durationMs + action.delayMs);
        } else {
            delay = Randomizer.nextDelayMs(random, p.intervalMs, action.delayMs, p.randomJitterMs);
            // 手势必须在下一次下发前完成，否则无障碍会取消上一个手势、input 命令会无限积压
            delay = Math.max(delay, action.durationMs + 20L);
        }
        ensureWakeLock(p);
        updateNotificationIfNeeded();
        worker.postDelayed(this::tick, delay);
    }

    /** 坐标裁剪到真实屏幕范围，屏蔽旋转/多窗口造成的越界坐标。 */
    private void sanitizeGesture(ClickAction action) {
        if (action.durationMs < 1) action.durationMs = 60;
        if (action.durationMs > 59000) action.durationMs = 59000;
        int[] size = Utils.screenSize(this);
        action.x = clamp(action.x, size[0]);
        action.y = clamp(action.y, size[1]);
        action.x2 = clamp(action.x2, size[0]);
        action.y2 = clamp(action.y2, size[1]);
    }

    private static int clamp(int value, int max) {
        if (max <= 0) return Math.max(0, value);
        return Math.max(0, Math.min(value, max - 1));
    }

    private void togglePause() {
        if (!active) return;
        paused = !paused;
        ClickerRuntime rt = ClickerRuntime.get();
        if (paused) {
            worker.removeCallbacksAndMessages(null);
            rt.setState(ClickerRuntime.State.PAUSED);
            rt.log("已暂停");
        } else {
            rt.setState(ClickerRuntime.State.RUNNING);
            rt.log("继续运行");
            worker.post(this::tick);
        }
        lastNotifiedCount = -1;
        lastNotifyAt = 0L;
        updateNotification();
    }

    private void stopClicking(String message) {
        active = false;
        paused = false;
        sRunning = false;
        if (worker != null) worker.removeCallbacksAndMessages(null);
        releaseWakeLock();
        // 注意：不在这里 release 引擎。ADB 连接与 Root 常驻 shell 由 EngineManager 单例持有，
        // 停止连点后保持连接可以让下次启动立即生效；进程退出时由系统回收。
        ClickerRuntime rt = ClickerRuntime.get();
        rt.setState(ClickerRuntime.State.IDLE);
        rt.log(message == null ? "已停止" : message);
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {
        }
        safeStopSelf();
    }

    private void safeStopSelf() {
        try {
            stopSelf();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ 震动 / 唤醒锁

    private void vibrateIfNeeded(Profile p) {
        if (!p.vibrate) return;
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(12);
            }
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock(Profile p) {
        if (!p.keepScreenOn) return;
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            @SuppressWarnings("deprecation")
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "AutoClicker:screen");
            wl.setReferenceCounted(false);
            // 单次只申请 10 分钟；tick() 里每分钟检查并续期，避免长时间运行后失效
            wl.acquire(10 * 60 * 1000L);
            wakeLock = wl;
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Exception ignored) {
        }
        wakeLock = null;
    }

    // ------------------------------------------------------------------ 通知

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "连点运行状态",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("自动连点器运行时的常驻通知");
        channel.setShowBadge(false);
        nm.createNotificationChannel(channel);
    }

    /** @return true 表示成功进入前台；false 表示失败（调用方必须停止服务）。 */
    private boolean startForegroundSafe(Profile p) {
        String title = "连点中 · " + engineLabel()
                + (runName == null || runName.isEmpty() ? "" : " · " + runName);
        String text = "已点击 0 次 · 间隔 " + p.intervalMs + "ms";
        try {
            startForegroundSafely(buildNotification(title, text, R.drawable.ic_play));
            return true;
        } catch (Exception e) {
            // 不做"换图标重试"掩盖真实原因：直接把异常写进运行时日志
            ClickerRuntime.get().log("前台服务启动失败：" + e.getClass().getSimpleName()
                    + " " + (e.getMessage() == null ? "" : e.getMessage()));
            return false;
        }
    }

    private void startForegroundSafely(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private Notification buildNotification(String title, String text, int smallIcon) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 1, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent toggleIntent = PendingIntent.getService(this, 2,
                new Intent(this, ClickerService.class).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopIntent = PendingIntent.getService(this, 3,
                new Intent(this, ClickerService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(contentIntent)
                .addAction(0, paused ? "继续" : "暂停", toggleIntent)
                .addAction(0, "停止", stopIntent)
                .build();
    }

    private void updateNotification() {
        Profile p = profile;
        if (p == null) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String title = (paused ? "已暂停 · " : "连点中 · ") + engineLabel()
                + (runName == null || runName.isEmpty() ? "" : " · " + runName);
        String text = "已点击 " + clickCount + " 次 · " + p.intervalMs + "ms";
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(title, text, R.drawable.ic_play));
        } catch (Exception ignored) {
        }
    }

    /** 只有点击次数或暂停状态变化时才刷新通知，避免每 tick 都 notify。 */
    private void updateNotificationIfNeeded() {
        long now = SystemClock.uptimeMillis();
        boolean changed = clickCount != lastNotifiedCount || paused != lastNotifiedPaused;
        if (!changed || now - lastNotifyAt < 1000L) return;
        lastNotifyAt = now;
        lastNotifiedCount = clickCount;
        lastNotifiedPaused = paused;
        updateNotification();
    }

    /** 唤醒锁到期后重新获取，保证长时间运行屏幕不会熄灭导致注入被拦截。 */
    private void ensureWakeLock(Profile p) {
        if (p == null || !p.keepScreenOn) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastWakeLockCheckAt < 60_000L) return;
        lastWakeLockCheckAt = now;
        try {
            if (wakeLock == null || !wakeLock.isHeld()) {
                releaseWakeLock();
                acquireWakeLock(p);
            }
        } catch (Exception ignored) {
        }
    }

    private String engineLabel() {
        return engine == null ? "未知引擎" : engine.label();
    }
}
