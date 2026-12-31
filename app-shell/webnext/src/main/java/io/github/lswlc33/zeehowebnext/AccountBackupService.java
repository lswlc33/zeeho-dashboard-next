package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Recovery 的后台服务：调用方先撤销旧网页与在途写回，再由串行 worker 调用。 */
public final class AccountBackupService {
    private static final String KEY = "zeeho.accounts.v1", TOKEN = "zeeho.token", CLEARED = "zeeho.session.cleared.v1";
    public enum Status { READY, EMPTY, STORAGE_BROKEN, POOL_BROKEN, MISSING_USER_ID, INVALID_INPUT, TOKEN_OWNER_CONFLICT,
        CAPACITY, STALE, POLICY_REQUIRED, COMMITTED, COMMITTED_SYNC_PENDING }
    /** KEEP 保留本地已有项（无本地项取输入首项）；REPLACE 按输入顺序取最后凭据。 */
    public enum Policy { KEEP_EXISTING, REPLACE_EXISTING }

    /** 可交给 UI 的身份摘要，不包含凭据；备注也不读取，避免用户将 token 填进备注导致泄漏。 */
    public static final class Account {
        public final String id, userid;
        public final boolean active;
        Account(String id, String userid, boolean active) { this.id = id; this.userid = userid; this.active = active; }
    }
    public static final class Snapshot {
        public final Status status;
        public final List<Account> accounts;
        public final int count;
        public final String activeId;
        private final String raw, tokenRaw, clearedRaw;
        private final long revision;
        private final AccountBackupService owner;
        Snapshot(AccountBackupService owner, Status status, List<Account> accounts, String activeId,
                 String raw, String tokenRaw, String clearedRaw, long revision) {
            this.owner = owner; this.status = status; this.accounts = Collections.unmodifiableList(accounts);
            this.count = accounts.size();
            this.activeId = activeId; this.raw = raw; this.tokenRaw = tokenRaw; this.clearedRaw = clearedRaw; this.revision = revision;
        }
    }
    public static final class ExportResult {
        public final Status status;
        /** 敏感字段：只用于用户主动复制/保存，不放进日志或 Intent。 */
        public final String json;
        public final int count;
        ExportResult(Status status, String json, int count) { this.status = status; this.json = json; this.count = count; }
    }
    public static final class Preview {
        public final Status status;
        public final List<String> userids, replacementUserids;
        public final int count, added, unchanged;
        public final boolean requiresPolicy;
        private final Snapshot before;
        private final List<AccountBackupCodec.Entry> entries;
        Preview(Status status, Snapshot before, List<AccountBackupCodec.Entry> entries,
                List<String> ids, List<String> conflicts, int added, int unchanged) {
            this.status = status; this.before = before; this.entries = entries;
            this.userids = Collections.unmodifiableList(ids); this.replacementUserids = Collections.unmodifiableList(conflicts);
            this.count = ids.size(); this.added = added; this.unchanged = unchanged; this.requiresPolicy = !conflicts.isEmpty();
        }
    }
    public static final class ApplyResult {
        public final Status status;
        public final boolean committed, nativeSynced;
        ApplyResult(Status status, boolean committed, boolean nativeSynced) {
            this.status = status; this.committed = committed; this.nativeSynced = nativeSynced;
        }
    }

    private final Context context;
    public AccountBackupService(Context context) { this.context = context.getApplicationContext(); }
    private static void worker() {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("BACKGROUND_WORKER_REQUIRED");
    }

