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

    /**
     * 参与后台任务的有效账号，顺序就是页面里的账号顺序。
     *
     * 与任务面板「全部账号」同一口径：有 token、没被单独关掉参与（noSign）、登录态没被标记失效
     * （invalidAt）。**读不到/解析失败返回空列表**——调用方据此退回单账号老路径，不能因为
     * 存储坏了就把当前会话当成"池子里只有它"再跑一遍（那会重复签到/发帖）。
     */
    static List<Entry> participants(Context c) {
        List<Entry> out = new ArrayList<>();
        JSONObject doc;
        try {
            doc = document(c);
        } catch (Exception broken) {
            return out;
        }
        if (doc == null) return out;
        JSONArray rows = doc.optJSONArray("accounts");
        if (rows == null) return out;
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rows.length() && out.size() < MAX_ACCOUNTS; i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = text(row, "id");
            // 页面 id 规则：^[A-Za-z0-9_-]{1,80}$；不合法的不认，免得两账号撞键。
            if (id.isEmpty() || id.length() > 80 || !id.matches("[A-Za-z0-9_-]+") || !ids.add(id)) continue;
            String token = cleanToken(text(row, "token"));
            if (token.isEmpty()) continue;
            if (row.optBoolean("noSign", false)) continue;
            if (number(row.opt("invalidAt")) > 0) continue;
            String uid = scalar(row.opt("uid"));
            out.add(new Entry(id, token, uid, labelOf(row, uid, out.size()), true));
        }
        return out;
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

    /** 页面账号档案原文；没有/解析不了就 null（≠ 空池：调用方用它区分"没有多账号"与"读不出来"）。 */
    private static JSONObject document(Context c) throws Exception {
        String raw = PanelStore.get(c, KEY);
        if (raw == null || raw.trim().isEmpty()) return null;
        JSONObject doc = new JSONObject(raw);
        return doc.optInt("v", 0) == 1 ? doc : null;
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
