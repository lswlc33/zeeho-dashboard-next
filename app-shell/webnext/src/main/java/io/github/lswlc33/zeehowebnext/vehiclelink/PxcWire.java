package io.github.lswlc33.zeehowebnext.vehiclelink;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * PXC instrument link constants and the control frame shared by every phone-to-instrument
 * path: vehicle network negotiation (10930 status probe), wallpaper transfer and the
 * projection engine. The engine itself owns the media and pull-frame framing; this class
 * only carries what the connection layer needs so no caller depends on a projection engine.
 *
 * Frame layout is the instrument's 16-byte little-endian header: type | length | length^type | code.
 */
public final class PxcWire {
    private PxcWire() {
    }

    /** Video data channel; the instrument pulls one H.264 access unit per request. */
    public static final int PORT_DATA = 10920;
    /** Media control channel: capture configuration, start, heartbeat. */
    public static final int PORT_MEDIA = 10921;
    /** Session control channel: client identity, serial check, start signal. */
    public static final int PORT_CONTROL = 10922;
    /** Phone-to-instrument status probe; the instrument may announce 10930..10939. */
    public static final int PORT_STATUS = 10930;

    public static final String FALLBACK_GO_IP = "192.168.0.1";

    public static final int CONTROL_HEADER = 16;
    public static final int CONTROL_MIN = 16;
    public static final int CONTROL_MAX = 262144;

    public static final int MSG_PING = 0x70000000;
    public static final int MSG_PONG = 0x70000001;
    public static final int STATUS_PROBE_REQUEST = 0x70000010;
    public static final int STATUS_PROBE_RESPONSE = 0x70000011;

    public static final int STATUS_PROBE_CONNECT_TIMEOUT_MS = 4000;
    public static final int STATUS_PROBE_READ_TIMEOUT_MS = 4000;

    public static final class ControlFrame {
        public final int type;
        public final int code;
        public final byte[] body;

        public ControlFrame(int type, byte[] body) {
            this(type, 0, body);
        }

        public ControlFrame(int type, int code, byte[] body) {
            this.type = type;
            this.code = code;
            this.body = body == null ? new byte[0] : body;
        }

        public static ControlFrame json(int type, String json) {
            return new ControlFrame(type, json == null ? new byte[0] : json.getBytes(StandardCharsets.UTF_8));
        }

        public String bodyText() {
            return body.length == 0 ? "" : new String(body, StandardCharsets.UTF_8);
        }

        public byte[] toBytes() throws IOException {
            int length = body.length + CONTROL_HEADER;
            if (length > CONTROL_MAX) {
                throw new IOException("Control frame is too large.");
            }
            ByteBuffer buffer = ByteBuffer.allocate(CONTROL_HEADER).order(ByteOrder.LITTLE_ENDIAN);
            buffer.putInt(type).putInt(length).putInt(length ^ type).putInt(code);
            byte[] header = buffer.array();
            byte[] out = new byte[length];
            System.arraycopy(header, 0, out, 0, CONTROL_HEADER);
            System.arraycopy(body, 0, out, CONTROL_HEADER, body.length);
            return out;
        }

        /** Reads one whole frame; a clean peer close returns {@code null}. */
        public static ControlFrame read(InputStream input) throws IOException {
            byte[] header = readFullyOrEof(input, CONTROL_HEADER);
            if (header == null) {
                return null;
            }
            ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            int type = buffer.getInt();
            int length = buffer.getInt();
            int checksum = buffer.getInt();
            int code = buffer.getInt();
            if (length < CONTROL_MIN || length > CONTROL_MAX) {
                throw new IOException("Invalid control frame length: " + length);
            }
            if ((length ^ type) != checksum) {
                throw new IOException("Invalid control frame checksum.");
            }
            byte[] body = readFully(input, length - CONTROL_HEADER);
            return new ControlFrame(type, code, body);
        }
    }

    public static void writeFrame(OutputStream output, byte[] bytes) throws IOException {
        output.write(bytes);
        output.flush();
    }

    static byte[] readFullyOrEof(InputStream input, int length) throws IOException {
        if (length == 0) {
            return new byte[0];
        }
        byte[] buffer = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = input.read(buffer, offset, length - offset);
            if (read < 0) {
                if (offset == 0) {
                    return null;
                }
                throw new EOFException("Truncated frame header.");
            }
            offset += read;
        }
        return buffer;
    }

    static byte[] readFully(InputStream input, int length) throws IOException {
        byte[] buffer = readFullyOrEof(input, length);
        if (buffer == null) {
            throw new EOFException("Truncated frame body.");
        }
        return buffer;
    }
}
