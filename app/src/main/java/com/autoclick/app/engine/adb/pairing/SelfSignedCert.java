package com.autoclick.app.engine.adb.pairing;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.TimeZone;

/**
 * 极简 X.509 v3 自签证书生成器（纯 Java，手工 DER 编码）。
 *
 * <p>用途：ADB 无线配对的 TLS 握手需要客户端出示证书，而 Android 没有公开的
 * X509v3CertificateBuilder（那是 BouncyCastle 的类）。配对场景下证书内容不参与
 * 身份判定（服务端 {@code SetCertVerifyCallback} 直接 {@code return 1} 接受任意证书），
 * 因此这里只生成满足握手要求的最小合法证书。</p>
 */
final class SelfSignedCert {

    private SelfSignedCert() {
    }

    // OID 弧（DER 编码用）
    private static final int[] OID_COMMON_NAME = {2, 5, 4, 3};
    private static final int[] OID_SHA256_WITH_RSA = {1, 2, 840, 113549, 1, 1, 11};
    private static final int[] OID_ECDSA_WITH_SHA256 = {1, 2, 840, 10045, 4, 3, 2};

    /** 生成自签证书：EC → SHA256withECDSA，RSA → SHA256withRSA。 */
    static X509Certificate generate(KeyPair keyPair, String commonName) throws Exception {
        PrivateKey privateKey = keyPair.getPrivate();
        String algorithm = privateKey.getAlgorithm();
        int[] sigOid;
        String sigAlgorithm;
        if ("EC".equalsIgnoreCase(algorithm) || "ECDSA".equalsIgnoreCase(algorithm)) {
            sigOid = OID_ECDSA_WITH_SHA256;
            sigAlgorithm = "SHA256withECDSA";
        } else if ("RSA".equalsIgnoreCase(algorithm)) {
            sigOid = OID_SHA256_WITH_RSA;
            sigAlgorithm = "SHA256withRSA";
        } else {
            throw new IllegalArgumentException("unsupported key algorithm: " + algorithm);
        }

        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        Date notBefore = cal.getTime();
        cal.add(Calendar.YEAR, 10);
        Date notAfter = cal.getTime();

        byte[] name = derSequence(derSet(derSequence(
                derOid(OID_COMMON_NAME), derUtf8String(commonName))));
        byte[] algorithmIdentifier = derSequence(derOid(sigOid), derNull());

        byte[] tbs = derSequence(
                derExplicit(0, derInteger(BigInteger.valueOf(2))),        // [0] version = v3
                derInteger(BigInteger.valueOf(System.currentTimeMillis())), // serialNumber
                algorithmIdentifier,
                name,                                                     // issuer
                derSequence(derUtcTime(notBefore), derUtcTime(notAfter)), // validity
                name,                                                     // subject
                keyPair.getPublic().getEncoded()                          // SPKI
        );

        Signature signature = Signature.getInstance(sigAlgorithm);
        signature.initSign(privateKey);
        signature.update(tbs);
        byte[] sig = signature.sign();

        byte[] certificate = derSequence(tbs, algorithmIdentifier, derBitString(sig));
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        return (X509Certificate) factory.generateCertificate(
                new java.io.ByteArrayInputStream(certificate));
    }

    // ------------------------------------------------------------------ DER 基础编码

    private static byte[] derSequence(byte[]... items) {
        return derTlv(0x30, concat(items));
    }

    private static byte[] derSet(byte[]... items) {
        return derTlv(0x31, concat(items));
    }

    /** 上下文标签 [n]（constructed）。 */
    private static byte[] derExplicit(int tagNumber, byte[] content) {
        return derTlv(0xa0 | tagNumber, content);
    }

    private static byte[] derInteger(BigInteger value) {
        return derTlv(0x02, value.toByteArray());
    }

    private static byte[] derNull() {
        return new byte[]{0x05, 0x00};
    }

    private static byte[] derUtf8String(String value) {
        return derTlv(0x0c, value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static byte[] derBitString(byte[] value) {
        byte[] content = new byte[value.length + 1];
        content[0] = 0x00; // 无未使用比特
        System.arraycopy(value, 0, content, 1, value.length);
        return derTlv(0x03, content);
    }

    private static byte[] derUtcTime(Date date) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyMMddHHmmss'Z'");
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return derTlv(0x17, fmt.format(date).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    /**
     * DER OID 编码：前两个弧合并为 40*a+b，其余每弧用 base-128（最高位为 1 表示后续还有字节）。
     */
    private static byte[] derOid(int[] arcs) {
        if (arcs.length < 2) {
            throw new IllegalArgumentException("OID needs at least 2 arcs");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(arcs[0] * 40 + arcs[1]);
        for (int i = 2; i < arcs.length; i++) {
            writeBase128(out, arcs[i]);
        }
        return derTlv(0x06, out.toByteArray());
    }

    private static void writeBase128(ByteArrayOutputStream out, int value) {
        if (value == 0) {
            out.write(0);
            return;
        }
        int bits = 32 - Integer.numberOfLeadingZeros(value);
        int groups = (bits + 6) / 7;
        for (int i = groups - 1; i >= 0; i--) {
            int chunk = (value >>> (7 * i)) & 0x7f;
            out.write(i == 0 ? chunk : (chunk | 0x80));
        }
    }

    private static byte[] derTlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 8);
        out.write(tag);
        writeLength(out, content.length);
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static void writeLength(ByteArrayOutputStream out, int length) {
        if (length < 0x80) {
            out.write(length);
            return;
        }
        int bytes = 0;
        int temp = length;
        while (temp > 0) {
            bytes++;
            temp >>>= 8;
        }
        out.write(0x80 | bytes);
        for (int i = bytes - 1; i >= 0; i--) {
            out.write((length >>> (8 * i)) & 0xff);
        }
    }

    private static byte[] concat(byte[]... items) {
        int total = 0;
        for (byte[] item : items) total += item.length;
        byte[] out = new byte[total];
        int offset = 0;
        for (byte[] item : items) {
            System.arraycopy(item, 0, out, offset, item.length);
            offset += item.length;
        }
        return out;
    }
}
