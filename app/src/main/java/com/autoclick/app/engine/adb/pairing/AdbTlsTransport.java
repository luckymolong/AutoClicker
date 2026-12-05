package com.autoclick.app.engine.adb.pairing;

import android.net.ssl.SSLSockets;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 把已建立的 TCP socket 升级为 TLS 通道（ADB 无线调试的 STLS 流程）。
 *
 * <p>ADB 的 STLS 握手：客户端发 CNXN 后，adbd 回 {@code A_STLS}；
 * 客户端回 {@code A_STLS} 表示同意，随后在同一 socket 上做 TLS 1.3 握手，
 * 之后的 ADB 报文全部走 TLS。本类只负责「升级」这一段。</p>
 *
 * <p>TLS 客户端证书使用与配对时上报的同一把 RSA 密钥（{@link AdbIdentity}），
 * 手机据此识别「这是已配对的那台设备」。对端证书不校验（自签）。</p>
 */
public final class AdbTlsTransport {

    private static final String TAG = "AutoClickerAdbTls";

    private final AdbIdentity identity;
    private SSLSocket socket;

    public AdbTlsTransport(AdbIdentity identity) {
        this.identity = identity;
    }

    /** 在给定 TCP socket 上完成 TLS 1.3 握手，返回加密后的流。 */
    public void upgrade(Socket raw, String host, int port, int handshakeTimeoutMs)
            throws IOException {
        try {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(null, null);
            X509Certificate cert = identity.getCertificate();
            if (cert == null) {
                throw new IOException("本机证书不可用，无法建立 ADB TLS 通道");
            }
            keyStore.setKeyEntry("adb", identity.getPrivateKey(), new char[0],
                    new java.security.cert.Certificate[]{cert});
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(
                    KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, new char[0]);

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

            SSLContext ctx = SSLContext.getInstance("TLSv1.3");
            ctx.init(kmf.getKeyManagers(), trustAll, new SecureRandom());
            SSLSocket ssl = (SSLSocket) ctx.getSocketFactory()
                    .createSocket(raw, host, port, true);
            ssl.setUseClientMode(true);
            ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
            ssl.setSoTimeout(Math.max(1000, handshakeTimeoutMs));
            ssl.startHandshake();
            ssl.setSoTimeout(0);
            socket = ssl;
            Log.i(TAG, "adb tls channel established");
        } catch (IOException e) {
            closeQuietly();
            throw e;
        } catch (Exception e) {
            closeQuietly();
            throw new IOException("建立 ADB TLS 通道失败：" + e.getMessage(), e);
        }
    }

    public boolean isActive() {
        SSLSocket ssl = socket;
        return ssl != null && !ssl.isClosed();
    }

    public InputStream getInputStream() throws IOException {
        SSLSocket ssl = socket;
        if (ssl == null) throw new IOException("TLS 通道未建立");
        return ssl.getInputStream();
    }

    public OutputStream getOutputStream() throws IOException {
        SSLSocket ssl = socket;
        if (ssl == null) throw new IOException("TLS 通道未建立");
        return ssl.getOutputStream();
    }

    public void closeQuietly() {
        SSLSocket ssl = socket;
        socket = null;
        if (ssl != null) {
            try {
                ssl.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** 供诊断：本次 TLS 会话的协议版本。 */
    public String getProtocol() {
        SSLSocket ssl = socket;
        return ssl == null ? "" : ssl.getSession().getProtocol();
    }
}
