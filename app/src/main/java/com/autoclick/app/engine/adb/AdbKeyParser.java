package com.autoclick.app.engine.adb;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;

/**
 * adbkey（RSA 私钥）的解析与编码工具，纯 JDK 实现（不使用 android.util.Base64），便于 JVM 单元测试。
 *
 * <p>支持两种 PEM：</p>
 * <ul>
 *   <li>{@code -----BEGIN PRIVATE KEY-----}（PKCS#8，adb 默认格式）</li>
 *   <li>{@code -----BEGIN RSA PRIVATE KEY-----}（PKCS#1，解析时手工包一层 PKCS#8 DER 头）</li>
 * </ul>
 *
 * <p>另外实现 adb 的 Android 公钥编码（与 {@code adbkey.pub} 的 base64 内容逐字节一致，
 * 供 AUTH(RSAPUBLICKEY) 使用），格式为：</p>
 * <pre>
 *   uint32 LE  len        // 模长的 32 位字数（2048 位 RSA 为 64）
 *   uint32 LE  n0inv      // -1 / n[0] mod 2^32（Montgomery 参数）
 *   uint8[]    n          // 模数，按 32 位小端字序列化
 *   uint8[]    rr         // R^2 mod n（R = 2^(32*len)），同样小端字序列化
 *   uint32 LE  exponent   // 公钥指数，通常 65537
 * </pre>
 */
public final class AdbKeyParser {

    /** adb 公钥里携带的 user@host 信息（仅用于设备端展示授权提示）。 */
    public static final String DEFAULT_USER_INFO = "autoclick@android";

    private static final String PKCS8_HEADER = "-----BEGIN PRIVATE KEY-----";
    private static final String PKCS8_FOOTER = "-----END PRIVATE KEY-----";
    private static final String PKCS1_HEADER = "-----BEGIN RSA PRIVATE KEY-----";
    private static final String PKCS1_FOOTER = "-----END RSA PRIVATE KEY-----";
    private static final String ENCRYPTED_HEADER = "-----BEGIN ENCRYPTED PRIVATE KEY-----";

    /** RSA AlgorithmIdentifier（含 NULL 参数）的 DER 字节。 */
    private static final byte[] RSA_ALGORITHM_IDENTIFIER = new byte[]{
            0x30, 0x0D, 0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86,
            (byte) 0xF7, 0x0D, 0x01, 0x01, 0x01, 0x05, 0x00
    };

