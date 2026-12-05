package com.autoclick.app.engine.adb.pairing;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ADB 配对用的 AES-128-GCM 封装（与 AOSP {@code Aes128Gcm} 完全一致）。
 *
 * <ul>
 *   <li>密钥：HKDF-SHA256(keyMaterial, info="adb pairing_auth aes-128-gcm key") 取前 16 字节；</li>
 *   <li>Nonce：12 字节，前 8 字节为小端序的 64 位递增序号，后 4 字节为 0；</li>
 *   <li>加密与解密各自维护独立序号；AAD 为空；Tag 长度 16 字节。</li>
 * </ul>
 */
public final class PairingAesGcm {

    private static final String HKDF_INFO = "adb pairing_auth aes-128-gcm key";
    private static final int KEY_LEN = 16;
    private static final int NONCE_LEN = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec keySpec;
    private long encSequence;
    private long decSequence;

    public PairingAesGcm(byte[] keyMaterial) {
        if (keyMaterial == null || keyMaterial.length == 0) {
            throw new IllegalArgumentException("key material must not be empty");
        }
        byte[] derived = Spake2Client.hkdf(keyMaterial, HKDF_INFO.getBytes(), KEY_LEN);
        this.keySpec = new SecretKeySpec(derived, "AES");
    }

    public byte[] encrypt(byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, nonceSpec(encSequence));
        encSequence++;
        return cipher.doFinal(plain);
    }

    public byte[] decrypt(byte[] cipherText) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keySpec, nonceSpec(decSequence));
        decSequence++;
        return cipher.doFinal(cipherText);
    }

    private static AlgorithmParameterSpec nonceSpec(long sequence) {
        byte[] nonce = new byte[NONCE_LEN];
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(sequence);
        return new GCMParameterSpec(TAG_BITS, nonce);
    }

    /** 加密后的长度（明文长度 + 16 字节 Tag）。 */
    public static int encryptedSize(int plainLen) {
        return plainLen + TAG_BITS / 8;
    }

    static byte[] copyOf(byte[] src, int from, int to) {
        return Arrays.copyOfRange(src, from, to);
    }
}
