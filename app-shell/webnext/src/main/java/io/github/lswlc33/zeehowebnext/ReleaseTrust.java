package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

/** 更新认证独立于账号：镜像只是传输方，发布证书才是唯一信任来源。 */
final class ReleaseTrust {
    static final String MANIFEST = "release-manifest.json";
    static final String KEY_ID = "a7c07850e5f23509cd161ddbccdde87319d43bc33038f7a991b39073fc00d86d";
    static final String CERT_SHA256 = "98ec534d668f192ebbafd210dad28ef84c673da9efe9e7d754cf4399d7bf32ea";
    static final String SPKI = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA0Z3V1aFZ8gpsaGWOsOb9cHbOqb5H4OcCmPUtjoJn5t7m1rsSkfSRa/tZsVcqsQ9bf4Ki58DnxVaWuBuZ6ohx6vOvgN6V9zfHp2bhG3a9qx4y/75pDmzJ1qNgcI1voqgcak+SQeP95GC4U7BYoxc6Up85qnCWVkWXvJSFwDCNjgj9JX/rLf30s/IoiP9fTs84pAoVN3YL0sZqy1sIsoViuXrbUA31iHeO4VRw0hgTPys0lCcnx1gvUase4dwV3LNHCy+gCk0WxrT3W5MznRZUdVQeejPv2GCyUHebzgiTlus0fTase6lvR74D6qinlnMwOaMluqsMgeRoi+g7khzoFwIDAQAB";
    static final int MAX_MANIFEST = 72 * 1024;
    static final long MAX_APK = 30L * 1024 * 1024;
    static final long MAX_ASSET = 8L * 1024 * 1024;
    private static final String PREFS = "release_trust_v1";
    private static final Set<String> PATHS = new HashSet<>(Arrays.asList(
        "index.html", "mock.json", "version.json", "manifest.webmanifest", "sw.js", "icons/favicon-32.png",
        "icons/icon-192.png", "icons/icon-512.png", "icons/icon-maskable-512.png", "icons/apple-touch-icon.png",
        "theme.LICENSE.txt", "app/version.json", "app/zeehowebnext.apk"));
    private ReleaseTrust() { }

