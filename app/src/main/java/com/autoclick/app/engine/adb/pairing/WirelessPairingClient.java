package com.autoclick.app.engine.adb.pairing;

import android.content.Context;
import android.net.ssl.SSLSockets;
import android.os.Build;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * ADB 无线调试配对客户端（Android 11+「无线调试 → 使用配对码配对设备」）。
 *
 * <p>流程（与 AOSP {@code pairing_connection.cpp} 一致）：</p>
 * <ol>
 *   <li>TCP 连接到手机配对页面显示的 IP:端口；</li>
 *   <li>TLS 1.3 握手（双方自签证书，<b>不校验</b>对端证书，与 AOSP 一致）；</li>
 *   <li>用 {@code exportKeyingMaterial("adb-label", 64)} 导出 64 字节材料，
 *       追加到配对码之后作为 SPAKE2 口令；</li>
 *   <li>交换 SPAKE2 消息 → 派生 AES-128-GCM 密钥；</li>
 *   <li>加密上报本机 RSA 公钥（PeerInfo），并解密对端公钥；</li>
 *   <li>配对成功后，手机把本机公钥写入已授权列表；之后即可用 TLS 通道连接无线调试端口。</li>
 * </ol>
 */
public final class WirelessPairingClient {

    private static final String TAG = "AutoClickerPairing";
    /** AOSP kExportedKeyLabel：短字符串，导出时按 C 语义含结尾 NUL */
    private static final String EXPORT_LABEL = "adb-label";
    private static final int EXPORT_LEN = 64;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 30000;

    private static final int PEER_INFO_SIZE = 8192;
    private static final int PEER_INFO_TYPE_RSA_PUB_KEY = 0;

    private final AdbIdentity identity;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile Socket activeSocket;

    public WirelessPairingClient(Context context, AdbIdentity identity) {
        this.identity = identity;
    }

    public void cancel() {
        cancelled.set(true);
        Socket s = activeSocket;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 执行一次配对（阻塞，必须在工作线程调用）。
     *
     * @param host        手机 IP
     * @param port        配对端口（「使用配对码配对设备」弹窗里显示的端口）
     * @param pairingCode 配对码
     * @return 对端（手机）的公钥字符串
     */
    public String pair(String host, int port, String pairingCode) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("手机 IP 不能为空");
        }
        if (port <= 0 || port > 65535) {
            throw new IOException("配对端口无效：" + port);
        }
        String code = pairingCode == null ? "" : pairingCode.trim();
        if (code.isEmpty()) {
            throw new IOException("配对码不能为空");
        }
        if (Build.VERSION.SDK_INT < 31) {
            throw new IOException("无线配对需要 Android 12（API 31）及以上（需要 TLS 密钥材料导出接口），"
                    + "当前 API " + Build.VERSION.SDK_INT);
        }
        if (!identity.ensureCreated()) {
            throw new IOException("无法创建本机 ADB 身份（RSA 密钥），请重试或检查存储权限");
        }
        String rsaPubKeyBlob = identity.getPublicKeyString();
        if (rsaPubKeyBlob == null || rsaPubKeyBlob.trim().isEmpty()) {
            throw new IOException("本机公钥为空，无法配对");
        }

