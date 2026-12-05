package com.autoclick.app.engine.adb;

import android.util.Log;

import com.autoclick.app.engine.adb.pairing.AdbIdentity;
import com.autoclick.app.engine.adb.pairing.AdbTlsTransport;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ADB 主机协议客户端（纯 TCP，不含 adb server 中转）。
 *
 * <p>典型时序：</p>
 * <pre>
 *   host                                device(adbd)
 *   CNXN  "host::\0"  ───────────────▶
 *                     ◀───────────────  AUTH(TOKEN, 20 字节随机数)
 *   AUTH(SIGNATURE, SHA1withRSA) ────▶
 *                     ◀───────────────  CNXN   （认证通过）
 *   OPEN  "shell:\0"  ───────────────▶
 *                     ◀───────────────  OKAY   （流建立）
 *   WRTE  "input tap x y\n" ─────────▶
 *                     ◀───────────────  OKAY   （流控应答）
 *                     ◀───────────────  WRTE   （命令回显，可选）
 *   CLSE  ───────────────────────────▶
 * </pre>
 *
 * <p>连接成功后由内部读线程统一读取并分发所有报文；业务线程只做写入。
 * 认证失败（设备再次下发 TOKEN）时抛出 {@link AdbAuthException}，
 * 消息固定为 {@link #AUTH_REJECTED_MESSAGE}。</p>
 */
public class AdbConnection implements Closeable {

    /** 主机协议版本（1.0.1）。 */
    public static final int A_VERSION = 0x01000001;
    /** 建议的单包最大数据量（握手时告知 adbd）。 */
    public static final int MAX_DATA = 256 * 1024;
    /** 默认数据量（adbd 未给出 maxdata 时）。 */
    public static final int DEFAULT_MAX_DATA = 4096;
    /** 允许接收的单包数据上限，防止异常长度导致内存问题。 */
    public static final int MAX_PACKET_DATA = 1024 * 1024;

    /** 认证被设备拒绝时对外暴露的错误文案（与产品约定一致）。 */
    public static final String AUTH_REJECTED_MESSAGE = "adbkey 未被授权，请在电脑上确认或重新 adb tcpip";

    private static final byte[] EMPTY = new byte[0];
    /** 协议字符串结束符（NUL）。 */
    private static final String NUL = String.valueOf((char) 0);

    private final Object stateLock = new Object();
    private final Object writeLock = new Object();
    private final Object shellLock = new Object();
    private final Map<Integer, AdbStream> streams = new ConcurrentHashMap<>();
    private final AtomicInteger nextStreamId = new AtomicInteger(1);

    private volatile Socket socket;
    /** TLS 升级后的加密套接字（无线调试通道）；未升级时为 null */
    private volatile Socket transportSocket;
    private volatile InputStream input;
    private volatile OutputStream output;
    /** 本机 ADB 身份（TLS 客户端证书）；为 null 时无法走无线调试 TLS 通道 */
    private volatile AdbIdentity identity;
    private volatile AdbTlsTransport tlsTransport;
    private volatile Thread readerThread;
    private volatile boolean connected;
    private volatile String closeReason = "";
    private volatile int remoteMaxData = DEFAULT_MAX_DATA;
    private volatile AdbStream shellStream;

    public AdbConnection() {
    }

    /** 设置本机 ADB 身份，用于无线调试（TLS 通道）连接。 */
    public void setIdentity(AdbIdentity identity) {
        this.identity = identity;
    }

    /** 本次连接是否已升级为 TLS 通道（无线调试）。 */
    public boolean isTlsActive() {
        AdbTlsTransport tls = tlsTransport;
        return tls != null && tls.isActive();
    }

    // ------------------------------------------------------------------ 连接管理

    /**
     * 建立 TCP 连接并完成 CNXN/AUTH 握手（阻塞，需在工作线程调用）。
     *
     * @param host              设备地址（127.0.0.1 或局域网 IP）
     * @param port              adbd 端口（adb tcpip 5555 后的 5555）
     * @param key               adbkey 私钥；为 null 时遇到 AUTH 会直接失败
     * @param connectTimeoutMs  TCP 连接超时
     * @param handshakeTimeoutMs 握手总超时（含设备端确认授权弹窗的等待时间）
     * @throws AdbAuthException adbkey 未被设备授权
     * @throws IOException      网络错误 / 协议错误
     */
    public void connect(String host, int port, PrivateKey key,
                        int connectTimeoutMs, int handshakeTimeoutMs) throws IOException {
        connect(host, port, key, connectTimeoutMs, handshakeTimeoutMs, null);
    }

    /**
     * 建立连接并完成握手；{@code identity} 非空时允许走 STLS（无线调试 TLS 通道）。
     *
     * <p>当 adbd 回复 {@code A_STLS} 时：先回包确认，再在同一 socket 上做 TLS 1.3 握手，
     * 之后重新发送 CNXN 并继续认证。这对应 Android 11+「无线调试」的端口。</p>
     */
    public void connect(String host, int port, PrivateKey key,
                        int connectTimeoutMs, int handshakeTimeoutMs,
                        AdbIdentity identity) throws IOException {
        synchronized (stateLock) {
            if (connected) {
                return;
            }
            releaseSocket("准备重新连接");
            this.identity = identity;
            this.tlsTransport = null;
            Socket sock = new Socket();
            try {
                sock.setTcpNoDelay(true);
                sock.connect(new InetSocketAddress(host, port), Math.max(1, connectTimeoutMs));
                sock.setSoTimeout(Math.max(1000, handshakeTimeoutMs));
                synchronized (writeLock) {
                    socket = sock;
                    transportSocket = sock;
                    output = new BufferedOutputStream(sock.getOutputStream(), 16 * 1024);
                    input = new BufferedInputStream(sock.getInputStream(), 16 * 1024);
                }
                closeReason = "";
                handshake(key, handshakeTimeoutMs);
                sock.setSoTimeout(0);
                connected = true;
                Thread t = new Thread(this::readLoop, "adb-reader");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY + 1);
                readerThread = t;
                t.start();
            } catch (IOException e) {
                releaseSocket(e.getMessage() == null ? "连接失败" : e.getMessage());
                throw e;
            } catch (RuntimeException e) {
                releaseSocket("连接异常");
                throw new IOException("ADB 连接异常：" + e.getMessage(), e);
            }
        }
    }

    public boolean isConnected() {
        Socket sock = socket;
        return connected && sock != null && !sock.isClosed();
    }

    /** 最近一次断开/失败原因。 */
    public String getCloseReason() {
        return closeReason;
    }

    /** 设备在 CNXN 中声明的一次可接收数据量。 */
    public int getRemoteMaxData() {
        return remoteMaxData;
    }

    @Override
    public void close() {
        Thread t;
        synchronized (stateLock) {
            t = readerThread;
            readerThread = null;
            shutdown("ADB 连接已关闭");
        }
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void shutdown(String reason) {
        synchronized (stateLock) {
            connected = false;
            if (reason != null && !reason.isEmpty()) {
                closeReason = reason;
            }
            for (AdbStream stream : streams.values()) {
                stream.onConnectionClosed(closeReason);
            }
            streams.clear();
            shellStream = null;
            releaseSocketLocked(closeReason);
        }
    }

    private void releaseSocket(String reason) {
        synchronized (stateLock) {
            releaseSocketLocked(reason);
        }
    }

    private void releaseSocketLocked(String reason) {
        closeReason = reason == null ? "" : reason;
        connected = false;
        AdbTlsTransport tls = tlsTransport;
        tlsTransport = null;
        if (tls != null) {
            tls.closeQuietly();
        }
        Socket sock = socket;
        socket = null;
        transportSocket = null;
        synchronized (writeLock) {
            output = null;
            input = null;
        }
        if (sock != null) {
            try {
                sock.close();
            } catch (IOException ignored) {
                // 关闭时的异常无意义
            }
        }
    }

    // ------------------------------------------------------------------ 握手 / 认证

    private void handshake(PrivateKey key, int handshakeTimeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + Math.max(1000, handshakeTimeoutMs);
        sendPacket(AdbPacket.A_CNXN, A_VERSION, MAX_DATA,
                ("host::" + NUL).getBytes(StandardCharsets.UTF_8));
        boolean signatureSent = false;
        boolean publicKeySent = false;
        while (true) {
            Incoming incoming;
            try {
                incoming = readPacket(deadline);
            } catch (IOException e) {
                if (publicKeySent) {
                    throw new AdbAuthException(AUTH_REJECTED_MESSAGE, e);
                }
                throw e;
            }
            AdbPacket packet = incoming.packet;
            if (packet.getCommand() == AdbPacket.A_CNXN) {
                int deviceMax = packet.getArg1();
                remoteMaxData = deviceMax >= 1024 ? Math.min(deviceMax, MAX_DATA) : DEFAULT_MAX_DATA;
                return;
            }
            if (packet.getCommand() == AdbPacket.A_STLS) {
                // 无线调试端口要求 TLS：回包确认 → TLS 握手。
                // 注意：握手成功后由设备侧先发 CNXN（AOSP: "Waiting for CNXN packet..."），
                // 客户端不能重发 CNXN，因此这里只是继续读下一包。
                upgradeToTls(packet.getArg0(), deadline);
                continue;
            }
            if (packet.getCommand() != AdbPacket.A_AUTH) {
                throw new IOException("ADB 握手阶段收到意外报文：" + packet);
            }
            if (packet.getArg0() != AdbPacket.AUTH_TOKEN) {
                throw new IOException("ADB 认证协议异常（AUTH arg0=" + packet.getArg0() + "）");
            }
            byte[] token = incoming.data;
            if (token == null || token.length != 20) {
                throw new IOException("ADB AUTH token 长度异常：" + (token == null ? 0 : token.length));
            }
            if (!signatureSent) {
                if (key == null) {
                    throw new AdbAuthException("未导入 adbkey，无法完成 ADB 认证");
                }
                byte[] signature = signToken(key, token);
                sendPacket(AdbPacket.A_AUTH, AdbPacket.AUTH_SIGNATURE, 0, signature);
                signatureSent = true;
            } else if (!publicKeySent) {
                if (key == null) {
                    throw new AdbAuthException("未导入 adbkey，无法完成 ADB 认证");
                }
                sendPacket(AdbPacket.A_AUTH, AdbPacket.AUTH_RSAPUBLICKEY, 0,
                        AdbKeyParser.adbPublicKeyPayload(key, AdbKeyParser.DEFAULT_USER_INFO));
                publicKeySent = true;
            } else {
                throw new AdbAuthException(AUTH_REJECTED_MESSAGE);
            }
        }
    }

    /** 回应 STLS 并在同一 socket 上升级为 TLS（无线调试）。 */
    private void upgradeToTls(int peerVersion, long deadline) throws IOException {
        AdbIdentity id = identity;
        if (id == null) {
            throw new IOException("设备要求 TLS 加密通道（无线调试），但未启用本机身份；"
                    + "请先通过「无线调试配对」连接");
        }
        Socket raw = socket;
        if (raw == null) {
            throw new IOException("ADB 连接已关闭");
        }
        // 回包确认：arg0 为双方协商的 STLS 版本
        sendPacket(AdbPacket.A_STLS, peerVersion == 0 ? A_VERSION : peerVersion, 0, null);
        int timeout = (int) Math.max(3000L, Math.min(deadline - System.currentTimeMillis(),
                30000L));
        AdbTlsTransport tls = new AdbTlsTransport(id);
        tls.upgrade(raw, "127.0.0.1", 0, timeout);
        synchronized (writeLock) {
            tlsTransport = tls;
            transportSocket = raw;
            input = new BufferedInputStream(tls.getInputStream(), 16 * 1024);
            output = new BufferedOutputStream(tls.getOutputStream(), 16 * 1024);
        }
        Log.i("AutoClickerAdb", "protocol upgraded to " + tls.getProtocol());
    }

    private static byte[] signToken(PrivateKey key, byte[] token) throws IOException {
        try {
            Signature signature = Signature.getInstance("SHA1withRSA");
            signature.initSign(key);
            signature.update(token);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IOException("adbkey 签名失败：" + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ 报文 IO

    private void sendPacket(int command, int arg0, int arg1, byte[] data) throws IOException {
        OutputStream out = output;
        if (out == null) {
            throw new IOException(closeReason.isEmpty() ? "ADB 连接已关闭" : closeReason);
        }
        byte[] header = AdbPacket.headerBytes(command, arg0, arg1,
                data == null ? 0 : data.length, AdbPacket.checksum(data));
        synchronized (writeLock) {
            out.write(header);
            if (data != null && data.length > 0) {
                out.write(data);
            }
            out.flush();
        }
    }

    private Incoming readPacket(long deadline) throws IOException {
        byte[] header = new byte[AdbPacket.HEADER_SIZE];
        readFully(header, 0, AdbPacket.HEADER_SIZE, deadline);
        AdbPacket packet = AdbPacket.parseHeader(header);
        int length = packet.getDataLength();
        byte[] data = EMPTY;
        if (length > 0) {
            if (length > MAX_PACKET_DATA) {
                throw new IOException("ADB 报文过大：" + length + " 字节");
            }
            data = new byte[length];
            readFully(data, 0, length, deadline);
        }
        return new Incoming(packet, data);
    }

    private void readFully(byte[] buffer, int offset, int length, long deadline) throws IOException {
        InputStream in = input;
        if (in == null) {
            throw new IOException(closeReason.isEmpty() ? "ADB 连接已关闭" : closeReason);
        }
        int remaining = length;
        int position = offset;
        while (remaining > 0) {
            if (deadline > 0) {
                Socket sock = transportSocket != null ? transportSocket : socket;
                if (sock == null) {
                    throw new IOException("ADB 连接已关闭");
                }
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    throw new SocketTimeoutException("ADB 读取超时");
                }
                try {
                    sock.setSoTimeout((int) Math.min(remain, Integer.MAX_VALUE));
                } catch (SocketException e) {
                    throw new IOException("ADB 套接字已关闭", e);
                }
            }
            int count;
            try {
                count = in.read(buffer, position, remaining);
            } catch (SocketTimeoutException e) {
                throw new SocketTimeoutException("ADB 读取超时");
            }
            if (count < 0) {
                throw new EOFException("ADB 连接已断开");
            }
            position += count;
            remaining -= count;
        }
    }

    // ------------------------------------------------------------------ 读线程

    private void readLoop() {
        try {
            while (isConnected()) {
                Incoming incoming = readPacket(0);
                handlePacket(incoming);
            }
        } catch (IOException e) {
            if (isConnected()) {
                fail(closeReason.isEmpty() ? ("ADB 连接断开：" + describe(e)) : closeReason);
            }
        } catch (RuntimeException e) {
            if (isConnected()) {
                fail("ADB 协议错误：" + describe(e));
            }
        }
    }

    private void handlePacket(Incoming incoming) throws IOException {
        AdbPacket packet = incoming.packet;
        switch (packet.getCommand()) {
            case AdbPacket.A_OKAY: {
                AdbStream stream = streams.get(packet.getArg1());
                if (stream != null) {
                    stream.onOkay(packet.getArg0());
                }
                break;
            }
            case AdbPacket.A_WRTE: {
                AdbStream stream = streams.get(packet.getArg1());
                if (stream != null) {
                    stream.onData(incoming.data);
                    int remote = stream.getRemoteId();
                    sendPacket(AdbPacket.A_OKAY, stream.getLocalId(),
                            remote > 0 ? remote : packet.getArg0(), null);
                } else {
                    sendPacket(AdbPacket.A_CLSE, packet.getArg1(), packet.getArg0(), null);
                }
                break;
            }
            case AdbPacket.A_CLSE: {
                AdbStream stream = streams.get(packet.getArg1());
                if (stream != null) {
                    streams.remove(stream.getLocalId());
                    if (stream == shellStream) {
                        shellStream = null;
                    }
                    stream.onRemoteClose("设备关闭了 ADB 流");
                }
                break;
            }
            default:
                break;
        }
    }

    private void fail(String reason) {
        synchronized (stateLock) {
            if (!connected && socket == null) {
                return;
            }
        }
        shutdown(reason);
    }

    // ------------------------------------------------------------------ 数据流 API

    /**
     * 打开一条数据流（OPEN service）并等待设备 OKAY。
     *
     * @param service      服务字符串，例如 "shell:"、"shell:input tap 1 2"
     * @param timeoutMs    等待 OKAY 的超时
     * @param discardOutput 是否丢弃设备回显（常驻 shell 用 true）
     */
    public AdbStream openStream(String service, int timeoutMs, boolean discardOutput) throws IOException {
        if (!isConnected()) {
            throw new IOException(closeReason.isEmpty() ? "ADB 连接已关闭" : closeReason);
        }
        AdbStream stream = new AdbStream(this, nextStreamId.getAndIncrement(),
                discardOutput, remoteMaxData);
        streams.put(stream.getLocalId(), stream);
        try {
            byte[] payload = (service + NUL).getBytes(StandardCharsets.UTF_8);
            sendPacket(AdbPacket.A_OPEN, stream.getLocalId(), 0, payload);
            stream.awaitOpen(timeoutMs);
            return stream;
        } catch (IOException e) {
            streams.remove(stream.getLocalId());
            throw e;
        }
    }

    /**
     * 打开/复用常驻 "shell:" 流（OPEN 一次，后续反复 WRTE）。
     *
     * @return 常驻 shell 流
     */
    public AdbStream openPersistentShell(int timeoutMs) throws IOException {
        synchronized (shellLock) {
            AdbStream existing = shellStream;
            if (existing != null && existing.isOpen()) {
                return existing;
            }
            AdbStream stream = openStream("shell:", timeoutMs, true);
            shellStream = stream;
            return stream;
        }
    }

    /** 当前常驻 shell 流（可能为 null）。 */
    public AdbStream getShellStream() {
        return shellStream;
    }

    /** 关闭一条流并通知设备（CLSE）。 */
    public void closeStream(AdbStream stream) {
        if (stream == null) {
            return;
        }
        boolean wasOpen = stream.isOpen();
        int remoteId = stream.getRemoteId();
        streams.remove(stream.getLocalId());
        if (stream == shellStream) {
            shellStream = null;
        }
        stream.markClosedLocally("本地关闭 ADB 流");
        if (wasOpen && remoteId > 0 && isConnected()) {
            try {
                sendPacket(AdbPacket.A_CLSE, stream.getLocalId(), remoteId, null);
            } catch (IOException ignored) {
                // 连接已断，无需再发 CLSE
            }
        }
    }

    /** 供 {@link AdbStream#write(byte[])} 调用：把分片数据写成 WRTE。 */
    boolean writeStreamData(AdbStream stream, byte[] chunk) throws IOException {
        if (stream == null || stream.isClosed() || stream.getRemoteId() <= 0) {
            return false;
        }
        sendPacket(AdbPacket.A_WRTE, stream.getLocalId(), stream.getRemoteId(), chunk);
        return true;
    }

    /**
     * 一次性执行 shell 命令（OPEN "shell:&lt;命令&gt;"，读取回显直到设备 CLSE）。
     * 常驻 shell 流不可用时的回退路径。
     */
    public String exec(String command, int timeoutMs) throws IOException {
        AdbStream stream = openStream("shell:" + command, timeoutMs, false);
        try {
            return stream.readAll(timeoutMs);
        } finally {
            closeStream(stream);
        }
    }

    private static String describe(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }

    private static final class Incoming {
        final AdbPacket packet;
        final byte[] data;

        Incoming(AdbPacket packet, byte[] data) {
            this.packet = packet;
            this.data = data;
        }
    }
}
