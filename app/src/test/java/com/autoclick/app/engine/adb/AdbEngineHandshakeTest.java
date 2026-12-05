package com.autoclick.app.engine.adb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

import com.autoclick.app.model.ClickAction;

import java.io.File;
import java.io.FileOutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * {@link AdbEngine} 的离线 JVM 单测：本地 {@link FakeAdbd}（ServerSocket 假 adbd）完成
 * CNXN -> AUTH(TOKEN) -> AUTH(SIGNATURE) -> CNXN -> OPEN/OKAY/WRTE/CLSE，
 * 并断言引擎能连接并发出 "input tap 100 200\n" 等命令。
 */
public class AdbEngineHandshakeTest {

    private static final long TIMEOUT_MS = 5000L;

    private FakeAdbd fake;
    private AdbEngine engine;
    private File keyFile;

    @After
    public void tearDown() {
        if (engine != null) {
            engine.release();
        }
        if (fake != null) {
            fake.close();
        }
        if (keyFile != null) {
            //noinspection ResultOfMethodCallIgnored
            keyFile.delete();
        }
    }

    // ------------------------------------------------------------------ 用例

    @Test
    public void testHandshakeAuthAndInputTap() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        keyFile = writeKeyFile(AdbKeyParser.toPemPkcs8(keyPair.getPrivate()));
        fake = new FakeAdbd(keyPair.getPublic(), false, true);
        engine = new AdbEngine(keyFile);

        assertTrue(engine.hasKey());
        assertTrue("指纹应以 SHA256: 开头", engine.keyFingerprint().startsWith("SHA256:"));
        assertFalse(engine.isConnected());
        assertEquals("adb", engine.id());
        assertEquals("ADB 模式", engine.label());

        assertTrue("握手应成功", engine.connect("127.0.0.1", fake.port()));
        assertTrue(engine.isConnected());
        assertTrue(fake.awaitHandshake(TIMEOUT_MS));
        assertEquals("客户端应先用 SIGNATURE 认证",
                Arrays.asList(AdbPacket.AUTH_SIGNATURE), fake.clientAuthTypes);
        assertEquals("已连接", engine.statusText(null).substring(0, 3));
        assertTrue(engine.isPersistentShellOpen());

        ClickAction tap = tap(100, 200);
        assertTrue("tap 应下发成功", engine.dispatch(tap, 0));
        assertEquals("input tap 100 200\n", pollCommand());

        assertNull("正常情况下不应有错误", fake.error());

