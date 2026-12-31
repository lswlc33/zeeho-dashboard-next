package io.github.lswlc33.zeehowebnext;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 进程级原生资源准备任务；Activity 只订阅状态，不持有下载或 WebView。 */
public final class StartupController {
    private static volatile StartupController instance;
    private final Context app;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService control = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-startup-control"); t.setDaemon(true); return t;
    });
    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<>();
    private volatile State state = new State(0, "idle", 0, -1, false, false, "");
    private long sequence, inspectionSequence;
    private boolean inspecting;
    private WebCache cache, inspectionCache;

    public static StartupController get(Context context) {
        StartupController current = instance;
        if (current != null) return current;
        synchronized (StartupController.class) {
            if (instance == null) instance = new StartupController(context.getApplicationContext());
            return instance;
        }
    }
    private StartupController(Context app) { this.app = app; }

    public static final class State {
        public final long taskId, done, total;
        public final int resourceIndex, resourceCount;
        public final String phase, error;
        public final boolean busy, ready;
        State(long taskId, String phase, long done, long total, boolean busy, boolean ready, String error) {
            this(taskId, phase, done, total, busy, ready, error, 0, 0);
        }
        State(long taskId, String phase, long done, long total, boolean busy, boolean ready, String error,
              int resourceIndex, int resourceCount) {
            this.taskId = taskId; this.phase = phase; this.done = done; this.total = total;
            this.busy = busy; this.ready = ready; this.error = error;
            this.resourceIndex = resourceIndex; this.resourceCount = resourceCount;
        }
    }
    public interface Listener { void onState(State state); }
    public interface Subscription extends AutoCloseable { @Override void close(); }
    private final class Observer implements Subscription {
        final Listener listener;
        volatile boolean closed;
        Observer(Listener listener) { this.listener = listener; }
        @Override public void close() { closed = true; observers.remove(this); }
        void deliver(State value) {
            if (closed || value != state) return;
            try { listener.onState(value); } catch (RuntimeException ignored) { /* 一个窗口不能打断其它订阅。 */ }
        }
    }
    public State snapshot() { return state; }
    public State getState() { return snapshot(); }
    /** 只读准备结果；Main 仍须 prepareStartupAsync，再走自己的导航/ready 验收。 */
    public boolean readinessCache() { return state.ready; }
    public synchronized String cachedBuild() {
        WebCache.Snapshot active = cache == null ? null : cache.active();
        return active == null ? "" : active.build;
    }
    public Subscription subscribe(Listener listener) {
        if (listener == null) throw new IllegalArgumentException("listener");
        Observer observer = new Observer(listener); observers.add(observer);
        ui.post(() -> observer.deliver(state));
        return observer;
    }
    private void publish(State value) {
        state = value;
        ui.post(() -> { for (Observer observer : observers) observer.deliver(value); });
    }
    /** onResume 的纯本地预检：离线有效快照可直接进入，不启动资源下载。 */
    public synchronized void refresh() {
        if (state.busy || inspecting) return;
        inspecting = true;
        publish(new State(state.taskId, "checking", 0, -1, true, false, ""));
        final long generation = sequence, inspection = ++inspectionSequence;
        control.execute(() -> {
            final WebCache local;
            try { local = new WebCache(app, WebCache.LOGICAL_ORIGIN); }
            catch (RuntimeException failure) { finishInspection(generation, inspection, null, failure.getMessage()); return; }
            synchronized (StartupController.this) {
                if (generation != sequence || inspection != inspectionSequence || !inspecting) { local.cancelNative(); return; }
                inspectionCache = local;
            }
            try {
                local.prepareStartupAsync(() -> finishInspection(generation, inspection, local, null),
                    error -> finishInspection(generation, inspection, local, error));
            } catch (RuntimeException failure) { finishInspection(generation, inspection, local, failure.getMessage()); }
        });
    }
    public void inspectLocalAsync() { refresh(); }

    private void finishInspection(long generation, long inspection, WebCache local, String error) {
        // 旧快照缺图标或许可不妨碍主文档离线加载；完整资产验收只用于新初始化。
        boolean ready = false;
        try { ready = error == null && local != null && local.canEnterActive(); }
        catch (RuntimeException failure) { error = failure.getMessage() == null ? "cache_unavailable" : failure.getMessage(); }
        synchronized (this) {
            if (inspection != inspectionSequence || generation != sequence || !inspecting) {
                if (local != null) local.cancelNative();
                return;
            }
            inspecting = false; inspectionCache = null;
            if (local != null) {
                WebCache previous = cache; cache = local;
                if (previous != null && previous != local) previous.cancelNative();
            }
            publish(new State(state.taskId, error != null ? "error" : ready ? "ready" : "idle",
                0, -1, false, ready, error == null ? "" : error));
        }
    }

    public synchronized void initialize(boolean force) {
        if (state.busy && !inspecting && !force) return;
        // 本地预检不能在新初始化之后覆盖状态或继续更改共享快照。
        ++inspectionSequence; inspecting = false;
        WebCache inspection = inspectionCache; inspectionCache = null;
        if (inspection != null) inspection.cancelNative();
        WebCache previous = cache; cache = null;
        if (previous != null) previous.cancelNative();
        final long id = ++sequence;
        publish(new State(id, "preparing", 0, -1, true, false, ""));
        control.execute(() -> {
            // 构造/SharedPreferences/共享磁盘锁都在后台，主线程只交换小状态对象。
            final WebCache next;
            try { next = new WebCache(app, WebCache.LOGICAL_ORIGIN, !force); }
            catch (RuntimeException failure) { finish(id, false, failure.getMessage()); return; }
            synchronized (StartupController.this) {
                if (id != sequence || !state.busy) { next.cancelNative(); return; }
                cache = next;
            }
            try {
                next.initializeNativeAsync(force, new WebCache.Progress() {
                    @Override public void onResource(int index, int count) {
                        synchronized (StartupController.this) {
                            if (id != sequence || !state.busy) return;
                            // 新资源尚未收到响应头，不能沿用上一份字节或猜总大小。
                            publish(new State(id, "downloading", 0, -1, true, false, "", index, count));
                        }
                    }
                    @Override public void onProgress(int percent, long done, long total) {
                        synchronized (StartupController.this) {
                            if (id != sequence || !state.busy) return;
                            State previous = state;
                            // done/total 是当前资源真实字节；没有 Content-Length 就保持未知。
                            publish(new State(id, "downloading", done, total > 0 ? total : -1, true, false, "",
                                previous.resourceIndex, previous.resourceCount));
                        }
                    }
                }, new WebCache.Callback() {
                    @Override public void onSuccess() {
                        try { finish(id, next.hasActive() && next.hasCompleteActive(), ""); }
                        catch (RuntimeException failure) { finish(id, false, failure.getMessage()); }
                    }
                    @Override public void onError(String message) { finish(id, false, message); }
                }, () -> id == state.taskId && state.busy);
            } catch (RuntimeException failure) { finish(id, false, failure.getMessage()); }
        });
    }
    private synchronized void finish(long id, boolean success, String error) {
        if (id != sequence || !state.busy) return;
        State previous = state;
        publish(new State(id, success ? "ready" : "error", previous.done, previous.total, false, success,
            success ? "" : error == null || error.isEmpty() ? "cache_unavailable" : error,
            previous.resourceIndex, previous.resourceCount));
    }
    public synchronized void cancel() {
        // checking 是只读预检，不是用户发起的下载；取消不能清掉本来可用的入口。
        if (!state.busy || inspecting) return;
        ++sequence; ++inspectionSequence;
        WebCache previous = cache;
        if (previous != null) previous.cancelNative();
        publish(new State(state.taskId, "cancelled", state.done, state.total, false, false, "",
            state.resourceIndex, state.resourceCount));
    }
}
