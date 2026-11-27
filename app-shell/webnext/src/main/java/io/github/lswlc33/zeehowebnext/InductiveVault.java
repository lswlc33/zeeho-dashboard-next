package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.system.Os;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** 原生私有物料保险库；缺文件才是空，损坏/凭据变化/Keystore 失效必须显式报错。 */
final class InductiveVault {
    private static final Object LOCK = new Object();
    private static final String KEY_ALIAS = "zeehowebnext_inductive_vault_v1";
    private static final String[] RECORD_KEYS = {"version", "credentialDigest", "vehicle"};
    static final int MAX_FILE_BYTES = 32 * 1024;

    private InductiveVault() { }

    static InductiveVehicle read(Context c, NativeStore.Session session) throws Exception {
        synchronized (LOCK) {
            Scope scope = scope(session);
            File file = file(c, scope);
            // 未完成的首次写入也不是「从未配对」；保留原件，等用户显式忘记或原生重新拉取。
            if (!file.exists()) {
                if (temporary(file).exists()) throw new IOException("inductive_vault_incomplete");
                return null;
            }
            byte[] envelope = readBounded(file);
            Crypto.checkEnvelope(envelope);
            byte[] plain = Crypto.open(key(false), scope.aad, envelope);
            try {
                JSONObject record = strictJson(plain);
                InductiveVehicle.requireKeys(record, RECORD_KEYS, true);
                if (InductiveVehicle.integer(record.opt("version")) != 1) throw corrupt();
                Object digest = record.opt("credentialDigest");
                if (!(digest instanceof String) || !((String) digest).matches("[0-9a-f]{64}")) throw corrupt();
                if (!MessageDigest.isEqual(scope.credentialDigest.getBytes(StandardCharsets.US_ASCII),
                        ((String) digest).getBytes(StandardCharsets.US_ASCII))) {
                    throw new GeneralSecurityException("inductive_vault_credentials_changed");
                }
                return InductiveVehicle.restore(record.optJSONObject("vehicle"), scope.vin, scope.ownerId, scope.ownerUid);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    static void save(Context c, NativeStore.Session session, InductiveVehicle vehicle) throws Exception {
        synchronized (LOCK) {
            Scope scope = scope(session);
            if (vehicle == null || !scope.vin.equals(vehicle.vin)
                    || !scope.ownerId.equals(vehicle.ownerId) || !scope.ownerUid.equals(vehicle.ownerUid)) {
                throw new IllegalArgumentException("inductive_vault_scope_mismatch");
            }
            File file = file(c, scope);
            // 不保存 Bearer 原文；同 VIN/车主更换 token 后旧物料不能被当成新凭据继续使用。
            JSONObject record = new JSONObject().put("version", 1)
                .put("credentialDigest", scope.credentialDigest).put("vehicle", vehicle.storageJson());
            byte[] plain = utf8(record.toString());
            try {
                byte[] envelope = Crypto.seal(key(true), scope.aad, plain);
                atomicWrite(file, envelope);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    /** Prepare a fresh destination-key envelope without touching an existing vault. Imported ownership is untrusted until cloud refresh. */
    static String prepareMigration(Context c, NativeStore.Session session, JSONObject row, File output) throws Exception {
        synchronized (LOCK) {
            Scope scope=scope(session);
            JSONObject copy=new JSONObject(row.toString()).put("ownerId",scope.ownerId).put("ownerUid",scope.ownerUid)
                .put("ownerVerified",false);
            InductiveVehicle vehicle=InductiveVehicle.restore(copy,scope.vin,scope.ownerId,scope.ownerUid);
            JSONObject record=new JSONObject().put("version",1).put("credentialDigest",scope.credentialDigest).put("vehicle",vehicle.storageJson());
            byte[] plain=utf8(record.toString());
            try { atomicWrite(output,Crypto.seal(key(true),scope.aad,plain)); }
            finally { Arrays.fill(plain,(byte)0); }
            return scope.fileName;
        }
    }

    static void forget(Context c, NativeStore.Session session) throws Exception {
        synchronized (LOCK) {
            File file = file(c, scope(session));
            deleteRecord(file);
            deleteRecord(temporary(file));
            // Keystore 密钥属于整个原生保险库，忘记一辆车不能破坏其他 VIN 的物料。
        }
    }

    static final class Scope {
        final String vin, ownerId, ownerUid, credentialDigest, fileName;
        final byte[] aad;

        private Scope(String vin, String ownerId, String ownerUid, String credentialDigest) throws Exception {
            this.vin = vin;
            this.ownerId = ownerId;
            this.ownerUid = ownerUid;
            this.credentialDigest = credentialDigest;
            // 长度前缀防 ID 中分隔符产生歧义，完整 VIN 防 hashCode 碰撞；不使用网页当前账号。
            aad = utf8("inductive-vault-v1:" + part(ownerId) + part(ownerUid) + part(vin));
            fileName = "inductive-" + digest(aad) + ".vault";
        }
    }

    static Scope scope(NativeStore.Session session) throws Exception {
        if (session == null) throw new IllegalArgumentException("inductive_vault_session_missing");
        String ownerId = InductiveVehicle.checkedIdentity(session.vehicleAccountId, "owner_id", 256, false);
        String ownerUid = InductiveVehicle.checkedIdentity(session.vehicleUid, "owner_uid", 256, false);
        String vin = InductiveVehicle.checkedIdentity(session.vin, "vin", 128, false);
        String token = session.vehicleToken;
        if (token == null || token.isEmpty() || token.length() > 8192) {
            throw new IllegalArgumentException("inductive_vault_credential_missing");
        }
        for (int i = 0; i < token.length(); i++) if (Character.isISOControl(token.charAt(i))) {
            throw new IllegalArgumentException("inductive_vault_credential_invalid");
        }
        byte[] bytes = utf8(token);
        try {
            if (bytes.length > 8192) throw new IllegalArgumentException("inductive_vault_credential_invalid");
            return new Scope(vin, ownerId, ownerUid, digest(bytes));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static String part(String text) { return text.length() + ":" + text; }

    private static String digest(byte[] bytes) throws GeneralSecurityException {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder text = new StringBuilder(64);
        for (byte b : hash) text.append("0123456789abcdef".charAt((b & 255) >>> 4))
            .append("0123456789abcdef".charAt(b & 15));
        return text.toString();
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(KEY_ALIAS)) {
                Key existing = store.getKey(KEY_ALIAS, null);
                if (!(existing instanceof SecretKey)) throw new GeneralSecurityException();
                return (SecretKey) existing;
            }
            // 读旧记录绝不生成新密钥；恢复/迁机缺原 Keystore 只能原生重新拉取，不能伪装为空。
            if (!create) throw new GeneralSecurityException("inductive_vault_key_missing");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
            return generator.generateKey();
        } catch (Exception unavailable) {
            throw new GeneralSecurityException("inductive_vault_keystore_unavailable");
        }
    }

    private static File file(Context c, Scope scope) throws IOException {
        if (c == null) throw new IOException("inductive_vault_context_missing");
        // Keystore 不随备份迁移；物料也放 noBackup 的私有目录，不借网页 KV 或外置文件做降级。
        File directory = c.getNoBackupFilesDir();
        if (directory == null || !directory.isDirectory()) throw new IOException("inductive_vault_directory_unavailable");
        return new File(directory, scope.fileName);
    }

    private static File temporary(File file) { return new File(file.getPath() + ".new"); }

    private static byte[] readBounded(File file) throws IOException {
        if (!file.isFile() || file.length() > MAX_FILE_BYTES) throw corrupt();
        try (FileInputStream in = new FileInputStream(file);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048];
            for (int count; (count = in.read(buffer)) != -1;) {
                if (bytes.size() > MAX_FILE_BYTES - count) throw corrupt();
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw corrupt();
        }
    }

    private static void atomicWrite(File file, byte[] bytes) throws IOException {
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("inductive_vault_size");
        File temp = temporary(file);
        FileOutputStream out = null;
        boolean started = false, committed = false;
        try {
            if (file.exists() && !file.isFile()) throw new IOException();
            out = new FileOutputStream(temp);
            started = true;
            out.write(bytes);
            out.getFD().sync();
            out.close();
            out = null;
            // 同目录原子 rename 在 fsync 之后才执行；任何前置失败均保留完整旧文件。
            Os.rename(temp.getAbsolutePath(), file.getAbsolutePath());
            committed = true;
        } catch (Exception failure) {
            throw new IOException("inductive_vault_write_failed");
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) { }
            if (started && !committed && temp.isFile()) temp.delete();
        }
    }

    private static void deleteRecord(File file) throws IOException {
        if (file.exists() && (!file.isFile() || !file.delete())) throw new IOException("inductive_vault_forget_failed");
    }

    /** 仅加密容器 helper 可用普通 JCE 离线测；生产入口仍只接受真实 Android Keystore。 */
    static final class Crypto {
        private static final byte[] MAGIC = {0x5a, 0x49, 0x56, 0x01};
        private static final int NONCE_BYTES = 12, TAG_BITS = 128;
        private static final int OVERHEAD = MAGIC.length + NONCE_BYTES + TAG_BITS / 8;

        private Crypto() { }

        static byte[] seal(SecretKey key, byte[] aad, byte[] plain) throws GeneralSecurityException {
            if (key == null || aad == null || aad.length == 0 || plain == null
                    || plain.length == 0 || plain.length > MAX_FILE_BYTES - OVERHEAD) throw size();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            // nonce 必须由 Cipher 生成；它与未知的车机 device_id/LTK 完全无关。
            cipher.init(Cipher.ENCRYPT_MODE, key);
            cipher.updateAAD(aad);
            byte[] nonce = cipher.getIV();
            if (nonce == null || nonce.length != NONCE_BYTES) throw size();
            byte[] encrypted = cipher.doFinal(plain);
            byte[] envelope = new byte[MAGIC.length + NONCE_BYTES + encrypted.length];
            System.arraycopy(MAGIC, 0, envelope, 0, MAGIC.length);
            System.arraycopy(nonce, 0, envelope, MAGIC.length, NONCE_BYTES);
            System.arraycopy(encrypted, 0, envelope, MAGIC.length + NONCE_BYTES, encrypted.length);
            return envelope;
        }

        static byte[] open(SecretKey key, byte[] aad, byte[] envelope) throws GeneralSecurityException {
            checkEnvelope(envelope);
            if (key == null || aad == null || aad.length == 0) throw size();
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS,
                    Arrays.copyOfRange(envelope, MAGIC.length, MAGIC.length + NONCE_BYTES)));
                cipher.updateAAD(aad);
                return cipher.doFinal(envelope, MAGIC.length + NONCE_BYTES,
                    envelope.length - MAGIC.length - NONCE_BYTES);
            } catch (GeneralSecurityException invalid) {
                throw new GeneralSecurityException("inductive_vault_authentication_failed");
            }
        }

        static void checkEnvelope(byte[] envelope) throws GeneralSecurityException {
            if (envelope == null || envelope.length <= OVERHEAD || envelope.length > MAX_FILE_BYTES) throw size();
            for (int i = 0; i < MAGIC.length; i++) if (envelope[i] != MAGIC[i]) throw size();
        }

        private static GeneralSecurityException size() { return new GeneralSecurityException("inductive_vault_corrupt_or_size"); }
    }

    static byte[] utf8(String text) throws IOException {
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(text));
            byte[] result = new byte[bytes.remaining()];
            bytes.get(result);
            return result;
        } catch (Exception invalid) { throw corrupt(); }
    }

