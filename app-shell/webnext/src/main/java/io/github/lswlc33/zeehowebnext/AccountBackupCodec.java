package io.github.lswlc33.zeehowebnext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 不依赖 Android 的有界严格 JSON；异常只含固定代码，绝不带输入凭据。 */
public final class AccountBackupCodec {
    public static final int MAX_ACCOUNTS = 20;
    public static final int MAX_TOKEN_LENGTH = 8192;
    public static final int MAX_USERID_LENGTH = 128;
    public static final int MAX_BACKUP_BYTES = 1024 * 1024;

    public static final class Entry {
        public final String token, userid;
        public Entry(String token, String userid) {
            this.token = checkedToken(token);
            this.userid = checkedUserid(userid, false);
        }
    }

    public static final class Invalid extends IllegalArgumentException {
        public final String code;
        Invalid(String code) { super(code); this.code = code; }
    }

    /** 单账号回退按凭据对选择来源；只在 token 相同时补 UID，防止跨缓存拼出别人的身份。 */
    static Entry legacySession(String raw, String nativeToken, String nativeUid) {
        Map<?, ?> session = Collections.emptyMap();
        if (raw != null && !raw.trim().isEmpty()) {
            Object parsed = parseStrict(raw, MAX_BACKUP_BYTES);
            if (!(parsed instanceof Map)) throw invalid("FIELDS");
            session = (Map<?, ?>) parsed;
        }
        Object tokenValue = session.get("token"), uidValue = session.get("profileUid");
        if (tokenValue != null && !(tokenValue instanceof String)) throw invalid("TOKEN");
        if (uidValue == null || "".equals(uidValue)) uidValue = session.get("uid");
        if (uidValue != null && !(uidValue instanceof String) && !(uidValue instanceof Number)) throw invalid("USERID");
        String token = tokenValue == null ? "" : (String) tokenValue;
        String uid = uidValue == null ? "" : checkedUserid(String.valueOf(uidValue), true);
        String localToken = nativeToken == null ? "" : nativeToken, localUid = nativeUid == null ? "" : nativeUid;
        if (token.trim().isEmpty()) return localToken.trim().isEmpty() ? null : new Entry(localToken, localUid);
        token = checkedToken(token);
        if (!localToken.trim().isEmpty() && token.equals(checkedToken(localToken))) {
            localUid = checkedUserid(localUid, true);
            if (!uid.isEmpty() && !localUid.isEmpty() && !uid.equals(localUid)) throw invalid("TOKEN_OWNER_CONFLICT");
            if (uid.isEmpty()) uid = localUid;
        }
        return new Entry(token, uid);
    }

    private AccountBackupCodec() { }

    public static List<Entry> decode(String text) {
        Object root = parseStrict(text, MAX_BACKUP_BYTES);
        boolean legacy = root instanceof Map;
        List<?> rows = legacy ? Collections.singletonList(root) : root instanceof List ? (List<?>) root : null;
        if (rows == null || rows.isEmpty() || rows.size() > MAX_ACCOUNTS) throw invalid("ACCOUNT_COUNT");
        List<Entry> out = new ArrayList<>();
        Map<String, String> owners = new LinkedHashMap<>();
        for (Object value : rows) {
            if (!(value instanceof Map)) throw invalid("FIELDS");
            Map<?, ?> row = (Map<?, ?>) value;
            String uidKey = legacy ? "userId" : "userid";
            if (row.size() != 2 || !row.containsKey("token") || !row.containsKey(uidKey)
                    || !(row.get("token") instanceof String) || !(row.get(uidKey) instanceof String)) throw invalid("FIELDS");
            Entry entry = new Entry((String) row.get("token"), (String) row.get(uidKey));
            String owner = owners.putIfAbsent(entry.token, entry.userid);
            if (owner != null && !owner.equals(entry.userid)) throw invalid("TOKEN_OWNER_CONFLICT");
            boolean duplicate = false;
            for (Entry old : out) if (old.token.equals(entry.token) && old.userid.equals(entry.userid)) duplicate = true;
            if (!duplicate) out.add(entry);
        }
        return Collections.unmodifiableList(out);
    }

    public static String encode(List<Entry> entries) {
        if (entries == null || entries.isEmpty() || entries.size() > MAX_ACCOUNTS) throw invalid("ACCOUNT_COUNT");
        StringBuilder out = new StringBuilder("[");
        for (Entry entry : entries) {
            if (out.length() > 1) out.append(',');
            out.append("{\"token\":").append(quote(checkedToken(entry.token)))
                .append(",\"userid\":").append(quote(checkedUserid(entry.userid, false))).append('}');
        }
        String text = out.append(']').toString();
        decode(text);
        return text;
    }

    static String checkedToken(String token) {
        if (token == null || token.length() > MAX_TOKEN_LENGTH || token.indexOf('\r') >= 0
                || token.indexOf('\n') >= 0 || token.indexOf('\0') >= 0) throw invalid("TOKEN");
        utf8(token, MAX_TOKEN_LENGTH * 4);
        String clean = token.trim().replaceFirst("(?i)^bearer\\s+", "").trim();
        if (clean.isEmpty()) throw invalid("TOKEN");
        return clean;
    }

