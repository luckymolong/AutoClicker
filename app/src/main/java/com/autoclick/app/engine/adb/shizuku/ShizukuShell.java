package com.autoclick.app.engine.adb.shizuku;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import rikka.shizuku.Shizuku;

/**
 * 通过 Shizuku 用户服务执行 shell 命令（常驻通道）。
 *
 * <p>用法：调用 {@link #ensureBound()} 绑定 Shizuku 用户服务（由 Shizuku 以 ADB UID 启动的
 * 独立进程），之后 {@link #exec(String)} 通过 binder 把命令转发过去。用户服务进程内用普通
 * ProcessBuilder 执行，因此天然拥有 ADB 权限，等价于 adb shell input tap。</p>
 *
 * <p>调用方应在工作线程使用；本类在 binder 回调里会切回主线程。</p>
 */
public final class ShizukuShell {

    private static final String TAG = "AutoClickerShizuku";
    /** 与 Manifest 中声明的 Service 类名一致 */
    public static final String USER_SERVICE_CLASS =
            "com.autoclick.app.engine.adb.shizuku.ShizukuUserService";

    private final Context context;
    private final Object lock = new Object();

    private IBinder serviceBinder;
    private boolean binding;
    private boolean bound;
    private volatile String lastError = "";
    private volatile long lastCheckAt;

    /** 收到服务绑定回调（由 Shizuku 在主线程调用）。 */
    private interface BindCallback {
        void onBound(IBinder binder);

        void onFailed(String error);
    }

    public ShizukuShell(Context context) {
        this.context = context == null ? null : context.getApplicationContext();
    }

    public String getLastError() {
        return lastError;
    }

    /** 用户服务是否已绑定且可用。 */
    public boolean isBound() {
        synchronized (lock) {
            return bound && serviceBinder != null;
        }
    }

    /** 是否正在绑定。 */
    public boolean isBinding() {
        synchronized (lock) {
            return binding;
        }
    }

    /**
     * 确保已绑定 Shizuku 用户服务。
     *
     * <p>已在绑定中或已绑定时立即返回；首次调用会发起 {@code Shizuku.bindUserService}，
     * 结果在主线程通过回调返回。为避免在工作线程等待，调用方通常先调用
     * {@link #ensureBoundAsync()} 再稍后使用。</p>
     *
     * @return 已绑定返回 true；未绑定返回 false（需等待回调）
     */
    public boolean ensureBound() {
        synchronized (lock) {
            if (bound && serviceBinder != null) return true;
            if (binding) return false;
            if (!ShizukuUtil.isReady()) {
                lastError = "Shizuku 未授权";
                return false;
            }
            if (context == null) {
                lastError = "缺少应用上下文，无法绑定 Shizuku 用户服务";
                return false;
            }
            binding = true;
            lastError = "正在绑定 Shizuku 用户服务";
        }
        try {
            ComponentName component = new ComponentName(context.getPackageName(), USER_SERVICE_CLASS);
            Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(component);
            args.daemon(true);
            args.tag("autoclicker");
            Shizuku.bindUserService(args, new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder binder) {
                    synchronized (lock) {
                        serviceBinder = binder;
                        bound = true;
                        lastError = "";
                        lastCheckAt = System.currentTimeMillis();
                    }
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    synchronized (lock) {
                        serviceBinder = null;
                        bound = false;
                    }
                }
            });
            return false;
        } catch (Throwable t) {
            synchronized (lock) {
                binding = false;
                lastError = "绑定 Shizuku 用户服务失败：" + t.getMessage();
                Log.e(TAG, "bind failed", t);
            }
            return false;
        }
    }

    /**
     * 阻塞等待绑定完成（最多 timeoutMs），用于在连点开始前先建立通道。
     *
     * @return 已绑定返回 true
     */
    public boolean ensureBoundBlocking(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (System.currentTimeMillis() < deadline) {
            if (isBound()) return true;
            ensureBound();
            try {
                Thread.sleep(40L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return isBound();
    }

    /**
     * 执行一条命令（通过已绑定的用户服务）。
     *
     * @return 写入成功返回 true
     */
    public boolean exec(String command) {
        if (command == null || command.trim().isEmpty()) return true;
        synchronized (lock) {
            IBinder binder = serviceBinder;
            if (!ShizukuUtil.isReady()) {
                lastError = "Shizuku 未授权";
                return false;
            }
            if (binder == null) {
                // 尚未绑定：尝试绑定一次，稍后调用方重试
                ensureBound();
                lastError = "Shizuku 用户服务未绑定，请稍后重试";
                return false;
            }
            try {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                data.writeInterfaceToken(IShizukuCommandService.DESCRIPTOR);
                data.writeString(command);
                boolean ok = binder.transact(
                        IBinder.FIRST_CALL_TRANSACTION, data, reply, 0);
                if (ok) {
                    ok = reply.readInt() != 0;
                }
                reply.recycle();
                data.recycle();
                if (ok) {
                    lastError = "";
                    return true;
                }
                lastError = "Shizuku 用户服务执行命令失败";
                return false;
            } catch (RemoteException e) {
                lastError = "Shizuku 用户服务断开：" + e.getMessage();
                Log.w(TAG, "transact failed", e);
                serviceBinder = null;
                bound = false;
                return false;
            } catch (Throwable t) {
                lastError = "Shizuku 命令异常：" + t.getMessage();
                Log.w(TAG, "transact failed", t);
                return false;
            }
        }
    }

    /** 探测用户服务是否就绪（诊断用）。 */
    public boolean isReady() {
        synchronized (lock) {
            IBinder binder = serviceBinder;
            if (binder == null) return false;
            try {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                data.writeInterfaceToken(IShizukuCommandService.DESCRIPTOR);
                boolean ok = binder.transact(IBinder.FIRST_CALL_TRANSACTION + 1, data, reply, 0);
                boolean ready = ok && reply.readInt() != 0;
                reply.recycle();
                data.recycle();
                lastCheckAt = System.currentTimeMillis();
                return ready;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    /** 断开用户服务绑定。 */
    public void unbind() {
        synchronized (lock) {
            try {
                if (context != null && serviceBinder != null && Shizuku.pingBinder()) {
                    // Shizuku 没有直接的 unbind API，解绑由 ShizukuServiceConnection 管理；
                    // 这里置空本地引用，下次调用会重新绑定
                    serviceBinder = null;
                    bound = false;
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 用户服务绑定时长（毫秒，用于状态展示）。 */
    public long uptimeMs() {
        return lastCheckAt == 0 ? 0 : System.currentTimeMillis() - lastCheckAt;
    }
}
