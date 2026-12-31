package io.github.lswlc33.zeehowebnext;

import java.util.ArrayList;
import java.util.List;

/** 执行生产窗口代次管理，覆盖快速切换、旧回调和系统移除失败；不依赖 Android 桩。 */
public final class BackgroundWindowLeaseTest {
    static final class Host implements BackgroundWindowLease.Host<String> {
        int next; boolean failAttach, failRemove;
        final List<String> events = new ArrayList<>(), live = new ArrayList<>();
        public String attach() throws Exception {
            if (failAttach) throw new Exception("attach");
            String w = "window" + ++next; live.add(w); events.add("add:" + w); return w;
        }
        public void remove(String w) throws Exception {
            if (failRemove) throw new Exception("remove");
            live.remove(w); events.add("remove:" + w);
        }
    }
    static int checks;
    static void check(boolean ok, String message) { checks++; if (!ok) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        Host host = new Host(); BackgroundWindowLease<String> lease = new BackgroundWindowLease<>(host);
        Object a = new Object(), b = new Object();
        lease.reconcile(1, a, true); String first = lease.current();
        lease.reconcile(2, a, true);
        check(host.next == 1 && host.live.size() == 1, "重复启动/页面重建不得重复挂载");
        lease.reconcile(3, b, true); String second = lease.current();
        check(host.events.indexOf("add:" + second) < host.events.indexOf("remove:" + first), "交接必须先建后拆");
        check(!lease.detached(first) && lease.current().equals(second), "旧 detach 不能清掉新窗口");
        check(!lease.reconcile(2, a, false) && lease.current().equals(second), "旧释放不能覆盖新归属");
        lease.reconcile(5, b, false);
        check(host.live.isEmpty() && lease.windows().isEmpty(), "关闭应清理全部窗口");
        check(!lease.reconcile(4, a, true) && host.live.isEmpty(), "关闭后迟到重试不得复活");
        lease.reconcile(6, a, true); first = lease.current(); host.failAttach = true;
        try { lease.reconcile(7, b, true); throw new AssertionError("应返回挂载失败"); } catch (Exception expected) { }
        check(lease.current().equals(first) && host.live.size() == 1, "新建失败保留旧窗口");
        host.failAttach = false; host.failRemove = true;
        try { lease.reconcile(8, b, true); throw new AssertionError("应返回清理失败"); } catch (Exception expected) { }
        check(host.live.size() == 2 && lease.windows().size() == 2, "清理失败不得遗失旧窗口引用");
        host.failRemove = false; lease.reconcile(8, b, true);
        check(host.live.size() == 1 && lease.windows().size() == 1, "同代重试只清理，不重复创建");
        host.failRemove = true;
        try { lease.reconcile(9, b, false); throw new AssertionError("应返回关闭失败"); } catch (Exception expected) { }
        check(lease.current() == null && lease.windows().size() == 1, "关闭失败仍追踪待清理窗口");
        host.failRemove = false; lease.reconcile(9, b, false);
        check(lease.windows().isEmpty() && host.live.isEmpty(), "关闭重试完成清理");
        lease.reconcile(10, a, true); first = lease.current(); host.live.remove(first);
        check(lease.detached(first) && lease.current() == null, "识别系统意外移除");
        lease.reconcile(11, a, true);
        check(host.live.size() == 1 && !lease.current().equals(first), "系统移除后可重新挂载");
        lease.reconcile(12, a, false);
        check(host.live.isEmpty(), "最终无窗口泄漏");
        System.out.println("PASS BackgroundWindowLease: " + checks + " checks");
    }
}
