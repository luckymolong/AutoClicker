package com.autoclick.app.engine.adb;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 假 adbd：在本地 ServerSocket 上模拟设备端的 ADB 协议时序，
 * 用于离线 JVM 单测（不依赖真机 / adb server）。
 *
 * <p>支持两种模式：</p>
 * <ul>
 *   <li>正常认证：AUTH(TOKEN) -> 校验 AUTH(SIGNATURE) -> CNXN -> OPEN/OKAY/WRTE/CLSE；</li>
 *   <li>拒绝认证：连续下发 AUTH(TOKEN)，记录客户端回 SIGNATURE / RSAPUBLICKEY。</li>
 * </ul>
 */
final class FakeAdbd implements Closeable {

    /** 设备发来的报文（包头 + 数据体）。 */
    private static final class Packet {
        final AdbPacket packet;
        final byte[] data;

        Packet(AdbPacket packet, byte[] data) {
            this.packet = packet;
            this.data = data;
        }
    }

    private final ServerSocket server;
    private final PublicKey expectedPublicKey;
    private final boolean rejectAuth;
    private final boolean supportPersistentShell;
    private final Thread thread;
    private final CountDownLatch closed = new CountDownLatch(1);

    /** 客户端在常驻 shell 流上发送的命令（含结尾换行）。 */
    final BlockingQueue<String> shellCommands = new LinkedBlockingQueue<>();
    /** 客户端 OPEN 过的服务名（已去掉结尾 NUL）。 */
    final BlockingQueue<String> openedServices = new LinkedBlockingQueue<>();
    /** 客户端 AUTH 报文的 arg0 序列（2=SIGNATURE，3=RSAPUBLICKEY）。 */
    final List<Integer> clientAuthTypes = Collections.synchronizedList(new ArrayList<>());
    /** 握手阶段是否已进入流处理。 */
    final CountDownLatch handshakeDone = new CountDownLatch(1);

    private volatile byte[] publicKeyPayload;
    private volatile Throwable error;
    private volatile Socket clientSocket;

