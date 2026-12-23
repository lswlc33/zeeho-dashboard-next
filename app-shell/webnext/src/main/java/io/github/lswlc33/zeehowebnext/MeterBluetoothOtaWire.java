package io.github.lswlc33.zeehowebnext;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;

/** WSOTA1 over a secure, paired RFCOMM stream. The reviewed transfer authorizes one digest-bound INSTALL. */
final class MeterBluetoothOtaWire {
    static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int BLOCK = 262144;

    interface Callback {
        void checkCurrent();
        void deadline(int milliseconds);
        void progress(int percent);
        void beforeInstall();
    }

    // Wi-Fi accepts several layouts. WSOTA1 additionally requires the fixed AE5i SW15 slot.
    static boolean compatible(File file) throws IOException {
        if (file.length() != MeterPackVerify.AE5I_PACK_SIZE) return false;
        try (RandomAccessFile pack = new RandomAccessFile(file, "r")) {
            byte[] version = Arrays.copyOf("SW.1.01.15".getBytes(StandardCharsets.US_ASCII), 64);
            byte[] metadata = "CustomerVersion=\"SW.1.01.15\"\nCustomerPcode=\"AE5I\"\n".getBytes(StandardCharsets.US_ASCII);
            return matches(pack, 0, "GEMINI".getBytes(StandardCharsets.US_ASCII))
                    && Integer.reverseBytes(pack.readInt()) == file.length()
                    && matches(pack, 64, version)
                    && matches(pack, 1024, "Gemini_ISP_image".getBytes(StandardCharsets.US_ASCII))
                    && matches(pack, 126422016, metadata);
        }
    }

    private static boolean matches(RandomAccessFile file, long offset, byte[] expected) throws IOException {
        byte[] bytes = new byte[expected.length];
        file.seek(offset);
        file.readFully(bytes);
        return Arrays.equals(expected, bytes);
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            int b = in.read();
            if (b == -1) throw new EOFException();
            if (b == '\n') return text.toString();
            if (b < 32 || b > 126) break;
            text.append((char) b);
        }
        throw new IOException("WSOTA1 invalid reply");
    }

    static String push(File file, InputStream in, OutputStream out, Callback callback) throws Exception {
        if (!compatible(file)) throw new IOException("WSOTA1 incompatible file");
        callback.checkCurrent();
        callback.deadline(10000);
        out.write("WSOTA1\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String[] ready = line(in).split(" ", -1);
        long size = MeterPackVerify.AE5I_PACK_SIZE;
        if (ready.length != 5 || !ready[0].equals("WSOTA1") || !ready[1].equals("READY")
                || !ready[2].equals("AE5I") || !MeterDisplayWire.atLeast(ready[3], 2, 89)
                || !ready[4].equals(Long.toString(size))) throw new IOException("WSOTA1 not ready");

        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream pack = new FileInputStream(file)) {
            byte[] buffer = new byte[4096];
            long sent = 0;
            while (sent < size) {
                callback.deadline(30000);
                callback.progress((int) (sent * 100 / size));
                long end = Math.min(sent + BLOCK, size);
                while (sent < end) {
                    int n = pack.read(buffer, 0, (int) Math.min(end - sent, buffer.length));
                    if (n <= 0) throw new EOFException();
                    callback.checkCurrent();
                    out.write(buffer, 0, n);
                    digest.update(buffer, 0, n);
                    sent += n;
                }
                out.flush();
                callback.deadline(30000);
                if (sent < size && !line(in).equals("WSOTA1 ACK " + sent)) throw new IOException("WSOTA1 invalid ACK");
            }
            if (pack.read() != -1) throw new IOException("WSOTA1 file changed");
        }
        StringBuilder hash = new StringBuilder();
        for (byte b : digest.digest()) hash.append(String.format(Locale.ROOT, "%02x", b & 255));
        if (!line(in).equals("WSOTA1 RECEIVED " + hash)) throw new IOException("WSOTA1 unverified receipt");
        callback.deadline(60000);
        callback.checkCurrent();
        callback.beforeInstall();
        out.write(("WSOTA1 INSTALL " + hash + "\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if (!line(in).equals("WSOTA1 INSTALLING " + hash)) throw new IOException("WSOTA1 missing install acknowledgement");
        callback.checkCurrent();
        return hash.toString();
    }
}
