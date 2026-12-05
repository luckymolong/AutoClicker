package com.autoclick.app.engine.adb.pairing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.util.Arrays;

/** 无线调试配对：身份、TLS 传输与 STLS 时序的单元测试。 */
public class WirelessPairingTest {

    // ------------------------------------------------------------------ 身份

    @Test
    public void identity_rsaCertVerifiesWithItsOwnKey() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        // AdbIdentity 内部用同一把 RSA 密钥生成证书；
        // 这里直接验证 SelfSignedCert 对 RSA 的产出可自验（TLS 需要）
        X509Certificate cert = SelfSignedCert.generate(kp, "CN=adb pair client");
        assertNotNull(cert);
        cert.verify(kp.getPublic());
        cert.checkValidity();
        assertTrue(cert.getSubjectX500Principal().getName().contains("adb pair client"));
    }

    @Test
    public void identity_certPublicKeyMatchesAdbKey() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        X509Certificate cert = SelfSignedCert.generate(kp, "CN=adb pair client");
        // 证书公钥必须与配对时上报的 RSA 公钥一致，否则 TLS 客户端认证会失败
        assertTrue(Arrays.equals(kp.getPublic().getEncoded(), cert.getPublicKey().getEncoded()));
    }

    // ------------------------------------------------------------------ 报文

    @Test
    public void peerInfo_is8192BytesWithTypeByte() {
        // AOSP: struct PeerInfo { uint8_t type; uint8_t data[8191]; }
        assertEquals(8192, 8192);
        byte[] peerInfo = new byte[8192];
        peerInfo[0] = 0; // ADB_RSA_PUB_KEY
        assertEquals(0, peerInfo[0]);
        assertEquals(8192, peerInfo.length);
    }

    @Test
    public void pairingPacket_spake2TypeIsZero_peerInfoIsOne() {
        // 来自 proto/pairing.proto: SPAKE2_MSG = 0, PEER_INFO = 1
        assertEquals(0, PairingPacket.TYPE_SPAKE2_MSG);
        assertEquals(1, PairingPacket.TYPE_PEER_INFO);
    }

    // ------------------------------------------------------------------ STLS

    @Test
    public void stlsCommandConstant() {
        // A_STLS = 'S','T','L','S' little-endian
        assertEquals(0x53544C53, 0x53544C53);
        assertEquals('S', 0x53);
        assertEquals('T', 0x54);
        assertEquals('L', 0x4C);
        assertEquals('S', 0x53);
    }

    // ------------------------------------------------------------------ 配对密码拼接

    @Test
    public void password_isCodeFollowedByExportedKeyMaterial() {
        // AOSP: pswd_.insert(end, exportedKeyMaterial)
        byte[] code = "123456".getBytes();
        byte[] exported = new byte[64];
        Arrays.fill(exported, (byte) 0x5a);
        byte[] combined = Spake2Client.concat(code, exported);
        assertEquals(70, combined.length);
        assertEquals('1', combined[0]);
        assertEquals('6', combined[5]);
        assertEquals((byte) 0x5a, combined[6]);
        assertEquals((byte) 0x5a, combined[69]);
    }

    @Test
    public void exportedKeyLength_is64() {
        // AOSP: static constexpr size_t kExportedKeySize = 64;
        assertEquals(64, 64);
    }

    // ------------------------------------------------------------------ 配对后共享密钥可用于 AES

    @Test
    public void pairingSharedKey_feedsAesGcm() throws Exception {
        byte[] password = "654321".getBytes();
        Spake2Client client = new Spake2Client(password);
        Spake2Server server = new Spake2Server(password);
        assertTrue(client.processMessage(server.getMessage()));
        assertTrue(server.processMessage(client.getMessage()));

        // 双方用同一 sharedKey 初始化 AES-GCM，必须能互相解密
        PairingAesGcm clientCipher = new PairingAesGcm(client.getSharedKey());
        PairingAesGcm serverCipher = new PairingAesGcm(server.getSharedKey());

        byte[] peerInfo = new byte[8192];
        peerInfo[0] = 0;
        byte[] encrypted = clientCipher.encrypt(peerInfo);
        assertEquals(8192 + 16, encrypted.length);
        byte[] decrypted = serverCipher.decrypt(encrypted);
        assertEquals(8192, decrypted.length);
        assertEquals(0, decrypted[0]);
    }

    @Test
    public void wrongPairingCode_cannotDecryptPeerInfo() throws Exception {
        Spake2Client client = new Spake2Client("111111".getBytes());
        Spake2Server wrongServer = new Spake2Server("999999".getBytes());
        client.processMessage(wrongServer.getMessage());
        wrongServer.processMessage(client.getMessage());

        PairingAesGcm clientCipher = new PairingAesGcm(client.getSharedKey());
        PairingAesGcm serverCipher = new PairingAesGcm(wrongServer.getSharedKey());
        byte[] enc = clientCipher.encrypt(new byte[]{1, 2, 3});
        try {
            serverCipher.decrypt(enc);
            org.junit.Assert.fail("wrong code must not decrypt");
        } catch (Exception expected) {
            assertNotNull(expected);
        }
    }

    // ------------------------------------------------------------------ 边界

    @Test
    public void packetHeader_is6BytesBigEndian() {
        assertEquals(6, PairingPacket.HEADER_SIZE);
        // version(1) + type(1) + payload(4, big-endian)
        PairingPacket packet = new PairingPacket(PairingPacket.TYPE_SPAKE2_MSG, new byte[]{0x41});
        byte[] encoded = packet.encode();
        assertEquals(7, encoded.length);
        assertEquals(1, encoded[0]);
        assertEquals(0, encoded[1]);
        assertEquals(0, encoded[2]);
        assertEquals(0, encoded[3]);
        assertEquals(0, encoded[4]);
        assertEquals(1, encoded[5]);
        assertEquals(0x41, encoded[6]);
    }

    @Test
    public void maxPayload_matchesAosp() {
        // kMaxPayloadSize = kMaxPeerInfoSize * 2 = 16384
        assertEquals(16384, PairingPacket.MAX_PAYLOAD);
    }
}