    static String checkedUserid(String uid, boolean allowEmpty) {
        if (uid == null || uid.length() > MAX_USERID_LENGTH || (!allowEmpty && uid.trim().isEmpty())) throw invalid("USERID");
        for (int i = 0; i < uid.length(); i++) if (uid.charAt(i) < 32 || uid.charAt(i) == 127) throw invalid("USERID");
        utf8(uid, MAX_USERID_LENGTH * 4);
        return uid;
    }

    static Object parseStrict(String text, int limit) {
        return parseStrict(text, limit, 100000);
    }

    static Object parseStrict(String text, int limit, int maxNodes) {
        utf8(text, limit);
        Parser parser = new Parser(text, maxNodes);
        Object value = parser.value(0);
        parser.space();
        if (parser.at != text.length()) throw invalid("JSON");
        return value;
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"' || ch == '\\') out.append('\\').append(ch);
            else if (ch < 32) out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
            else out.append(ch);
        }
        return out.append('"').toString();
    }

    private static void utf8(String text, int limit) {
        if (text == null || text.length() > limit) throw invalid("SIZE");
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch < 128) bytes++;
            else if (ch < 2048) bytes += 2;
            else if (Character.isHighSurrogate(ch)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) throw invalid("UNICODE");
                bytes += 4;
            } else if (Character.isLowSurrogate(ch)) throw invalid("UNICODE");
            else bytes += 3;
            if (bytes > limit) throw invalid("SIZE");
        }
    }

    static Invalid invalid(String code) { return new Invalid(code); }

    private static final class Parser {
        final String text;
        final int maxNodes;
        int at, nodes;
        Parser(String text, int maxNodes) { this.text = text; this.maxNodes = maxNodes; }
        void space() { while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++; }
        boolean take(char ch) { space(); if (at < text.length() && text.charAt(at) == ch) { at++; return true; } return false; }
        void need(char ch) { if (!take(ch)) throw invalid("JSON"); }
        Object value(int depth) {
            if (depth > 32 || ++nodes > maxNodes) throw invalid("SIZE");
            space();
            if (at == text.length()) throw invalid("JSON");
            char ch = text.charAt(at);
            if (ch == '"') return string();
            if (take('{')) {
                Map<String, Object> out = new LinkedHashMap<>();
                if (take('}')) return out;
                do {
                    String key = string(); need(':');
                    if (out.containsKey(key)) throw invalid("DUPLICATE_KEY");
                    out.put(key, value(depth + 1));
                    if (take('}')) return out;
                    need(',');
                } while (true);
            }
            if (take('[')) {
                List<Object> out = new ArrayList<>();
                if (take(']')) return out;
                do { out.add(value(depth + 1)); if (take(']')) return out; need(','); } while (true);
            }
            for (String literal : new String[]{"true", "false", "null"}) {
                if (text.startsWith(literal, at)) { at += literal.length(); return "null".equals(literal) ? null : Boolean.valueOf(literal); }
            }
            int start = at;
            if (at < text.length() && text.charAt(at) == '-') at++;
            if (at >= text.length()) throw invalid("JSON");
            if (text.charAt(at) == '0') at++;
            else { if (text.charAt(at) < '1' || text.charAt(at) > '9') throw invalid("JSON"); digits(); }
            if (at < text.length() && text.charAt(at) == '.') { at++; int before = at; digits(); if (at == before) throw invalid("JSON"); }
            if (at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
                at++; if (at < text.length() && (text.charAt(at) == '+' || text.charAt(at) == '-')) at++;
                int before = at; digits(); if (at == before) throw invalid("JSON");
            }
            try { return new java.math.BigDecimal(text.substring(start, at)); } catch (NumberFormatException bad) { throw invalid("JSON"); }
        }
        void digits() { while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') at++; }
        String string() {
            need('"'); StringBuilder out = new StringBuilder();
            while (at < text.length()) {
                char ch = text.charAt(at++);
                if (ch == '"') { String result = out.toString(); utf8(result, 2 * 1024 * 1024); return result; }
                if (ch < 32) throw invalid("JSON");
                if (ch == '\\') {
                    if (at == text.length()) throw invalid("JSON");
                    switch (text.charAt(at++)) {
                        case '"': ch = '"'; break; case '\\': ch = '\\'; break; case '/': ch = '/'; break;
                        case 'b': ch = '\b'; break; case 'f': ch = '\f'; break; case 'n': ch = '\n'; break;
                        case 'r': ch = '\r'; break; case 't': ch = '\t'; break;
                        case 'u':
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                if (at == text.length()) throw invalid("JSON");
                                int digit = "0123456789abcdef".indexOf(Character.toLowerCase(text.charAt(at++)));
                                if (digit < 0) throw invalid("JSON"); code = code * 16 + digit;
                            }
                            ch = (char) code; break;
                        default: throw invalid("JSON");
                    }
                }
                out.append(ch);
            }
            throw invalid("JSON");
        }
    }
}
