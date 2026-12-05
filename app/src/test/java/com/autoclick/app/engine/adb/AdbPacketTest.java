package com.autoclick.app.engine.adb;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** {@link AdbPacket} 的纯 JVM 单元测试：24 字节包头编解码、magic 校验、checksum 计算。 */
public class AdbPacketTest {

    @Test
    public void testCommandConstants() {
        assertEquals(0x4E584E43, AdbPacket.A_CNXN);
        assertEquals(0x41555448, AdbPacket.A_AUTH);
        assertEquals(0x4F50454E, AdbPacket.A_OPEN);
        assertEquals(0x4F4B4159, AdbPacket.A_OKAY);
        assertEquals(0x57525445, AdbPacket.A_WRTE);
        assertEquals(0x434C5345, AdbPacket.A_CLSE);
        assertEquals(0x53544C53, AdbPacket.A_STLS);
        assertEquals(1, AdbPacket.AUTH_TOKEN);
        assertEquals(2, AdbPacket.AUTH_SIGNATURE);
        assertEquals(3, AdbPacket.AUTH_RSAPUBLICKEY);
        assertEquals(24, AdbPacket.HEADER_SIZE);
    }

    @Test
    public void testHeaderIs24BytesLittleEndianAndMagic() {
        byte[] data = "abc".getBytes(StandardCharsets.UTF_8);
        AdbPacket packet = new AdbPacket(AdbPacket.A_OPEN, 0x01020304, 0x05060708, data);
        byte[] header = packet.headerBytes();

        assertEquals(24, header.length);
        // command 小端：OPEN = 0x4F50454E -> 4E 45 50 4F
        assertEquals(0x4E, header[0] & 0xFF);
        assertEquals(0x45, header[1] & 0xFF);
        assertEquals(0x50, header[2] & 0xFF);
        assertEquals(0x4F, header[3] & 0xFF);
        // arg0 = 0x01020304 -> 04 03 02 01
        assertEquals(0x04, header[4] & 0xFF);
        assertEquals(0x03, header[5] & 0xFF);
        assertEquals(0x02, header[6] & 0xFF);
        assertEquals(0x01, header[7] & 0xFF);
        assertEquals(0x01020304, AdbPacket.readIntLE(header, 4));
        assertEquals(0x05060708, AdbPacket.readIntLE(header, 8));
        assertEquals(3, AdbPacket.readIntLE(header, 12));
        assertEquals(AdbPacket.checksum(data), AdbPacket.readIntLE(header, 16));
        // magic = command ^ 0xFFFFFFFF
        assertEquals(AdbPacket.A_OPEN ^ 0xFFFFFFFF, AdbPacket.readIntLE(header, 20));
        assertEquals(packet.magic(), AdbPacket.readIntLE(header, 20));
    }

    @Test
    public void testAllCommandsHaveValidMagic() {
        int[] commands = {
                AdbPacket.A_CNXN, AdbPacket.A_AUTH, AdbPacket.A_OPEN,
                AdbPacket.A_OKAY, AdbPacket.A_WRTE, AdbPacket.A_CLSE, AdbPacket.A_STLS
        };
        for (int command : commands) {
            AdbPacket packet = new AdbPacket(command, 0, 0, (byte[]) null);
            assertEquals(command ^ 0xFFFFFFFF, packet.magic());
            AdbPacket parsed = AdbPacket.parseHeader(packet.headerBytes());
            assertEquals(command, parsed.getCommand());
        }
    }

    @Test
    public void testParseHeaderRoundTrip() {
        byte[] data = "shell:".concat(String.valueOf((char) 0)).getBytes(StandardCharsets.UTF_8);
        AdbPacket packet = new AdbPacket(AdbPacket.A_CNXN, 0x01000001, 256 * 1024, data);
        AdbPacket parsed = AdbPacket.parseHeader(packet.headerBytes());
        assertEquals(packet.getCommand(), parsed.getCommand());
        assertEquals(packet.getArg0(), parsed.getArg0());
        assertEquals(packet.getArg1(), parsed.getArg1());
        assertEquals(data.length, parsed.getDataLength());
        assertEquals(AdbPacket.checksum(data), parsed.getDataCrc32());
        assertEquals(packet.getDataLength(), parsed.getDataLength());
    }