        engine.disconnect();
        assertFalse(engine.isConnected());
        assertTrue(engine.getLastError() == null || engine.getLastError().isEmpty());
    }

    @Test
    public void testDispatchMapsSwipeLongPressWaitAndRandomOffset() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        keyFile = writeKeyFile(AdbKeyParser.toPemPkcs8(keyPair.getPrivate()));
        fake = new FakeAdbd(keyPair.getPublic(), false, true);
        engine = new AdbEngine(keyFile);
        assertTrue(engine.connect("127.0.0.1", fake.port()));

        // TYPE_SWIPE：不叠加随机偏移
        ClickAction swipe = new ClickAction();
        swipe.type = ClickAction.TYPE_SWIPE;
        swipe.x = 10;
        swipe.y = 20;
        swipe.x2 = 30;
        swipe.y2 = 40;
        swipe.durationMs = 120;
        assertTrue(engine.dispatch(swipe, 5));
        assertEquals("input swipe 10 20 30 40 120\n", pollCommand());

        // TYPE_LONG_PRESS：input swipe x y x y duration
        ClickAction longPress = new ClickAction();
        longPress.type = ClickAction.TYPE_LONG_PRESS;
        longPress.x = 5;
        longPress.y = 6;
        longPress.durationMs = 500;
        assertTrue(engine.dispatch(longPress, 0));
        assertEquals("input swipe 5 6 5 6 500\n", pollCommand());

        // TYPE_TAP + 随机偏移：坐标落在 ±3 范围内
        ClickAction tap = tap(100, 200);
        assertTrue(engine.dispatch(tap, 3));
        String command = pollCommand();
        assertTrue("命令格式错误: " + command, command.matches("input tap \\d+ \\d+\n"));
        String[] parts = command.trim().split(" ");
        int x = Integer.parseInt(parts[2]);
        int y = Integer.parseInt(parts[3]);
        assertTrue("x 偏移越界: " + x, x >= 97 && x <= 103);
        assertTrue("y 偏移越界: " + y, y >= 197 && y <= 203);

        // TYPE_WAIT：直接成功且不发命令
        ClickAction wait = new ClickAction();
        wait.type = ClickAction.TYPE_WAIT;
        wait.durationMs = 100;
        assertTrue(engine.dispatch(wait, 0));
        assertNull("WAIT 不应发送 shell 命令", fake.shellCommands.poll(300, TimeUnit.MILLISECONDS));

        assertNull(fake.error());
    }

    @Test
    public void testFallbackToOneShotShellWhenPersistentShellUnavailable() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        keyFile = writeKeyFile(AdbKeyParser.toPemPkcs8(keyPair.getPrivate()));
        // 假 adbd 不支持常驻 "shell:" 流：OPEN shell: 直接 CLSE
        fake = new FakeAdbd(keyPair.getPublic(), false, false);
        engine = new AdbEngine(keyFile);

        assertTrue("握手成功即视为已连接（命令走回退路径）", engine.connect("127.0.0.1", fake.port()));
        assertTrue(engine.isConnected());
        assertFalse(engine.isPersistentShellOpen());

        assertTrue(engine.dispatch(tap(7, 9), 0));
        String oneShot = awaitOpenedServiceStartingWith("shell:input tap", TIMEOUT_MS);
        assertEquals("shell:input tap 7 9", oneShot);
        assertTrue("回退路径不应走常驻 shell 的 WRTE", fake.shellCommands.isEmpty());
        assertNull(fake.error());
    }

    @Test
    public void testAuthRejectedReportsKeyNotAuthorized() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        keyFile = writeKeyFile(AdbKeyParser.toPemPkcs8(keyPair.getPrivate()));
        fake = new FakeAdbd(keyPair.getPublic(), true, true);
        engine = new AdbEngine(keyFile);

        assertFalse("设备拒绝认证时应连接失败", engine.connect("127.0.0.1", fake.port()));
        assertFalse(engine.isConnected());
        assertTrue("错误信息应提示 adbkey 未被授权，实际: " + engine.getLastError(),
                engine.getLastError().contains("未被授权"));
        assertTrue(engine.statusText(null).contains("未被授权"));

        assertTrue(fake.awaitHandshake(TIMEOUT_MS));
        assertEquals("先 SIGNATURE 再 RSAPUBLICKEY",
                Arrays.asList(AdbPacket.AUTH_SIGNATURE, AdbPacket.AUTH_RSAPUBLICKEY),
                fake.clientAuthTypes);

        byte[] payload = fake.publicKeyPayload();
        assertNotNull(payload);
        assertEquals(0, payload[payload.length - 1]); // 结尾 NUL
        String text = new String(payload, 0, payload.length - 1, StandardCharsets.UTF_8);
        int space = text.indexOf(' ');
        assertTrue(space > 0);
        assertEquals(524, Base64.getDecoder().decode(text.substring(0, space)).length);
    }

    @Test
    public void testConnectWithoutKeyFailsFast() throws Exception {
        File missing = new File(System.getProperty("java.io.tmpdir"),
                "autoclick-missing-adbkey-" + System.nanoTime() + ".pem");
        engine = new AdbEngine(missing);
        assertFalse(engine.hasKey());

        int closedPort = closedPort();
        long start = System.currentTimeMillis();
        assertFalse(engine.connect("127.0.0.1", closedPort));
        long elapsed = System.currentTimeMillis() - start;
        assertTrue("未导入 adbkey 应快速失败（实际 " + elapsed + "ms）", elapsed < 2000L);
        assertTrue(engine.getLastError().contains("adbkey"));
        assertFalse(engine.isConnected());
    }

    @Test
    public void testConnectRefused() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        keyFile = writeKeyFile(AdbKeyParser.toPemPkcs8(keyPair.getPrivate()));
        engine = new AdbEngine(keyFile);
        assertFalse(engine.connect("127.0.0.1", closedPort()));
        assertFalse(engine.isConnected());
        assertTrue("错误信息应包含连接失败，实际: " + engine.getLastError(),
                engine.getLastError().contains("连接失败"));
    }

    @Test
    public void testImportKeyPemAndFingerprint() throws Exception {
        KeyPair keyPair = newRsaKeyPair();
        File file = File.createTempFile("autoclick-adbkey-import-", ".pem");
        keyFile = file;
        assertTrue(file.exists());
        engine = new AdbEngine(file);
        assertFalse(engine.hasKey()); // 空文件

        assertFalse(engine.importKeyPem("not a pem"));
        assertTrue(engine.getLastError().contains("adbkey"));

        // PKCS#1 导入后应统一保存为 PKCS#8
        assertTrue(engine.importKeyPem(AdbKeyParser.toPemPkcs1(keyPair.getPrivate())));
        assertTrue(engine.hasKey());
        String saved = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertTrue(saved.contains("-----BEGIN PRIVATE KEY-----"));
        assertEquals(AdbKeyParser.fingerprint(keyPair.getPrivate()), engine.keyFingerprint());

        assertFalse(engine.importKeyPem(null));
    }

    @Test
    public void testDispatchWhenNotConnected() {
        File missing = new File(System.getProperty("java.io.tmpdir"),
                "autoclick-absent-" + System.nanoTime() + ".pem");
        engine = new AdbEngine(missing);
        assertFalse(engine.dispatch(tap(1, 2), 0));
        assertTrue(engine.getLastError().contains("未连接"));

        ClickAction wait = new ClickAction();
        wait.type = ClickAction.TYPE_WAIT;
        assertTrue("WAIT 不需要连接", engine.dispatch(wait, 0));
    }

    // ------------------------------------------------------------------ 工具

    private static ClickAction tap(int x, int y) {
        ClickAction action = new ClickAction();
        action.type = ClickAction.TYPE_TAP;
        action.x = x;
        action.y = y;
        action.durationMs = 60;
        return action;
    }

    private String pollCommand() throws InterruptedException {
        String command = fake.shellCommands.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS);
        assertNotNull("超时未收到 shell 命令", command);
        return command;
    }

    private String awaitOpenedServiceStartingWith(String prefix, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String service = fake.openedServices.poll(deadline - System.currentTimeMillis(),
                    TimeUnit.MILLISECONDS);
            if (service == null) {
                break;
            }
            if (service.startsWith(prefix)) {
                return service;
            }
        }
        return null;
    }

    private static KeyPair newRsaKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private File writeKeyFile(String pem) throws Exception {
        File file = File.createTempFile("autoclick-adbkey-", ".pem");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(pem.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
        return file;
    }

    private static int closedPort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
