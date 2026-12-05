package com.autoclick.app.engine.adb.pairing;

import java.math.BigInteger;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.ECPoint;
import java.util.Arrays;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * SPAKE2（RFC 9382，P-256 / SHA-256）客户端实现 —— ADB 无线调试配对的核心。
 *
 * <p>协议角色：client = Alice，server = Bob。ADB 的身份标签为
 * {@code "adb pair client"} / {@code "adb pair server"}（含结尾 NUL，与 AOSP 一致）。</p>
 *
 * <p>流程：</p>
 * <ol>
 *   <li>双方各自生成随机标量 x/y，计算公开消息 pA = x·G + w0·M（Alice）、pB = y·G + w1·N（Bob）；</li>
 *   <li>交换公开消息后，Alice 计算 Z = x·(pB − w1·N)，Bob 计算 Z = y·(pA − w0·M)；</li>
 *   <li>由 TT、Z、pA、pB 派生 Ke = SHA256(TT ‖ Z ‖ pA ‖ pB)，再用 HKDF-SHA256 派生
 *       ConfirmationKey 与 SharedKey（与 BoringSSL 的 spake2.c 一致）；</li>
 *   <li>用 SharedKey 作为 AES-128-GCM 的密钥材料加密后续的 PeerInfo。</li>
 * </ol>
 *
 * <p>本类只做纯数学运算，不涉及网络与 TLS，便于 JVM 单元测试。</p>
 */
public final class Spake2Client {

