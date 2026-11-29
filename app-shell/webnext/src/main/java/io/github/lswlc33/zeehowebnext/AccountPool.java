package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 页面账号池的**只读**视图：后台每日任务按账号逐个跑，一个账号一条通知。
 *
 * 为什么读 {@link PanelStore} 而不是让页面再推一份到 prefs：账号池本来就是页面写的私有存储
 * （key {@code zeeho.accounts.v1}，见 public/js/accounts.js）。后台 Job 跑的时候页面通常没开，
 * 推送式同步会拿不到最新列表（删号/换 token 后可能对着旧列表跑）；而这份文件是持久的、和页面
 * 同一个进程同一份缓存，读它就是当前事实。
 *
 * 页面档案可能随版本演进（label/vehicles/credentialRev 等字段我们不用），这里只认
 * id/token/uid/label 与两个参与标记，遇到缺字段或格式不认识就跳过该条，**绝不因为看不懂就替用户
 * 猜一个 token 出来**。页面自己的 normalize() 规则（id 白名单、token 非空、最多 20 个）在这里重写一遍，
 * 是为了原生侧不依赖页面代码是否加载过。
 */
final class AccountPool {

    static final String KEY = "zeeho.accounts.v1";
    /** 与 public/js/accounts.js 的 MAX_ACCOUNTS 一致。 */
    private static final int MAX_ACCOUNTS = 20;

    /** 一个参与后台每日任务的账号。token/uid 是**这个账号**的凭据，不是当前会话的。 */
    static final class Entry {
        final String id, token, uid, label;
        /** 页面上的「参与每日任务」开关与登录态标记都还允许跑。 */
        final boolean participating;

        Entry(String id, String token, String uid, String label, boolean participating) {
            this.id = id; this.token = token; this.uid = uid; this.label = label;
            this.participating = participating;
        }

        /** 账号归属核对用：稳定 id + 凭据。页面换了 token（重新登录）就是另一个身份，旧 run 必须停。 */
        boolean sameCredential(Entry other) {
            return other != null && id.equals(other.id) && token.equals(other.token) && uid.equals(other.uid);
        }
    }

    private AccountPool() {
    }

    /** 参与账号、显式排除和读取状态来自同一份文档，不能把未知状态当成允许当前会话回退。 */
    static final class Selection {
        final boolean available;
        final List<Entry> participants;
        private final Set<String> noSignIds;

        Selection(boolean available, List<Entry> participants, Set<String> noSignIds) {
            this.available = available;
            this.participants = participants;
            this.noSignIds = noSignIds;
        }

        boolean allowsCurrent(String id) {
            return available && !noSignIds.contains(id);
        }
    }

    /** 有 token、未 noSign、未 invalidAt 的账号，保留页面顺序、首个 id 和最多 20 个的既有口径。 */
    static List<Entry> participants(Context c) {
        return selection(c).participants;
    }

    static Selection selection(Context c) {
        List<Entry> out = new ArrayList<>();
        Set<String> noSignIds = new HashSet<>();
        JSONObject doc;
        try {
            doc = document(c);
        } catch (Exception broken) {
            return new Selection(false, out, noSignIds);
        }
        // 缺少 key 的旧版与合法 v1 空池仍允许老的单账号回退。
        if (doc == null) return new Selection(true, out, noSignIds);
        JSONArray rows = doc.optJSONArray("accounts");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = text(row, "id");
            // 页面 id 规则：^[A-Za-z0-9_-]{1,80}$；不合法的不认，免得两账号撞键。
            if (id.isEmpty() || id.length() > 80 || !id.matches("[A-Za-z0-9_-]+") || !ids.add(id)) continue;
            // 即使 token 缺失或已收满参与账号，也不能让明确 noSign 的当前账号被补回。
            if (row.optBoolean("noSign", false)) { noSignIds.add(id); continue; }
            if (out.size() >= MAX_ACCOUNTS) continue;
            String token = cleanToken(text(row, "token"));
            if (token.isEmpty()) continue;
            if (number(row.opt("invalidAt")) > 0) continue;
            String uid = scalar(row.opt("uid"));
            out.add(new Entry(id, token, uid, labelOf(row, uid, out.size()), true));
        }
        return new Selection(true, out, noSignIds);
    }

    /** 账号池里 id 对应的那条（不筛参与标记）：用来判断"这个 run 的账号还在不在、凭据变没变"。 */
    static Entry find(Context c, String id) {
        if (id == null || id.isEmpty()) return null;
        JSONObject doc;
        try {
            doc = document(c);
        } catch (Exception broken) {
            return null;
        }
        if (doc == null) return null;
        JSONArray rows = doc.optJSONArray("accounts");
        if (rows == null) return null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !id.equals(text(row, "id"))) continue;
            String token = cleanToken(text(row, "token"));
            if (token.isEmpty()) return null;
            String uid = scalar(row.opt("uid"));
            // 原地核对要连"还参与"一起看：跑批途中用户关掉参与开关，这个账号就该停下。
            boolean participating = !row.optBoolean("noSign", false) && number(row.opt("invalidAt")) <= 0;
            return new Entry(id, token, uid, labelOf(row, uid, i), participating);
        }
        return null;
    }

    /** 只有 key 确实缺失才返回 null；读取失败、损坏或未知档案必须与空池区分。 */
    private static JSONObject document(Context c) throws Exception {
        PanelStore.ReadState state = PanelStore.readState(c, KEY);
        if (!state.available) throw new IllegalStateException("account_pool_unavailable");
        if (state.value == null) return null;
        JSONObject doc = new JSONObject(state.value);
        if (doc.optDouble("v", 0) != 1 || doc.optJSONArray("accounts") == null)
            throw new IllegalArgumentException("unsupported_account_pool");
        return doc;
    }

    /**
     * 通知标题里用的账号名：用户填的备注优先，其次打码的账号 id（与页面 maskId 同口径），
     * 都没有就用「账号 N」。长度收到 24 字以内——通知标题折行会把结果挤没。
     */
    private static String labelOf(JSONObject row, String uid, int index) {
        String label = text(row, "label").trim();
        if (label.isEmpty() && !uid.isEmpty()) {
            label = uid.length() > 6 ? uid.substring(0, 4) + "\u2026" + uid.substring(uid.length() - 2) : uid;
        }
        if (label.isEmpty()) label = "账号 " + (index + 1);
        return label.length() > 24 ? label.substring(0, 24) : label;
    }

    private static String cleanToken(String value) {
        String token = value.trim();
        return token.replaceFirst("(?i)^bearer\\s+", "").trim();
    }

    private static String text(JSONObject j, String key) {
        Object value = j.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static String scalar(Object value) {
        return value instanceof String || value instanceof Number ? String.valueOf(value) : "";
    }

    private static double number(Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : 0;
    }
}
