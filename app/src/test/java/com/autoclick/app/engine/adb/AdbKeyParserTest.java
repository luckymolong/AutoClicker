package com.autoclick.app.engine.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.util.Base64;

/**
 * {@link AdbKeyParser} 的纯 JVM 单元测试：
 * 生成 RSA 密钥对 -> 两种 PEM 格式 -> 解析回私钥 -> 用公钥验签，
 * 以及 adb 公钥结构 / 指纹 / 非法输入。
 */
public class AdbKeyParserTest {

    private static KeyPair newRsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static byte[] token() {
        byte[] token = new byte[20];
        for (int i = 0; i < token.length; i++) {
            token[i] = (byte) (i * 7 + 3);
        }
        return token;
    }

    private static byte[] sign(PrivateKey key, byte[] data) throws Exception {
        Signature signature = Signature.getInstance("SHA1withRSA");
        signature.initSign(key);
        signature.update(data);
        return signature.sign();
    }

    private static boolean verify(PublicKey key, byte[] data, byte[] signatureBytes) throws Exception {
        Signature signature = Signature.getInstance("SHA1withRSA");
        signature.initVerify(key);
        signature.update(data);
        return signature.verify(signatureBytes);
    }

    private static BigInteger modulusOf(PrivateKey key) {
        return ((RSAPrivateCrtKey) key).getModulus();
    }

    // ------------------------------------------------------------------ PEM 解析

    @Test
    public void testPkcs8RoundTrip() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        String pem = AdbKeyParser.toPemPkcs8(keyPair.getPrivate());
        assertTrue(pem.contains("-----BEGIN PRIVATE KEY-----"));
        assertTrue(pem.contains("-----END PRIVATE KEY-----"));

        PrivateKey parsed = AdbKeyParser.parsePem(pem);
        assertEquals(modulusOf(keyPair.getPrivate()), modulusOf(parsed));