    private AdbKeyParser() {
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 解析 adbkey PEM 文本为 RSA 私钥。
     *
     * @param pemText PEM 文本（支持 CRLF、首尾空白）
     * @return RSA 私钥（RSAPrivateCrtKey）
     * @throws GeneralSecurityException PEM 格式/内容非法
     */
    public static PrivateKey parsePem(String pemText) throws GeneralSecurityException {
        if (pemText == null || pemText.trim().isEmpty()) {
            throw new InvalidKeySpecException("adbkey 内容为空");
        }
        String text = pemText.trim();
        if (text.contains(ENCRYPTED_HEADER) || text.contains("Proc-Type: 4,ENCRYPTED")) {
            throw new InvalidKeySpecException("不支持加密的 adbkey，请导出未加密的 PEM 私钥");
        }
        byte[] encoded;
        if (text.contains(PKCS8_HEADER) && text.contains(PKCS8_FOOTER)) {
            encoded = decodeBase64(stripPemBlock(text, PKCS8_HEADER, PKCS8_FOOTER));
        } else if (text.contains(PKCS1_HEADER) && text.contains(PKCS1_FOOTER)) {
            byte[] pkcs1 = decodeBase64(stripPemBlock(text, PKCS1_HEADER, PKCS1_FOOTER));
            encoded = wrapPkcs1AsPkcs8(pkcs1);
        } else {
            throw new InvalidKeySpecException(
                    "无法识别的 adbkey 格式（需要 PKCS#8 \"BEGIN PRIVATE KEY\" 或 PKCS#1 \"BEGIN RSA PRIVATE KEY\"）");
        }
        KeyFactory factory = KeyFactory.getInstance("RSA");
        PrivateKey key = factory.generatePrivate(new PKCS8EncodedKeySpec(encoded));
        if (!(key instanceof RSAPrivateCrtKey)) {
            throw new InvalidKeySpecException("adbkey 不是 RSA 私钥");
        }
        return key;
    }

    /**
     * 校验私钥可用于 adb 认证：必须是 RSAPrivateCrtKey 且模长为 2048 位
     * （Android adbd 的 android_pubkey 只支持最长 2048 位）。
     */
    public static void requireAdbCompatibleKey(PrivateKey key) throws InvalidKeySpecException {
        RSAPrivateCrtKey crt = asCrtKey(key);
        int bits = crt.getModulus().bitLength();
        if (bits != 2048) {
            throw new InvalidKeySpecException("adbkey 必须为 2048 位 RSA 私钥（当前 " + bits + " 位）");
        }
    }

    /** 由 RSA 私钥推导公钥。 */
    public static PublicKey publicKey(PrivateKey key) throws GeneralSecurityException {
        RSAPrivateCrtKey crt = asCrtKey(key);
        return KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
    }

    // ------------------------------------------------------------------ 编码

    /** 输出 PKCS#8 PEM（"BEGIN PRIVATE KEY"）。 */
    public static String toPemPkcs8(PrivateKey key) {
        byte[] der = key.getEncoded();
        if (der == null || der.length == 0) {
            der = wrapPkcs1AsPkcs8(toPkcs1Der(key));
        }
        return toPem("PRIVATE KEY", der);
    }

    /** 输出 PKCS#1 PEM（"BEGIN RSA PRIVATE KEY"）。 */
    public static String toPemPkcs1(PrivateKey key) {
        return toPem("RSA PRIVATE KEY", toPkcs1Der(key));
    }

    /** RSAPrivateKey 的 PKCS#1 DER（供测试与 PKCS#8 包装使用）。 */
    public static byte[] toPkcs1Der(PrivateKey key) {
        RSAPrivateCrtKey crt = asCrtKey(key);
        ByteArrayOutputStream body = new ByteArrayOutputStream(1024);
        writeBytes(body, derInteger(BigInteger.ZERO));
        writeBytes(body, derInteger(crt.getModulus()));
        writeBytes(body, derInteger(crt.getPublicExponent()));
        writeBytes(body, derInteger(crt.getPrivateExponent()));
        writeBytes(body, derInteger(crt.getPrimeP()));
        writeBytes(body, derInteger(crt.getPrimeQ()));
        writeBytes(body, derInteger(crt.getPrimeExponentP()));
        writeBytes(body, derInteger(crt.getPrimeExponentQ()));
        writeBytes(body, derInteger(crt.getCrtCoefficient()));
        return derEncode(0x30, body.toByteArray());
    }

    // ------------------------------------------------------------------ 指纹 / 公钥

    /**
     * 公钥指纹：模数（无符号大端字节）的 SHA-256 前 8 字节，形如 {@code SHA256:ab12cd34ef567890}。
     */
    public static String fingerprint(PrivateKey key) throws GeneralSecurityException {
        RSAPrivateCrtKey crt = asCrtKey(key);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(unsignedBytes(crt.getModulus()));
        StringBuilder sb = new StringBuilder("SHA256:");
        for (int i = 0; i < 8; i++) {
            sb.append(Character.forDigit((hash[i] >> 4) & 0x0F, 16));
            sb.append(Character.forDigit(hash[i] & 0x0F, 16));
        }
        return sb.toString();
    }

    /** adb 格式公钥字符串：base64(Android 公钥结构) + 空格 + user@host（不含结尾 NUL）。 */
    public static String adbPublicKeyString(PrivateKey key, String userInfo) {
        String b64 = Base64.getEncoder().encodeToString(androidPublicKeyBlob(key));
        String user = userInfo == null || userInfo.trim().isEmpty() ? DEFAULT_USER_INFO : userInfo.trim();
        return b64 + " " + user;
    }

    /** AUTH(RSAPUBLICKEY) 的完整数据体：adb 公钥字符串 + 结尾 NUL。 */
    public static byte[] adbPublicKeyPayload(PrivateKey key, String userInfo) {
        byte[] text = adbPublicKeyString(key, userInfo).getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[text.length + 1];
        System.arraycopy(text, 0, out, 0, text.length);
        out[text.length] = 0;
        return out;
    }

    /** 编码 Android 格式的 RSA 公钥结构（与 adbkey.pub 的 base64 部分一致）。 */
    public static byte[] androidPublicKeyBlob(PrivateKey key) {
        RSAPrivateCrtKey crt = asCrtKey(key);
        BigInteger modulus = crt.getModulus();
        BigInteger exponent = crt.getPublicExponent();
        int wordCount = (modulus.bitLength() + 31) / 32;
        if (wordCount <= 0 || wordCount > 64) {
            throw new IllegalArgumentException("不支持的 RSA 模长：" + modulus.bitLength() + " 位");
        }
        long wordBits = 32L * wordCount;
        BigInteger n0 = modulus.mod(BigInteger.ONE.shiftLeft(32));
        BigInteger n0Inv = n0.modInverse(BigInteger.ONE.shiftLeft(32));
        BigInteger minusOneInv = BigInteger.ONE.shiftLeft(32).subtract(n0Inv)
                .mod(BigInteger.ONE.shiftLeft(32));
        BigInteger r = BigInteger.ONE.shiftLeft((int) wordBits);
        BigInteger rr = r.multiply(r).mod(modulus);

        int byteCount = wordCount * 4;
        byte[] blob = new byte[8 + byteCount * 2 + 4];
        AdbPacket.writeIntLE(blob, 0, wordCount);
        AdbPacket.writeIntLE(blob, 4, minusOneInv.intValue());
        byte[] nLe = toLittleEndianFixed(modulus, byteCount);
        byte[] rrLe = toLittleEndianFixed(rr, byteCount);
        System.arraycopy(nLe, 0, blob, 8, byteCount);
        System.arraycopy(rrLe, 0, blob, 8 + byteCount, byteCount);
        AdbPacket.writeIntLE(blob, 8 + byteCount * 2, exponent.intValue());
        return blob;
    }

    // ------------------------------------------------------------------ 内部工具

    private static RSAPrivateCrtKey asCrtKey(PrivateKey key) {
        if (key == null || !(key instanceof RSAPrivateCrtKey)) {
            throw new IllegalArgumentException("不是 RSA 私钥");
        }
        return (RSAPrivateCrtKey) key;
    }

    private static String stripPemBlock(String text, String begin, String end) throws InvalidKeySpecException {
        int start = text.indexOf(begin);
        if (start < 0) {
            throw new InvalidKeySpecException("PEM 缺少起始标记：" + begin);
        }
        int bodyStart = start + begin.length();
        int stop = text.indexOf(end, bodyStart);
        if (stop < 0) {
            throw new InvalidKeySpecException("PEM 缺少结束标记：" + end);
        }
        return text.substring(bodyStart, stop).replaceAll("\\s+", "");
    }

    private static byte[] decodeBase64(String base64) throws InvalidKeySpecException {
        try {
            return Base64.getDecoder().decode(base64.getBytes(StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException e) {
            throw new InvalidKeySpecException("adbkey base64 解码失败：" + e.getMessage());
        }
    }

    private static byte[] wrapPkcs1AsPkcs8(byte[] pkcs1) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream(pkcs1.length + 32);
        writeBytes(inner, new byte[]{0x02, 0x01, 0x00});
        writeBytes(inner, RSA_ALGORITHM_IDENTIFIER);
        writeBytes(inner, derEncode(0x04, pkcs1));
        return derEncode(0x30, inner.toByteArray());
    }

    private static String toPem(String type, byte[] der) {
        String base64 = Base64.getEncoder().encodeToString(der);
        StringBuilder sb = new StringBuilder(base64.length() + base64.length() / 64 + 64);
        sb.append("-----BEGIN ").append(type).append("-----\n");
        for (int i = 0; i < base64.length(); i += 64) {
            sb.append(base64, i, Math.min(base64.length(), i + 64)).append('\n');
        }
        sb.append("-----END ").append(type).append("-----\n");
        return sb.toString();
    }

    private static byte[] derInteger(BigInteger value) {
        return derEncode(0x02, value.toByteArray());
    }

    private static byte[] derEncode(int tag, byte[] content) {
        byte[] length = derLength(content.length);
        byte[] out = new byte[1 + length.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(length, 0, out, 1, length.length);
        System.arraycopy(content, 0, out, 1 + length.length, content.length);
        return out;
    }

    private static byte[] derLength(int length) {
        if (length < 0x80) {
            return new byte[]{(byte) length};
        }
        int size = 1;
        int value = length;
        while (value > 0xFF) {
            value >>>= 8;
            size++;
        }
        byte[] out = new byte[1 + size];
        out[0] = (byte) (0x80 | size);
        for (int i = 0; i < size; i++) {
            out[size - i] = (byte) ((length >>> (8 * i)) & 0xFF);
        }
        return out;
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] data) {
        out.write(data, 0, data.length);
    }

    /** 无符号大端字节（去掉 BigInteger.toByteArray 的前导符号 0）。 */
    private static byte[] unsignedBytes(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] out = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, out, 0, out.length);
            return out;
        }
        return bytes;
    }

    /** 定长小端字节（值超出长度时高位截断；不足补 0）。 */
    private static byte[] toLittleEndianFixed(BigInteger value, int length) {
        byte[] bigEndian = value.toByteArray();
        byte[] out = new byte[length];
        int copy = Math.min(bigEndian.length, length);
        for (int i = 0; i < copy; i++) {
            out[i] = bigEndian[bigEndian.length - 1 - i];
        }
        return out;
    }
}
