package com.autoclick.app.engine.adb.pairing;

import android.content.Context;
import android.util.Log;

import com.autoclick.app.engine.adb.AdbKeyParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.X509Certificate;

/**
 * 本机 ADB 身份：一把 RSA-2048 密钥 + 由它签发的自签名 X.509 证书。
 *
 * <p>为什么需要它：无线调试配对时，向手机上报的是本机 RSA 公钥（PeerInfo）；
 * 而之后建立 TLS 通道时，客户端要用<b>同一把密钥</b>对应的证书做 TLS 客户端认证。
 * 手机端会把配对时登记的这份公钥当作「已授权密钥」，TLS 证书公钥必须与之匹配。</p>
 *
 * <p>密钥保存在 {@code filesDir/adbkey.pem}（PKCS#8），证书按需从私钥重新生成，
 * 不落盘以免证书过期后失效。</p>
 */
public final class AdbIdentity {

    private static final String TAG = "AutoClickerIdentity";
    public static final String KEY_FILE_NAME = "adbkey.pem";

    private final Context context;
    private PrivateKey privateKey;
    private X509Certificate certificate;
    private String publicKeyString;

    public AdbIdentity(Context context) {
        this.context = context.getApplicationContext();
    }

    private File keyFile() {
        return new File(context.getFilesDir(), KEY_FILE_NAME);
    }

    /** 是否已有本机密钥。 */
    public boolean hasKey() {
        return ensureLoaded();
    }

    private synchronized boolean ensureLoaded() {
        if (privateKey != null) return true;
        File file = keyFile();
        if (!file.isFile() || file.length() == 0) {
            return false;
        }
        try {
            String pem = readFile(file);
            privateKey = AdbKeyParser.parsePem(pem);
            AdbKeyParser.requireAdbCompatibleKey(privateKey);
            certificate = SelfSignedCert.generate(
                    new KeyPair(AdbKeyParser.publicKey(privateKey), privateKey),
                    "CN=adb pair client");
            publicKeyString = AdbKeyParser.adbPublicKeyString(
                    privateKey, AdbKeyParser.DEFAULT_USER_INFO);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "load identity failed", e);
            privateKey = null;
            certificate = null;
            publicKeyString = null;
            return false;
        }
    }

    /**
     * 确保存在本机身份；不存在则生成新的 RSA-2048 密钥并保存。
     *
     * @return 成功返回 true
     */
    public synchronized boolean ensureCreated() {
        if (ensureLoaded()) return true;
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            PrivateKey key = keyPair.getPrivate();
            AdbKeyParser.requireAdbCompatibleKey(key);

            File file = keyFile();
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IllegalStateException("无法创建密钥目录：" + parent);
            }
            String pem = AdbKeyParser.toPemPkcs8(key);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(pem.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            file.setReadable(false, false);
            file.setReadable(true, true);
            file.setWritable(false, false);
            file.setWritable(true, true);

            privateKey = key;
            certificate = SelfSignedCert.generate(keyPair, "CN=adb pair client");
            publicKeyString = AdbKeyParser.adbPublicKeyString(
                    key, AdbKeyParser.DEFAULT_USER_INFO);
            Log.i(TAG, "generated new adb identity");
            return true;
        } catch (Exception e) {
            Log.e(TAG, "generate identity failed", e);
            return false;
        }
    }

    public synchronized PrivateKey getPrivateKey() {
        ensureLoaded();
        return privateKey;
    }

    public synchronized X509Certificate getCertificate() {
        ensureLoaded();
        return certificate;
    }

    /** ADB 公钥字符串（base64 blob + 空格 + user），即 PeerInfo 要上报的内容。 */
    public synchronized String getPublicKeyString() {
        ensureLoaded();
        return publicKeyString;
    }

    /** 删除本机身份（调试用）。 */
    public synchronized void reset() {
        privateKey = null;
        certificate = null;
        publicKeyString = null;
        File file = keyFile();
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static String readFile(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) file.length()];
            int offset = 0;
            while (offset < buf.length) {
                int read = in.read(buf, offset, buf.length - offset);
                if (read < 0) break;
                offset += read;
            }
            return new String(buf, 0, offset, StandardCharsets.UTF_8);
        }
    }
}
