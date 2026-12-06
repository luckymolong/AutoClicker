package com.autoclick.app.engine.adb;

import android.content.Context;

import com.autoclick.app.engine.ClickEngine;
import com.autoclick.app.engine.adb.pairing.AdbIdentity;
import com.autoclick.app.engine.adb.pairing.WirelessPairingClient;
import com.autoclick.app.engine.adb.shizuku.ShizukuShell;
import com.autoclick.app.engine.adb.shizuku.ShizukuUtil;
import com.autoclick.app.model.ClickAction;
import com.autoclick.app.util.Randomizer;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ADB 模式引擎：手机 App 通过 TCP 直连本机 adbd（{@code adb tcpip 5555} 后 adbd 监听 127.0.0.1:5555），
 * 用导入的电脑端 adbkey 私钥完成 RSA 认证，再通过常驻 "shell:" 流发送
 * {@code input tap x y} / {@code input swipe ...} 注入点击。
 *
 * <p>线程模型：</p>
 * <ul>
 *   <li>{@link #connect(String, int)} 阻塞（TCP + 握手 + 打开常驻 shell），必须在工作线程调用；</li>
 *   <li>{@link #dispatch(ClickAction, int)} 只做一次 socket 写入（常驻流）或把一次性命令
 *       投递到后台线程（回退模式），耗时在毫秒级，不碰主线程/UI；</li>
 *   <li>所有网络读取由 {@link AdbConnection} 内部读线程完成。</li>
 * </ul>
 *
 * <p>密钥：私钥保存在 {@code context.getFilesDir()/adbkey.pem}，支持 PKCS#8 与 PKCS#1 两种 PEM。</p>
 */
public class AdbEngine implements ClickEngine {

    public static final String ID = "adb";
    /** adbkey 私钥文件名（保存在应用私有目录）。 */
    public static final String KEY_FILE_NAME = "adbkey.pem";
    /** 认证被拒时对外暴露的文案。 */
    public static final String AUTH_REJECTED_MESSAGE = AdbConnection.AUTH_REJECTED_MESSAGE;

    private static final int CONNECT_TIMEOUT_MS = 8000;
    /** 握手超时需留足「允许 USB 调试」系统弹窗的人工确认时间 */
    private static final int HANDSHAKE_TIMEOUT_MS = 60000;
    private static final int SHELL_OPEN_TIMEOUT_MS = 5000;
    private static final int FALLBACK_TIMEOUT_MS = 8000;

    private final Context context;
    private final File explicitKeyFile;
    private final Object lock = new Object();
    private final Object keyLock = new Object();
    private final Random random = new Random();
    private final ExecutorService fallbackExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "adb-engine-command");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean shellReopenPending = new AtomicBoolean(false);

    private volatile AdbConnection connection;
    private volatile String lastError = "";
    private volatile String host = "";
    private volatile int port = 0;
    private volatile PrivateKey cachedKey;
    private volatile long cachedKeyModified = -1L;
    /** 本机 ADB 身份（无线调试配对 + TLS 客户端证书） */
    private volatile AdbIdentity identity;
    /** 是否通过无线调试（TLS 通道）连接 */
    private volatile boolean wireless;
    /** Shizuku 用户服务通道（优先于自实现配对通道） */
    private final ShizukuShell shizukuShell;

    public AdbEngine(Context context) {
        this(context, null);
    }

    /** 单测/无 Context 场景使用：直接指定 adbkey 文件路径。 */
    AdbEngine(File keyFile) {
        this(null, keyFile);
    }

    private AdbEngine(Context context, File keyFile) {
        this.context = context;
        this.explicitKeyFile = keyFile;
        if (context != null) {
            this.identity = new AdbIdentity(context);
            this.shizukuShell = new ShizukuShell(context);
        } else {
            this.shizukuShell = new ShizukuShell(null);
        }
    }

    /** 本机 ADB 身份（首次使用时自动生成 RSA-2048 密钥）。 */
    public AdbIdentity getIdentity() {
        return identity;
    }

    /** 本次连接是否走无线调试 TLS 通道。 */
    public boolean isWireless() {
        return wireless;
    }

    /**
     * 无线调试配对（阻塞，需在工作线程调用）。
     *
     * <p>配对成功后手机会把本机公钥写入已授权列表；随后用
     * {@link #connectWireless(String, int)} 连接无线调试端口即可。</p>
     *
     * @param host        手机 IP
     * @param pairingPort 「使用配对码配对设备」弹窗显示的端口
     * @param pairingCode 配对码
     * @return 成功返回 true；失败返回 false 并设置 lastError
     */
    public boolean pairWireless(String host, int pairingPort, String pairingCode) {
        if (identity == null) {
            lastError = "无线调试需要应用上下文，当前引擎不可用";
            return false;
        }
        WirelessPairingClient client = new WirelessPairingClient(context, identity);
        try {
            client.pair(host, pairingPort, pairingCode);
            lastError = "";
            return true;
        } catch (IOException e) {
            lastError = e.getMessage() == null ? "无线配对失败" : e.getMessage();
            return false;
        } catch (RuntimeException e) {
            lastError = "无线配对异常：" + e.getMessage();
            return false;
        }
    }

    /**
     * 连接无线调试端口（TLS 通道，阻塞，需在工作线程调用）。
     *
     * @param host 手机 IP
     * @param port 无线调试页面显示的端口（不是配对端口）
     */
    public boolean connectWireless(String host, int port) {
        wireless = true;
        try {
            return connectInternal(host, port, identity);
        } finally {
            if (!isConnected()) {
                wireless = false;
            }
        }
    }

    // ------------------------------------------------------------------ Shizuku

    /** Shizuku 是否已授权可用（当前 ADB 授权的主通道）。 */
    public boolean isShizukuReady() {
        return ShizukuUtil.isReady();
    }

    public ShizukuUtil.State getShizukuState() {
        return ShizukuUtil.getState();
    }

    public String getShizukuStatusText() {
        return ShizukuUtil.statusText();
    }

    /** 申请 Shizuku 权限（结果通过 Shizuku 的权限回调通知）。 */
    public boolean requestShizukuPermission() {
        return ShizukuUtil.requestPermission();
    }

    /** 诊断：向 Shizuku 用户服务下发一条命令（工作线程调用）。 */
    public boolean execShizukuDiagnostic(String command) {
        if (!isShizukuReady()) return false;
        shizukuShell.ensureBound();
        return shizukuShell.exec(command);
    }

    /** 释放 Shizuku 用户服务通道。 */
    public void releaseShizuku() {
        shizukuShell.unbind();
    }

    /**
     * 准备 Shizuku 通道（在连点开始前的工作线程调用）。
     *
     * <p>{@code Shizuku.bindUserService} 是异步的，这里会等待绑定完成，
     * 避免第一轮点击在通道未就绪时丢失。</p>
     *
     * @return 通道已就绪返回 true
     */
    public boolean prepareShizukuChannel(long timeoutMs) {
        if (!isShizukuReady()) {
            return false;
        }
        try {
            return shizukuShell.ensureBoundBlocking(timeoutMs);
        } catch (Throwable t) {
            lastError = "准备 Shizuku 通道失败：" + t.getMessage();
            return false;
        }
    }

    /** Shizuku 用户服务通道是否已建立。 */
    public boolean isShizukuChannelBound() {
        return shizukuShell.isBound();
    }

    // ------------------------------------------------------------------ ClickEngine

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String label() {
        return "ADB 模式";
    }

    @Override
    public boolean isAvailable(Context context) {
        return isShizukuReady() || isConnected();
    }

    @Override
    public String statusText(Context context) {
        if (isShizukuReady()) {
            return "Shizuku 已授权（ADB 权限）";
        }
        if (isConnected()) {
            return (wireless ? "无线已连接 " : "已连接 ") + host + ":" + port;
        }
        String error = lastError;
        if (error != null && !error.isEmpty()) {
            return error;
        }
        if (hasKey()) {
            return "未连接（已导入 adbkey）";
        }
        return "未连接（未导入 adbkey）";
    }

    @Override
    public boolean dispatch(ClickAction action, int randomOffsetPx) {
        if (action == null) {
            lastError = "动作为空，无法执行";
            return false;
        }
        String command;
        try {
            command = buildCommand(action, Math.max(0, randomOffsetPx));
        } catch (RuntimeException e) {
            lastError = "构建 ADB 命令失败：" + describe(e);
            return false;
        }
        if (command == null) {
            // TYPE_WAIT：由调度器负责等待，这里直接成功
            return true;
        }
        // 分支：Shizuku（ADB 级权限代理）
        if (isShizukuReady()) {
            if (!shizukuShell.isBound()) {
                shizukuShell.ensureBound();
            }
            if (shizukuShell.exec(command)) {
                return true;
            }
            lastError = "Shizuku 执行失败：" + shizukuShell.getLastError();
            return false;
        }
        AdbConnection conn = connection;
        if (conn == null) {
            lastError = "ADB 未连接，请先在「ADB 调试」中连接设备";
            return false;
        }
        if (!conn.isConnected()) {
            String reason = conn.getCloseReason();
            lastError = "ADB 连接已断开" + (reason == null || reason.isEmpty() ? "" : "：" + reason);
            return false;
        }
        AdbStream shell = conn.getShellStream();
        if (shell != null && shell.isOpen()) {
            try {
                if (shell.write((command + "\n").getBytes(StandardCharsets.UTF_8))) {
                    return true;
                }
            } catch (IOException e) {
                // 常驻流写失败：落到一次性命令回退路径
            }
        } else {
            // 常驻 shell 掉了，后台尝试重建，避免一直走回退路径
            scheduleShellReopen(conn);
        }
        return execFallback(conn, command);
    }

    @Override
    public void release() {
        wireless = false;
        disconnect();
    }

    // ------------------------------------------------------------------ ADB 连接管理

    /**
     * 连接设备 adbd（阻塞，需在工作线程调用）。
     *
     * @return 握手成功返回 true（常驻 shell 打开失败时仍返回 true，命令走一次性回退）
     */
    public boolean connect(String host, int port) {
        wireless = false;
        return connectInternal(host, port, null);
    }

    private boolean connectInternal(String host, int port, AdbIdentity tlsIdentity) {
        String targetHost = host == null ? "" : host.trim();
        if (targetHost.isEmpty()) {
            lastError = "ADB 主机地址为空";
            return false;
        }
        if (port <= 0 || port > 65535) {
            lastError = "ADB 端口无效：" + port;
            return false;
        }
        PrivateKey key = loadKey();
        if (key == null) {
            lastError = tlsIdentity != null
                    ? "本机 ADB 身份不可用，请重试无线配对"
                    : "未导入 adbkey，请先导入电脑上的 adbkey 私钥（~/.android/adbkey）";
            return false;
        }
        try {
            AdbKeyParser.requireAdbCompatibleKey(key);
        } catch (GeneralSecurityException e) {
            lastError = e.getMessage();
            return false;
        }
        synchronized (lock) {
            disconnectLocked();
            AdbConnection conn = new AdbConnection();
            try {
                conn.connect(targetHost, port, key, CONNECT_TIMEOUT_MS, HANDSHAKE_TIMEOUT_MS,
                        tlsIdentity);
            } catch (AdbAuthException e) {
                String message = e.getMessage();
                lastError = message == null || message.isEmpty() ? AUTH_REJECTED_MESSAGE : message;
                conn.close();
                return false;
            } catch (IOException e) {
                lastError = "ADB 连接失败：" + describe(e);
                conn.close();
                return false;
            }
            connection = conn;
            this.host = targetHost;
            this.port = port;
            lastError = "";
            try {
                conn.openPersistentShell(SHELL_OPEN_TIMEOUT_MS);
            } catch (IOException e) {
                // 设备不支持常驻 shell 时退回一次性命令模式，连接本身仍可用
                lastError = "";
            }
            return true;
        }
    }

    public void disconnect() {
        synchronized (lock) {
            disconnectLocked();
        }
    }

    private void disconnectLocked() {
        AdbConnection conn = connection;
        connection = null;
        shellReopenPending.set(false);
        if (conn != null) {
            conn.close();
        }
    }

    public boolean isConnected() {
        AdbConnection conn = connection;
        return conn != null && conn.isConnected();
    }

    public String getLastError() {
        return lastError;
    }

    /** 常驻 shell 流是否可用（供诊断/单测）。 */
    boolean isPersistentShellOpen() {
        AdbConnection conn = connection;
        AdbStream shell = conn == null ? null : conn.getShellStream();
        return shell != null && shell.isOpen();
    }

    // ------------------------------------------------------------------ adbkey 管理

    /** 是否已导入 adbkey 文件。 */
    public boolean hasKey() {
        File file = keyFile();
        return file != null && file.isFile() && file.length() > 0;
    }

    /**
     * 导入 adbkey 私钥 PEM（支持 PKCS#8 / PKCS#1），成功后以 PKCS#8 形式保存到私有目录。
     *
     * @return 成功返回 true；失败返回 false 并设置 lastError
     */
    public boolean importKeyPem(String pemText) {
        try {
            PrivateKey key = AdbKeyParser.parsePem(pemText);
            AdbKeyParser.requireAdbCompatibleKey(key);
            File file = keyFile();
            if (file == null) {
                lastError = "adbkey 保存路径不可用";
                return false;
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                lastError = "无法创建 adbkey 目录：" + parent.getAbsolutePath();
                return false;
            }
            String pem = AdbKeyParser.toPemPkcs8(key);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(pem.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            try {
                file.setReadable(false, false);
                file.setReadable(true, true);
                file.setWritable(false, false);
                file.setWritable(true, true);
            } catch (SecurityException ignored) {
                // 权限收紧失败不影响功能
            }
            synchronized (keyLock) {
                cachedKey = key;
                cachedKeyModified = file.lastModified();
            }
            lastError = "";
            return true;
        } catch (GeneralSecurityException | RuntimeException e) {
            lastError = "adbkey 导入失败：" + describe(e);
            return false;
        } catch (IOException e) {
            lastError = "adbkey 保存失败：" + describe(e);
            return false;
        }
    }

    /** 公钥指纹（如 {@code SHA256:ab12cd34ef567890}）；未导入或解析失败时返回空串。 */
    public String keyFingerprint() {
        PrivateKey key = loadKey();
        if (key == null) {
            return "";
        }
        try {
            return AdbKeyParser.fingerprint(key);
        } catch (GeneralSecurityException e) {
            lastError = "adbkey 指纹计算失败：" + describe(e);
            return "";
        }
    }

    private File keyFile() {
        if (explicitKeyFile != null) {
            return explicitKeyFile;
        }
        Context ctx = context;
        if (ctx == null) {
            return null;
        }
        try {
            File dir = ctx.getFilesDir();
            return dir == null ? null : new File(dir, KEY_FILE_NAME);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private PrivateKey loadKey() {
        File file = keyFile();
        if (file == null || !file.isFile() || file.length() == 0) {
            return null;
        }
        long modified = file.lastModified();
        PrivateKey key = cachedKey;
        if (key != null && modified == cachedKeyModified) {
            return key;
        }
        synchronized (keyLock) {
            if (cachedKey != null && modified == cachedKeyModified) {
                return cachedKey;
            }
            try {
                String pem = readFile(file);
                PrivateKey parsed = AdbKeyParser.parsePem(pem);
                cachedKey = parsed;
                cachedKeyModified = modified;
                return parsed;
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                lastError = "adbkey 解析失败：" + describe(e);
                return null;
            }
        }
    }

    private static String readFile(File file) throws IOException {
        byte[] data = new byte[(int) Math.min(file.length(), 64 * 1024)];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < data.length) {
                int count = in.read(data, offset, data.length - offset);
                if (count < 0) {
                    break;
                }
                offset += count;
            }
            if (offset < data.length) {
                byte[] trimmed = new byte[offset];
                System.arraycopy(data, 0, trimmed, 0, offset);
                data = trimmed;
            }
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 命令构建 / 执行

    /** 把动作转换为 shell 命令；TYPE_WAIT 返回 null。 */
    private String buildCommand(ClickAction action, int offsetPx) {
        switch (action.type) {
            case ClickAction.TYPE_WAIT:
                return null;
            case ClickAction.TYPE_SWIPE:
                return "input swipe " + action.x + " " + action.y + " "
                        + action.x2 + " " + action.y2 + " " + Math.max(1, action.durationMs);
            case ClickAction.TYPE_LONG_PRESS: {
                int x = Randomizer.coordinate(random, action.x, offsetPx);
                int y = Randomizer.coordinate(random, action.y, offsetPx);
                return "input swipe " + x + " " + y + " " + x + " " + y
                        + " " + Math.max(1, action.durationMs);
            }
            case ClickAction.TYPE_TAP:
            default: {
                int x = Randomizer.coordinate(random, action.x, offsetPx);
                int y = Randomizer.coordinate(random, action.y, offsetPx);
                return "input tap " + x + " " + y;
            }
        }
    }

    private boolean execFallback(AdbConnection conn, String command) {
        try {
            fallbackExecutor.execute(() -> {
                try {
                    conn.exec(command, FALLBACK_TIMEOUT_MS);
                } catch (IOException e) {
                    lastError = "ADB 命令执行失败：" + describe(e);
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            lastError = "ADB 命令队列已满";
            return false;
        }
    }

    private void scheduleShellReopen(final AdbConnection conn) {
        if (!shellReopenPending.compareAndSet(false, true)) {
            return;
        }
        try {
            fallbackExecutor.execute(() -> {
                try {
                    conn.openPersistentShell(SHELL_OPEN_TIMEOUT_MS);
                } catch (IOException ignored) {
                    // 仍不可用则继续走一次性命令回退
                } finally {
                    shellReopenPending.set(false);
                }
            });
        } catch (RejectedExecutionException e) {
            shellReopenPending.set(false);
        }
    }

    private static String describe(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
}
