package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.Intent;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;

public final class WallpaperNativeContract {
    static int checks;
    static void verify(boolean ok, String label) { if (!ok) throw new AssertionError(label); checks++; }
    interface Attempt { void run() throws Exception; }
    static void rejected(Attempt operation, String label) throws Exception {
        boolean refused = false; try { operation.run(); } catch (IOException | IllegalArgumentException expected) { refused = true; }
        verify(refused, label);
    }
    static NativeStore.Session session(long epoch, long vehicleEpoch, String owner, String vin) {
        return new NativeStore.Session("account", "token", "uid", vin, "fixture", owner, owner + "-token", owner + "-uid", epoch, vehicleEpoch);
    }
    static byte[] png(int w, int h) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB), "PNG", out); return out.toByteArray();
    }
    static String data(byte[] png) { return "data:image/png;base64," + Base64.getEncoder().encodeToString(png); }
    static JSONObject metadata(int mw, int mh, int sw, int sh) {
        return new JSONObject().put("fileName", "fixture.zip").put("wallpaperNum", "4").put("displayWallpaperSet", "1")
            .put("mainWidth", mw).put("mainHeight", mh).put("speedWidth", sw).put("speedHeight", sh);
    }
    // Synthetic byte goldens pin the existing strict contract, not captured vehicle responses.
    // Headers deliberately do not depend on WallpaperWire constants.
    static final byte[] ACK_67 = HexFormat.of().parseHex("0102800000430000000c7b22636f6465223a2231227d");
    static final byte[] ACK_69 = HexFormat.of().parseHex("0102800000450000000c7b22636f6465223a2231227d");
    static final byte[] ACK_70 = HexFormat.of().parseHex("0102100000460000000c7b22636f6465223a2231227d");

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }
    static final class FragmentedInput extends ByteArrayInputStream {
        int bulkReads;
        FragmentedInput(byte[] bytes) { super(bytes); }
        @Override public synchronized int read(byte[] bytes, int offset, int length) {
            return super.read(bytes, offset, Math.min(length, 1 + bulkReads++ % 3));
        }
    }
    static void frame(DataInputStream input, byte[] header, byte[] body, String label) throws Exception {
        verify(Arrays.equals(input.readNBytes(10), header), label + " exact 10-byte header");
        verify(Arrays.equals(input.readNBytes(body.length), body), label + " exact body");
    }
    static void wireGolden(File directory, int size) throws Exception {
        byte[] payload = new byte[size];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte)(i * 31 + 7);
        String name = "wire-" + size + "-\u5408\u6210.zip";
        File sample = new File(directory, name);
        // Raw synthetic bytes isolate framing; ZIP validation has separate package tests.
        Files.write(sample.toPath(), payload);
        try {
            FragmentedInput replies = new FragmentedInput(concat(ACK_67, ACK_69, ACK_70));
            ByteArrayOutputStream sent = new ByteArrayOutputStream();
            List<WallpaperWire.Stage> stages = new ArrayList<>(); List<Long> progress = new ArrayList<>();
            new WallpaperWire(replies, sent).transfer(sample, "4", "1", (stage, count, total) -> {
                stages.add(stage); verify(total == size, "wire total is the actual file length");
                if (stage == WallpaperWire.Stage.SENDING) progress.add(count);
            });
            verify(stages.stream().filter(stage -> stage != WallpaperWire.Stage.SENDING).toList().equals(List.of(
                WallpaperWire.Stage.HASHING, WallpaperWire.Stage.WAITING_INFO_ACK,
                WallpaperWire.Stage.WAITING_COMPLETE_ACK, WallpaperWire.Stage.WAITING_VERIFICATION,
                WallpaperWire.Stage.VERIFIED)), "independent ACK 67/69/70 stages stay ordered");
            verify(replies.bulkReads > 3 && replies.available() == 0, "ACK bodies tolerate fragmented input and are consumed");
            String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(payload));
            byte[] metadata = ("{\"fileName\":\"" + name + "\",\"fileSize\":" + size
                + ",\"md5\":\"" + md5 + "\",\"wallpaperNum\":\"4\",\"displayWallpaperSet\":\"1\"}")
                .getBytes(StandardCharsets.UTF_8);
            byte[] metadataHeader = concat(HexFormat.of().parseHex("010110000043"), new byte[]{
                (byte)(metadata.length >>> 24), (byte)(metadata.length >>> 16),
                (byte)(metadata.length >>> 8), (byte)metadata.length});
            DataInputStream frames = new DataInputStream(new ByteArrayInputStream(sent.toByteArray()));
            frame(frames, metadataHeader, metadata, "67 metadata uses UTF-8 byte length, numeric size and actual MD5");
            int[] lengths = size == 65535 ? new int[]{65535}
                : size == 65536 ? new int[]{65536} : new int[]{65536, 1};
            String[] headers = size == 65535 ? new String[]{"0100100000440000ffff"}
                : size == 65536 ? new String[]{"01001000004400010000"}
                : new String[]{"01001000004400010000", "01001000004400000001"};
            int offset = 0; List<Long> expectedProgress = new ArrayList<>();
            for (int i = 0; i < lengths.length; i++) {
                frame(frames, HexFormat.of().parseHex(headers[i]),
                    Arrays.copyOfRange(payload, offset, offset + lengths[i]), "68 slice " + i + " for " + size);
                offset += lengths[i]; expectedProgress.add((long)offset);
            }
            verify(offset == size && progress.equals(expectedProgress), "slices cover each file byte exactly once");
            frame(frames, HexFormat.of().parseHex("01011000004500000000"), new byte[0], "69 completion has empty body");
            verify(frames.read() == -1, "no extra requests or invented ACK after completion");
        } finally { Files.deleteIfExists(sample.toPath()); }
    }
    static void wireRejected(File zip, byte[] replies, WallpaperWire.Stage forbidden, String label) throws Exception {
        List<WallpaperWire.Stage> stages = new ArrayList<>();
        rejected(() -> new WallpaperWire(new FragmentedInput(replies), new ByteArrayOutputStream())
            .transfer(zip, "4", "1", (stage, sent, total) -> stages.add(stage)), label);
        verify(!stages.contains(WallpaperWire.Stage.VERIFIED), label + " never reports VERIFIED");
        if (forbidden != WallpaperWire.Stage.VERIFIED)
            verify(!stages.contains(forbidden), label + " cannot advance past the missing or invalid ACK");
    }
    static void wireContracts(File directory, File zip) throws Exception {
        for (int size : new int[]{65535, 65536, 65537}) wireGolden(directory, size);
        List<WallpaperWire.Stage> stages = new ArrayList<>();
        new WallpaperWire(new FragmentedInput(concat(ACK_67, ACK_69, ACK_70)), new ByteArrayOutputStream())
            .transfer(zip, "4", "1", (stage, sent, total) -> stages.add(stage));
        verify(stages.get(stages.size() - 1) == WallpaperWire.Stage.VERIFIED, "real protocol VERIFY gates verified stage");
        wireRejected(zip, new byte[0], WallpaperWire.Stage.SENDING, "missing ACK 67");
        wireRejected(zip, ACK_67, WallpaperWire.Stage.WAITING_VERIFICATION, "missing ACK 69");
        wireRejected(zip, concat(ACK_67, ACK_69), WallpaperWire.Stage.VERIFIED, "missing ACK 70");
        wireRejected(zip, concat(ACK_69, ACK_70), WallpaperWire.Stage.SENDING, "ACK 69 cannot replace ACK 67");
        wireRejected(zip, concat(ACK_70, ACK_69, ACK_70), WallpaperWire.Stage.SENDING, "early ACK 70 cannot replace ACK 67");
        wireRejected(zip, concat(ACK_67, ACK_70, ACK_70), WallpaperWire.Stage.WAITING_VERIFICATION, "ACK 70 cannot replace ACK 69");
        wireRejected(zip, concat(ACK_67, ACK_70, ACK_69), WallpaperWire.Stage.WAITING_VERIFICATION, "ACK 69/70 reordered");
        wireRejected(zip, concat(ACK_67, ACK_67, ACK_69, ACK_70), WallpaperWire.Stage.WAITING_VERIFICATION, "duplicate ACK 67");
        wireRejected(zip, concat(ACK_67, ACK_69, ACK_69), WallpaperWire.Stage.VERIFIED, "duplicate ACK 69 cannot replace ACK 70");
        wireRejected(zip, concat(ACK_67, ACK_69, ACK_67), WallpaperWire.Stage.VERIFIED, "stale ACK 67 cannot replace ACK 70");
        for (int command : new int[]{0x44, 0x47}) {
            byte[] unknown = ACK_67.clone(); unknown[5] = (byte)command;
            wireRejected(zip, concat(unknown, ACK_69, ACK_70), WallpaperWire.Stage.SENDING, "unknown ACK command " + command);
        }
        wireRejected(zip, concat(HexFormat.of().parseHex("0102800000430000000a7b22636f6465223a317d"), ACK_69, ACK_70),
            WallpaperWire.Stage.SENDING, "numeric ACK code remains rejected in strict mode");
        for (int index : new int[]{0, 1, 2}) {
            byte[] wrong = ACK_67.clone(); wrong[index] = (byte)(index == 0 ? 2 : index == 1 ? 1 : 0x10);
            wireRejected(zip, concat(wrong, ACK_69, ACK_70), WallpaperWire.Stage.SENDING, "wrong fixed ACK header byte " + index);
        }
        wireRejected(zip, Arrays.copyOf(ACK_67, 9), WallpaperWire.Stage.SENDING, "truncated ACK header");
        wireRejected(zip, Arrays.copyOf(ACK_67, ACK_67.length - 1), WallpaperWire.Stage.SENDING, "truncated ACK body");
    }
    public static void main(String[] args) throws Exception {
        Context context = new Context(); NativeStore.Session first = session(1, 2, "owner", "TESTVIN"); NativeStore.current = first;
        Intent receipt = CouiWallpaperReceipt.verified(context, first, "123");
        verify(receipt != null && "123".equals(CouiWallpaperReceipt.using(first)), "verified status appears before cloud sync");
        verify(CouiWallpaperReceipt.consume(receipt, first, "123"), "one-time correct receipt");
        verify(!CouiWallpaperReceipt.consume(receipt, first, "123"), "receipt replay refused");
        CouiWallpaperReceipt.reconcile(first, Set.of("old"));
        verify("123".equals(CouiWallpaperReceipt.using(first)), "old cloud list cannot undo real verified");
        CouiWallpaperReceipt.reconcile(first, Set.of("123"));
        verify(CouiWallpaperReceipt.using(first) == null, "cloud confirmation retires temporary override");
        CouiWallpaperReceipt.reconcile(first, Set.of("456"));
        verify(CouiWallpaperReceipt.using(first) == null, "later cloud application remains authoritative");
        CouiWallpaperReceipt.verified(context, first, "123"); CouiWallpaperReceipt.deleted(first, "456");
        verify("123".equals(CouiWallpaperReceipt.using(first)), "other deletion keeps verified");
        CouiWallpaperReceipt.deleted(first, "123"); verify(CouiWallpaperReceipt.using(first) == null, "confirmed current deletion clears");
        CouiWallpaperReceipt.verified(context, first, "123"); CouiWallpaperReceipt.clear(first);
        verify(CouiWallpaperReceipt.using(first) == null, "default/new application clears override");
        receipt = CouiWallpaperReceipt.verified(context, first, "123");
        NativeStore.current = session(1, 3, "owner", "TESTVIN");
        verify(CouiWallpaperReceipt.using(first) == null, "native generation invalidates status");
        verify(!CouiWallpaperReceipt.consume(receipt, first, "123"), "late old generation receipt refused");
        NativeStore.current = first; receipt = CouiWallpaperReceipt.verified(context, first, "123");
        verify(!CouiWallpaperReceipt.consume(receipt, session(1, 2, "other-owner", "TESTVIN"), "123"), "same VIN different owner refused");
        NativeStore.changing = true; verify(CouiWallpaperReceipt.verified(context, first, "123") == null, "no receipt during commit"); NativeStore.changing = false;
        verify(!CouiWallpaperReceipt.consume(new Intent(), first, "123"), "forged empty receipt refused");
        CouiWallpaperReceipt.verified(context, first, ""); verify(CouiWallpaperReceipt.using(first) == null, "experiment does not leave permanent empty ID override");

        File directory = new File(args[0]); if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException("temp");
        String main = data(png(800, 480)), speed = data(png(240, 359));
        WallpaperLocalPackage.Request request = WallpaperLocalPackage.parse(metadata(800, 480, 240, 359).toString());
        WallpaperActivity.Spec spec = WallpaperLocalPackage.build(directory, request, main, speed, () -> {});
        File zip = new File(directory, spec.fileName);
        verify(spec.fileSize == zip.length() && spec.md5.matches("[0-9a-f]{32}"), "local package derives size and MD5 from actual bytes");
        try (ZipFile file = new ZipFile(zip)) { verify(file.size() == 2 && file.getEntry("2.png") != null && file.getEntry("1.png") != null, "two PNG slots packaged"); }
        verify(!new File(directory, "main-source.png").exists() && !new File(directory, "speed-source.png").exists(), "temporary decoded sources removed");
        WallpaperLocalPackage.Request one = WallpaperLocalPackage.parse(metadata(0, 0, 240, 359).put("fileName", "one.zip").toString());
        WallpaperLocalPackage.build(directory, one, "", speed, () -> {});
        try (ZipFile file = new ZipFile(new File(directory, "one.zip"))) { verify(file.size() == 1 && file.getEntry("1.png") != null, "speed-only package keeps slot 1"); }
        rejected(() -> WallpaperLocalPackage.parse(metadata(800, 0, 0, 0).toString()), "partial dimensions refused");
        rejected(() -> WallpaperLocalPackage.parse(metadata(0, 0, 0, 0).toString()), "empty images refused");
        rejected(() -> WallpaperLocalPackage.parse(metadata(800, 480, 0, 0).put("url", "https://oss-cfmoto-private.zeehoev.com/a.zip").toString()), "local builder cannot fetch remote URL");
        rejected(() -> WallpaperLocalPackage.build(directory, request, data(png(801, 480)), speed, () -> {}), "wrong pixel dimensions refused");
        byte[] corrupted = png(800, 480); corrupted[corrupted.length - 1] ^= 1;
        rejected(() -> WallpaperLocalPackage.build(directory, request, data(corrupted), speed, () -> {}), "bad PNG CRC refused");
        WallpaperLocalPackage.Request cancelled = WallpaperLocalPackage.parse(metadata(800, 480, 240, 359).put("fileName", "cancel.zip").toString());
        int[] calls = {0}; rejected(() -> WallpaperLocalPackage.build(directory, cancelled, main, speed, () -> { if (++calls[0] > 4) throw new IOException("cancelled/timeout"); }), "cancellation interrupts preparation");
        verify(!new File(directory, "cancel.zip").exists() && !new File(directory, "main-source.png").exists(), "cancel removes partial package and sources");
        spec = WallpaperLocalPackage.build(directory, request, main, speed, () -> {});
        wireContracts(directory, zip);
        WallpaperActivity.Spec noMac = WallpaperActivity.Spec.parse(new JSONObject().put("wallpaperNum", "4").put("displayWallpaperSet", "1")
            .put("wifiAddress", "v=1&action=9&modelid=1&ssid=TEST-CAR&pwd=fixture-pass").toString());
        verify(noMac.profile != null && !noMac.autoAvailable, "valid pairing without MAC allows manual path");
        System.out.println("Wallpaper native contracts: " + checks + " passed");
    }
}
