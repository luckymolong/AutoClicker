package com.autoclick.app.engine.adb.pairing;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECPoint;
import java.util.Arrays;

/** SPAKE2 / 配对密码学单元测试（纯 JVM，无 Android 依赖）。 */
public class Spake2PairingTest {

    // ------------------------------------------------------------------ 曲线常量

    @Test
    public void constants_areOnCurve() {
        assertTrue("generator must be on P-256",
                Spake2Client.isOnCurve(new ECPoint(Spake2Client.GX, Spake2Client.GY)));
        assertTrue("M must be on P-256",
                Spake2Client.isOnCurve(Spake2Client.decodePoint(Spake2Client.M_POINT)));
        assertTrue("N must be on P-256",
                Spake2Client.isOnCurve(Spake2Client.decodePoint(Spake2Client.N_POINT)));
        assertTrue(Spake2Client.selfTest());
    }

    @Test
    public void mAndN_matchRfc9382XCoordinate() {
        // RFC 9382 给的是压缩形式（02/03 ‖ x）；未压缩形式为 04 ‖ x ‖ y，
        // 因此跳过首字节 04 之后的 32 字节必须与 RFC 的 x 坐标逐字节一致。
        String mHex = hex(Spake2Client.M_POINT);
        String nHex = hex(Spake2Client.N_POINT);
        assertEquals("04", mHex.substring(0, 2));
        assertEquals("04", nHex.substring(0, 2));
        assertEquals("886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f",
                mHex.substring(2, 66));
        assertEquals("d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49",
                nHex.substring(2, 66));
        assertEquals(65, Spake2Client.M_POINT.length);
        assertEquals(65, Spake2Client.N_POINT.length);
    }

    @Test
    public void mAndN_matchAdbExecutableGroundTruth() {
        // 与本机 adb.exe(37.0.1) 内编译的常量逐字节一致（从二进制偏移 7607287 / 7607352 提取）
        assertEquals("04886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f"
                        + "5ff355163e43ce224e0b0e65ff02ac8e5c7be09419c785e0ca547d55a12e2d20",
                hex(Spake2Client.M_POINT));
        assertEquals("04d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49"
                        + "07d60aa6bfade45008a636337f5168c64d9bd36034808cd564490b1e656edbe7",
                hex(Spake2Client.N_POINT));
    }

    @Test
    public void mAndN_areDifferentPoints() {
        assertFalse(Arrays.equals(Spake2Client.M_POINT, Spake2Client.N_POINT));
    }

    // ------------------------------------------------------------------ 曲线运算

    @Test
    public void scalarMultiply_generatorByOrder_isInfinity() {
        ECPoint g = new ECPoint(Spake2Client.GX, Spake2Client.GY);
        ECPoint result = Spake2Client.multiply(g, Spake2Client.N_ORDER);
        assertEquals(ECPoint.POINT_INFINITY, result);
    }

    @Test
    public void scalarMultiply_knownVector() {
        // 2·G 的已知坐标（SEC2 / NIST P-256 测试向量）
        ECPoint g = new ECPoint(Spake2Client.GX, Spake2Client.GY);
        ECPoint two = Spake2Client.multiply(g, BigInteger.valueOf(2));
        assertEquals(new BigInteger(
                        "7cf27b188d034f7e8a52380304b51ac3c08969e277f21b35a60b48fc47669978", 16),
                two.getAffineX());
        assertEquals(new BigInteger(
                        "07775510db8ed040293d9ac69f7430dbba7dade63ce982299e04b79d227873d1", 16),
                two.getAffineY());
    }

    @Test
    public void addAndNegate_areConsistent() {
        ECPoint g = new ECPoint(Spake2Client.GX, Spake2Client.GY);
        ECPoint sum = Spake2Client.add(g, Spake2Client.negate(g));
        assertEquals(ECPoint.POINT_INFINITY, sum);
    }

    @Test
    public void add_isCommutative() {
        ECPoint g = new ECPoint(Spake2Client.GX, Spake2Client.GY);
        ECPoint m = Spake2Client.decodePoint(Spake2Client.M_POINT);
        assertEquals(Spake2Client.add(g, m), Spake2Client.add(m, g));
    }

    @Test
    public void encodeDecode_roundTrip() {
        ECPoint m = Spake2Client.decodePoint(Spake2Client.M_POINT);
        assertArrayEquals(Spake2Client.M_POINT, Spake2Client.encodePoint(m));
    }