    public Snapshot snapshot() {
        worker();
        PanelStore.ReadState pool = PanelStore.readState(context, KEY);
        PanelStore.ReadState token = PanelStore.readState(context, TOKEN);
        PanelStore.ReadState cleared = PanelStore.readState(context, CLEARED);
        Status status = !pool.available || !token.available || !cleared.available ? Status.STORAGE_BROKEN
            : pool.revision != token.revision || pool.revision != cleared.revision ? Status.STALE : Status.READY;
        List<Account> accounts = new ArrayList<>(); String active = "";
        if (status == Status.READY) {
            try {
                JSONObject doc = document(pool.value); active = doc.getString("active");
                JSONArray rows = doc.getJSONArray("accounts");
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i);
                    accounts.add(new Account(row.getString("id"), uid(row), active.equals(row.getString("id"))));
                }
                if (accounts.isEmpty()) status = Status.EMPTY;
            } catch (Exception broken) { status = Status.POOL_BROKEN; accounts.clear(); active = ""; }
        }
        return new Snapshot(this, status, accounts, active, pool.value, token.value, cleared.value, pool.revision);
    }

    public ExportResult exportAccounts() {
        worker(); Snapshot before = snapshot();
        if (before.status != Status.READY) return new ExportResult(before.status, null, 0);
        try {
            JSONArray rows = document(before.raw).getJSONArray("accounts");
            for (int i = 0; i < rows.length(); i++) {
                if (uid(rows.getJSONObject(i)).trim().isEmpty()) return new ExportResult(Status.MISSING_USER_ID, null, rows.length());
            }
            List<AccountBackupCodec.Entry> out = new ArrayList<>();
            // 当前账号排首只作用于导出副本，原始池顺序和 active 完全不变。
            for (int pass = 0; pass < 2; pass++) for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                if (before.activeId.equals(row.getString("id")) == (pass == 0))
                    out.add(new AccountBackupCodec.Entry(row.getString("token"), uid(row)));
            }
            return new ExportResult(Status.READY, AccountBackupCodec.encode(out), out.size());
        } catch (Exception broken) { return new ExportResult(Status.POOL_BROKEN, null, 0); }
    }

    public Preview importPreview(String text) {
        worker(); Snapshot before = snapshot();
        if (before.status != Status.READY && before.status != Status.EMPTY) return failedPreview(before.status, before);
        try {
            List<AccountBackupCodec.Entry> entries = AccountBackupCodec.decode(text);
            JSONArray rows = document(before.raw).getJSONArray("accounts");
            List<String> ids = new ArrayList<>(), conflicts = new ArrayList<>();
            List<AccountBackupCodec.Entry> seen = new ArrayList<>(); int added = 0, unchanged = 0;
            for (AccountBackupCodec.Entry entry : entries) {
                if (!ids.contains(entry.userid)) ids.add(entry.userid);
                String oldToken = null;
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.getJSONObject(i); String token = AccountBackupCodec.checkedToken(row.getString("token"));
                    if (token.equals(entry.token) && !uid(row).equals(entry.userid)) return failedPreview(Status.TOKEN_OWNER_CONFLICT, before);
                    if (uid(row).equals(entry.userid)) oldToken = token;
                }
                for (AccountBackupCodec.Entry previous : seen) if (previous.userid.equals(entry.userid)) oldToken = previous.token;
                if (oldToken == null) added++;
                else if (oldToken.equals(entry.token)) unchanged++;
                else if (!conflicts.contains(entry.userid)) conflicts.add(entry.userid);
                seen.add(entry);
            }
            if (rows.length() + added > AccountBackupCodec.MAX_ACCOUNTS) return failedPreview(Status.CAPACITY, before);
            return new Preview(Status.READY, before, entries, ids, conflicts, added, unchanged);
        } catch (AccountBackupCodec.Invalid invalid) {
            return failedPreview("TOKEN_OWNER_CONFLICT".equals(invalid.code) ? Status.TOKEN_OWNER_CONFLICT : Status.INVALID_INPUT, before);
        } catch (Exception broken) { return failedPreview(Status.POOL_BROKEN, before); }
    }

    private static Preview failedPreview(Status status, Snapshot before) {
        return new Preview(status, before, Collections.emptyList(), new ArrayList<>(), new ArrayList<>(), 0, 0);
    }

    /** 只提交预览冻结的版本，失败不自动重试；发生 STALE 必须重新预览并让用户确认。 */
    public ApplyResult apply(Preview preview, Policy policy) {
        worker();
        if (preview == null || preview.before.owner != this || preview.status != Status.READY)
            return new ApplyResult(Status.INVALID_INPUT, false, false);
        if (preview.requiresPolicy && policy == null) return new ApplyResult(Status.POLICY_REQUIRED, false, false);
        try {
            Snapshot before = preview.before; JSONObject doc = document(before.raw); JSONArray rows = doc.getJSONArray("accounts");
            for (AccountBackupCodec.Entry entry : preview.entries) {
                JSONObject found = null;
                for (int i = 0; i < rows.length(); i++) if (uid(rows.getJSONObject(i)).equals(entry.userid)) found = rows.getJSONObject(i);
                if (found != null) {
                    if (!AccountBackupCodec.checkedToken(found.getString("token")).equals(entry.token) && policy == Policy.REPLACE_EXISTING) {
                        found.put("token", entry.token).put("uid", entry.userid)
                            .put("credentialRev", increment(found.opt("credentialRev") instanceof Number
                                ? Math.max(1, ((Number) found.opt("credentialRev")).longValue()) : 1));
                        // 换凭据不猜已有效，保留 invalidAt/noSign/备注/车辆缓存和全部账号历史。
                    }
                } else {
                    found = new JSONObject().put("id", "a_" + UUID.randomUUID().toString().replace("-", ""))
                        .put("token", entry.token).put("uid", entry.userid).put("bindingUid", "").put("label", "")
                        .put("vin", "").put("vehicles", new JSONArray()).put("credentialRev", 1)
                        .put("addedAt", System.currentTimeMillis()).put("invalidAt", 0).put("invalidMsg", "").put("noSign", false);
                    rows.put(found);
                }
            }
            if (before.accounts.isEmpty()) doc.put("active", rows.getJSONObject(0).getString("id"));
            doc.put("rev", increment(doc.opt("rev")));
            // 提交前再次校验整个结果，包含容量和同 token 的账号归属，绝不部分恢复。
            document(doc.toString());
            JSONObject active = null;
            for (int i = 0; i < rows.length(); i++) if (doc.getString("active").equals(rows.getJSONObject(i).getString("id"))) active = rows.getJSONObject(i);
            if (active == null) return new ApplyResult(Status.POOL_BROKEN, false, false);
            JSONObject puts = new JSONObject().put(KEY, doc.toString()).put(TOKEN, AccountBackupCodec.checkedToken(active.getString("token")));
            JSONObject expected = new JSONObject().put(KEY, nullable(before.raw)).put(TOKEN, nullable(before.tokenRaw));
            if (doc.optBoolean("legacyClosed", false)) {
                puts.put(CLEARED, "1"); expected.put(CLEARED, nullable(before.clearedRaw));
            }
            String transaction = new JSONObject().put("puts", puts).put("removes", new JSONArray()).put("expected", expected).toString();
            if (!PanelStore.commitConditional(context, transaction, before.revision)) return new ApplyResult(Status.STALE, false, false);
            // PanelStore 已落盘；NativeStore 是第二份文件的同步镜像，不承诺跨文件原子或 prefs 持久确认。
            boolean synced = synchronizeNative(doc.toString());
            return new ApplyResult(synced ? Status.COMMITTED : Status.COMMITTED_SYNC_PENDING, true, synced);
        } catch (Exception failed) { return new ApplyResult(Status.POOL_BROKEN, false, false); }
    }

    /** 可在提交后同步失败时由 worker 重试；总是重读当前池，不回放旧凭据。 */
    public boolean synchronizeNative() { worker(); return synchronizeNative(null); }
    private boolean synchronizeNative(String expectedPool) {
        try {
            PanelStore.ReadState state = PanelStore.readState(context, KEY);
            if (!state.available || state.value == null || (expectedPool != null && !expectedPool.equals(state.value))) return false;
            JSONObject doc = document(state.value); JSONArray rows = doc.getJSONArray("accounts"); JSONObject selected = null;
            for (int i = 0; i < rows.length(); i++) if (doc.getString("active").equals(rows.getJSONObject(i).getString("id"))) selected = rows.getJSONObject(i);
            if (selected == null) return false;
            String id = selected.getString("id"), token = AccountBackupCodec.checkedToken(selected.getString("token")), user = uid(selected);
            // 先在身份锁外请求/等待 prefs 预热；不把私有库读取、磁盘或 Keystore 准备放进身份锁。
            context.getSharedPreferences("webnext_native", Context.MODE_PRIVATE).getAll();
            JSONObject session = new JSONObject().put("accountId", id).put("token", token).put("uid", user)
                .put("vin", "").put("name", "").put("vehicles", new JSONArray());
            // 不只在写后报迟到：私有库写门闩将最后一次 revision/值校验与原生同步排在同一提交顺序。
            // 磁盘读取已在进入 NativeStore.LOCK 前完成；池变动返回 pending，下一次重读当前池。
            return PanelStore.withReadState(context, KEY, state, () -> {
                synchronized (NativeStore.LOCK) {
                    NativeStore.Session current = NativeStore.snapshot(context);
                    if (id.equals(current.accountId) && token.equals(current.token) && user.equals(current.uid)) {
                        // 同身份完全不写：VIN、车主、全部合法路由、车况和两层 epoch 都原样保留。
                        return true;
                    }
                    // active 的真实凭据已变才撤销旧授权；不能把新 token 搭上旧 VIN/车主凭据。
                    NativeStore.Session accepted = NativeStore.updateSessionV2(context, session);
                    return accepted != null && id.equals(accepted.accountId)
                        && token.equals(accepted.token) && user.equals(accepted.uid);
                }
            });
        } catch (Exception failed) { return false; }
    }

    private static Object nullable(String value) { return value == null ? JSONObject.NULL : value; }
    private static String uid(JSONObject row) {
        Object value = row.opt("uid");
        if (!(value instanceof String) && !(value instanceof Number)) throw AccountBackupCodec.invalid("POOL");
        return AccountBackupCodec.checkedUserid(String.valueOf(value), true);
    }
    private static long increment(Object value) {
        long number = value instanceof Number ? ((Number) value).longValue() : 0;
        if (number < 0 || number >= 9007199254740991L) throw AccountBackupCodec.invalid("REVISION");
        return Math.max(1, number + 1);
    }
    private static JSONObject document(String raw) throws Exception {
        if (raw == null) return new JSONObject().put("v", 1).put("active", "").put("mode", "separate").put("rev", 0).put("accounts", new JSONArray());
        AccountBackupCodec.parseStrict(raw, 2 * 1024 * 1024);
        JSONObject doc = new JSONObject(raw);
        Object version = doc.opt("v");
        if (!(version instanceof Number) || ((Number) version).doubleValue() != 1) throw AccountBackupCodec.invalid("POOL");
        JSONArray rows = doc.getJSONArray("accounts");
        if (rows.length() > AccountBackupCodec.MAX_ACCOUNTS) throw AccountBackupCodec.invalid("POOL");
        Set<String> ids = new HashSet<>(), tokens = new HashSet<>(), uids = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            Object idValue = row.opt("id"), tokenValue = row.opt("token");
            if (!(idValue instanceof String) || !((String) idValue).matches("[A-Za-z0-9_-]{1,80}") || !ids.add((String) idValue)
                    || !(tokenValue instanceof String) || !tokens.add(AccountBackupCodec.checkedToken((String) tokenValue))) throw AccountBackupCodec.invalid("POOL");
            String uid = uid(row); if (!uid.isEmpty() && !uids.add(uid)) throw AccountBackupCodec.invalid("POOL");
        }
        Object active = doc.opt("active");
        if (!(active instanceof String) || (rows.length() == 0 ? !((String) active).isEmpty() : !ids.contains((String) active))) throw AccountBackupCodec.invalid("POOL");
        return doc;
    }
}
