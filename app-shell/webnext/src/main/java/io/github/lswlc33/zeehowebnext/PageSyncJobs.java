package io.github.lswlc33.zeehowebnext;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 首屏同步不能让 JavaBridge 等身份锁；进程内只保留一个运行任务和一个最新待办。 */
final class PageSyncJobs {
    static final int MAX_TEXT = 256 * 1024;
    private static final long TIMEOUT_NS = TimeUnit.SECONDS.toNanos(120);
    private static final Object JOB_LOCK = new Object();
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1), work -> {
            Thread thread = new Thread(work, "page-sync");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    private static volatile Task latest;
    private static Task pending;
    private static boolean running;

    private PageSyncJobs() { }

    private static final class Task {
        final String ticket = UUID.randomUUID().toString();
        final WeakReference<ShellBridge> owner;
        final long acceptedAt = System.nanoTime();
        String payload;
        volatile String result;

        Task(ShellBridge bridge, String json) {
            owner = new WeakReference<>(bridge);
            payload = json;
            result = envelope(ticket, false, false, 0L, "");
        }
    }

    /** 这里仅限长度和队列槽，不解析正文、不取 NativeStore.LOCK，也不等待 UI 或磁盘。 */
    static String begin(ShellBridge bridge, String json) {
        if (bridge == null || json == null || json.isEmpty() || json.length() > MAX_TEXT) return "";
        Task task = new Task(bridge, json);
        synchronized (JOB_LOCK) {
            if (pending != null) pending.payload = null;
            latest = task;
            pending = task;
            if (!running) {
                running = true;
                try { IO.execute(PageSyncJobs::drain); }
                catch (java.util.concurrent.RejectedExecutionException unavailable) {
                    running = false;
                    pending = null;
                    task.payload = null;
                    task.result = envelope(task.ticket, true, false, 0L, "sync_unavailable");
                    return "";
                }
            }
        }
        return task.ticket;
    }

    /** 导航/销毁只撤销本桥票据；不能因旧 Activity 离开而取消另一个宿主的新同步。 */
    static void cancel(ShellBridge bridge) {
        if (bridge == null) return;
        synchronized (JOB_LOCK) {
            Task task = latest;
            if (task != null && task.owner.get() == bridge) latest = null;
            if (pending != null && pending.owner.get() == bridge) {
                pending.payload = null;
                pending = null;
            }
        }
    }

    /** 小回执只读内存；被替代、超时或未知的票据必须结束，不能让旧页面一直轮询。 */
    static String poll(String ticket) {
        Task task = latest;
        if (ticket == null || ticket.length() != 36 || task == null || !task.ticket.equals(ticket)) {
            return envelope(ticket, true, false, 0L, "stale_ticket");
        }
        if (expired(task)) return envelope(ticket, true, false, 0L, "sync_timeout");
        String result = task.result;
        return latest == task ? result : envelope(ticket, true, false, 0L, "stale_ticket");
    }

    private static boolean expired(Task task) {
        return System.nanoTime() - task.acceptedAt >= TIMEOUT_NS;
    }

    private static boolean current(Task task) {
        return latest == task && !expired(task);
    }

    private static void drain() {
        while (true) {
            final Task task;
            final String payload;
            synchronized (JOB_LOCK) {
                task = pending;
                pending = null;
                if (task == null) {
                    running = false;
                    return;
                }
                payload = task.payload;
                task.payload = null;
            }
            if (!current(task)) continue;
            try {
                // 原文仅在有界进程内待办中暂存；校验失败不持久化，也不把异常正文带回日志/网页。
                AppLog.validateJson(payload, MAX_TEXT, false);
                JSONObject input = new JSONObject(payload);
                for (Iterator<String> keys = input.keys(); keys.hasNext();) {
                    String key = keys.next();
                    if (!"session".equals(key) && !"status".equals(key)) throw new IOException("invalid_sync");
                }
                JSONObject session = input.optJSONObject("session");
                Object value = input.opt("status");
                if (value != null && value != JSONObject.NULL && !(value instanceof JSONObject)) {
                    throw new IOException("invalid_status");
                }
                JSONObject status = value instanceof JSONObject ? (JSONObject) value : null;
                validateSession(session);
                validateStatus(session, status);
                if (!current(task)) continue;
                ShellBridge owner = task.owner.get();
                if (owner == null) throw new IOException("host_unavailable");
                long frame = owner.commitPageSync(session, status, () -> current(task));
                if (frame <= 0L || frame > 9_007_199_254_740_991L) throw new IOException("stale_ticket");
                task.result = envelope(task.ticket, true, true, frame, "");
            } catch (Exception failure) {
                String error = failure.getMessage();
                if (!java.util.Set.of("invalid_sync", "invalid_session", "invalid_status", "host_unavailable", "stale_ticket",
                    "too_large", "too_deep", "invalid_json").contains(error == null ? "" : error)) error = "sync_failed";
                task.result = envelope(task.ticket, true, false, 0L, error);
            } catch (LinkageError failure) {
                // 老系统/桥依赖不可用时也结算票据，不把当前串行队列永久挂起。
                task.result = envelope(task.ticket, true, false, 0L, "sync_unavailable");
            }
        }
    }

    private static void validateSession(JSONObject session) throws IOException {
        if (session == null) throw new IOException("invalid_session");
        for (String key : new String[]{"accountId", "token", "vin", "name"}) {
            if (!(session.opt(key) instanceof String)) throw new IOException("invalid_session");
        }
        if (!scalar(session.opt("uid")) || !(session.opt("vehicles") instanceof JSONArray)) {
            throw new IOException("invalid_session");
        }
        for (String key : new String[]{"vehicleAccountId", "vehicleToken"}) {
            if (session.has(key) && !(session.opt(key) instanceof String)) throw new IOException("invalid_session");
        }
        if (session.has("vehicleUid") && !scalar(session.opt("vehicleUid"))) throw new IOException("invalid_session");
        Object task = session.opt("task");
        if (task != null && task != JSONObject.NULL && !(task instanceof JSONObject)) throw new IOException("invalid_session");
        JSONArray routes = session.optJSONArray("vehicles");
        for (int i = 0; i < routes.length(); i++) {
            JSONObject route = routes.optJSONObject(i);
            if (route == null) throw new IOException("invalid_session");
            for (String key : new String[]{"vin", "accountId", "token"}) {
                if (!(route.opt(key) instanceof String)) throw new IOException("invalid_session");
            }
            if (route.has("uid") && !scalar(route.opt("uid"))) throw new IOException("invalid_session");
            if (route.has("name") && !(route.opt("name") instanceof String)) throw new IOException("invalid_session");
        }
        // 合法车主、歧义路由和凭据矛盾仍由 NativeStore 的既存原子门判断，不另猜车主。
    }

    private static boolean scalar(Object value) {
        return value instanceof String || value instanceof Number && Double.isFinite(((Number) value).doubleValue());
    }

    static void validateStatus(JSONObject session, JSONObject status) throws IOException {
        if (status == null) return;
        if (session == null || !(status.opt("vin") instanceof String)
            || !session.optString("vin").equals(status.optString("vin"))) {
            throw new IOException("invalid_status");
        }
        String account = session.optString("accountId");
        if (account.isEmpty()) account = "single";
        if (status.has("accountId") && (!(status.opt("accountId") instanceof String)
            || !account.equals(status.optString("accountId")))) throw new IOException("invalid_status");
        if (status.has("uid") && (!scalar(status.opt("uid"))
            || !String.valueOf(session.opt("uid")).equals(String.valueOf(status.opt("uid"))))) {
            throw new IOException("invalid_status");
        }
        if (status.has("vehicleAccountId") && (!(status.opt("vehicleAccountId") instanceof String)
            || !acceptedOwner(session).equals(status.optString("vehicleAccountId")))) {
            throw new IOException("invalid_status");
        }
    }

    /** 只预判选中路由的属主，不借顶层声明猜车主；最终授权仍走 NativeStore 的原子校验。 */
    private static String acceptedOwner(JSONObject session) {
        String vin = session.optString("vin");
        if (vin.isEmpty() || !vin.equals(vin.trim())) return "";
        JSONArray routes = session.optJSONArray("vehicles");
        if (routes == null) return "";
        JSONObject selected = null;
        for (int i = 0; i < routes.length(); i++) {
            JSONObject route = routes.optJSONObject(i);
            if (route == null || !vin.equals(route.optString("vin"))
                || route.optString("accountId").isEmpty() || route.optString("token").isEmpty()) continue;
            if (selected != null && (!selected.optString("accountId").equals(route.optString("accountId"))
                || !selected.optString("token").equals(route.optString("token"))
                || !uid(selected).equals(uid(route)))) return "";
            selected = route;
        }
        if (selected == null) return "";
        String owner = selected.optString("accountId");
        if ((session.has("vehicleAccountId") && !owner.equals(session.optString("vehicleAccountId")))
            || (session.has("vehicleToken") && !selected.optString("token").equals(session.optString("vehicleToken")))
            || (session.has("vehicleUid") && !uid(selected).equals(uid(session, "vehicleUid")))) return "";
        return owner;
    }

    private static String uid(JSONObject json) { return uid(json, "uid"); }

    private static String uid(JSONObject json, String field) {
        Object value = json.opt(field);
        return value instanceof String || value instanceof Number ? String.valueOf(value) : "";
    }

    private static String envelope(String ticket, boolean done, boolean ok, long frame, String error) {
        try {
            JSONObject result = new JSONObject().put("ticket", ticket == null || ticket.length() > 80 ? "" : ticket)
                .put("done", done).put("ok", ok).put("error", error);
            result.put("json", ok ? new JSONObject().put("frame", frame) : JSONObject.NULL);
            return result.toString();
        } catch (Exception impossible) { return "{\"done\":true,\"ok\":false,\"error\":\"sync_failed\",\"json\":null}"; }
    }
}