    @Test
    public void decodePoint_rejectsOffCurve() {
        byte[] bad = Spake2Client.M_POINT.clone();
        bad[64] = (byte) (bad[64] ^ 0x01);
        try {
            Spake2Client.decodePoint(bad);
            org.junit.Assert.fail("should reject off-curve point");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("not on P-256"));
        }
    }

    // ------------------------------------------------------------------ 口令 → 标量

    @Test
    public void passwordToScalar_isInRangeAndDeterministic() {
        byte[] pw = "123456".getBytes();
        BigInteger w0 = Spake2Client.passwordToScalar(pw);
        BigInteger w1 = Spake2Client.passwordToScalar(pw);
        assertEquals("must be deterministic", w0, w1);
        assertTrue("scalar must be >= 1", w0.compareTo(BigInteger.ONE) >= 0);
        assertTrue("scalar must be < n", w0.compareTo(Spake2Client.N_ORDER) < 0);
    }

    @Test
    public void passwordToScalar_differsPerPassword() {
        assertFalse(Spake2Client.passwordToScalar("111111".getBytes())
                .equals(Spake2Client.passwordToScalar("222222".getBytes())));
    }

    // ------------------------------------------------------------------ SPAKE2 双向握手

    @Test
    public void spake2_clientAndServer_deriveSameKey() {
        byte[] password = "654321".getBytes();
        Spake2Client alice = new Spake2Client(password);
        Spake2Server bob = new Spake2Server(password);

        assertEquals(65, alice.getMessage().length);
        assertEquals(65, bob.getMessage().length);

        assertTrue("alice processes bob", alice.processMessage(bob.getMessage()));
        assertTrue("bob processes alice", bob.processMessage(alice.getMessage()));

        assertArrayEquals("shared keys must match",
                alice.getSharedKey(), bob.getSharedKey());
        assertArrayEquals("confirmation keys must match",
                alice.getConfirmationKey(), bob.getConfirmationKey());
        assertEquals(32, alice.getSharedKey().length);
    }

    @Test
    public void spake2_wrongPassword_keysDiffer() {
        Spake2Client alice = new Spake2Client("111111".getBytes());
        Spake2Server bob = new Spake2Server("222222".getBytes());
        alice.processMessage(bob.getMessage());
        bob.processMessage(alice.getMessage());
        assertFalse("different passwords must not agree",
                Arrays.equals(alice.getSharedKey(), bob.getSharedKey()));
    }

    @Test
    public void spake2_messagesAreRandomized() {
        byte[] password = "123456".getBytes();
        Spake2Client a1 = new Spake2Client(password);
        Spake2Client a2 = new Spake2Client(password);
        assertFalse("each session must use a fresh scalar",
                Arrays.equals(a1.getMessage(), a2.getMessage()));
    }

    @Test
    public void spake2_processMessageOnlyOnce() {
        Spake2Client alice = new Spake2Client("123456".getBytes());
        Spake2Server bob = new Spake2Server("123456".getBytes());
        alice.processMessage(bob.getMessage());
        try {
            alice.processMessage(bob.getMessage());
            org.junit.Assert.fail("second call must throw");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("only be called once"));
        }
    }

    @Test
    public void spake2_rejectsMalformedPeerMessage() {
        // processMessage 只能调用一次，因此每个畸形输入都用独立实例
        assertFalse(new Spake2Client("123456".getBytes()).processMessage(new byte[]{0x04, 0x01}));
        assertFalse(new Spake2Client("123456".getBytes()).processMessage(null));
        assertFalse(new Spake2Client("123456".getBytes()).processMessage(new byte[65]));
    }

    // ------------------------------------------------------------------ AES-128-GCM

    @Test
    public void aesGcm_encryptDecryptRoundTrip() throws Exception {
        byte[] keyMaterial = new byte[32];
        for (int i = 0; i < keyMaterial.length; i++) keyMaterial[i] = (byte) i;
        PairingAesGcm cipher = new PairingAesGcm(keyMaterial);
        byte[] plain = "hello adb pairing".getBytes("UTF-8");
        byte[] enc = cipher.encrypt(plain);
        assertEquals(plain.length + 16, enc.length);
        assertArrayEquals(plain, cipher.decrypt(enc));
    }

    @Test
    public void aesGcm_sequenceNumbersAdvance() throws Exception {
        byte[] keyMaterial = new byte[32];
        PairingAesGcm cipher = new PairingAesGcm(keyMaterial);
        byte[] a = "first".getBytes("UTF-8");
        byte[] b = "second".getBytes("UTF-8");
        byte[] encA = cipher.encrypt(a);
        byte[] encB = cipher.encrypt(b);
        assertFalse("nonce must differ per message", Arrays.equals(encA, encB));
        assertArrayEquals(a, cipher.decrypt(encA));
        assertArrayEquals(b, cipher.decrypt(encB));
    }

    @Test
    public void aesGcm_tamperedCiphertextFails() throws Exception {
        PairingAesGcm cipher = new PairingAesGcm(new byte[32]);
        byte[] enc = cipher.encrypt("payload".getBytes("UTF-8"));
        enc[0] = (byte) (enc[0] ^ 0xff);
        try {
            cipher.decrypt(enc);
            org.junit.Assert.fail("tampered data must not decrypt");
        } catch (Exception expected) {
            assertNotNull(expected);
        }
    }

    @Test
    public void aesGcm_crossInstanceWithSameSequence() throws Exception {
        // 对端用相同密钥材料与相同序号加密，我方必须能解开
        byte[] keyMaterial = new byte[32];
        PairingAesGcm sender = new PairingAesGcm(keyMaterial);
        PairingAesGcm receiver = new PairingAesGcm(keyMaterial);
        byte[] plain = "peer info".getBytes("UTF-8");
        assertArrayEquals(plain, receiver.decrypt(sender.encrypt(plain)));
    }

    // ------------------------------------------------------------------ 报文帧

    @Test
    public void packet_encodeDecodeRoundTrip() throws Exception {
        byte[] payload = new byte[]{1, 2, 3, 4, 5};
        PairingPacket packet = new PairingPacket(PairingPacket.TYPE_PEER_INFO, payload);
        byte[] encoded = packet.encode();
        assertEquals(PairingPacket.HEADER_SIZE + payload.length, encoded.length);
        assertEquals(1, encoded[0]);
        assertEquals(PairingPacket.TYPE_PEER_INFO, encoded[1]);
        // payload 长度是网络字节序（big-endian）
        assertEquals(0, encoded[2]);
        assertEquals(0, encoded[3]);
        assertEquals(0, encoded[4]);
        assertEquals(5, encoded[5]);

        PairingPacket decoded = PairingPacket.decodeHeader(
                new java.io.DataInputStream(new java.io.ByteArrayInputStream(encoded)));
        assertEquals(PairingPacket.VERSION, decoded.getVersion());
        assertEquals(PairingPacket.TYPE_PEER_INFO, decoded.getType());
        assertArrayEquals(payload, decoded.getPayload());
    }

    @Test
    public void packet_rejectsOversizedPayload() {
        try {
            new PairingPacket(PairingPacket.TYPE_SPAKE2_MSG, new byte[PairingPacket.MAX_PAYLOAD + 1]);
            org.junit.Assert.fail("should reject oversized payload");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("out of range"));
        }
    }

    @Test
    public void packet_rejectsEmptyPayload() {
        try {
            new PairingPacket(PairingPacket.TYPE_SPAKE2_MSG, new byte[0]);
            org.junit.Assert.fail("should reject empty payload");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected);
        }
    }

    @Test
    public void packet_rejectsUnknownVersion() throws Exception {
        byte[] bad = new byte[]{9, 0, 0, 0, 0, 1, 0x42};
        try {
            PairingPacket.decodeHeader(
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(bad)));
            org.junit.Assert.fail("should reject version 9");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("版本"));
        }
    }

    @Test
    public void packet_rejectsUnknownType() throws Exception {
        byte[] bad = new byte[]{1, 7, 0, 0, 0, 1, 0x42};
        try {
            PairingPacket.decodeHeader(
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(bad)));
            org.junit.Assert.fail("should reject type 7");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("类型"));
        }
    }

    // ------------------------------------------------------------------ 自签证书

    @Test
    public void selfSignedCert_ec_isParsableAndVerifies() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(256);
        KeyPair kp = gen.generateKeyPair();
        java.security.cert.X509Certificate cert = SelfSignedCert.generate(kp, "CN=adb pair client");
        assertNotNull(cert);
        assertEquals(3, cert.getVersion());
        assertTrue(cert.getSubjectX500Principal().getName().contains("adb pair client"));
        cert.verify(kp.getPublic()); // 自签必须能自验
        cert.checkValidity();
    }

    @Test
    public void selfSignedCert_rsa_isParsableAndVerifies() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        java.security.cert.X509Certificate cert = SelfSignedCert.generate(kp, "CN=adb pair client");
        assertNotNull(cert);
        assertEquals(3, cert.getVersion());
        cert.verify(kp.getPublic());
    }

    // ------------------------------------------------------------------ HKDF

    @Test
    public void hkdf_isDeterministicAndLengthCorrect() {
        byte[] ikm = new byte[32];
        byte[] info = "test info".getBytes();
        byte[] a = Spake2Client.hkdf(ikm, info, 64);
        byte[] b = Spake2Client.hkdf(ikm, info, 64);
        assertEquals(64, a.length);
        assertArrayEquals(a, b);
    }

    @Test
    public void hkdf_differentInfoGivesDifferentOutput() {
        byte[] ikm = new byte[32];
        assertFalse(Arrays.equals(
                Spake2Client.hkdf(ikm, "info-a".getBytes(), 32),
                Spake2Client.hkdf(ikm, "info-b".getBytes(), 32)));
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