    @Test
    public void testToByteArrayContainsDataBody() {
        byte[] data = "input tap 1 2\n".getBytes(StandardCharsets.UTF_8);
        AdbPacket packet = new AdbPacket(AdbPacket.A_WRTE, 3, 4, data);
        byte[] raw = packet.toByteArray(data);
        assertEquals(24 + data.length, raw.length);
        assertArrayEquals(data, Arrays.copyOfRange(raw, 24, raw.length));
        // 头部与数据体可以分别校验
        AdbPacket parsed = AdbPacket.parseHeader(Arrays.copyOfRange(raw, 0, 24));
        assertEquals(data.length, parsed.getDataLength());
        assertArrayEquals(raw, AdbPacket.encode(AdbPacket.A_WRTE, 3, 4, data));
    }

    @Test
    public void testChecksum() {
        assertEquals(0, AdbPacket.checksum(null));
        assertEquals(0, AdbPacket.checksum(new byte[0]));
        assertEquals(6, AdbPacket.checksum(new byte[]{1, 2, 3}));
        // 逐字节无符号累加
        assertEquals(510, AdbPacket.checksum(new byte[]{(byte) 0xFF, (byte) 0xFF}));
        byte[] big = new byte[1000];
        Arrays.fill(big, (byte) 0xFF);
        assertEquals(1000 * 255, AdbPacket.checksum(big));
        assertEquals(5, AdbPacket.checksum(new byte[]{1, 2, 3}, 1, 2));
    }

    @Test
    public void testChecksumInvalidRange() {
        try {
            AdbPacket.checksum(new byte[]{1, 2, 3}, 1, 3);
            fail("非法区间应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void testParseHeaderRejectsBadMagic() {
        byte[] header = new AdbPacket(AdbPacket.A_WRTE, 1, 2, (byte[]) null).headerBytes();
        header[23] ^= (byte) 0xFF;
        try {
            AdbPacket.parseHeader(header);
            fail("magic 错误应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("magic"));
        }
    }

    @Test
    public void testParseHeaderRejectsShortBuffer() {
        try {
            AdbPacket.parseHeader(new byte[23]);
            fail("包头不足 24 字节应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            AdbPacket.parseHeader(null);
            fail("null 应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void testParseHeaderRejectsNegativeLength() {
        // data_length 写成 0xFFFFFFFF（作为无符号数超过 4GB）
        byte[] header = AdbPacket.headerBytes(AdbPacket.A_WRTE, 1, 2, -1, 0);
        try {
            AdbPacket.parseHeader(header);
            fail("负的数据长度应抛 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void testCommandNames() {
        assertEquals("CNXN", new AdbPacket(AdbPacket.A_CNXN, 0, 0, (byte[]) null).commandName());
        assertEquals("AUTH", new AdbPacket(AdbPacket.A_AUTH, 0, 0, (byte[]) null).commandName());
        assertEquals("OPEN", new AdbPacket(AdbPacket.A_OPEN, 0, 0, (byte[]) null).commandName());
        assertEquals("OKAY", new AdbPacket(AdbPacket.A_OKAY, 0, 0, (byte[]) null).commandName());
        assertEquals("WRTE", new AdbPacket(AdbPacket.A_WRTE, 0, 0, (byte[]) null).commandName());
        assertEquals("CLSE", new AdbPacket(AdbPacket.A_CLSE, 0, 0, (byte[]) null).commandName());
        assertEquals("STLS", new AdbPacket(AdbPacket.A_STLS, 0, 0, (byte[]) null).commandName());
    }
}
