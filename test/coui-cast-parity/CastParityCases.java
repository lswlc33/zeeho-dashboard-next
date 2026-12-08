package io.github.lswlc33.zeehowebnext.cast;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** 执行真实生产方法；Android、网卡枚举与 socket 是可控边界，不连接设备或真实网络。 */
public final class CastParityCases {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
    private static Object field(Object target, String name) throws Exception { return CastLifecycleCase.field(target, name); }
    private static void set(Object target, String name, Object value) throws Exception { CastLifecycleCase.set(target, name, value); }
    private static Object call(Object target, String name, Class<?>[] types, Object... values) throws Exception {
        return CastLifecycleCase.call(target, name, types, values);
    }
    private static void await(java.util.function.BooleanSupplier condition, String message) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(4);
        check(condition.getAsBoolean(), message);
    }
    private static final class EncoderEvents implements CastEncoder.Listener {
        volatile int fatal;
        String codec, mode;
        public void onFormatChanged(int width, int height, String codec, String mode) { this.codec = codec; this.mode = mode; }
        public void onFramesDropped(int count) {}
        public void onFirstKeyFrame() {}
        public void onFatal(String code, String detail) { fatal++; }
        public void onProjectionStopped() {}
    }
    private static CastTiers.Plan plan() throws Exception {
        // 用真实协商字段及档位规划，不另造编码参数策略。
        return CastTiers.plan(new CastWire.CaptureConfig(1024, 600, 30, 2, 2097152, true), CastTiers.PERFORMANCE, null, null);
    }
    @SuppressWarnings("unchecked")
    private static void encoderCases() throws Exception {
        MediaCodec.resetFixtures();
        List<MediaCodecInfo> candidates = new ArrayList<>();
        for (int i = 0; i < 8; i++) candidates.add(new MediaCodecInfo("fixture-hardware-" + i, true));
        candidates.add(new MediaCodecInfo("c2.android.fixture", false));
        MediaCodecList.preferred = "fixture-hardware-0";
        MediaCodecList.candidates = candidates.toArray(new MediaCodecInfo[0]);
        EncoderEvents events = new EncoderEvents();
        CastEncoder encoder = new CastEncoder(events);
        List<String> selected = (List<String>) call(encoder, "selectEncoders", new Class<?>[]{MediaFormat.class}, MediaFormat.createVideoFormat("video/avc", 1024, 600));
        check(selected.size() == 6, "编码候选总数有界");
        check(selected.get(0).equals("fixture-hardware-0") && selected.get(5).equals("c2.android.fixture"), "系统首选优先且软件编码器保留一个位置");
        check(selected.stream().distinct().count() == selected.size(), "编码器候选去重");

        MediaCodec.resetFixtures();
        MediaCodecList.preferred = "fixture-bad-hardware";
        MediaCodecList.candidates = new MediaCodecInfo[]{new MediaCodecInfo("fixture-bad-hardware", true), new MediaCodecInfo("c2.android.fixture", false)};
        MediaCodec.rejectStart.add("fixture-bad-hardware");
        events = new EncoderEvents(); encoder = new CastEncoder(events);
        check(encoder.start(plan()), "硬编 start 失败后转软件编码器");
        check(events.fatal == 0 && events.codec.equals("c2.android.fixture"), "候选失败不能提前发 fatal 或发布失败编码器");
        check(MediaCodec.attempts.equals(Arrays.asList("fixture-bad-hardware", "fixture-bad-hardware", "c2.android.fixture")), "每个候选带配置及默认配置分别重试");
        check(MediaCodec.instances.get(0).released && MediaCodec.instances.get(1).released && MediaCodec.instances.get(0).surface.released && MediaCodec.instances.get(1).surface.released, "失败候选和已创建 Surface 全部释放");
        encoder.stop();
        check(MediaCodec.instances.stream().allMatch(item -> item.released && (item.surface == null || item.surface.released)), "stop 释放成功候选及 Surface");

        MediaCodec.resetFixtures();
        MediaCodecList.preferred = "fixture-profile-only"; MediaCodec.rejectProfile.add("fixture-profile-only");
        events = new EncoderEvents(); encoder = new CastEncoder(events);
        check(encoder.start(plan()) && events.mode.equals("codec-default"), "去掉 profile 后同编码器可成功");
        check(MediaCodec.instances.size() == 2 && MediaCodec.instances.get(0).released, "profile 失败重新创建候选并释放旧实例");
        encoder.stop();

        MediaCodec.resetFixtures();
        MediaCodecList.rejectLookup = true;
        MediaCodecList.candidates = new MediaCodecInfo[]{new MediaCodecInfo("c2.android.lookup-fallback", false)};
        events = new EncoderEvents(); encoder = new CastEncoder(events);
        check(encoder.start(plan()) && events.codec.equals("c2.android.lookup-fallback"), "系统首选查询异常仍枚举软件候选");
        encoder.stop();

        MediaCodec.resetFixtures();
        MediaCodecList.preferred = "fixture-create-failed"; MediaCodec.rejectCreate.add("fixture-create-failed");
        MediaCodecList.candidates = new MediaCodecInfo[]{new MediaCodecInfo("c2.android.after-create", false)};
        events = new EncoderEvents(); encoder = new CastEncoder(events);
        check(encoder.start(plan()) && events.codec.equals("c2.android.after-create"), "create 抛 IOException 后继续下一候选");
        encoder.stop();

        MediaCodec.resetFixtures();
        MediaCodecList.preferred = "fixture-configure-failed"; MediaCodec.rejectConfigure.add("fixture-configure-failed");
        events = new EncoderEvents(); encoder = new CastEncoder(events);
        check(!encoder.start(plan()) && events.fatal == 1 && !encoder.isRunning(), "候选耗尽只报一次 fatal 且不进入运行态");
        check(MediaCodec.instances.size() == 2 && MediaCodec.instances.stream().allMatch(item -> item.released), "配置失败候选耗尽也不泄漏");
        encoder.stop();

        MediaCodec.resetFixtures();
        events = new EncoderEvents(); encoder = new CastEncoder(events);
        check(encoder.start(plan()), "drain 回归先建立运行态");
        MediaCodec.rejectDrain = true;
        EncoderEvents observed = events;
        await(() -> observed.fatal == 1, "drain RuntimeException 必须报 fatal");
        check(!encoder.isRunning(), "保留 58ea7c43：drain 退出后不再假报运行中");
        encoder.stop(); MediaCodec.resetFixtures();
    }
    private static final class SocketEvents implements CastP2pLink.Callback {
        final List<Socket> sockets = java.util.Collections.synchronizedList(new ArrayList<>());
        volatile int ready, errors;
        public void onPhase(String phase, String reason) {}
        public void onError(String code, String detail) { errors++; }
        public void onProbed(String host, long elapsed) {}
        public void onListenersReady() { ready++; }
        public void onSocket(int port, Socket socket) { sockets.add(socket); }
        public void onLog(String event, JSONObject data) {}
    }
    private static int pending(CastP2pLink link) {
        try {
            synchronized (field(link, "lifecycleLock")) { return ((List<?>) field(link, "pendingSockets")).size(); }
        } catch (Exception failure) { throw new AssertionError(failure); }
    }
    private static void socketCases() throws Exception {
        OfflineServerSocket.binds = 0; OfflineServerSocket.queues.clear();
        OfflineSocket.acceptStatus = true;
        OfflineSocket.readStarted = new CountDownLatch(1); OfflineSocket.release = new CountDownLatch(1);
        SocketEvents events = new SocketEvents();
        CastP2pLink link = new CastP2pLink(CastLifecycleCase.context(), events, new AtomicLong(1));
        link.start(CastLifecycleCase.profile(), 1);
        call(link, "probe", new Class<?>[]{String.class}, "192.0.2.1");
        check(OfflineSocket.readStarted.await(2, TimeUnit.SECONDS) && OfflineServerSocket.binds == 3, "探测写出前已绑定三端口");
        OfflineSocket first = new OfflineSocket(), replacement = new OfflineSocket(), stranger = new OfflineSocket();
        stranger.peer = InetAddress.getByName("192.0.2.99");
        OfflineServerSocket.offer(CastWire.PORT_DATA, first);
        CastP2pLink activeLink = link;
        await(() -> pending(activeLink) == 1, "协议确认前暂存反连 socket");
        OfflineServerSocket.offer(CastWire.PORT_DATA, replacement);
        await(() -> first.closed, "同端口重复反连关闭旧 socket");
        check(pending(link) == 1 && events.sockets.isEmpty(), "每端口最多留一个且未确认不交给业务");
        OfflineServerSocket.offer(CastWire.PORT_MEDIA, stranger);
        await(() -> stranger.closed, "非车机源地址拒绝并关闭");
        OfflineServerSocket.offer(CastWire.PORT_MEDIA, new OfflineSocket());
        OfflineServerSocket.offer(CastWire.PORT_CONTROL, new OfflineSocket());
        await(() -> pending(activeLink) == 3, "三个合法端口都暂存到协议确认");
        OfflineSocket.release.countDown();
        await(() -> events.ready == 1 && events.sockets.size() == 3, "协议确认只交付当前三条连接");
        check(!events.sockets.contains(first) && events.sockets.contains(replacement), "不交付被替代的连接");
        check(field(link, "timeoutTask") != null, "三通道没有视频时保留超时");
        CastService service = new CastService(); set(service, "p2p", link);
        set(service, "attemptBaseSentFrames", 7L); set(service, "sentFramesTotal", 7L);
        service.onFrameSent(128, true);
        check(field(link, "timeoutTask") == null && (Boolean) field(link, "streaming"), "服务本轮首视频包取消握手超时（非仅 TCP 就绪）");
        link.stop();
        check(events.sockets.stream().allMatch(socket -> ((OfflineSocket) socket).closed), "stop 关闭已交付反连 socket");
        check(events.errors == 0, "主动停止不报迟到网络错误");

        OfflineServerSocket.binds = 0; OfflineServerSocket.queues.clear();
        OfflineSocket.readStarted = new CountDownLatch(1); OfflineSocket.release = new CountDownLatch(1);
        SocketEvents stopped = new SocketEvents();
        link = new CastP2pLink(CastLifecycleCase.context(), stopped, new AtomicLong(1));
        link.start(CastLifecycleCase.profile(), 1); call(link, "probe", new Class<?>[]{String.class}, "192.0.2.1");
        check(OfflineSocket.readStarted.await(2, TimeUnit.SECONDS), "待停止探测已进入阻塞读");
        OfflineSocket held = new OfflineSocket(); OfflineServerSocket.offer(CastWire.PORT_DATA, held);
        CastP2pLink stopping = link;
        await(() -> pending(stopping) == 1, "停止前存在暂存 socket");
        link.stop(); OfflineSocket.release.countDown();
        check(held.closed && pending(link) == 0, "stop 回收暂存 socket");
        Thread.sleep(20);
        check(stopped.ready == 0 && stopped.sockets.isEmpty(), "停止后的探测回包不能激活旧连接");
    }
    private static void routeCases() throws Exception {
        Context context = CastLifecycleCase.context();
        android.net.ConnectivityManager manager = (android.net.ConnectivityManager) context.services.get(Context.CONNECTIVITY_SERVICE);
        android.net.Network network = manager.networks[0];
        BoundFactory factory = (BoundFactory) network.factory;
        network.properties.addresses.get(0).address = InetAddress.getByName("192.168.8.2");
        network.properties.addresses.get(0).prefix = 23;
        CastP2pLink link = new CastP2pLink(context, new SocketEvents(), new AtomicLong(1));
        Socket routed = (Socket) call(link, "newSocketBoundTo", new Class<?>[]{String.class}, "192.168.9.1");
        check(factory.creates == 1 && routed instanceof OfflineSocket, "Network 绑定使用实际 /23 子网而非固定 /24"); routed.close();
        network.caps.vpn = true;
        expectNoRoute(link, "VPN 不能代替车机出口"); network.caps.vpn = false; network.caps.wifi = false;
        expectNoRoute(link, "蜂窝网络不能代替车机出口"); network.caps.wifi = true;
        manager.networks = new android.net.Network[0];
        OfflineNetworkInterface.interfaces.add(new OfflineNetworkInterface("wlan0", "192.168.8.2", 23));
        expectNoRoute(link, "未注册 Network 的普通网卡不冒充 P2P");
        OfflineNetworkInterface.interfaces.add(new OfflineNetworkInterface("p2p-fixture", "192.168.8.2", 23));
        OfflineSocket bound = (OfflineSocket) call(link, "newSocketBoundTo", new Class<?>[]{String.class}, "192.168.9.1");
        check(((InetSocketAddress) bound.bound).getAddress().equals(InetAddress.getByName("192.168.8.2")), "未注册 Network 时绑定实际 P2P 接口本地地址"); bound.close();
        OfflineNetworkInterface.interfaces.clear();
    }
    private static void expectNoRoute(CastP2pLink link, String label) throws Exception {
        try { call(link, "newSocketBoundTo", new Class<?>[]{String.class}, "192.168.9.1"); throw new AssertionError(label); }
        catch (InvocationTargetException failure) { check(failure.getCause() instanceof IOException, label); }
    }

    private static void bridgeAndControlCases() throws Exception {
        android.app.Activity activity = new android.app.Activity();
        android.webkit.WebView web = new android.webkit.WebView();
        ZeehoCastBridge bridge = new ZeehoCastBridge(activity, web);
        check(!new JSONObject(bridge.getDiagnostics("5")).optBoolean("ok"), "COUI 未可信页面不能读取内部诊断");
        bridge.setDocumentTrusted(true);
        check(new JSONObject(bridge.getDiagnostics("5")).optBoolean("ok"), "COUI 可信页面可读取诊断");
        check(!ZeehoCastBridge.forgetProfile((Context) null), "COUI 原生清配对拒绝空 Context");
        activity.getSharedPreferences(ZeehoCastBridge.PREFS_NAME, 0).edit().putString(ZeehoCastBridge.KEY_LAST_PROFILE, "fixture-profile").apply();
        check(ZeehoCastBridge.forgetProfile(activity) && !activity.getSharedPreferences(ZeehoCastBridge.PREFS_NAME, 0).contains(ZeehoCastBridge.KEY_LAST_PROFILE), "保留 COUI 原生清配对及删后回读");
        bridge.release();
        check(!new JSONObject(bridge.getDiagnostics("5")).optBoolean("ok"), "释放后的桥不得读取诊断");
        CastControlChannel control = new CastControlChannel(activity, new CastControlChannel.Listener() {
            public void onStartSignal() {} public void onClientInfoAnswered(boolean ok) {} public void onSerialChecked(String sn, String set) {}
            public void onFrame(String direction, int type, int bytes) {} public void onControlClosed(String reason) {}
        }, new AtomicLong(1));
        java.io.ByteArrayOutputStream replacedOutput = new java.io.ByteArrayOutputStream();
        set(control, "socket", new Socket() {
            public java.io.OutputStream getOutputStream() { return replacedOutput; }
        });
        set(control, "mirrorStarted", true);
        control.closeQuietly("replaced");
        check(replacedOutput.size() == 0, "替换重复控制连接时不向车机发送停止镜像指令");

        CastControlChannel stopped = new CastControlChannel(activity, new CastControlChannel.Listener() {
            public void onStartSignal() {} public void onClientInfoAnswered(boolean ok) {} public void onSerialChecked(String sn, String set) {}
            public void onFrame(String direction, int type, int bytes) {} public void onControlClosed(String reason) {}
        }, new AtomicLong(1));
        java.io.ByteArrayOutputStream stoppedOutput = new java.io.ByteArrayOutputStream();
        set(stopped, "socket", new Socket() {
            public java.io.OutputStream getOutputStream() { return stoppedOutput; }
        });
        set(stopped, "mirrorStarted", true);
        stopped.closeQuietly("stopped");
        CastWire.ControlFrame stopMirror = CastWire.ControlFrame.read(new java.io.ByteArrayInputStream(stoppedOutput.toByteArray()));
        check(stopMirror != null && stopMirror.type == CastWire.MSG_MIRROR_CONTROL
                && stopMirror.bodyText().equals("{\"control\":0}"), "主动停止时仍发送停止镜像指令");
        for (int type : new int[]{CastWire.MSG_PING, CastWire.MSG_ACK, CastWire.MSG_INFO_A, CastWire.MSG_INFO_B, CastWire.MSG_RUNNING_LOG, CastWire.MSG_CLIENT_INFO_REQUEST}) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] body = "{\"HUID\":\"fixture-huid\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            boolean accepted = (Boolean) call(control, "dispatch", new Class<?>[]{CastWire.ControlFrame.class, java.io.OutputStream.class}, new CastWire.ControlFrame(type, 0x87654321, body), output);
            CastWire.ControlFrame reply = CastWire.ControlFrame.read(new java.io.ByteArrayInputStream(output.toByteArray()));
            check(accepted && reply != null && reply.code == 0x87654321, "所有控制回复保留请求 frame.code：" + type);
        }
    }

    static void run() throws Exception {
        encoderCases(); socketCases(); routeCases(); bridgeAndControlCases();
        System.out.println("PASS COUI 投屏新增行为回归（" + checks + " 项）；只用离线边界，不代表系统/实车验收");
    }
}