    FakeAdbd(PublicKey expectedPublicKey, boolean rejectAuth, boolean supportPersistentShell) throws IOException {
        this.expectedPublicKey = expectedPublicKey;
        this.rejectAuth = rejectAuth;
        this.supportPersistentShell = supportPersistentShell;
        this.server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
        this.thread = new Thread(this::serve, "fake-adbd");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    int port() {
        return server.getLocalPort();
    }

    Throwable error() {
        return error;
    }

    byte[] publicKeyPayload() {
        return publicKeyPayload;
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException ignored) {
            // ignore
        }
        Socket socket = clientSocket;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
        try {
            thread.join(1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ 服务端实现

    private void serve() {
        try {
            Socket socket = server.accept();
            clientSocket = socket;
            socket.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

            Packet cnxn = readPacket(in);
            if (cnxn.packet.getCommand() != AdbPacket.A_CNXN) {
                throw new IllegalStateException("期望 CNXN，实际 " + cnxn.packet);
            }
            if (rejectAuth) {
                serveRejectAuth(in, out);
                return;
            }
            if (!serveAuth(in, out)) {
                return;
            }
            serveStreams(in, out);
        } catch (EOFException | SocketException e) {
            // 客户端主动关闭，属于正常收尾
        } catch (Throwable t) {
            error = t;
        } finally {
            closed.countDown();
            try {
                server.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }

    private boolean serveAuth(DataInputStream in, DataOutputStream out) throws IOException {
        byte[] token = fixedToken();
        send(out, AdbPacket.A_AUTH, AdbPacket.AUTH_TOKEN, 0, token);

        Packet auth = readPacket(in);
        if (auth.packet.getCommand() != AdbPacket.A_AUTH
                || auth.packet.getArg0() != AdbPacket.AUTH_SIGNATURE) {
            throw new IllegalStateException("期望 AUTH(SIGNATURE)，实际 " + auth.packet);
        }
        clientAuthTypes.add(auth.packet.getArg0());
        if (!verifySignature(expectedPublicKey, token, auth.data)) {
            throw new IllegalStateException("AUTH 签名校验失败（客户端未用对应私钥签名）");
        }
        send(out, AdbPacket.A_CNXN, 0x01000001, 4096,
                ("device::fake" + (char) 0).getBytes(StandardCharsets.UTF_8));
        handshakeDone.countDown();
        return true;
    }

    private void serveRejectAuth(DataInputStream in, DataOutputStream out) throws IOException, InterruptedException {
        byte[] token = fixedToken();
        send(out, AdbPacket.A_AUTH, AdbPacket.AUTH_TOKEN, 0, token);

        Packet signature = readPacket(in);
        clientAuthTypes.add(signature.packet.getArg0());

        send(out, AdbPacket.A_AUTH, AdbPacket.AUTH_TOKEN, 0, token);
        Packet publicKey = readPacket(in);
        clientAuthTypes.add(publicKey.packet.getArg0());
        publicKeyPayload = publicKey.data;

        // 第三次 TOKEN：引擎应判定 adbkey 未被授权并放弃
        send(out, AdbPacket.A_AUTH, AdbPacket.AUTH_TOKEN, 0, token);
        handshakeDone.countDown();
        Thread.sleep(100L);
    }

    private void serveStreams(DataInputStream in, DataOutputStream out) throws IOException {
        int nextServerId = 100;
        Map<Integer, Integer> streamIds = new HashMap<>();
        while (true) {
            Packet packet = readPacket(in);
            switch (packet.packet.getCommand()) {
                case AdbPacket.A_OPEN: {
                    String service = stripNul(new String(packet.data, StandardCharsets.UTF_8));
                    openedServices.add(service);
                    int clientId = packet.packet.getArg0();
                    int serverId = nextServerId++;
                    streamIds.put(serverId, clientId);
                    if (service.equals("shell:") && !supportPersistentShell) {
                        send(out, AdbPacket.A_CLSE, serverId, clientId, null);
                    } else if (service.equals("shell:")) {
                        send(out, AdbPacket.A_OKAY, serverId, clientId, null);
                    } else if (service.startsWith("shell:")) {
                        send(out, AdbPacket.A_OKAY, serverId, clientId, null);
                        send(out, AdbPacket.A_WRTE, serverId, clientId,
                                ("exec:" + service).getBytes(StandardCharsets.UTF_8));
                        send(out, AdbPacket.A_CLSE, serverId, clientId, null);
                    } else {
                        send(out, AdbPacket.A_CLSE, serverId, clientId, null);
                    }
                    break;
                }
                case AdbPacket.A_WRTE: {
                    int clientId = packet.packet.getArg0();
                    int serverId = packet.packet.getArg1();
                    shellCommands.add(new String(packet.data, StandardCharsets.UTF_8));
                    send(out, AdbPacket.A_OKAY, serverId, clientId, null);
                    break;
                }
                case AdbPacket.A_CLSE: {
                    streamIds.remove(packet.packet.getArg1());
                    break;
                }
                default:
                    break;
            }
        }
    }

    // ------------------------------------------------------------------ 协议工具

    private static void send(DataOutputStream out, int command, int arg0, int arg1, byte[] data)
            throws IOException {
        out.write(new AdbPacket(command, arg0, arg1, data).toByteArray(data));
        out.flush();
    }

    private static Packet readPacket(DataInputStream in) throws IOException {
        byte[] header = new byte[AdbPacket.HEADER_SIZE];
        in.readFully(header);
        AdbPacket packet = AdbPacket.parseHeader(header);
        byte[] data = new byte[packet.getDataLength()];
        if (data.length > 0) {
            in.readFully(data);
        }
        return new Packet(packet, data);
    }

    private static byte[] fixedToken() {
        byte[] token = new byte[20];
        new Random(20251205L).nextBytes(token);
        return token;
    }

    private static boolean verifySignature(PublicKey key, byte[] token, byte[] signatureBytes)
            throws IOException {
        try {
            Signature signature = Signature.getInstance("SHA1withRSA");
            signature.initVerify(key);
            signature.update(token);
            return signature.verify(signatureBytes);
        } catch (Exception e) {
            throw new IOException("验证签名失败：" + e.getMessage(), e);
        }
    }

    private static String stripNul(String text) {
        int index = text.indexOf((char) 0);
        return index >= 0 ? text.substring(0, index) : text;
    }

    /** 等待握手完成（对认证拒绝场景也可用于同步）。 */
    boolean awaitHandshake(long timeoutMs) throws InterruptedException {
        return handshakeDone.await(timeoutMs, TimeUnit.MILLISECONDS);
    }
}
