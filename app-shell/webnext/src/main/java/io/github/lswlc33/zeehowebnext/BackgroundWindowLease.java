package io.github.lswlc33.zeehowebnext;

import java.util.ArrayList;
import java.util.List;

/** 窗口归属与代次独立于 Android，防止迟到操作覆盖用户新选择。仅在主线程使用。 */
final class BackgroundWindowLease<W> {
    interface Host<W> {
        W attach() throws Exception;
        void remove(W window) throws Exception;
    }
    private final Host<W> host;
    private long revision = -1;
    private Object owner;
    private W window;
    private final List<W> retiring = new ArrayList<>();

    BackgroundWindowLease(Host<W> host) { this.host = host; }
    W current() { return window; }
    List<W> windows() {
        List<W> result = new ArrayList<>(retiring);
        if (window != null) result.add(window);
        return result;
    }
    boolean reconcile(long ticket, Object nextOwner, boolean wanted) throws Exception {
        if (ticket < revision) return false;
        revision = ticket;
        if (!wanted) {
            if (window != null) retiring.add(window);
            window = null;
            owner = null;
        } else if (window == null || owner != nextOwner) {
            // 新建失败不改变旧归属；成功后先交接新窗口，再回收旧窗口。
            W replacement = host.attach();
            if (window != null) retiring.add(window);
            window = replacement;
            owner = nextOwner;
        }
        Exception failure = null;
        for (int i = retiring.size() - 1; i >= 0; i--) {
            try { host.remove(retiring.get(i)); retiring.remove(i); }
            catch (Exception error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
        }
        // 移除失败仍保留引用，重试可以继续清理，不把丢失引用当作窗口已消失。
        if (failure != null) throw failure;
        return true;
    }
    boolean detached(W expected) {
        retiring.remove(expected);
        if (window != expected) return false;
        window = null;
        owner = null;
        return true;
    }
}
