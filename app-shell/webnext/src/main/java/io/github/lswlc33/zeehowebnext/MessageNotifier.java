package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 官方消息的逐条通知（2026-11-01 用户要求）：
 * - **每条未读消息单独发一个通知**，绝不合并成"N 条信息"；
 * - 通知必须写明**官方发出时间**（服务端 messageTime），不是接收时钟；通知的 when 也用官方时间；
 * - 派发成功的消息按「稳定账号 + messageId」持久记账，之后再轮询不会重发历史未读。
 *
 * 页面由统一监控调度获取；此处只消费已通过 canonical 授权的消息页面，不另开网络请求。
 * 记账语义：只有**成功提交到系统**的消息才记 tombstone；失败留给下一轮重试，
 * 不做"拉不到就发合并通知"的降级（用户明确禁止合并）。
 */
final class MessageNotifier {

    /** 每账号的系统提交失败退避；不影响统一调度继续接受页面、对账已读。 */
    private static final long RETRY_MS = 15 * 60_000L;
    /** 全局通知权限或渠道关闭时，仅延后该账号的系统提交尝试。 */
    private static final long BLOCKED_RETRY_MS = 30 * 60_000L;

    private MessageNotifier() {
    }

    private static final String MON_PENDING = "mn_message_pending", MON_SENT = "mn_message_sent";
    private static final String MON_RETRY = "mn_message_retry", MON_GROUP = "mn_message_group", MON_EXPIRED = "mn_message_expired";
    private static final int MON_MAX_PENDING = 60, MON_MAX_SENT = 512;
    private static final long MON_TTL = 24 * 60 * 60_000L;

    /** Consume each accepted page; the first page and aggregate unread count are not dedupe gates. */
    static void notifyUnread(Context c, MonitorIdentity.AccountTicket ticket, JSONObject accepted, AppLog.Scope scope) {
        MonitorIdentity.commitIfAuthorized(c, ticket, () -> {
            synchronized (Notify.CARD_LOCK) {
                if (!"monitor".equals(ticket.origin)) return;
                boolean foreground = MonitorIdentity.isForegroundAccount(ticket);
                if (foreground) Notify.cancelMonitorMessages(c, ticket.accountKey);
                // Foreground suppresses posting, never accepted-page reconciliation or success receipts.
                deliverMonitor(c, ticket, accepted, scope, !foreground);
            }
        });
    }

