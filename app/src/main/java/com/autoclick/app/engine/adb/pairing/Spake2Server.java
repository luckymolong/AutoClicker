package com.autoclick.app.engine.adb.pairing;

import java.math.BigInteger;
import java.security.SecureRandom;
import java.security.spec.ECPoint;
import java.util.Arrays;

/**
 * SPAKE2 服务端（Bob）实现。
 *
 * <p>生产代码中手机（adbd）充当服务端；这里提供等价实现用于 JVM 单元测试验证
 * 客户端与服务端能派生出相同的密钥。数学与 {@link Spake2Client} 对称，
 * 区别在于使用 N 点与 w1，并交换身份标签顺序。</p>
 */
public final class Spake2Server {

    private static final byte[] CLIENT_NAME = "adb pair client\u0000".getBytes();
    private static final byte[] SERVER_NAME = "adb pair server\u0000".getBytes();
    private static final byte[] SEED_PREFIX = Spake2Client.hex("5368616b65506f6f6c2d5350414b4532");
    private static final byte[] KDF_INFO = "SPAKE2 Key".getBytes();
    private static final int KEY_SIZE = 32;

    private final byte[] ourMsg;
    private final byte[] password;
    private final SecureRandom random = new SecureRandom();
    private BigInteger y;
    private byte[] sharedKey;
    private byte[] confirmationKey;
    private boolean processed;

    public Spake2Server(byte[] password) {
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("password must not be empty");
        }
        this.password = password.clone();
        this.y = new BigInteger(Spake2Client.N_ORDER.bitLength(), random)
                .mod(Spake2Client.N_ORDER);
        if (y.signum() == 0) y = BigInteger.ONE;
        // pB = y·G + w1·N
        ECPoint g = new ECPoint(Spake2Client.GX, Spake2Client.GY);
        ECPoint n = Spake2Client.decodePoint(Spake2Client.N_POINT);
        BigInteger w1 = Spake2Client.passwordToScalar(password);
        ECPoint pB = Spake2Client.add(Spake2Client.multiply(g, y),
                Spake2Client.multiply(n, w1));
        this.ourMsg = Spake2Client.encodePoint(pB);
    }

    public byte[] getMessage() {
        return ourMsg.clone();
    }

    public byte[] getSharedKey() {
        return sharedKey == null ? null : sharedKey.clone();
    }

    public byte[] getConfirmationKey() {
        return confirmationKey == null ? null : confirmationKey.clone();
    }

    public boolean processMessage(byte[] theirMsg) {
        if (processed) {
            throw new IllegalStateException("processMessage can only be called once");
        }
        processed = true;
        try {
            if (theirMsg == null || theirMsg.length != 65 || theirMsg[0] != 0x04) {
                return false;
            }
            ECPoint pA = Spake2Client.decodePoint(theirMsg);
            BigInteger w0 = Spake2Client.passwordToScalar(password);
            ECPoint m = Spake2Client.decodePoint(Spake2Client.M_POINT);
            // Z = y·(pA − w0·M)
            ECPoint z = Spake2Client.multiply(
                    Spake2Client.add(pA, Spake2Client.negate(Spake2Client.multiply(m, w0))), y);

            byte[] tt = Spake2Client.concat(SEED_PREFIX,
                    le32(CLIENT_NAME.length), CLIENT_NAME,
                    le32(SERVER_NAME.length), SERVER_NAME);
            byte[] ke = Spake2Client.sha256(
                    tt, Spake2Client.encodePoint(z), theirMsg, ourMsg);

            byte[] okm = Spake2Client.hkdf(ke, KDF_INFO, KEY_SIZE * 2);
            confirmationKey = Arrays.copyOfRange(okm, 0, KEY_SIZE);
            sharedKey = Arrays.copyOfRange(okm, KEY_SIZE, KEY_SIZE * 2);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static byte[] le32(int value) {
        return new byte[]{
                (byte) (value & 0xff),
                (byte) ((value >>> 8) & 0xff),
                (byte) ((value >>> 16) & 0xff),
                (byte) ((value >>> 24) & 0xff)
        };
    }
}
