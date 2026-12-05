package com.autoclick.app.engine.adb.pairing;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * ADB 配对报文帧（与 AOSP {@code PairingPacketHeader} 一致）。
 *
 * <pre>
 *   struct PairingPacketHeader {
 *       uint8_t  version;   // 固定为 1
 *       uint8_t  type;      // PairingPacket.Type
 *       uint32_t payload;   // 网络字节序（big-endian）
 *   }  // 共 6 字节，无填充
 * </pre>
 */
public final class PairingPacket {

    public static final int HEADER_SIZE = 6;
    public static final int VERSION = 1;

    /** adb.proto.PairingPacket.Type */
    public static final int TYPE_SPAKE2_MSG = 0;
    public static final int TYPE_PEER_INFO = 1;

    /** kMaxPeerInfoSize * 2 */
    public static final int MAX_PAYLOAD = 8192 * 2;

    private final int version;
    private final int type;
    private final byte[] payload;

    public PairingPacket(int type, byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD) {
            throw new IllegalArgumentException("payload size out of range: "
                    + (payload == null ? -1 : payload.length));
        }
        this.version = VERSION;
        this.type = type;
        this.payload = payload.clone();
    }

    private PairingPacket(int version, int type, byte[] payload) {
        this.version = version;
        this.type = type;
        this.payload = payload;
    }

    public int getVersion() {
        return version;
    }

    public int getType() {
        return type;
    }

    public byte[] getPayload() {
        return payload.clone();
    }

    public byte[] encode() {
        ByteBuffer buf = ByteBuffer.allocate(HEADER_SIZE + payload.length).order(ByteOrder.BIG_ENDIAN);
        buf.put((byte) version);
        buf.put((byte) type);
        buf.putInt(payload.length);
        buf.put(payload);
        return buf.array();
    }

    public static PairingPacket decodeHeader(DataInputStream in) throws IOException {
        byte[] head = new byte[HEADER_SIZE];
        try {
            in.readFully(head);
        } catch (EOFException e) {
            throw new IOException("配对连接被对端关闭", e);
        }
        int version = head[0] & 0xff;
        if (version != VERSION) {
            throw new IOException("不支持的配对协议版本：" + version);
        }
        int type = head[1] & 0xff;
        if (type != TYPE_SPAKE2_MSG && type != TYPE_PEER_INFO) {
            throw new IOException("未知的配对报文类型：" + type);
        }
        int size = ByteBuffer.wrap(head, 2, 4).order(ByteOrder.BIG_ENDIAN).getInt();
        if (size <= 0 || size > MAX_PAYLOAD) {
            throw new IOException("配对报文长度越界：" + size);
        }
        byte[] payload = new byte[size];
        try {
            in.readFully(payload);
        } catch (EOFException e) {
            throw new IOException("配对报文不完整", e);
        }
        return new PairingPacket(version, type, payload);
    }

    public void writeTo(OutputStream out) throws IOException {
        out.write(encode());
        out.flush();
    }
}