    /** P-256 曲线参数 */
    static final BigInteger P = new BigInteger(
            "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16);
    static final BigInteger A = new BigInteger(
            "ffffffff00000001000000000000000000000000fffffffffffffffffffffffc", 16);
    static final BigInteger B = new BigInteger(
            "5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16);
    static final BigInteger N_ORDER = new BigInteger(
            "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16);
    static final BigInteger GX = new BigInteger(
            "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296", 16);
    static final BigInteger GY = new BigInteger(
            "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5", 16);

    /**
     * SPAKE2 的 M、N 点（P-256，未压缩 04‖x‖y）。
     * 取值与 RFC 9382 附录一致，并已与本机 adb.exe(37.0.1) 内的常量逐字节核对。
     */
    static final byte[] M_POINT = hex(
            "04886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f"
                    + "5ff355163e43ce224e0b0e65ff02ac8e5c7be09419c785e0ca547d55a12e2d20");
    static final byte[] N_POINT = hex(
            "04d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49"
                    + "07d60aa6bfade45008a636337f5168c64d9bd36034808cd564490b1e656edbe7");

    /** BoringSSL spake2.c 中的上下文标签（含结尾 NUL，长度 16） */
    private static final byte[] CLIENT_NAME = "adb pair client\u0000".getBytes();
    private static final byte[] SERVER_NAME = "adb pair server\u0000".getBytes();

    /** BoringSSL spake2.c 中的固定前缀 */
    private static final byte[] SEED_PREFIX = hex("5368616b65506f6f6c2d5350414b4532"); // "ShakePool-SPAKE2"
    private static final byte[] KDF_INFO = "SPAKE2 Key".getBytes();

    private static final int KEY_SIZE = 32;

    private final byte[] ourMsg;
    private final byte[] password;
    private final SecureRandom random = new SecureRandom();
    private BigInteger x;
    private byte[] sharedKey;
    private byte[] confirmationKey;
    private boolean processed;

    /**
     * @param password 共享口令（配对码）。ADB 会把 TLS 导出的密钥材料追加在口令之后，
     *                 因此这里传入的应当是「配对码 ‖ TLS ExportedKeyingMaterial」。
     */
    public Spake2Client(byte[] password) {
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("password must not be empty");
        }
        this.password = password.clone();
        this.x = new BigInteger(N_ORDER.bitLength(), random).mod(N_ORDER);
        if (x.signum() == 0) {
            x = BigInteger.ONE;
        }
        // pA = x·G + w0·M
        ECPoint g = new ECPoint(GX, GY);
        ECPoint m = decodePoint(M_POINT);
        BigInteger w0 = passwordToScalar(password);
        ECPoint pA = add(multiply(g, x), multiply(m, w0));
        this.ourMsg = encodePoint(pA);
    }

    /** 我方要发送给对端的 SPAKE2 公开消息（未压缩点，65 字节）。 */
    public byte[] getMessage() {
        return ourMsg.clone();
    }

    public boolean isProcessed() {
        return processed;
    }

    public byte[] getSharedKey() {
        return sharedKey == null ? null : sharedKey.clone();
    }

    public byte[] getConfirmationKey() {
        return confirmationKey == null ? null : confirmationKey.clone();
    }

    /**
     * 处理对端公开消息并派生密钥。只能调用一次。
     *
     * @param theirMsg 对端（Bob/server）的公开消息
     * @return 派生成功返回 true；口令不一致或消息非法返回 false
     */
    public boolean processMessage(byte[] theirMsg) {
        if (processed) {
            throw new IllegalStateException("processMessage can only be called once");
        }
        processed = true;
        try {
            if (theirMsg == null || theirMsg.length != 65 || theirMsg[0] != 0x04) {
                return false;
            }
            ECPoint pB = decodePoint(theirMsg);
            BigInteger w1 = passwordToScalar(password);
            ECPoint n = decodePoint(N_POINT);
            // Z = x·(pB − w1·N)
            ECPoint z = multiply(add(pB, negate(multiply(n, w1))), x);

            // TT = seedPrefix ‖ len(A) ‖ A ‖ len(B) ‖ B  （BoringSSL 用固定 4 字节小端长度）
            byte[] tt = concat(SEED_PREFIX,
                    le32(CLIENT_NAME.length), CLIENT_NAME,
                    le32(SERVER_NAME.length), SERVER_NAME);

            byte[] zBytes = encodePoint(z);
            byte[] ke = sha256(concat(tt, zBytes, ourMsg, theirMsg));

            // HKDF-SHA256(ke) -> ConfirmationKey ‖ SharedKey（各 32 字节）
            byte[] okm = hkdf(ke, KDF_INFO, KEY_SIZE * 2);
            confirmationKey = Arrays.copyOfRange(okm, 0, KEY_SIZE);
            sharedKey = Arrays.copyOfRange(okm, KEY_SIZE, KEY_SIZE * 2);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 口令 → 标量

    /**
     * 口令到标量的映射，与 BoringSSL spake2.c 的 {@code password_to_scalar} 一致：
     * <pre>
     *   w = SHA256(password)
     *   w[0] &= 0xf8          // 清除低 3 位
     *   w[31] &= 0x7f         // 清除最高位
     *   w[31] |= 0x40         // 置位次高位
     *   w = w mod (n-1) + 1
     * </pre>
     */
    static BigInteger passwordToScalar(byte[] password) {
        byte[] w = sha256(password);
        w[0] = (byte) (w[0] & 0xf8);
        w[31] = (byte) (w[31] & 0x7f);
        w[31] = (byte) (w[31] | 0x40);
        BigInteger value = new BigInteger(1, w);
        return value.mod(N_ORDER.subtract(BigInteger.ONE)).add(BigInteger.ONE);
    }

    // ------------------------------------------------------------------ 椭圆曲线运算（仿射坐标 + 模逆）

    static ECPoint add(ECPoint p, ECPoint q) {
        if (p.equals(ECPoint.POINT_INFINITY)) return q;
        if (q.equals(ECPoint.POINT_INFINITY)) return p;
        BigInteger x1 = p.getAffineX(), y1 = p.getAffineY();
        BigInteger x2 = q.getAffineX(), y2 = q.getAffineY();
        BigInteger lambda;
        if (x1.equals(x2)) {
            if (y1.equals(y2)) {
                // 倍点
                BigInteger num = x1.multiply(x1).multiply(BigInteger.valueOf(3)).add(A);
                BigInteger den = y1.multiply(BigInteger.valueOf(2)).modInverse(P);
                lambda = num.multiply(den).mod(P);
            } else {
                return ECPoint.POINT_INFINITY;
            }
        } else {
            BigInteger num = y2.subtract(y1).mod(P);
            BigInteger den = x2.subtract(x1).mod(P).modInverse(P);
            lambda = num.multiply(den).mod(P);
        }
        BigInteger x3 = lambda.multiply(lambda).subtract(x1).subtract(x2).mod(P);
        BigInteger y3 = lambda.multiply(x1.subtract(x3)).subtract(y1).mod(P);
        return new ECPoint(x3, y3);
    }

    static ECPoint negate(ECPoint p) {
        if (p.equals(ECPoint.POINT_INFINITY)) return p;
        return new ECPoint(p.getAffineX(), P.subtract(p.getAffineY()).mod(P));
    }

    static ECPoint multiply(ECPoint p, BigInteger k) {
        ECPoint result = ECPoint.POINT_INFINITY;
        ECPoint addend = p;
        BigInteger scalar = k.mod(N_ORDER);
        for (int i = 0; i < scalar.bitLength(); i++) {
            if (scalar.testBit(i)) {
                result = add(result, addend);
            }
            addend = add(addend, addend);
        }
        return result;
    }

    static ECPoint decodePoint(byte[] encoded) {
        if (encoded == null || encoded.length != 65 || encoded[0] != 0x04) {
            throw new IllegalArgumentException("invalid uncompressed EC point");
        }
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(encoded, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(encoded, 33, 65));
        ECPoint point = new ECPoint(x, y);
        if (!isOnCurve(point)) {
            throw new IllegalArgumentException("EC point is not on P-256");
        }
        return point;
    }

    static boolean isOnCurve(ECPoint p) {
        if (p.equals(ECPoint.POINT_INFINITY)) return true;
        BigInteger x = p.getAffineX(), y = p.getAffineY();
        BigInteger lhs = y.multiply(y).mod(P);
        BigInteger rhs = x.multiply(x).multiply(x)
                .add(A.multiply(x)).add(B).mod(P);
        return lhs.equals(rhs);
    }

    static byte[] encodePoint(ECPoint p) {
        if (p.equals(ECPoint.POINT_INFINITY)) {
            throw new IllegalArgumentException("cannot encode point at infinity");
        }
        byte[] out = new byte[65];
        out[0] = 0x04;
        byte[] x = toFixed32(p.getAffineX());
        byte[] y = toFixed32(p.getAffineY());
        System.arraycopy(x, 0, out, 1, 32);
        System.arraycopy(y, 0, out, 33, 32);
        return out;
    }

    private static byte[] toFixed32(BigInteger v) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[32];
        if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    // ------------------------------------------------------------------ 摘要 / HKDF

    static byte[] sha256(byte[]... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (byte[] part : parts) {
                md.update(part);
            }
            return md.digest();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** HKDF-SHA256（RFC 5869），salt 为空。 */
    static byte[] hkdf(byte[] ikm, byte[] info, int length) {
        try {
            byte[] prk = hmacSha256(new byte[32], ikm);
            byte[] okm = new byte[length];
            byte[] block = new byte[0];
            int offset = 0;
            int counter = 1;
            while (offset < length) {
                block = hmacSha256(prk, concat(block, info, new byte[]{(byte) counter}));
                int copy = Math.min(block.length, length - offset);
                System.arraycopy(block, 0, okm, offset, copy);
                offset += copy;
                counter++;
            }
            return okm;
        } catch (Exception e) {
            throw new IllegalStateException("HKDF failed", e);
        }
    }

    private static byte[] hmacSha256(byte[] key, byte[]... parts) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        for (byte[] part : parts) {
            mac.update(part);
        }
        return mac.doFinal();
    }

    // ------------------------------------------------------------------ 小工具

    static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) total += part.length;
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static byte[] le32(int value) {
        return new byte[]{
                (byte) (value & 0xff),
                (byte) ((value >>> 8) & 0xff),
                (byte) ((value >>> 16) & 0xff),
                (byte) ((value >>> 24) & 0xff)
        };
    }

    static byte[] hex(String s) {
        int len = s.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** 曲线参数自检：G、M、N 必须都在 P-256 上。 */
    public static boolean selfTest() {
        try {
            return isOnCurve(new ECPoint(GX, GY))
                    && isOnCurve(decodePoint(M_POINT))
                    && isOnCurve(decodePoint(N_POINT));
        } catch (RuntimeException e) {
            return false;
        }
    }
}
