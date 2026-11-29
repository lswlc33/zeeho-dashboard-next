package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.util.Log;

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
 * 拉列表为什么异步：30 秒轮询只拉 pageSize=1（只看未读总数，省流量）。轮询确认"有新未读"后，
 * 才来这里拉正文列表（十几 KB，低频），然后逐条派发。
 * 记账语义：只有**成功提交到系统**的消息才记 tombstone；失败留给下一轮重试，
 * 不做"拉不到就发合并通知"的降级（用户明确禁止合并）。
 */
final class MessageNotifier {

    private static final String TAG = "ZeehoWebNext";
    /** 每页上限（接口封顶 20）。 */
    private static final int PAGE_SIZE = 20;
    /** 最多翻几页：未读数再大也只扫这么多条，避免一次轮询把界面拖住。 */
    private static final int MAX_PAGES = 3;
    /**
     * 一次派发失败后的重试间隔。
     *
     * 为什么必须有（2026-11-23 核查）：通知权限被拒或渠道被用户关掉时，每条消息都
     * "提交失败"，而失败刻意不记 tombstone（保留重试机会）→ 下一轮轮询会再拉一遍
     * 最多 3 页列表，60 秒一轮、整夜不停。失败现在按 15 分钟节流：仍然会重试，
     * 但不会把流量和电量烧在一条永远发不出去的通知上。
     */
    private static final long RETRY_MS = 15 * 60_000L;
    /** 系统层面整类被拦（全局通知权限 / 渠道关闭）时拉列表纯属白跑，退避更久。 */
    private static final long BLOCKED_RETRY_MS = 30 * 60_000L;

    private static volatile long retryAfter;

    private MessageNotifier() {
    }

    /**
     * 拉未读消息并逐条通知。返回 true = 这一轮全部提交成功（调用方可以推进"已提醒"水位）；
     * false = 有失败/异常，保留重试机会（**不要**因此发合并通知）。
     */
    static boolean notifyUnread(Context c, NativeStore.Session session) {
        if (session == null || !session.accountReady()) return false;
        synchronized (NativeStore.LOCK) {
            if (!NativeStore.sameAccount(c, session)) return false;
        }
        long now = System.currentTimeMillis();
        if (now < retryAfter) return false;
        // 整类被系统拦掉时连列表都不用拉：先把退避时间推远，再如实返回 false
        // （调用方不推进已提醒水位，恢复权限后仍会补发）。
        if (!Notify.allowed(c, Notify.CH_MSG)) {
            retryAfter = now + BLOCKED_RETRY_MS;
            Log.i(TAG, "per-message notify skipped: channel blocked");
            return false;
        }
        AppLog.Scope scope = NativeStore.accountScope(c, session.accountId, "", "message-notify");
        ApiClient api = new ApiClient(session.token, scope);
        boolean all = true;
        int dispatched = 0;
        int unreadSeen = 0;
        // 见到过 unread 字段的条数：用来区分"确实全已读"和"字段完全缺失"（后者不能吞消息）。
        int fieldSeen = 0;
        // 是否真的翻到了列表末尾（空页/短页/无进展）。只有翻完了才能断言"没有未读"。
        boolean allPagesScanned = false;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            ApiClient.Result r;
            try {
                r = api.msgList(session.uid, PAGE_SIZE, page);
            } catch (Exception e) {
                Log.w(TAG, "unread list fetch failed", e);
                return fail();
            }
            if (!r.ok || !(r.data instanceof org.json.JSONObject)) return fail();
            org.json.JSONObject data = (org.json.JSONObject) r.data;
            JSONArray list = data.optJSONArray("messageVOList");
            if (list == null || list.length() == 0) { allPagesScanned = true; break; }
            boolean progressed = false;
            for (int i = 0; i < list.length(); i++) {
                org.json.JSONObject m = list.optJSONObject(i);
                if (m == null) continue;
                String mid = ApiClient.text(m, "messageId");
                if (mid.isEmpty() || !seen.add(mid)) continue;   // 同一页重复/空 id 不处理
                progressed = true;
                if (!m.has("unread") || m.isNull("unread")) continue;   // 字段缺失：既不计数也不算已读
                fieldSeen++;
                // unread 反向：1=已读 / 0=未读（2026-10-28 字节码实证）。缺证据按已读，避免重发。
                if (!"0".equals(ApiClient.text(m, "unread"))) continue;
                unreadSeen++;
                String content = ApiClient.text(m, "content");
                String ts = ApiClient.text(m, "messageTime");
                String official = officialTime(ts, ApiClient.text(m, "messageTimeStr"));
                long when = officialMillis(ts);
                // 消息归账号：锁内重验账号代次/凭据，提交与去重记账不能被切号穿插。
                // 列表网络请求仍在锁外；单纯换车不会作废当前账号的消息。
                synchronized (NativeStore.LOCK) {
                    if (!NativeStore.sameAccount(c, session)) return false;
                    if (Notify.messageAlreadySent(c, session.accountId, mid)) continue;
                    if (Notify.messageOne(c, mid, content, official, when)) {
                        Notify.markMessageSent(c, session.accountId, mid);
                        dispatched++;
                    } else {
                        all = false;   // 渠道被拦/提交失败：不记 tombstone，下一轮再试
                    }
                }
            }
            if (!progressed || list.length() < PAGE_SIZE) { allPagesScanned = true; break; }   // 到底了
        }
        Log.i(TAG, "per-message notify done: unread=" + unreadSeen + " dispatched=" + dispatched
            + " all=" + all + " scanned=" + allPagesScanned);
        if (!all) retryAfter = System.currentTimeMillis() + RETRY_MS;
        // 一条未读都没看到时分两种：
        //  · 列表翻到了末尾、且每条都带 unread 字段 → 确实全已读（或已被别处读完）。这时**必须**
        //    返回 true 让调用方推进水位，否则 60 秒一轮永远重复拉最多 3 页列表
        //    （2026-11-23 核查出的真实流量坑：用户读完消息后后台仍在整夜刷接口）。
        //  · 没翻完 / 字段完全缺失 → 判不准：既不能推进水位（会吞掉未读），也别每轮重拉，按失败退避。
        if (unreadSeen == 0) return fieldSeen > 0 && allPagesScanned ? true : fail();
        return all;
    }

    /** 失败时记录退避并如实返回 false（调用方不会因此推进已提醒水位）。 */
    private static boolean fail() {
        retryAfter = System.currentTimeMillis() + RETRY_MS;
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
