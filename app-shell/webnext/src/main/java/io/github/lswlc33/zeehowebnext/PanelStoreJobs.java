package io.github.lswlc33.zeehowebnext;

import android.content.Context;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 非关键缓存的票据队列；桥线程只碰小内存，成功回执仍来自 PanelStore 的原子落盘。 */
final class PanelStoreJobs {
    private static final int MAX_WAITING = 4;
    private static final int MAX_RESULTS = 8;
    private static final int MAX_RAW_CHARS = 8 * 1024 * 1024;
    private static final long TTL = TimeUnit.SECONDS.toNanos(60);
    private static final Object LOCK = new Object();
    private static final ArrayDeque<Job> QUEUE = new ArrayDeque<>();
    private static final Map<String, Job> PENDING = new HashMap<>();
    private static final LinkedHashMap<String, Result> RESULTS = new LinkedHashMap<>();
    private static int retainedChars;
    private static long sequence;
    private static boolean started;

    private PanelStoreJobs() {
    }

    static String begin(Context c, String json) {
        // 不在桥线程解析/扫描 UTF-8 或访问私有目录，原文校验由单 worker 完成。
        if (c == null || json == null || json.isEmpty() || json.length() > MAX_RAW_CHARS) {
            return receipt("", true, false, "invalid_request");
        }
        Context app = c.getApplicationContext();
        long revision = PanelStore.revision();
        synchronized (LOCK) {
            long now = System.nanoTime();
            expire(now);
            if (QUEUE.size() >= MAX_WAITING || json.length() > MAX_RAW_CHARS - retainedChars) {
                return receipt("", true, false, "busy");
            }
            if (!started) {
                try {
                    Thread worker = new Thread(PanelStoreJobs::work, "panel-store-jobs");
                    worker.setDaemon(true);
                    worker.start();
                    started = true;
                } catch (RuntimeException unavailable) {
                    return receipt("", true, false, "unavailable");
                }
            }
            String ticket = "ps-" + Long.toUnsignedString(++sequence, 36);
            Job job = new Job(app == null ? c : app, json, ticket, revision, now + TTL);
            retainedChars += json.length();
            PENDING.put(ticket, job);
            QUEUE.addLast(job);
            LOCK.notifyAll();
            return job.pending;
        }
    }

    static String poll(String ticket) {
        if (!validTicket(ticket)) return receipt("", true, false, "unknown_ticket");
        synchronized (LOCK) {
            expire(System.nanoTime());
            Result result = RESULTS.get(ticket);
            if (result != null) return result.receipt;
            Job job = PENDING.get(ticket);
            return job == null ? receipt(ticket, true, false, "unknown_ticket") : job.pending;
        }
    }

    private static void work() {
        while (true) {
            Job job;
            String json;
            Context context;
            synchronized (LOCK) {
                expire(System.nanoTime());
                while (QUEUE.isEmpty()) {
                    try { LOCK.wait(); } catch (InterruptedException ignored) { }
                    expire(System.nanoTime());
                }
                job = QUEUE.removeFirst();
                job.running = true;
                json = job.json;
                context = job.context;
            }
            boolean ok = false;
            try {
                // 绝不带队列锁进入私有库；同步事务在同一私有锁内推进 revision，旧排队写必失败。
                ok = PanelStore.commitConditional(context, json, job.revision);
            } catch (RuntimeException failure) {
                // 不记录原文/异常详情，私有身份或缓存内容不能落入日志。
            }
            // worker 空闲时也清掉栈上的原文引用，预算释放后不能暗留上一份大 JSON。
            json = null;
            context = null;
            synchronized (LOCK) {
                long now = System.nanoTime();
                PENDING.remove(job.ticket);
                release(job);
                if (!job.done) {
                    job.done = true;
                    saveResult(job.ticket, now >= job.deadline ? false : ok,
                        now >= job.deadline ? "expired" : ok ? "" : "commit_failed", now);
                }
            }
        }
    }

    /** 最多扫描 5 个活跃票据和 8 个小回执；超时必须终结失败，不能让页面无限轮询。 */
    private static void expire(long now) {
        for (Iterator<Map.Entry<String, Result>> it = RESULTS.entrySet().iterator(); it.hasNext();) {
            if (now >= it.next().getValue().deadline) it.remove();
        }
        for (Iterator<Job> it = PENDING.values().iterator(); it.hasNext();) {
            Job job = it.next();
            if (now < job.deadline) continue;
            it.remove();
            job.done = true;
            if (!job.running) {
                QUEUE.remove(job);
                release(job);
            }
            // 正在 IO 的原文仍计预算，直到 worker 释放；超时后不可再补发乐观成功。
            saveResult(job.ticket, false, "expired", now);
        }
    }

    private static void release(Job job) {
        retainedChars -= job.chars;
        job.json = null;
        job.context = null;
    }

    private static void saveResult(String ticket, boolean ok, String error, long now) {
        RESULTS.put(ticket, new Result(receipt(ticket, true, ok, error), now + TTL));
        while (RESULTS.size() > MAX_RESULTS) RESULTS.remove(RESULTS.keySet().iterator().next());
    }

    private static boolean validTicket(String ticket) {
        if (ticket == null || ticket.isEmpty() || ticket.length() > 64) return false;
        for (int i = 0; i < ticket.length(); i++) {
            char ch = ticket.charAt(i);
            if (ch != '-' && (ch < 'a' || ch > 'z') && (ch < '0' || ch > '9')) return false;
        }
        return true;
    }

    private static String receipt(String ticket, boolean done, boolean ok, String error) {
        // 只拼生成/有界校验过的票据和固定错误码，不返回任何 KV 原文或整库 JSON。
        return "{\"ticket\":\"" + ticket + "\",\"done\":" + done + ",\"ok\":" + ok
            + ",\"error\":\"" + error + "\"}";
    }

    private static final class Job {
        Context context;
        String json;
        final int chars;
        final String ticket;
        final String pending;
        final long revision;
        final long deadline;
        boolean running;
        boolean done;

        Job(Context context, String json, String ticket, long revision, long deadline) {
            this.context = context;
            this.json = json;
            this.chars = json.length();
            this.ticket = ticket;
            this.pending = receipt(ticket, false, false, "");
            this.revision = revision;
            this.deadline = deadline;
        }
    }

    private static final class Result {
        final String receipt;
        final long deadline;

        Result(String receipt, long deadline) {
            this.receipt = receipt;
            this.deadline = deadline;
        }
    }
}
