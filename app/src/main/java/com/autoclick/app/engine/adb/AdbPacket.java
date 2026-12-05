package com.autoclick.app.engine.adb;

import java.util.Locale;

/**
 * ADB 主机协议数据包（24 字节包头 + 可选数据体）。
 *
 * <p>包头布局（全部小端序）：</p>
 * <pre>
 *   offset 0  : uint32 command      命令常量，例如 CNXN/AUTH/OPEN/OKAY/WRTE/CLSE
 *   offset 4  : uint32 arg0         命令参数 0
 *   offset 8  : uint32 arg1         命令参数 1
 *   offset 12 : uint32 data_length  数据体长度
 *   offset 16 : uint32 data_crc32   数据体校验和（逐字节无符号求和）
 *   offset 20 : uint32 magic        = command ^ 0xFFFFFFFF
 * </pre>
 *
 * <p>本类只负责编码/解码与校验，不涉及网络 IO，因此可以在纯 JVM 单元测试中直接使用。</p>
 */
public final class AdbPacket {

    /** 包头长度（字节）。 */
    public static final int HEADER_SIZE = 24;

    /** 建立连接（host -> device 时为 "host::\0"）。 */
    public static final int A_CNXN = 0x4E584E43;
    /** 认证（arg0 = AUTH_TOKEN / AUTH_SIGNATURE / AUTH_RSAPUBLICKEY）。 */
    public static final int A_AUTH = 0x41555448;
    /** 打开一个流（如 "shell:\0"）。 */
    public static final int A_OPEN = 0x4F50454E;
    /** 确认/流控应答。 */
    public static final int A_OKAY = 0x4F4B4159;
    /** 关闭一个流。 */
    public static final int A_CLSE = 0x434C5345;
    /** 在流上写数据。 */
    public static final int A_WRTE = 0x57525445;
    /** 设备要求升级为 TLS 通道（本实现不支持，收到后报错）。 */
    public static final int A_STLS = 0x53544C53;

    /** AUTH arg0：设备下发的 20 字节随机 token。 */
    public static final int AUTH_TOKEN = 1;
    /** AUTH arg0：token 的 SHA1withRSA 签名。 */
    public static final int AUTH_SIGNATURE = 2;
    /** AUTH arg0：adb 格式的 RSA 公钥（base64 + 空格 + user，末尾补 NUL）。 */
    public static final int AUTH_RSAPUBLICKEY = 3;

    private final int command;
    private final int arg0;
    private final int arg1;
    private final int dataLength;
    private final int dataCrc32;

    /**
     * 用数据体构造数据包（自动计算长度与校验和）。
     *
     * @param data 数据体，可为 null（等同空）
     */
    public AdbPacket(int command, int arg0, int arg1, byte[] data) {
        this(command, arg0, arg1, data == null ? 0 : data.length, checksum(data));
    }

    /**
     * 直接按包头字段构造数据包（用于解析收到的包头）。
     *
     * @param dataLength 数据体长度（按无符号 32 位理解，调用方保证非负）
     * @param dataCrc32  数据体校验和
     */
    public AdbPacket(int command, int arg0, int arg1, int dataLength, int dataCrc32) {
        this.command = command;
        this.arg0 = arg0;
        this.arg1 = arg1;
        this.dataLength = dataLength;
        this.dataCrc32 = dataCrc32;
    }

    public int getCommand() {
        return command;
    }

    public int getArg0() {
        return arg0;
    }

    public int getArg1() {
        return arg1;
    }

    public int getDataLength() {
        return dataLength;
    }

    public int getDataCrc32() {
        return dataCrc32;
    }

    /** 当前包头应有的 magic 值。 */
    public int magic() {
        return magic(command);
    }

    /** 由命令计算 magic：command ^ 0xFFFFFFFF。 */
    public static int magic(int command) {
        return command ^ 0xFFFFFFFF;
    }

    /** 编码 24 字节包头。 */
    public byte[] headerBytes() {
        return headerBytes(command, arg0, arg1, dataLength, dataCrc32);
    }