    static JSONObject strictJson(byte[] bytes) throws IOException {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_FILE_BYTES) throw corrupt();
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
            // Android JSONObject 本身宽松：必须先拒绝重复键、尾随内容、单引号和坏 Unicode。
            new StrictJson(text).check();
            return new JSONObject(text);
        } catch (Exception invalid) { throw corrupt(); }
    }

    private static IOException corrupt() { return new IOException("inductive_vault_corrupt"); }

    /** 存储 schema 只含对象/字符串/布尔/整数；数组、null、小数等没有合法字段，直接拒绝。 */
    private static final class StrictJson {
        private final String text;
        private int at;

        StrictJson(String text) { this.text = text; }

        void check() throws IOException {
            whitespace();
            object(0);
            whitespace();
            if (at != text.length()) throw corrupt();
        }

        private void object(int depth) throws IOException {
            if (depth > 4) throw corrupt();
            expect('{');
            whitespace();
            Set<String> keys = new HashSet<>();
            if (take('}')) return;
            do {
                whitespace();
                String key = string();
                if (key.length() > 64 || !keys.add(key)) throw corrupt();
                whitespace();
                expect(':');
                whitespace();
                if (peek() == '{') object(depth + 1);
                else if (peek() == '"') string();
                else if (peek() == 't') literal("true");
                else if (peek() == 'f') literal("false");
                else number();
                whitespace();
                if (take('}')) return;
                expect(',');
            } while (true);
        }

        private String string() throws IOException {
            expect('"');
            StringBuilder result = new StringBuilder();
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') {
                    utf8(result.toString());
                    return result.toString();
                }
                if (c < 32) throw corrupt();
                if (c != '\\') { result.append(c); continue; }
                if (at >= text.length()) throw corrupt();
                char escape = text.charAt(at++);
                switch (escape) {
                    case '"': case '\\': case '/': result.append(escape); break;
                    case 'b': result.append('\b'); break;
                    case 'f': result.append('\f'); break;
                    case 'n': result.append('\n'); break;
                    case 'r': result.append('\r'); break;
                    case 't': result.append('\t'); break;
                    case 'u':
                        if (text.length() - at < 4) throw corrupt();
                        int value = 0;
                        for (int i = 0; i < 4; i++) {
                            char hex = text.charAt(at++);
                            int digit = hex >= '0' && hex <= '9' ? hex - '0'
                                : hex >= 'a' && hex <= 'f' ? hex - 'a' + 10
                                : hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                            if (digit < 0) throw corrupt();
                            value = value * 16 + digit;
                        }
                        result.append((char) value);
                        break;
                    default: throw corrupt();
                }
            }
            throw corrupt();
        }

        private void number() throws IOException {
            take('-');
            if (take('0')) return;
            char first = peek();
            if (first < '1' || first > '9') throw corrupt();
            at++;
            while (peek() >= '0' && peek() <= '9') at++;
        }

        private void literal(String expected) throws IOException {
            if (!text.startsWith(expected, at)) throw corrupt();
            at += expected.length();
        }

        private char peek() { return at < text.length() ? text.charAt(at) : (char) 0; }
        private boolean take(char c) { if (peek() != c) return false; at++; return true; }
        private void expect(char c) throws IOException { if (!take(c)) throw corrupt(); }
        private void whitespace() {
            while (at < text.length() && (text.charAt(at) == ' ' || text.charAt(at) == '\n'
                    || text.charAt(at) == '\r' || text.charAt(at) == '\t')) at++;
        }
    }
}