    static final class Asset {
        final String path, sha256;
        final long size;
        Asset(String path, long size, String sha256) { this.path = path; this.size = size; this.sha256 = sha256; }
    }
    static final class Manifest {
        final String envelope, digest, build, panelVersion, apkName, notes;
        final long sequence, apkCode;
        final Map<String, Asset> assets;
        Manifest(String envelope, String digest, JSONObject payload, Map<String, Asset> assets) throws IOException {
            this.envelope = envelope; this.digest = digest; this.assets = Collections.unmodifiableMap(assets);
            sequence = integer(payload, "sequence", 1, 9_007_199_254_740_991L);
            JSONObject panel = payload.optJSONObject("panel"), apk = payload.optJSONObject("apk");
            if (panel == null || apk == null) throw invalid("missing release metadata");
            build = text(panel, "build", 80); panelVersion = text(panel, "version", 32);
            if (!build.matches("[0-9A-Za-z .:_-]+") || !panelVersion.matches("[0-9]+(?:\\.[0-9]+){1,3}")) throw invalid("invalid panel version");
            apkCode = integer(apk, "versionCode", 1, Integer.MAX_VALUE);
            apkName = text(apk, "versionName", 32);
            notes = text(apk, "notes", 4096);
            if (!"app/zeehowebnext.apk".equals(apk.optString("path"))) throw invalid("invalid APK path");
            for (String path : Arrays.asList("index.html", "mock.json", "version.json", "app/version.json", "app/zeehowebnext.apk")) asset(path);
        }
        Asset asset(String path) throws IOException {
            Asset asset = assets.get(path);
            if (asset == null) throw invalid("asset not advertised: " + path);
            return asset;
        }
    }
    static Manifest verify(String envelope) throws IOException {
        try {
            if (envelope == null || envelope.getBytes(StandardCharsets.UTF_8).length > MAX_MANIFEST) throw invalid("manifest limit");
            JSONObject outer = new JSONObject(envelope);
            if (integer(outer, "schema", 1, 1) != 1 || !KEY_ID.equals(outer.optString("keyId"))) throw invalid("unknown publisher");
            byte[] payloadBytes = decode(text(outer, "payload", 65536));
            if (payloadBytes.length > 48 * 1024) throw invalid("payload limit");
            byte[] sig = decode(text(outer, "signature", 1024));
            PublicKey key = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decode(SPKI)));
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key); verifier.update(payloadBytes);
            if (!verifier.verify(sig)) throw invalid("publisher signature mismatch");
            String bytes = new String(payloadBytes, StandardCharsets.UTF_8);
            JSONObject payload = new JSONObject(bytes);
            if (!bytes.equals(canonical(payload))) throw invalid("noncanonical payload");
            JSONArray list = payload.optJSONArray("assets");
            if (list == null || list.length() != PATHS.size()) throw invalid("asset list limit");
            Map<String, Asset> assets = new LinkedHashMap<>();
            String previous = "";
            for (int i = 0; i < list.length(); i++) {
                JSONObject a = list.optJSONObject(i);
                if (a == null) throw invalid("invalid asset");
                String path = text(a, "path", 100), sha = text(a, "sha256", 64);
                if (!allowedPath(path) || previous.compareTo(path) >= 0 || !sha.matches("[0-9a-f]{64}")) throw invalid("invalid asset path/hash/order");
                long size = integer(a, "size", 1, path.endsWith(".apk") ? MAX_APK : MAX_ASSET);
                assets.put(path, new Asset(path, size, sha)); previous = path;
            }
            return new Manifest(envelope, hash(payloadBytes), payload, assets);
        } catch (IOException e) { throw e; }
        catch (Exception e) { throw invalid("malformed manifest"); }
    }
    static boolean allowedPath(String path) { return PATHS.contains(path); }
    static Manifest fetch(Context c, String primary) throws IOException {
        String body = RemoteSources.fetchTextRace(primary, MANIFEST + "?_=" + System.currentTimeMillis(), MAX_MANIFEST,
            candidate -> { try { Manifest m = verify(candidate); checkRollback(c, m); return true; } catch (IOException e) { return false; } });
        Manifest m = verify(body); accept(c, m); return m;
    }
    static synchronized void checkRollback(Context c, Manifest m) throws IOException {
        android.content.SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long high = p.getLong("sequence", 0);
        if (m.sequence < high || (m.sequence == high && !m.digest.equals(p.getString("digest", "")))) throw invalid("release replay/rollback");
        if (m.apkCode < p.getLong("apkCode", 0)) throw invalid("APK version rollback");
        String oldBuild = p.getString("build", ""), oldVersion = p.getString("panelVersion", "");
        if (!oldVersion.isEmpty() && compareVersions(m.panelVersion, oldVersion) < 0) throw invalid("panel version rollback");
        if (!oldBuild.isEmpty() && m.build.compareTo(oldBuild) < 0) throw invalid("panel build rollback");
    }
    static synchronized void accept(Context c, Manifest m) throws IOException {
        checkRollback(c, m);
        if (!c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("sequence", m.sequence)
            .putString("digest", m.digest).putLong("apkCode", m.apkCode).putString("build", m.build)
            .putString("panelVersion", m.panelVersion).commit()) throw invalid("cannot persist trust checkpoint");
    }
    private static int compareVersions(String a, String b) {
        String[] aa = a.split("\\."), bb = b.split("\\.");
        for (int i = 0; i < Math.max(aa.length, bb.length); i++) {
            long x = i < aa.length ? Long.parseLong(aa[i]) : 0, y = i < bb.length ? Long.parseLong(bb[i]) : 0;
            if (x != y) return Long.compare(x, y);
        }
        return 0;
    }
    static void verifyFile(Manifest manifest, String path, File file) throws IOException {
        Asset a = manifest.asset(path);
        if (!file.isFile() || java.nio.file.Files.isSymbolicLink(file.toPath()) || file.length() != a.size) throw invalid("asset size mismatch: " + path);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(file)) {
                byte[] buffer = new byte[16384]; int count; long read = 0;
                while ((count = in.read(buffer)) != -1) { read += count; if (read > a.size) throw invalid("asset limit"); digest.update(buffer, 0, count); }
            }
            if (!a.sha256.equals(hex(digest.digest()))) throw invalid("asset hash mismatch: " + path);
        } catch (GeneralSecurityException e) { throw invalid("SHA-256 unavailable"); }
    }
    static String hash(byte[] bytes) throws IOException {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (GeneralSecurityException e) { throw invalid("SHA-256 unavailable"); }
    }
    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }
    private static byte[] decode(String text) throws IOException {
        try { byte[] b = Base64.getDecoder().decode(text); if (!Base64.getEncoder().encodeToString(b).equals(text)) throw invalid("invalid base64"); return b; }
        catch (IllegalArgumentException e) { throw invalid("invalid base64"); }
    }
    private static long integer(JSONObject j, String key, long min, long max) throws IOException {
        Object value = j.opt(key);
        if (!(value instanceof Number)) throw invalid("invalid integer: " + key);
        double d = ((Number) value).doubleValue(); long n = ((Number) value).longValue();
        if (d != n || n < min || n > max) throw invalid("integer range: " + key); return n;
    }
    private static String text(JSONObject j, String key, int max) throws IOException {
        Object v = j.opt(key);
        if (!(v instanceof String) || ((String) v).isEmpty() || ((String) v).length() > max) throw invalid("invalid text: " + key); return (String) v;
    }
    // 固定 UTF-8 canonical：对象键排序，整数十进制，无空白；双方都拒绝非标准编码。
    static String canonical(Object value) throws IOException {
        if (value instanceof JSONObject) {
            JSONObject j = (JSONObject) value; List<String> keys = new ArrayList<>();
            Iterator<String> it = j.keys(); while (it.hasNext()) keys.add(it.next()); Collections.sort(keys);
            StringBuilder out = new StringBuilder("{");
            for (String k : keys) { if (out.length() > 1) out.append(','); out.append(quote(k)).append(':').append(canonical(j.opt(k))); }
            return out.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray a = (JSONArray) value; StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < a.length(); i++) { if (i > 0) out.append(','); out.append(canonical(a.opt(i))); } return out.append(']').toString();
        }
        if (value instanceof String) return quote((String) value);
        if (value instanceof Number) { double d = ((Number) value).doubleValue(); long n = ((Number) value).longValue(); if (d != n || Math.abs(d) > 9_007_199_254_740_991L) throw invalid("noninteger canonical number"); return Long.toString(n); }
        if (value instanceof Boolean) return value.toString();
        if (value == null || value == JSONObject.NULL) return "null";
        throw invalid("invalid canonical value");
    }
    private static String quote(String value) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default: if (c < 32) out.append(String.format(Locale.ROOT, "\\u%04x", (int)c)); else out.append(c);
            }
        }
        return out.append('"').toString();
    }
    private static IOException invalid(String reason) { return new IOException("release_authentication_failed: " + reason); }
}