    /** 按字段编码 24 字节包头（不做合法性校验，便于单元测试构造异常包头）。 */
    public static byte[] headerBytes(int command, int arg0, int arg1, int dataLength, int dataCrc32) {
        byte[] header = new byte[HEADER_SIZE];
        writeIntLE(header, 0, command);
        writeIntLE(header, 4, arg0);
        writeIntLE(header, 8, arg1);
        writeIntLE(header, 12, dataLength);
        writeIntLE(header, 16, dataCrc32);
        writeIntLE(header, 20, magic(command));
        return header;
    }

    /**
     * 编码完整报文（包头 + 数据体）。
     *
     * @param data 数据体，必须与当前包记录的 dataLength 一致（可为 null 表示无数据体）
     */
    public byte[] toByteArray(byte[] data) {
        int dataSize = data == null ? 0 : data.length;
        if (dataSize != dataLength) {
            throw new IllegalArgumentException("数据体长度不匹配：期望 " + dataLength + "，实际 " + dataSize);
        }
        byte[] header = headerBytes();
        if (dataSize == 0) {
            return header;
        }
        byte[] out = new byte[HEADER_SIZE + dataSize];
        System.arraycopy(header, 0, out, 0, HEADER_SIZE);
        System.arraycopy(data, 0, out, HEADER_SIZE, dataSize);
        return out;
    }

    /** 便捷方法：编码一个完整报文。 */
    public static byte[] encode(int command, int arg0, int arg1, byte[] data) {
        return new AdbPacket(command, arg0, arg1, data).toByteArray(data);
    }

    /** 解析 24 字节包头（从 offset 开始）。 */
    public static AdbPacket parseHeader(byte[] header, int offset) {
        if (header == null || offset < 0 || header.length - offset < HEADER_SIZE) {
            throw new IllegalArgumentException("ADB 包头长度不足 " + HEADER_SIZE + " 字节");
        }
        int command = readIntLE(header, offset);
        int magic = readIntLE(header, offset + 20);
        if (magic != magic(command)) {
            throw new IllegalArgumentException("ADB magic 校验失败：command=0x"
                    + Integer.toHexString(command) + " magic=0x" + Integer.toHexString(magic));
        }
        int dataLength = readIntLE(header, offset + 12);
        if (dataLength < 0) {
            throw new IllegalArgumentException("ADB 数据长度非法：" + dataLength);
        }
        return new AdbPacket(
                command,
                readIntLE(header, offset + 4),
                readIntLE(header, offset + 8),
                dataLength,
                readIntLE(header, offset + 16));
    }

    /** 解析 24 字节包头。 */
    public static AdbPacket parseHeader(byte[] header) {
        return parseHeader(header, 0);
    }

    /** 数据体校验和：逐字节按无符号累加，溢出按 32 位回绕。 */
    public static int checksum(byte[] data) {
        return data == null ? 0 : checksum(data, 0, data.length);
    }

    /** 数据体校验和（指定区间）。 */
    public static int checksum(byte[] data, int offset, int length) {
        if (data == null) {
            return 0;
        }
        if (offset < 0 || length < 0 || offset + length > data.length) {
            throw new IllegalArgumentException("checksum 区间非法");
        }
        int sum = 0;
        for (int i = offset; i < offset + length; i++) {
            sum += data[i] & 0xFF;
        }
        return sum;
    }

    /** 读取小端 32 位整数。 */
    public static int readIntLE(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    /** 写入小端 32 位整数。 */
    public static void writeIntLE(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        data[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    /** 命令的可读名称。 */
    public String commandName() {
        switch (command) {
            case A_CNXN: return "CNXN";
            case A_AUTH: return "AUTH";
            case A_OPEN: return "OPEN";
            case A_OKAY: return "OKAY";
            case A_CLSE: return "CLSE";
            case A_WRTE: return "WRTE";
            case A_STLS: return "STLS";
            default: return "0x" + Integer.toHexString(command);
        }
    }

    @Override
    public String toString() {
        return String.format(Locale.US, "AdbPacket{%s arg0=%d arg1=%d len=%d crc=%d}",
                commandName(), arg0, arg1, dataLength & 0xFFFFFFFFL, dataCrc32 & 0xFFFFFFFFL);
    }
}