        Socket raw = new Socket();
        activeSocket = raw;
        try {
            raw.connect(new InetSocketAddress(host.trim(), port), CONNECT_TIMEOUT_MS);
            raw.setSoTimeout(READ_TIMEOUT_MS);
            raw.setTcpNoDelay(true);

            SSLSocket tls = wrapTls(raw, host.trim(), port);
            try {
                tls.startHandshake();
                byte[] exported = exportKeyingMaterial(tls);
                if (exported == null || exported.length != EXPORT_LEN) {
                    throw new IOException("无法从 TLS 连接导出密钥材料，无线配对不可用");
                }
                byte[] password = Spake2Client.concat(code.getBytes("UTF-8"), exported);

                DataInputStream in = new DataInputStream(
                        new BufferedInputStream(tls.getInputStream()));
                OutputStream out = new BufferedOutputStream(tls.getOutputStream());

                Spake2Client spake = new Spake2Client(password);
                new PairingPacket(PairingPacket.TYPE_SPAKE2_MSG, spake.getMessage()).writeTo(out);

                PairingPacket theirSpake = PairingPacket.decodeHeader(in);
                if (theirSpake.getType() != PairingPacket.TYPE_SPAKE2_MSG) {
                    throw new IOException("对端未发送 SPAKE2 消息（type=" + theirSpake.getType() + "）");
                }
                if (!spake.processMessage(theirSpake.getPayload())) {
                    throw new IOException("配对码错误或配对已过期，请在手机上重新生成配对码");
                }

                PairingAesGcm cipher = new PairingAesGcm(spake.getSharedKey());

                byte[] pubKeyBytes = rsaPubKeyBlob.trim().getBytes("UTF-8");
                byte[] peerInfo = new byte[PEER_INFO_SIZE];
                peerInfo[0] = (byte) PEER_INFO_TYPE_RSA_PUB_KEY;
                System.arraycopy(pubKeyBytes, 0, peerInfo, 1,
                        Math.min(pubKeyBytes.length, PEER_INFO_SIZE - 1));

                byte[] encrypted;
                try {
                    encrypted = cipher.encrypt(peerInfo);
                } catch (Exception e) {
                    throw new IOException("加密本机公钥失败：" + e.getMessage(), e);
                }
                new PairingPacket(PairingPacket.TYPE_PEER_INFO, encrypted).writeTo(out);

                PairingPacket theirInfo = PairingPacket.decodeHeader(in);
                if (theirInfo.getType() != PairingPacket.TYPE_PEER_INFO) {
                    throw new IOException("对端未发送公钥信息（type=" + theirInfo.getType() + "）");
                }
                byte[] decrypted;
                try {
                    decrypted = cipher.decrypt(theirInfo.getPayload());
                } catch (Exception e) {
                    throw new IOException("解密对端公钥失败（配对码可能错误）：" + e.getMessage(), e);
                }
                if (decrypted.length != PEER_INFO_SIZE) {
                    throw new IOException("对端公钥长度异常：" + decrypted.length);
                }
                int end = decrypted.length;
                while (end > 1 && decrypted[end - 1] == 0) {
                    end--;
                }
                String theirPub = new String(decrypted, 1, end - 1, "UTF-8").trim();
                if (theirPub.isEmpty()) {
                    throw new IOException("对端未返回有效公钥");
                }
                Log.i(TAG, "wireless pairing succeeded");
                return theirPub;
            } finally {
                try {
                    tls.close();
                } catch (Exception ignored) {
                }
            }
        } finally {
            activeSocket = null;
            try {
                raw.close();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ TLS

    private SSLSocket wrapTls(Socket raw, String host, int port) throws IOException {
        try {
            // 服务端使用自签证书；ADB 配对不校验对端证书（AOSP 同样直接 return 1）
            TrustManager[] trustAll = new TrustManager[]{new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};

            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(null, null);
            X509Certificate cert = identity.getCertificate();
            if (cert == null) {
                throw new IOException("本机证书不可用");
            }
            keyStore.setKeyEntry("adb", identity.getPrivateKey(), new char[0],
                    new java.security.cert.Certificate[]{cert});
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, new char[0]);

            SSLContext ctx = SSLContext.getInstance("TLSv1.3");
            ctx.init(kmf.getKeyManagers(), trustAll, new SecureRandom());
            SSLSocket socket = (SSLSocket) ctx.getSocketFactory()
                    .createSocket(raw, host, port, true);
            socket.setUseClientMode(true);
            socket.setEnabledProtocols(new String[]{"TLSv1.3"});
            socket.setSoTimeout(READ_TIMEOUT_MS);
            return socket;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("建立 TLS 连接失败：" + e.getMessage(), e);
        }
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.S)
    private static byte[] exportKeyingMaterial(SSLSocket socket) {
        try {
            return SSLSockets.exportKeyingMaterial(socket, EXPORT_LABEL, null, EXPORT_LEN);
        } catch (Throwable t) {
            Log.w(TAG, "exportKeyingMaterial failed", t);
            return null;
        }
    }
}
