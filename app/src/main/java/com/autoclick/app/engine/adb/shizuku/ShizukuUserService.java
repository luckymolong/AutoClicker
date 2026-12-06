package com.autoclick.app.engine.adb.shizuku;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * Shizuku 用户服务：由 Shizuku 以 <b>ADB（shell）UID</b> 启动的独立进程。
 *
 * <p>这是 Shizuku 推荐的模式 —— 不使用私有的 {@code Shizuku.newProcess}，
 * 而是声明一个 Service，由 Shizuku 拉起到特权进程里。该进程内使用普通的
 * {@link ProcessBuilder} 即可获得 ADB 权限，用来执行 {@code input tap} 等命令。</p>
 *
 * <p>为减少进程创建开销，这里维护一个常驻 {@code sh} 进程，命令直接写入其 stdin。</p>
 */
public class ShizukuUserService extends Service {

    private static final String TAG = "AutoClickerShizukuUser";

    private static final Object LOCK = new Object();
    private Process shell;
    private BufferedWriter writer;
    private volatile String lastError = "";
    private volatile boolean startedAtLogged = false;

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "shizuku user service created");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return new CommandStub();
    }

    @Override
    public void onDestroy() {
        closeShell();
        super.onDestroy();
    }

    /** 惰性启动常驻 shell。 */
    private boolean ensureShellLocked() {
        if (shell != null && shell.isAlive() && writer != null) {
            return true;
        }
        closeShellLocked();
        try {
            shell = new ProcessBuilder("sh").redirectErrorStream(true).start();
            writer = new BufferedWriter(
                    new OutputStreamWriter(shell.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader out = new BufferedReader(
                    new InputStreamReader(shell.getInputStream(), StandardCharsets.UTF_8));
            Thread t = new Thread(() -> {
                try {
                    String line;
                    while ((line = out.readLine()) != null) {
                        Log.v(TAG, "sh: " + line);
                    }
                } catch (Exception ignored) {
                }
            }, "shizuku-user-shell");
            t.setDaemon(true);
            t.start();

            writer.write("id");
            writer.write("\n");
            writer.flush();
            Thread.sleep(120L);
            if (!shell.isAlive()) {
                lastError = "Shizuku 用户服务 shell 启动后退出";
                closeShellLocked();
                return false;
            }
            lastError = "";
            startedAtLogged = true;
            return true;
        } catch (Throwable e) {
            lastError = "启动 Shizuku 用户服务 shell 失败：" + e.getMessage();
            Log.e(TAG, "start failed", e);
            closeShellLocked();
            return false;
        }
    }

    /** 由 Stub 调用：执行一条命令。 */
    private boolean exec(String command) {
        if (command == null || command.trim().isEmpty()) return true;
        synchronized (LOCK) {
            if (!ensureShellLocked()) return false;
            try {
                writer.write(command);
                writer.write("\n");
                writer.flush();
                return true;
            } catch (Throwable t) {
                lastError = "写入 Shizuku 用户服务 shell 失败：" + t.getMessage();
                closeShellLocked();
                return false;
            }
        }
    }

    private boolean isReady() {
        synchronized (LOCK) {
            return ensureShellLocked();
        }
    }

    private String getLastError() {
        return lastError;
    }

    private void closeShell() {
        synchronized (LOCK) {
            closeShellLocked();
        }
    }

    private void closeShellLocked() {
        try {
            if (writer != null) writer.close();
        } catch (Exception ignored) {
        }
        writer = null;
        try {
            if (shell != null) shell.destroy();
        } catch (Exception ignored) {
        }
        shell = null;
    }

    /** 手工实现的 IBinder Stub（继承 Binder，无需 aidl）。 */
    private final class CommandStub extends android.os.Binder {

        private static final int CALL_EXEC = IBinder.FIRST_CALL_TRANSACTION;
        private static final int CALL_IS_READY = IBinder.FIRST_CALL_TRANSACTION + 1;
        private static final int CALL_LAST_ERROR = IBinder.FIRST_CALL_TRANSACTION + 2;

        @Override
        public String getInterfaceDescriptor() {
            return IShizukuCommandService.DESCRIPTOR;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            try {
                data.enforceInterface(IShizukuCommandService.DESCRIPTOR);
                switch (code) {
                    case CALL_EXEC: {
                        String command = data.readString();
                        reply.writeNoException();
                        reply.writeInt(exec(command) ? 1 : 0);
                        return true;
                    }
                    case CALL_IS_READY: {
                        boolean ready = isReady();
                        reply.writeNoException();
                        reply.writeInt(ready ? 1 : 0);
                        return true;
                    }
                    case CALL_LAST_ERROR: {
                        reply.writeNoException();
                        reply.writeString(getLastError());
                        return true;
                    }
                    default:
                        return super.onTransact(code, data, reply, flags);
                }
            } catch (Throwable t) {
                Log.e(TAG, "onTransact failed", t);
                return false;
            }
        }
    }
}