        byte[] token = token();
        byte[] signature = sign(parsed, token);
        assertEquals(256, signature.length); // RSA-2048 签名长度
        assertTrue("解析出的私钥签名应能被原公钥验证", verify(keyPair.getPublic(), token, signature));
    }

    @Test
    public void testPkcs1RoundTrip() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        String pem = AdbKeyParser.toPemPkcs1(keyPair.getPrivate());
        assertTrue(pem.contains("-----BEGIN RSA PRIVATE KEY-----"));
        assertTrue(pem.contains("-----END RSA PRIVATE KEY-----"));

        PrivateKey parsed = AdbKeyParser.parsePem(pem);
        assertEquals(modulusOf(keyPair.getPrivate()), modulusOf(parsed));
        byte[] token = token();
        assertTrue(verify(keyPair.getPublic(), token, sign(parsed, token)));
    }

    @Test
    public void testParseToleratesCrlfAndOuterWhitespace() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        String pem = AdbKeyParser.toPemPkcs1(keyPair.getPrivate());
        String messy = "\r\n  " + pem.replace("\n", "\r\n") + "  \r\n";
        PrivateKey parsed = AdbKeyParser.parsePem(messy);
        assertEquals(modulusOf(keyPair.getPrivate()), modulusOf(parsed));
    }

    @Test
    public void testRejectsInvalidInput() {
        assertInvalid(null);
        assertInvalid("");
        assertInvalid("hello world");
        assertInvalid("-----BEGIN PRIVATE KEY-----\nnotbase64!!\n-----END PRIVATE KEY-----");
        assertInvalid("-----BEGIN ENCRYPTED PRIVATE KEY-----\nAAAA\n-----END ENCRYPTED PRIVATE KEY-----");
    }

    @Test
    public void testRejectsNonRsaKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        KeyPair ecKeyPair = generator.generateKeyPair();
        String base64 = Base64.getEncoder().encodeToString(ecKeyPair.getPrivate().getEncoded());
        String pem = "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n";
        assertInvalid(pem);
    }

    private static void assertInvalid(String pem) {
        try {
            AdbKeyParser.parsePem(pem);
            fail("非法 adbkey 应抛 GeneralSecurityException");
        } catch (GeneralSecurityException expected) {
            // ok
        }
    }

    // ------------------------------------------------------------------ 位数校验 / 指纹

    @Test
    public void testRequireAdbCompatibleKey() throws Exception {
        KeyPair ok = newRsaKeyPair();
        AdbKeyParser.requireAdbCompatibleKey(ok.getPrivate()); // 2048 位不抛异常

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        KeyPair tooSmall = generator.generateKeyPair();
        try {
            AdbKeyParser.requireAdbCompatibleKey(tooSmall.getPrivate());
            fail("1024 位 RSA 应被拒绝");
        } catch (GeneralSecurityException expected) {
            assertTrue(expected.getMessage().contains("2048"));
        }
    }

    @Test
    public void testFingerprintFormatAndStability() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        String fingerprint = AdbKeyParser.fingerprint(keyPair.getPrivate());
        assertTrue("指纹格式错误: " + fingerprint, fingerprint.matches("SHA256:[0-9a-f]{16}"));
        // 两种 PEM 解析出的私钥指纹一致
        String fingerprint2 = AdbKeyParser.fingerprint(
                AdbKeyParser.parsePem(AdbKeyParser.toPemPkcs1(keyPair.getPrivate())));
        assertEquals(fingerprint, fingerprint2);
        // 不同密钥指纹不同
        assertNotEquals(fingerprint, AdbKeyParser.fingerprint(newRsaKeyPair().getPrivate()));
    }

    @Test
    public void testPublicKeyDerivationMatchesKeyPair() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        PublicKey derived = AdbKeyParser.publicKey(keyPair.getPrivate());
        byte[] token = token();
        assertTrue(verify(derived, token, sign(keyPair.getPrivate(), token)));
    }

    // ------------------------------------------------------------------ adb 公钥结构

    @Test
    public void testAndroidPublicKeyBlobStructure() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        BigInteger modulus = modulusOf(keyPair.getPrivate());
        byte[] blob = AdbKeyParser.androidPublicKeyBlob(keyPair.getPrivate());

        // 2048 位 RSA：4 + 4 + 256 + 256 + 4 = 524 字节
        assertEquals(524, blob.length);
        assertEquals(64, AdbPacket.readIntLE(blob, 0)); // 模长 64 个 32 位字

        // 模数按小端序列化在 offset 8，重建后应与原模数一致
        byte[] modulusLe = new byte[256];
        System.arraycopy(blob, 8, modulusLe, 0, modulusLe.length);
        BigInteger rebuilt = new BigInteger(1, reverse(modulusLe));
        assertEquals(modulus, rebuilt);

        // R^2 mod n
        BigInteger expectedRr = BigInteger.ONE.shiftLeft(4096).mod(modulus);
        byte[] rrLe = new byte[256];
        System.arraycopy(blob, 8 + 256, rrLe, 0, rrLe.length);
        assertEquals(expectedRr, new BigInteger(1, reverse(rrLe)));

        // n0inv = -1 / n[0] mod 2^32
        BigInteger n0Inv = BigInteger.ONE.shiftLeft(32)
                .subtract(modulus.mod(BigInteger.ONE.shiftLeft(32))
                        .modInverse(BigInteger.ONE.shiftLeft(32)));
        assertEquals(n0Inv.intValue(), AdbPacket.readIntLE(blob, 4));

        assertEquals(65537, AdbPacket.readIntLE(blob, 8 + 512));
    }

    @Test
    public void testAdbPublicKeyPayload() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        byte[] payload = AdbKeyParser.adbPublicKeyPayload(keyPair.getPrivate(), "user@host");
        assertTrue(payload.length > 0);
        assertEquals(0, payload[payload.length - 1]); // 结尾 NUL

        String text = new String(payload, 0, payload.length - 1, StandardCharsets.UTF_8);
        int space = text.indexOf(' ');
        assertTrue("公钥 payload 应包含空格分隔的 user@host", space > 0);
        assertEquals("user@host", text.substring(space + 1));

        byte[] blob = Base64.getDecoder().decode(text.substring(0, space));
        assertEquals(524, blob.length);

        // userInfo 为空时使用默认值
        byte[] defaultPayload = AdbKeyParser.adbPublicKeyPayload(keyPair.getPrivate(), null);
        String defaultText = new String(defaultPayload, 0, defaultPayload.length - 1, StandardCharsets.UTF_8);
        assertTrue(defaultText.endsWith(AdbKeyParser.DEFAULT_USER_INFO));
    }

    @Test
    public void testAdbPublicKeyStringHasNoTrailingNul() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        String text = AdbKeyParser.adbPublicKeyString(keyPair.getPrivate(), "a@b");
        assertTrue(text.endsWith(" a@b"));
        assertTrue(!text.contains(String.valueOf((char) 0)));
    }

    private static byte[] reverse(byte[] input) {
        byte[] out = new byte[input.length];
        for (int i = 0; i < input.length; i++) {
            out[i] = input[input.length - 1 - i];
        }
        return out;
    }
}
