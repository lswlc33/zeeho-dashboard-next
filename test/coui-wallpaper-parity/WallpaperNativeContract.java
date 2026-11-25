package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.content.Intent;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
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
    static byte[] ack(int property, String body) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(out);
        byte[] json = body.getBytes(StandardCharsets.UTF_8);
        d.writeByte(WallpaperWire.VERSION); d.writeByte(WallpaperWire.CONTROL_ACK); d.writeInt(property); d.writeInt(json.length); d.write(json);
        return out.toByteArray();
    }
    static byte[] replies(boolean verify, boolean numeric) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String body = numeric ? "{\"code\":1}" : "{\"code\":\"1\"}";
        out.write(ack(WallpaperWire.INFO_ACK, body)); out.write(ack(WallpaperWire.COMPLETE_ACK, body));
        if (verify) out.write(ack(WallpaperWire.VERIFY, body)); return out.toByteArray();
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
        List<WallpaperWire.Stage> stages = new ArrayList<>();
        new WallpaperWire(new ByteArrayInputStream(replies(true, false)), new ByteArrayOutputStream()).transfer(zip, "4", "1", (stage, sent, total) -> stages.add(stage));
        verify(stages.get(stages.size()-1) == WallpaperWire.Stage.VERIFIED, "real protocol VERIFY gates verified stage");
        stages.clear(); rejected(() -> new WallpaperWire(new ByteArrayInputStream(replies(false, false)), new ByteArrayOutputStream()).transfer(zip, "4", "1", (stage, sent, total) -> stages.add(stage)), "missing VERIFY cannot succeed");
        verify(!stages.contains(WallpaperWire.Stage.VERIFIED), "complete ACK alone never shows verified");
        rejected(() -> new WallpaperWire(new ByteArrayInputStream(replies(true, true)), new ByteArrayOutputStream()).transfer(zip, "4", "1", null), "numeric ACK cannot fake string success code");
        WallpaperActivity.Spec noMac = WallpaperActivity.Spec.parse(new JSONObject().put("wallpaperNum", "4").put("displayWallpaperSet", "1")
            .put("wifiAddress", "v=1&action=9&modelid=1&ssid=TEST-CAR&pwd=fixture-pass").toString());
        verify(noMac.profile != null && !noMac.autoAvailable, "valid pairing without MAC allows manual path");
        System.out.println("Wallpaper native contracts: " + checks + " passed");
    }
}
