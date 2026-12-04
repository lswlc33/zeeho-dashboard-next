package io.github.lswlc33.zeehowebnext;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.LongSupplier;
import java.util.function.BooleanSupplier;

/** Fair shared admission for Service, Job and widget requests; no Android dependencies. */
final class MonitorQueue {
    static final class Result {
        final boolean success, auth; final long interval;
        Result(boolean success, boolean auth, long interval) { this.success=success; this.auth=auth; this.interval=interval; }
    }
    static final class Task {
        final String key, account, version, generation; final Work work; final BooleanSupplier consumer;
        Task(String key, String account, String version, Callable<Result> work) {
            this(key, account, version, () -> true, shared -> work.call());
        }
        Task(String key, String account, String version, BooleanSupplier consumer, Work work) {
            this(key, account, version, version, consumer, work);
        }
        Task(String key, String account, String version, String generation, BooleanSupplier consumer, Work work) {
            this.key=key; this.account=account; this.version=version; this.generation=generation; this.consumer=consumer; this.work=work;
        }
    }
    interface Work { Result call(BooleanSupplier consumers) throws Exception; }
    private static final long[] BACKOFF = {60_000,120_000,300_000,900_000};
    private static final Result CANCELLED = new Result(true, false, 0);
    private static final Result FAILED = new Result(false, false, 60_000);
    private static final Result AUTH_BLOCKED = new Result(false, true, 1_800_000);
    private static final class Cycle {
        final Task task;
        final CompletableFuture<Result> completion = new CompletableFuture<>();
        final Set<BooleanSupplier> consumers = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean accepting = true;
        Cycle(Task task) { this.task=task; consumers.add(task.consumer); }
    }
    private static final class Entry {
        String account, version, generation;
        long next, order; int failures;
        Cycle running, pending;
        Entry(Task task, long order) { account=task.account; version=task.version; generation=task.generation; this.order=order; }
    }
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, Long> authUntil = new HashMap<>();
    private final Set<String> busyAccounts = new HashSet<>();
    private final Executor executor; private final LongSupplier clock; private long order; private int running;
    MonitorQueue(Executor executor, LongSupplier clock) { this.executor=executor; this.clock=clock; }
    List<CompletableFuture<Result>> submit(List<Task> tasks, boolean force) {
        List<CompletableFuture<Result>> result = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        synchronized (this) {
            long now=clock.getAsLong();
            Set<String> live = new HashSet<>();
            for (Task t:tasks) {
                live.add(t.key);
                Entry e=entries.computeIfAbsent(t.key, ignored -> new Entry(t,order++));
                // A physical VIN keeps one slot through source handoff. The old worker stays
                // on budget until it settles; its successor never inherits old results/backoff.
                Cycle join = e.pending != null ? e.pending : e.running;
                if (join != null && join.accepting && sameSource(join.task, t)) {
                    join.consumers.add(t.consumer);
                    result.add(join.completion);
                    continue;
                }
                if (e.pending != null) {
                    Cycle replaced=e.pending; replaced.accepting=false; replaced.consumers.clear(); e.pending=null;
                    actions.add(() -> replaced.completion.complete(CANCELLED));
                }
                if (e.running != null && !sameSource(e.running.task, t)) {
                    e.running.accepting=false; e.running.consumers.clear();
                }
                boolean changed = !e.account.equals(t.account) || !e.version.equals(t.version) || !e.generation.equals(t.generation);
                if ((changed || force && e.failures==0 || e.next<=now)
                    && authUntil.getOrDefault(authKey(t),0L)<=now) {
                    e.pending = new Cycle(t);
                    result.add(e.pending.completion);
                }
            }
            entries.entrySet().removeIf(item -> !live.contains(item.getKey())
                && item.getValue().running==null && item.getValue().pending==null);
            pumpLocked(actions);
        }
        actions.forEach(Runnable::run);
        return result;
    }
    synchronized void unsubscribe(BooleanSupplier consumer) {
        for (Entry e:entries.values()) {
            if (e.running != null) e.running.consumers.remove(consumer);
            if (e.pending != null) e.pending.consumers.remove(consumer);
        }
    }
    private boolean consumersActive(Cycle cycle) {
        while (true) {
            List<BooleanSupplier> current;
            synchronized (this) {
                if (!cycle.accepting) return false;
                current = new ArrayList<>(cycle.consumers);
            }
            List<BooleanSupplier> stopped = new ArrayList<>();
            BooleanSupplier active = null;
            for (BooleanSupplier consumer : current) {
                try {
                    if (consumer.getAsBoolean()) active=consumer; else stopped.add(consumer);
                } catch (RuntimeException unavailable) { stopped.add(consumer); }
            }
            synchronized (this) {
                // Failed guards describe permanently stopped caller generations. Ignore old
                // successful scans after unsubscribe, and rescan any concurrent joiner.
                for (BooleanSupplier consumer : stopped) cycle.consumers.remove(consumer);
                if (active != null && cycle.consumers.contains(active)) return true;
                if (cycle.consumers.isEmpty()) {
                    cycle.accepting=false;
                    return false;
                }
            }
        }
    }
    private static boolean sameSource(Task a, Task b) {
        return a.account.equals(b.account) && a.version.equals(b.version) && a.generation.equals(b.generation);
    }
    private static String authKey(Task t) { return t.account+"|"+t.version; }
    private static String authKey(Entry e) { return e.account+"|"+e.version; }
    private void pumpLocked(List<Runnable> actions) {
        while (running<2) {
            long now=clock.getAsLong();
            Entry selected=null;
            for (Entry e:entries.values()) {
                Cycle pending=e.pending;
                if (e.running!=null || pending==null || busyAccounts.contains(pending.task.account)) continue;
                if (authUntil.getOrDefault(authKey(pending.task),0L)>now) {
                    e.pending=null;
                    actions.add(() -> pending.completion.complete(AUTH_BLOCKED));
                    continue;
                }
                if (selected==null || e.order<selected.order) selected=e;
            }
            if (selected==null) return;
            Entry e=selected;
            Cycle cycle=e.pending;
            Task t=cycle.task;
            if (!e.account.equals(t.account) || !e.version.equals(t.version) || !e.generation.equals(t.generation)) {
                e.next=0; e.failures=0;
            }
            e.account=t.account; e.version=t.version; e.generation=t.generation;
            e.pending=null; e.running=cycle;
            running++; busyAccounts.add(t.account);
            actions.add(() -> dispatch(e,cycle));
        }
    }
    private void dispatch(Entry entry, Cycle cycle) {
        try {
            executor.execute(() -> {
                Result value;
                try {
                    value=consumersActive(cycle) ? cycle.task.work.call(() -> consumersActive(cycle)) : CANCELLED;
                } catch (Exception failure) { value=FAILED; }
                finish(entry,cycle,value);
            });
        } catch (RuntimeException rejected) {
            finish(entry,cycle,FAILED);
        }
    }
    private void finish(Entry e, Cycle cycle, Result value) {
        List<Runnable> actions = new ArrayList<>();
        Result result;
        synchronized (this) {
            e.running=null;
            running--; busyAccounts.remove(cycle.task.account);
            result = cycle.accepting ? value : CANCELLED;
            cycle.accepting=false; cycle.consumers.clear();
            if (result != CANCELLED) {
                long done=clock.getAsLong();
                if (result.auth) authUntil.put(authKey(e),done+1_800_000);
                long delay=result.success ? result.interval : result.auth ? 1_800_000 : BACKOFF[Math.min(e.failures++,BACKOFF.length-1)];
                if (result.success) e.failures=0;
                e.next=done+delay;
            }
            e.order=order++;
            pumpLocked(actions);
        }
        actions.forEach(Runnable::run);
        cycle.completion.complete(result);
    }
    static final class Snapshot {
        final int running, queued, retrying, auth; final long nextRetry;
        Snapshot(int running, int queued, int retrying, int auth, long nextRetry) {
            this.running=running; this.queued=queued; this.retrying=retrying; this.auth=auth; this.nextRetry=nextRetry;
        }
    }
    synchronized Snapshot snapshot() {
        int queued=0,retrying=0,auth=0; long retry=Long.MAX_VALUE, now=clock.getAsLong();
        for(Entry e:entries.values()) {
            boolean denied=authUntil.getOrDefault(authKey(e),0L)>now;
            if(denied) { auth++; retry=Math.min(retry,authUntil.get(authKey(e))); }
            else if(e.failures>0 && e.next>now) { retrying++; retry=Math.min(retry,e.next); }
            if(e.pending!=null) queued++;
        }
        return new Snapshot(running,queued,retrying,auth,retry==Long.MAX_VALUE?0:retry);
    }
    static long vehicleInterval(int charge, int lock, boolean known) {
        if(known && (charge==1 || charge==2)) return 150_000;
        if(lock==0) return 60_000;
        if(lock==1 && known) return 300_000;
        return 60_000;
    }
}