    private static void deliverMonitor(Context c, MonitorIdentity.AccountTicket ticket, JSONObject accepted, AppLog.Scope scope, boolean maySubmit) {
        android.content.SharedPreferences p = NativeStore.scopeSp(c, ticket.accountKey);
        long now = System.currentTimeMillis();
        long generation = PendingEvents.monitorGroupVersion(c, NativeStore.N_MESSAGE);
        boolean sameGroup = generation == p.getLong(MON_GROUP, 0);
        java.util.LinkedHashMap<String, JSONObject> retry = new java.util.LinkedHashMap<>();
        JSONArray pending = sameGroup ? array(p.getString(MON_PENDING, "[]")) : new JSONArray();
        java.util.LinkedHashSet<String> sent = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
            p.getString(MON_SENT, "").split(" ")));
        sent.remove("");
        java.util.LinkedHashSet<String> expired = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
            p.getString(MON_EXPIRED, "").split(" ")));
        expired.remove("");
        for (int i = 0; i < pending.length(); i++) {
            JSONObject row = pending.optJSONObject(i);
            if (row == null) continue;
            String mid = ApiClient.text(row, "messageId");
            if (mid.isEmpty()) continue;
            String key = Notify.digest(mid);
            if (row.optLong("until", 0) <= now || row.optLong("created", 0) > now) expired.add(key);
            else if (!sent.contains(key)) retry.put(mid, row);
        }
        JSONArray pages = accepted.optJSONArray("messagePages");
        if (pages == null) pages = new JSONArray().put(accepted.optJSONObject("messagePage"));
        // Present data supersedes the retry cache. No fresh TTL is assigned to an existing row.
        java.util.Set<String> observed = new java.util.HashSet<>();
        for (int page = 0; page < pages.length(); page++) {
            JSONObject obj = pages.optJSONObject(page);
            JSONArray rows = obj == null ? null : obj.optJSONArray("messageVOList");
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String mid = ApiClient.text(row, "messageId");
                String unread = ApiClient.text(row, "unread");
                if (mid.isEmpty() || !("0".equals(unread) || "1".equals(unread)) || !observed.add(mid)) continue;
                if ("1".equals(unread)) { retry.remove(mid); Notify.cancelMonitorMessage(c, ticket.accountKey, mid); continue; }
                String key = Notify.digest(mid);
                if (sent.contains(key) || expired.contains(key) || retry.size() >= MON_MAX_PENDING || retry.containsKey(mid)) continue;
                try {
                    retry.put(mid, new JSONObject().put("messageId", mid)
                        .put("content", ApiClient.text(row, "content")).put("messageTime", ApiClient.text(row, "messageTime"))
                        .put("messageTimeStr", ApiClient.text(row, "messageTimeStr"))
                        .put("created", now).put("until", now + MON_TTL));
                } catch (Exception ignored) { }
            }
        }
        long after = sameGroup ? p.getLong(MON_RETRY, 0) : 0;
        long watermark = p.getLong("mn_message_submitted_at", 0);
        if (!NativeStore.notifyOn(c, NativeStore.N_MESSAGE)) retry.clear();
        if (maySubmit && !retry.isEmpty() && (after <= now || after > now + BLOCKED_RETRY_MS)) {
            if (!Notify.allowed(c, Notify.CH_MSG)) after = now + BLOCKED_RETRY_MS;
            else {
                boolean failed = false;
                for (java.util.Iterator<JSONObject> it = retry.values().iterator(); it.hasNext();) {
                    JSONObject row = it.next();
                    String mid = ApiClient.text(row, "messageId"), rawTime = ApiClient.text(row, "messageTime");
                    String displayed = ApiClient.text(row, "messageTimeStr");
                    long when = officialMillis(rawTime);
                    if (when <= 0) when = officialMillis(displayed);
                    if (!Notify.messageOne(c, ticket, scope, mid, ApiClient.text(row, "content"), officialTime(rawTime, displayed), when)) {
                        failed = true;
                        continue;
                    }
                    sent.add(Notify.digest(mid));
                    watermark = Math.max(watermark, when);
                    it.remove();
                }
                after = failed ? now + RETRY_MS : 0;
            }
        }
        if (retry.isEmpty()) after = 0;
        while (sent.size() > MON_MAX_SENT) sent.remove(sent.iterator().next());
        while (expired.size() > MON_MAX_SENT) expired.remove(expired.iterator().next());
        JSONArray keep = new JSONArray();
        for (JSONObject row : retry.values()) keep.put(row);
        // Only successful individual submissions contribute to this informational watermark. Never use it to skip a page.
        p.edit().putString(MON_PENDING, keep.toString()).putString(MON_SENT, String.join(" ", sent))
            .putString(MON_EXPIRED, String.join(" ", expired)).putLong(MON_GROUP, generation)
            .putLong(MON_RETRY, after).putLong("mn_message_submitted_at", watermark).apply();
    }

    private static JSONArray array(String value) {
        try { return new JSONArray(value); }
        catch (Exception invalid) { return new JSONArray(); }
    }

    static void revokeMonitor(Context c, String accountKey) {
        NativeStore.scopeSp(c, accountKey).edit().remove(MON_PENDING).remove(MON_RETRY).apply();
    }

    static boolean monitorMessageSubmitted(Context c, String scope, String item) {
        return java.util.Arrays.asList(NativeStore.scopeSp(c, scope).getString(MON_SENT, "").split(" ")).contains(item);
    }

    /** UI projections never publish business notifications. Only accepted canonical monitor pages
     * may reach deliverMonitor, so an onStop race cannot create a second tag, receipt or request loop.
     * False is deliberate: this retired entry point must not claim a successful submission. */
    static boolean notifyUnread(Context c, NativeStore.Session session) {
        return false;
    }

    /** 官方时间解析成毫秒（供通知 when）；解析不出返回 0（调用方用"无官方时间"分支，不拿接收时钟冒充）。 */
    static long officialMillis(String ts) {
        String t = ts == null ? "" : ts.trim();
        if (t.isEmpty()) return 0L;
        try {
            // 10 位是秒级时间戳（2018 年前后服务端常见形态），12~13 位才是毫秒。
            // 2026-11-23 核查：原来只认 12~13 位，秒级会静默解析成 0 → 通知不显示官方时间。
            if (t.matches("\\d{10}")) return Long.parseLong(t) * 1000L;
            if (t.matches("\\d{12,13}")) return Long.parseLong(t);
            Date d = ApiTime.parse(t);
            return d == null ? 0L : d.getTime();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    /**
     * 官方时间展示串：优先把 messageTime（毫秒时间戳或可解析串）按本机格式化；
     * messageTimeStr 是服务端给的现成展示串，兜底直用。两者都空返回空串。
     */
    static String officialTime(String ts, String str) {
        long ms = officialMillis(ts);
        if (ms > 0) {
            try {
                return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
            } catch (RuntimeException ignored) { }
        }
        return str == null ? "" : str.trim();
    }

    /**
     * 消息时间串解析：ISO（带/不带时区、可带小数秒）或本地墙钟。
     * 只服务展示与 when，解析不出就退 messageTimeStr / 不显示官方时间。
     */
    private static final class ApiTime {
        static Date parse(String t) {
            try {
                if (t.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}.*")) {
                    String norm = t.replaceAll("([+-]\\d{2})(\\d{2})$", "$1:$2");
                    // 无时区的 ISO（2026-11-01T09:30:00）按本机时区解释——服务端给的就是本地时间
                    String pattern = norm.matches(".*(Z|[+-]\\d{2}:\\d{2})$")
                            ? "yyyy-MM-dd'T'HH:mm:ss[.SSS]XXX"
                            : "yyyy-MM-dd'T'HH:mm:ss[.SSS]";
                    try {
                        return new SimpleDateFormat(pattern, Locale.US).parse(norm);
                    } catch (java.text.ParseException ignored) {
                        return null;
                    }
                }
                java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^(\\d{4})[-.](\\d{1,2})[-.](\\d{1,2})[ T](\\d{1,2}):(\\d{2})").matcher(t);
                if (m.find()) {
                    java.util.Calendar cal = java.util.Calendar.getInstance();
                    cal.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1,
                        Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), 0);
                    cal.set(java.util.Calendar.MILLISECOND, 0);
                    return cal.getTime();
                }
            } catch (RuntimeException ignored) { }
            return null;
        }
    }
}
