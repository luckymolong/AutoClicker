package com.autoclick.app.engine.adb;

import java.io.Closeable;
import java.io.IOException;
import java.util.Arrays;

/**
 * ADB 协议中的一条数据流（OPEN 之后由设备回应 OKAY 建立）。
 *
 * <p>线程模型：所有回调都由 {@link AdbConnection} 的读线程调用；
 * 业务线程通过 {@link #write(byte[])} 发送数据、通过 {@link #read(byte[], int, int, int)}
 * 阻塞读取设备回显。内部用同一把锁保护缓冲区与状态，读线程负责回 OKAY 做流控应答。</p>
 *
 * <p>常驻 shell 流使用“丢弃模式”（{@code discardOutput = true}）：只回 ACK 不缓存输出，
 * 避免长时间运行后内存膨胀，也让 dispatch 不必等待回显。</p>
 */
public final class AdbStream implements Closeable {

    /** 单条流缓存上限（一次性 shell 命令的回显）。 */
    private static final int MAX_BUFFER = 512 * 1024;

    private final AdbConnection connection;
    private final int localId;
    private final boolean discardOutput;
    private final Object lock = new Object();
    private final byte[] buffer;

    private int bufferSize;
    private volatile int remoteId;
    private volatile boolean open;
    private volatile boolean closed;
    private volatile String closeReason = "";
    private volatile int maxPayload;

    AdbStream(AdbConnection connection, int localId, boolean discardOutput, int maxPayload) {
        this.connection = connection;
        this.localId = localId;
        this.discardOutput = discardOutput;
        this.maxPayload = maxPayload > 0 ? maxPayload : AdbConnection.DEFAULT_MAX_DATA;
        // 常驻 shell 不回显，避免白白占用 512KB
        this.buffer = discardOutput ? new byte[0] : new byte[MAX_BUFFER];
    }

    public int getLocalId() {
        return localId;
    }

    /** 设备侧流 id（收到 OKAY 后才有意义）。 */
    public int getRemoteId() {
        return remoteId;
    }

    /** 可发送、可读取（已收到 OKAY 且未关闭）。 */
    public boolean isOpen() {
        return open && !closed;
    }

    public boolean isClosed() {
        return closed;
    }

    public String getCloseReason() {
        return closeReason;
    }

    @Override
    public void close() {
        connection.closeStream(this);
    }

    // ------------------------------------------------------------------ 读线程回调

    /** 设备回应 OKAY：流建立完成（remoteId 为设备侧 id）。 */
    void onOkay(int remoteId) {
        this.remoteId = remoteId;
        synchronized (lock) {
            open = true;
            lock.notifyAll();
        }
    }

    /** 设备通过 WRTE 送来数据。 */
    void onData(byte[] data) {
        if (data == null || data.length == 0) {
            return;
        }
        synchronized (lock) {
            if (closed || discardOutput) {
                return;
            }
            int room = MAX_BUFFER - bufferSize;
            if (room < data.length) {
                // 回显超长时丢弃最旧的一半，保证不会 OOM
                int drop = Math.max(1, bufferSize / 2);
                System.arraycopy(buffer, drop, buffer, 0, bufferSize - drop);
                bufferSize -= drop;
                room = MAX_BUFFER - bufferSize;
            }
            int copy = Math.min(data.length, room);
            System.arraycopy(data, 0, buffer, bufferSize, copy);
            bufferSize += copy;
            lock.notifyAll();
        }
    }

    /** 设备主动 CLSE。 */
    void onRemoteClose(String reason) {
        synchronized (lock) {
            closed = true;
            if (closeReason.isEmpty()) {
                closeReason = reason;
            }
            lock.notifyAll();
        }
    }

    /** 底层连接断开。 */
    void onConnectionClosed(String reason) {
        synchronized (lock) {
            closed = true;
            if (closeReason.isEmpty()) {
                closeReason = reason;
            }
            lock.notifyAll();
        }
    }

    /** 本地关闭。 */
    void markClosedLocally(String reason) {
        synchronized (lock) {
            closed = true;
            if (closeReason.isEmpty()) {
                closeReason = reason;
            }
            lock.notifyAll();
        }
    }

    // ------------------------------------------------------------------ 业务 API

    /** 等待设备 OKAY；超时或设备 CLSE 时抛异常。 */
    public void awaitOpen(int timeoutMs) throws IOException {
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : 0;
        synchronized (lock) {
            while (!open && !closed) {
                if (deadline == 0) {
                    waitQuietly(0);
                } else {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        throw new IOException("打开 ADB 流超时：" + localId);
                    }
                    waitQuietly(remain);
                }
            }
            if (!open) {
                throw new IOException("设备拒绝打开 ADB 流：" + closeReason);
            }
        }
    }

    /**
     * 发送数据（必要时按设备 maxdata 分片）。
     *
     * @return 是否写入成功；流已关闭时返回 false
     */
    public boolean write(byte[] data) throws IOException {
        if (data == null || data.length == 0) {
            return true;
        }
        if (!isOpen() || remoteId <= 0) {
            return false;
        }
        int chunkSize = maxPayload > 0 ? maxPayload : AdbConnection.DEFAULT_MAX_DATA;
        for (int offset = 0; offset < data.length; offset += chunkSize) {
            int length = Math.min(chunkSize, data.length - offset);
            byte[] chunk = Arrays.copyOfRange(data, offset, offset + length);
            if (!connection.writeStreamData(this, chunk)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 阻塞读取数据。
     *
     * @param timeoutMs 0 表示一直等待
     * @return 读到的字节数；-1 表示流已关闭且无剩余数据；0 表示超时
     */
    public int read(byte[] out, int offset, int length, int timeoutMs) throws IOException {
        if (out == null || length <= 0) {
            return 0;
        }
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : 0;
        synchronized (lock) {
            while (bufferSize == 0) {
                if (closed) {
                    return -1;
                }
                if (deadline == 0) {
                    waitQuietly(0);
                } else {
                    long remain = deadline - System.currentTimeMillis();
                    if (remain <= 0) {
                        return 0;
                    }
                    waitQuietly(remain);
                }
            }
            int count = Math.min(length, bufferSize);
            System.arraycopy(buffer, 0, out, offset, count);
            int remain = bufferSize - count;
            if (remain > 0) {
                System.arraycopy(buffer, count, buffer, 0, remain);
            }
            bufferSize = remain;
            return count;
        }
    }

    /** 读取全部回显（直到设备关闭流或超时），用于一次性 shell 命令。 */
    public String readAll(int timeoutMs) throws IOException {
        long deadline = timeoutMs > 0 ? System.currentTimeMillis() + timeoutMs : 0;
        byte[] chunk = new byte[4096];
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        while (true) {
            int waitMs;
            if (deadline == 0) {
                waitMs = 0;
            } else {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    break;
                }
                waitMs = (int) Math.min(remain, Integer.MAX_VALUE);
            }
            int count = read(chunk, 0, chunk.length, waitMs);
            if (count <= 0) {
                break;
            }
            out.write(chunk, 0, count);
            // 缩小下一次等待窗口，避免到期后仍永久阻塞
            if (deadline != 0 && System.currentTimeMillis() >= deadline) {
                break;
            }
            if (out.size() > MAX_BUFFER) {
                break;
            }
        }
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    private void waitQuietly(long millis) throws IOException {
        try {
            if (millis <= 0) {
                lock.wait();
            } else {
                lock.wait(millis);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待 ADB 流被中断", e);
        }
    }

    @Override
    public String toString() {
        return "AdbStream{local=" + localId + ", remote=" + remoteId
                + ", open=" + open + ", closed=" + closed + '}';
    }
}
