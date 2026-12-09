package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通知日志：记录**本 App 主动发出的通知**（后台轮询出来的充电开始/结束、低电量、离线、胎压、
 * 自动任务结果、抓取结果、车控结果…）。
 *
 * 旧页面的通知历史继续维护；应用日志同时记录消息/进度、尝试、抑制、系统提交与撤销。
 * 「系统提交」只表示 NotificationManager 接受调用，不能冒充实际送达。
 * 结果镜像只由这里负责，Notify 不再另写一份相同 journal 事件。
 *
 * 业务通知尝试带成功/失败与原因；为满足系统时限而短暂发布的服务占位通知不记成功历史。
 * 日志要能回答"是没发、发了被系统拒、还是你自己关了这个分组"。
 *
 * 存储：`files/notify/log.json`（JSON 数组，最新的在前，最多 {@link #MAX} 条）。
 * 单文件读改写是够的：写入频率是"每 60 秒至多几条"，比拼多条小文件更省心。
 */
final class NotifyLog {

    private static final String FILE = "notify_log.json";
    /** 最多保留多少条。够看清最近几天的事件，又不会让文件无限长。 */
    static final int MAX = 300;
    /**
     * 同一条（kind/title/text/结果/原因全同）在这个时间窗内只记一次。
     *
     * 为什么必须有：低电量、胎压、离线这几类是"状态型"——**发不出去时**（关了这个分组／没给通知权限）
     * 调用方的去重标记不会置位，于是每一轮轮询都会再试一次（60 秒一轮）。不去重的话
     * 车在充电桩上停一夜就能把 300 条上限刷满、把真正有用的"开始充电"挤掉。
     * 窗口取 15 分钟：既不会被 60 秒轮询刷屏，也不会把两次真实事件（隔了很久的两次充电）合并。
     */
    private static final long DEDUPE_MS = 15 * 60_000L;
    private static final Object LOCK = new Object();

    /** 记录结果：成功 / 失败（带原因）。 */
    static final class Entry {
        final long at;
        final String kind;      // charge_start / charge_stop / low / offline / tire / task / capture / action / auth ...
        final String title;
        final String text;
        final boolean ok;
        final String reason;    // 失败原因（ok=true 时为空）

        Entry(long at, String kind, String title, String text, boolean ok, String reason) {
            this.at = at; this.kind = kind; this.title = title;
            this.text = text; this.ok = ok; this.reason = reason == null ? "" : reason;
        }

        JSONObject toJson() {
            JSONObject j = new JSONObject();
            try {
                j.put("at", at);
                j.put("kind", kind == null ? "" : kind);
                j.put("title", title == null ? "" : title);
                j.put("text", text == null ? "" : text);
                j.put("ok", ok);
                j.put("reason", reason);
            } catch (Exception ignored) {
            }
            return j;
        }
    }

    private NotifyLog() {
    }

    private static File file(Context c) {
        return new File(new File(c.getFilesDir(), "notify"), FILE);
    }

    /**
     * 记一条。**只要尝试发送就调这里**（在真正 notify 之前/之后都行，成败由调用方给）。
     * 失败不影响通知本身：日志写不进去只是少一份记录，不能因此让通知发不出去。
     *
     * 整段（读-判重-插-写）必须在**同一把锁**里：轮询线程和 15 分钟兜底任务会并发调进来，
     * 原来 read() 与 write() 各锁一次，两个写者能交错成"都读到旧数组 → 各自插一条 → 后写的覆盖前一条"，
     * 偶尔丢记录。这里改成内部 _read/_write（不自锁），外层统一持锁。
     */
    static void record(Context c, String kind, String title, String text, boolean ok, String reason) {
        if (c == null) return;
        record(c, NativeStore.journalScope(c, NativeStore.snapshot(c), "notification"), kind, title, text,
            ok, reason, ok ? "submitted" : "failed", ok ? "ok" : "warn", "");
    }

    /** scope 在提交前冻结；旧历史判重不能吞掉 journal 的一次真实尝试/失败。 */
    static void record(Context c, AppLog.Scope scope, String kind, String title, String text,
                       boolean ok, String reason, String phase, String level, String detail) {
        record(c, scope, kind, title, text, ok, reason, phase, level, detail, null);
    }

    static void record(Context c, AppLog.Scope scope, String kind, String title, String text,
                       boolean ok, String reason, String phase, String level, String detail, JSONObject content) {
        if (c == null) return;
        try { if (scope != null && !AppLog.current(scope)) return; }
        catch (Throwable ignored) { return; }
        // Visible notification content belongs only in private history, not the diagnostic journal.
        trace(scope, kind, kind, phase, level, (ok ? "已提交系统；" : "未提交系统；")
            + "reason=" + safeText(reason) + "；" + safeText(detail));
        if (content != null && content.optBoolean("contentCaptured")) {
            title = content.optString("title"); text = content.optString("text");
        }
        title = safeText(title); text = safeText(text); reason = safeText(reason);
        synchronized (LOCK) {
            try {
                if (scope != null && !AppLog.current(scope)) return;
                List<JSONObject> rows = readLocked(c);
                String why = reason == null ? "" : reason;
                // 发不出去的同类通知在窗口内只记一次（见 DEDUPE_MS 的注释）。
                // 失败按内容去重；成功告警仍是独立事件，只有下方明确列出的常驻状态允许替换。
                long now = content == null ? System.currentTimeMillis() : content.optLong("at", System.currentTimeMillis());
                if (!ok) {
                    for (JSONObject row : rows) {
                        if (now - row.optLong("at", 0) > DEDUPE_MS) break;   // 数组最新在前，更早的不用看
                        if (!row.optBoolean("ok", false)
                            && eq(row.optString("kind"), kind)
                            && eq(row.optString("title"), title)
                            && eq(row.optString("text"), text)
                            && eq(row.optString("reason"), why)
                            && eq(row.optString("accountId"), scope == null ? "" : scope.accountId)
                            && eq(row.optString("phase"), phase)
                            && (content == null || eq(row.optString("notificationKey"), content.optString("notificationKey"))
                                && eq(row.optString("bigText"), content.optString("bigText"))
                                && eq(row.optString("summary"), content.optString("summary"))
                                && eq(row.optString("style"), content.optString("style")))) return;
                    }
                }
                JSONObject entry = new Entry(now, kind, title, text, ok, why).toJson();
                try {
                    if (scope != null) entry.put("account", scope.account).put("accountId", scope.accountId)
                        .put("source", scope.source).put("runId", scope.runId).put("sessionId", scope.sessionId)
                        .put("generation", scope.generation);
                    entry.put("phase", phase).put("level", level).put("detail", safeText(detail)).put("journalMirrored", true)
                        .put("eventId", java.util.UUID.randomUUID().toString());
                    if (content != null) {
                        entry.put("schema", 2).put("notificationId", content.optInt("notificationId"))
                            .put("notificationKey", content.optString("notificationKey"))
                            .put("contentCaptured", content.optBoolean("contentCaptured"));
                        for (String field : new String[]{"bigText", "bigTitle", "summary", "subText", "style", "channel"})
                            entry.put(field, safeText(content.optString(field)));
                    }
                } catch (Throwable ignored) { }
                // Only ongoing state cards replace their latest update. Alerts/messages/tasks remain events.
                for (int i = 0; content != null && i < rows.size(); i++) {
                    JSONObject previous = rows.get(i);
                    if (!eq(previous.optString("notificationKey"), entry.optString("notificationKey"))
                        || !eq(previous.optString("accountId"), entry.optString("accountId"))) continue;
                    if (NotificationHistoryPolicy.replaceState(previous, entry)) {
                        entry.put("firstAt", previous.optLong("firstAt", previous.optLong("at")))
                            .put("updates", previous.optInt("updates", 1) + 1)
                            .put("eventId", previous.optString("eventId"));
                        rows.remove(i);
                    }
                    break; // A failed attempt is a boundary, even when an older success exists.
                }
                rows.add(0, entry);
                if (rows.size() > MAX) rows = new ArrayList<>(rows.subList(0, MAX));
                writeLocked(c, rows);
            } catch (Exception ignored) {
                // 日志是辅助信息，写失败不能影响通知链路
            }
        }
    }

    static void trace(AppLog.Scope scope, String kind, String title, String phase, String level, String detail) {
        NativeStore.journal(scope, "notification", safeText(title), phase, level,
            "kind=" + safeText(kind) + "；" + safeText(detail));
    }

    private static String safeText(String text) {
        try { return NotificationHistoryPolicy.safe(text); }
        catch (Throwable ignored) { return "[诊断文本不可用]"; }
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null || b.isEmpty() : a.equals(b == null ? "" : b);
    }

    /** 旧版本未标识临时前台提交；历史视图合并其重复状态，不改写原始记录。 */
    static List<JSONObject> read(Context c) {
        List<JSONObject> rows;
        synchronized (LOCK) {
            rows = readLocked(c);
        }
        return compactHistory(c, rows);
    }

    /** Whitelist UI fields and redact current credentials again without diagnostic-preview clipping. */
    static List<JSONObject> readForHistory(Context c, String... secrets) {
        List<JSONObject> result = new ArrayList<>();
        for (JSONObject row : read(c)) {
            try { result.add(NotificationHistoryPolicy.project(row, secrets)); }
            catch (Exception ignored) { }
        }
        return result;
    }

    private static final class LegacyGroup {
        final JSONObject newest;
        int count = 1;
        long firstAt;

        LegacyGroup(JSONObject newest) {
            this.newest = newest;
            firstAt = newest.optLong("at");
        }
    }

    static List<JSONObject> compactHistory(Context c, List<JSONObject> rows) {
        List<JSONObject> result = new ArrayList<>(rows.size());
        List<LegacyGroup> groups = new ArrayList<>();
        Map<String, LegacyGroup> pending = new HashMap<>();
        for (JSONObject row : rows) {
            boolean monitor = "service".equals(row.optString("kind"));
            String account = row.optString("accountId");
            boolean legacy = monitor && "前台服务通知".equals(row.optString("title"))
                && "notificationId=1000；channel=service".equals(row.optString("detail"))
                && row.optString("text").isEmpty();
            // 不合并失败、其他通知或新版真正的前台提升。失败也把同账号旧成功状态隔开。
            if (!legacy || !row.optBoolean("ok") || !"submitted".equals(row.optString("phase"))) {
                if (monitor) pending.remove(account);
                result.add(row);
                continue;
            }
            LegacyGroup group = pending.get(account);
            long interval = group == null ? -1 : group.newest.optLong("at") - row.optLong("at");
            if (group != null && interval >= 0 && interval <= DEDUPE_MS) {
                group.count++;
                group.firstAt = Math.min(group.firstAt, row.optLong("at"));
                continue;
            }
            try {
                JSONObject display = new JSONObject(row.toString()).put("title", c.getString(R.string.cn_history_monitor));
                group = new LegacyGroup(display);
                pending.put(account, group);
                groups.add(group);
                result.add(display);
            } catch (Exception ignored) { result.add(row); }
        }
        for (LegacyGroup group : groups) {
            if (group.count > 1) try {
                group.newest.put("mergedCount", group.count).put("firstAt", group.firstAt)
                    .put("text", c.getString(R.string.cn_history_merged, group.count));
            } catch (Exception ignored) { }
        }
        return result;
    }

    private static List<JSONObject> readLocked(Context c) {
        List<JSONObject> out = new ArrayList<>();
        File f = file(c);
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(
            new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(o);
            }
        } catch (Exception ignored) {
            // 文件损坏：当作空日志（下次写入会重建）
        }
        return out;
    }

    static void clear(Context c) {
        synchronized (LOCK) {
            try {
                File f = file(c);
                if (f.exists()) f.delete();
            } catch (Exception ignored) {
            }
        }
    }

    static void clearStored(Context c) throws java.io.IOException {
        synchronized (LOCK) {
            File f = file(c);
            if (java.nio.file.Files.isSymbolicLink(f.getParentFile().toPath()) || java.nio.file.Files.isSymbolicLink(f.toPath())
                || (f.exists() && !f.isFile())) throw new java.io.IOException("unsafe_path");
            java.nio.file.Files.deleteIfExists(f.toPath());
        }
    }

    static void visitStored(Context c, java.util.function.Consumer<File> visitor) {
        synchronized (LOCK) { visitor.accept(file(c)); }
    }

    private static void writeLocked(Context c, List<JSONObject> rows) {
        File dir = new File(c.getFilesDir(), "notify");
        if (!dir.exists() && !dir.mkdirs()) return;
        File f = file(c);
        JSONArray arr = new JSONArray();
        for (JSONObject row : rows) arr.put(row);
        try (OutputStreamWriter w = new OutputStreamWriter(
            new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(arr.toString());
        } catch (Exception ignored) {
        }
    }

    /** 给页面「通知历史」用的 JSON 数组字符串（最新在前）。 */
    static String json(Context c) {
        JSONArray arr = new JSONArray();
        for (JSONObject row : read(c)) arr.put(row);
        return arr.toString();
    }
}
