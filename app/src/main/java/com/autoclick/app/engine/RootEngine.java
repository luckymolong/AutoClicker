package com.autoclick.app.engine;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.autoclick.app.model.ClickAction;
import com.autoclick.app.util.Randomizer;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Root 模式：通过 su 启动常驻 shell，反复发送 input tap/swipe 命令注入点击。
 * 常驻 shell 避免了每次点击都新建进程的开销。
 */
public class RootEngine implements ClickEngine {

    public static final String ID = "root";

    /** Root 检测状态（供 UI 直接判断，避免字符串比较）。 */
    public enum State {UNKNOWN, AVAILABLE, UNAVAILABLE}

    private static volatile State state = State.UNKNOWN;
    private static volatile long checkedAt = 0L;
    /** root 状态缓存有效期（毫秒），过期后由 UI 触发重新检测 */
    private static final long ROOT_CACHE_TTL_MS = 60000L;

    private final Object lock = new Object();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private Process shellProcess;
    private BufferedWriter shellIn;
    private Thread shellReader;
    private volatile String lastError = "";
    private volatile String lastOutput = "";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "Root 模式";
    }

    @Override
    public boolean isAvailable(Context context) {
        return state == State.AVAILABLE;
    }

    @Override
    public String statusText(Context context) {
        State v = state;
        if (v == State.UNKNOWN) return "检测中…";
        return v == State.AVAILABLE ? "已授权 root" : "未获取 root";
    }

    public State getState() {
        return state;
    }

    public String getLastError() {
        return lastError;
    }

    public boolean hasRootCached() {
        return state == State.AVAILABLE;
    }

    /** 缓存是否已过期（需要后台重新检测）。 */
    public boolean needsRecheck() {
        return state != State.UNKNOWN && System.currentTimeMillis() - checkedAt > ROOT_CACHE_TTL_MS;
    }

    /** 在后台线程检测 root 并回调（主线程）。 */
    public void checkAsync(Executor executor, final Runnable done) {
        executor.execute(() -> {
            boolean ok = checkBlocking();
            state = ok ? State.AVAILABLE : State.UNAVAILABLE;
            checkedAt = System.currentTimeMillis();
            if (done != null) main.post(done);
        });
    }

    /** 阻塞检测 root（调用方必须在工作线程）。 */
    public static boolean checkBlocking() {
        ExecResult r = execSu("id", 5000);
        return r != null && r.code == 0 && r.output.contains("uid=0");
    }

    @Override
    public boolean dispatch(ClickAction action, int randomOffsetPx) {
        String cmd = buildCommand(action, randomOffsetPx);
        if (cmd == null) return true; // WAIT 类型
        synchronized (lock) {
            if (ensureShellLocked()) {
                try {
                    shellIn.write(cmd);
                    shellIn.write("\n");
                    shellIn.flush();
                    return true;
                } catch (Exception e) {
                    lastError = "写入 su shell 失败: " + e.getMessage();
                    closeShellLocked();
                }
            }
        }
        // 回退：一次性 su -c 执行
        ExecResult r = execSu(cmd, 6000);
        if (r == null || r.code != 0) {
            lastError = "su 执行失败" + (r == null ? "（超时）" : "（exit=" + r.code + "）");
            return false;
        }
        return true;
    }

    private String buildCommand(ClickAction a, int offsetPx) {
        if (a == null) return null;
        switch (a.type) {
            case ClickAction.TYPE_WAIT:
                return null;
            case ClickAction.TYPE_SWIPE:
                return "input swipe " + a.x + " " + a.y + " " + a.x2 + " " + a.y2
                        + " " + Math.max(1, a.durationMs);
            case ClickAction.TYPE_LONG_PRESS: {
                int x = Randomizer.coordinate(random, a.x, offsetPx);
                int y = Randomizer.coordinate(random, a.y, offsetPx);
                return "input swipe " + x + " " + y + " " + x + " " + y
                        + " " + Math.max(300, a.durationMs);
            }
            case ClickAction.TYPE_TAP:
            default: {
                int x = Randomizer.coordinate(random, a.x, offsetPx);
                int y = Randomizer.coordinate(random, a.y, offsetPx);
                return "input tap " + x + " " + y;
            }
        }
    }

    private boolean ensureShellLocked() {
        try {
            if (shellProcess != null && shellProcess.isAlive() && shellIn != null) {
                return true;
            }
        } catch (Exception ignored) {
        }
        closeShellLocked();
        try {
            ProcessBuilder pb = new ProcessBuilder("su");
            pb.redirectErrorStream(true);
            shellProcess = pb.start();
            shellIn = new BufferedWriter(new OutputStreamWriter(shellProcess.getOutputStream(), StandardCharsets.UTF_8));
            final BufferedReader reader = new BufferedReader(
                    new InputStreamReader(shellProcess.getInputStream(), StandardCharsets.UTF_8));
            shellReader = new Thread(() -> {
                try {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        lastOutput = line;
                    }
                } catch (Exception ignored) {
                }
            }, "root-shell-reader");
            shellReader.setDaemon(true);
            shellReader.start();
            shellIn.write("id");
            shellIn.write("\n");
            shellIn.flush();
            Thread.sleep(250L);
            if (!shellProcess.isAlive()) {
                lastError = "su 进程已退出（可能未授权 root）";
                closeShellLocked();
                return false;
            }
            return true;
        } catch (Exception e) {
            lastError = "启动 su 失败: " + e.getMessage();
            closeShellLocked();
            return false;
        }
    }

    private void closeShellLocked() {
        try {
            if (shellIn != null) shellIn.close();
        } catch (Exception ignored) {
        }
        shellIn = null;
        try {
            if (shellProcess != null) shellProcess.destroy();
        } catch (Exception ignored) {
        }
        shellProcess = null;
        shellReader = null;
    }

    @Override
    public void release() {
        synchronized (lock) {
            closeShellLocked();
        }
    }

    private static final class ExecResult {
        int code = -1;
        String output = "";
    }

    private static ExecResult execSu(String command, int timeoutMs) {
        Process p = null;
        try {
            p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            final Process proc = p;
            final StringBuilder sb = new StringBuilder();
            Thread t = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line).append('\n');
                } catch (Exception ignored) {
                }
            }, "su-exec-reader");
            t.setDaemon(true);
            t.start();
            boolean finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            ExecResult res = new ExecResult();
            if (!finished) {
                p.destroy();
                t.join(150L);
                return null;
            }
            t.join(300L);
            res.code = p.exitValue();
            res.output = sb.toString().trim();
            return res;
        } catch (Exception e) {
            if (p != null) p.destroy();
            return null;
        }
    }
}
