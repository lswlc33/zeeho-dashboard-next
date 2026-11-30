package io.github.lswlc33.zeehowebnext.cast;

import android.media.MediaCodec;
import android.media.projection.MediaProjectionManager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** 只执行生产 Java；Android 编码输出/Socket 为边界桩，不代表真机或实车验收。 */
public final class CastProtocolRegression {
    private static int checks;
    private static final byte[] IDR = {0, 0, 0, 1, 0x65, 42};
    private static final byte[] DELTA = {0, 0, 0, 1, 0x41, 42};
    private static final byte[] CSD = {0, 0, 0, 1, 0x67, 42, 0, 0, 0, 1, 0x68, 42};

    private static void check(boolean result, String label) {
        checks++;
        if (!result) throw new AssertionError(label);
    }

    private static CastEncoder encoder() throws Exception {
        CastEncoder encoder = new CastEncoder(new CastEncoder.Listener() {
            public void onFormatChanged(int w, int h, String name, String mode) { }
            public void onFramesDropped(int count) { }
            public void onFirstKeyFrame() { }
            public void onFatal(String code, String detail) { throw new AssertionError(code + ": " + detail); }
            public void onProjectionStopped() { }
        });
        CastLifecycleCase.set(encoder, "running", true);
        CastLifecycleCase.set(encoder, "codec", MediaCodec.createByCodecName("protocol-fixture"));
        return encoder;
    }

    private static void enqueue(CastEncoder encoder, boolean key, long pts) throws Exception {
        CastLifecycleCase.call(encoder, "enqueue", new Class[]{CastEncoder.Frame.class},
                new CastEncoder.Frame(key ? IDR : DELTA, key, pts));
    }

    private static void output(CastEncoder encoder, byte[] payload, int flags) throws Exception {
        MediaCodec source = (MediaCodec) CastLifecycleCase.field(encoder, "codec");
        // 验证真实 BufferInfo 的非零 offset/size，前后垃圾不可进入视频包。
        source.output = ByteBuffer.allocate(payload.length + 7);
        source.output.position(3);
        source.output.put(payload);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        info.offset = 3;
        info.size = payload.length;
        info.flags = flags;
        CastLifecycleCase.call(encoder, "handleOutputBuffer",
                new Class[]{MediaCodec.class, int.class, MediaCodec.BufferInfo.class}, source, 0, info);
    }

    private static void speedQuery() throws Exception {
        CastControlChannel channel = new CastControlChannel(CastLifecycleCase.context(),
                new CastControlChannel.Listener() {
                    public void onStartSignal() { }
                    public void onClientInfoAnswered(boolean ok) { }
                    public void onSerialChecked(String sn, String clientSet) { }
                    public void onFrame(String direction, int type, int bytes) { }
                    public void onControlClosed(String reason) { }
                }, new AtomicLong(1));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CastLifecycleCase.call(channel, "dispatch", new Class[]{CastWire.ControlFrame.class, OutputStream.class},
                new CastWire.ControlFrame(0x10690, 0x87654321, new byte[0]), bytes);
        CastWire.ControlFrame ack = CastWire.ControlFrame.read(new ByteArrayInputStream(bytes.toByteArray()));
        check(ack != null && ack.type == 0x10691 && ack.code == 0x87654321 && ack.body.length == 0,
                "10922 链路速度查询必须回空 ACK 并保留 code");
        for (int command : new int[]{0x103b0, 0x103a0, 0x10470, 0x104a0, 0x10020, 0x10691, 0x80000010}) {
            bytes.reset();
            CastLifecycleCase.call(channel, "dispatch", new Class[]{CastWire.ControlFrame.class, OutputStream.class},
                    new CastWire.ControlFrame(command, 41, new byte[0]), bytes);
            check(bytes.size() == 0, "未知 Android 通知及 ACK 不盲目回包: " + Integer.toHexString(command));
        }
    }

    private static void queueRecovery() throws Exception {
        CastEncoder encoder = encoder();
        try {
            enqueue(encoder, false, 0);
            check(encoder.pollFrame(0) == null, "新流必须从关键帧开始");
            enqueue(encoder, true, 1);
            for (int i = 2; i <= CastEncoder.FRAME_QUEUE_LIMIT + 1; i++) enqueue(encoder, false, i);
            check(encoder.pollFrame(0) == null, "溢出后不能发送缺少 IDR/参考帧的 P 帧");
            enqueue(encoder, false, 10);
            check(encoder.pollFrame(0) == null, "丢失参考链后持续等待新关键帧");
            enqueue(encoder, true, 11);
            enqueue(encoder, false, 12);
            check(encoder.pollFrame(0).presentationTimeUs == 11, "新关键帧恢复出队");
            check(encoder.pollFrame(0).presentationTimeUs == 12, "恢复后保持连续 P 帧");
            check(encoder.getFramesDropped() >= 6, "统计清掉的参考链及等待期间丢帧");
            check(((MediaCodec) CastLifecycleCase.field(encoder, "codec")).syncRequests > 0,
                    "丢参考链必须请求新关键帧");
        } finally { encoder.stop(); }
    }

    private static void queueLimits() throws Exception {
        CastEncoder encoder = encoder();
        try {
            enqueue(encoder, true, 1);
            for (int i = 2; i <= CastEncoder.FRAME_QUEUE_LIMIT; i++) enqueue(encoder, false, i);
            enqueue(encoder, true, 20);
            CastEncoder.Frame resumed = encoder.pollFrame(0);
            check(resumed != null && resumed.keyframe && resumed.presentationTimeUs == 20,
                    "满队列遇到新 IDR 可立即清旧 GOP 并恢复");
            check(encoder.getQueuedFrames() == 0 && (Integer) CastLifecycleCase.field(encoder, "queuedBytes") == 0,
                    "出队同步扣除字节统计");
            byte[] oversized = new byte[CastEncoder.FRAME_QUEUE_BYTES_LIMIT + 1];
            CastLifecycleCase.call(encoder, "enqueue", new Class[]{CastEncoder.Frame.class},
                    new CastEncoder.Frame(oversized, true, 21));
            check(encoder.pollFrame(0) == null, "单帧超过字节上限不能入队");
            enqueue(encoder, false, 22);
            check(encoder.pollFrame(0) == null, "拒绝超大 IDR 后不能漏出依赖帧");
            byte[] large = new byte[CastEncoder.FRAME_QUEUE_BYTES_LIMIT / 2 + 1];
            CastLifecycleCase.call(encoder, "enqueue", new Class[]{CastEncoder.Frame.class},
                    new CastEncoder.Frame(large, true, 23));
            CastLifecycleCase.call(encoder, "enqueue", new Class[]{CastEncoder.Frame.class},
                    new CastEncoder.Frame(large, false, 24));
            check(encoder.getQueuedFrames() == 0, "只有两帧仍须触发总字节上限并清 GOP");
            enqueue(encoder, true, 25);
            check(encoder.pollFrame(0).presentationTimeUs == 25, "字节溢出后新 IDR 恢复");
            enqueue(encoder, false, 26);
            encoder.stop();
            check(encoder.getQueuedFrames() == 0 && (Integer) CastLifecycleCase.field(encoder, "queuedBytes") == 0,
                    "stop 清除队列及字节占用");
        } finally { encoder.stop(); }
    }

    private static void firstFrame() throws Exception {
        CastEncoder encoder = encoder();
        try {
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            check(encoder.pollFrame(0) == null, "缺少 SPS/PPS 的首帧不能宣告可解码");
            MediaCodec source = (MediaCodec) CastLifecycleCase.field(encoder, "codec");
            source.outputFormat.setByteBuffer("csd-0", ByteBuffer.wrap(CSD));
            CastLifecycleCase.call(encoder, "readOutputFormat", new Class[]{MediaCodec.class}, source);
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            CastEncoder.Frame frame = encoder.pollFrame(0);
            check(frame != null && frame.keyframe && CastEncoder.hasSpsPps(frame.data) && encoder.hasParameterSets(),
                    "csd-0 合并参数集可补齐首个 IDR 且诊断可见");
            int[] first = CastEncoder.scanAnnexB(frame.data).get(0);
            check((frame.data[first[0] + first[1]] & 31) == 9, "AUD 应位于参数集与 IDR 之前");
            output(encoder, new byte[]{0, 0, 0, 1, 9, 0x10, 0, 0, 0, 1, 0x65, 42}, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            frame = encoder.pollFrame(0);
            first = CastEncoder.scanAnnexB(frame.data).get(0);
            check((frame.data[first[0] + first[1]] & 31) == 9 && CastEncoder.hasSpsPps(frame.data),
                    "原始帧已有 AUD 时参数集仍插在 AUD 之后");
        } finally { encoder.stop(); }
        encoder = encoder();
        try {
            byte[] inline = new byte[CSD.length + IDR.length];
            System.arraycopy(CSD, 0, inline, 0, CSD.length);
            System.arraycopy(IDR, 0, inline, CSD.length, IDR.length);
            output(encoder, inline, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            check(encoder.pollFrame(0) != null, "内联完整参数集可作为首帧");
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            CastEncoder.Frame frame = encoder.pollFrame(0);
            check(frame != null && CastEncoder.hasSpsPps(frame.data), "后续 IDR 能复用内联参数集");
            output(encoder, new byte[]{1, 2, 3}, 0);
            output(encoder, DELTA, 0);
            check(encoder.pollFrame(0) == null, "丢弃无法解析的编码输出后等待新 IDR");
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            check(encoder.pollFrame(0).keyframe, "坏帧后新 IDR 恢复");
            CastLifecycleCase.set(encoder, "csd0", new byte[0]);
            CastLifecycleCase.set(encoder, "csd1", new byte[0]);
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            output(encoder, DELTA, 0);
            check(encoder.pollFrame(0) == null, "流中丢失参数集的 IDR 后也不发送依赖 P 帧");
        } finally { encoder.stop(); }
    }

    private static void checkBytes(byte[] actual, byte[] expected, String label) {
        check(Arrays.equals(actual, expected), label + ": " + Arrays.toString(actual));
    }

    private static void malformedAnnexBRecovery(byte[] malformed, String label) throws Exception {
        CastEncoder encoder = encoder();
        try {
            MediaCodec source = (MediaCodec) CastLifecycleCase.field(encoder, "codec");
            source.outputFormat.setByteBuffer("csd-0", ByteBuffer.wrap(CSD));
            CastLifecycleCase.call(encoder, "readOutputFormat", new Class[]{MediaCodec.class}, source);
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            CastEncoder.Frame first = encoder.pollFrame(0);
            check(first != null && first.keyframe && CastEncoder.hasSpsPps(first.data), label + "：先建立完整参考链");
            int syncBefore = source.syncRequests;
            long droppedBefore = encoder.getFramesDropped();
            output(encoder, malformed, 0);
            check(encoder.pollFrame(0) == null, label + "：坏输出不能补 AUD 后作为视频发送");
            check(encoder.getFramesDropped() > droppedBefore, label + "：记录坏输出丢帧");
            check(source.syncRequests > syncBefore, label + "：丢失参考链立即请求新 IDR");
            output(encoder, DELTA, 0);
            check(encoder.pollFrame(0) == null, label + "：后续 P 帧等待新 IDR");
            output(encoder, IDR, MediaCodec.BUFFER_FLAG_KEY_FRAME);
            CastEncoder.Frame recovered = encoder.pollFrame(0);
            check(recovered != null && recovered.keyframe && CastEncoder.hasSpsPps(recovered.data),
                    label + "：新 IDR 带参数集恢复");
            output(encoder, DELTA, 0);
            CastEncoder.Frame delta = encoder.pollFrame(0);
            check(delta != null && !delta.keyframe, label + "：恢复后重新允许连续 P 帧");
        } finally { encoder.stop(); }
    }

    private static void avcc258Boundary() {
        // 必须保留长度前缀优先校验，不能为修复 Annex-B 坏帧而回退成起始码优先。
        byte[] avcc = new byte[262];
        Arrays.fill(avcc, 4, avcc.length, (byte) 42);
        avcc[2] = 1;
        avcc[3] = 2;
        avcc[4] = 0x65;
        byte[] converted = CastEncoder.toAnnexB(avcc);
        check(converted.length == 262, "258-byte AVCC NAL 转换不改变总长度");
        checkBytes(Arrays.copyOf(converted, 5), new byte[]{0, 0, 0, 1, 0x65}, "258-byte AVCC 前缀转换 golden");
        checkBytes(Arrays.copyOf(avcc, 5), new byte[]{0, 0, 1, 2, 0x65}, "AVCC 源数据保持不变");
        check(Arrays.equals(Arrays.copyOfRange(converted, 4, converted.length),
                Arrays.copyOfRange(avcc, 4, avcc.length)), "AVCC 转换保留完整 NAL payload");
    }

    private static final class StreamCountingSocket extends Socket {
        int inputAccesses;
        int outputAccesses;
        int closes;
        public InputStream getInputStream() {
            inputAccesses++;
            return new ByteArrayInputStream(new byte[0]);
        }
        public OutputStream getOutputStream() {
            outputAccesses++;
            return new ByteArrayOutputStream();
        }
        public void close() { closes++; }
        public boolean isClosed() { return closes > 0; }
    }

    private static CastMediaChannel.Host inactiveMediaHost(List<String> reasons) {
        return new CastMediaChannel.Host() {
            public CastTiers.Plan onConfigure(CastWire.CaptureConfig config) { throw new AssertionError("inactive configure"); }
            public boolean onStartCasting() { throw new AssertionError("inactive start"); }
            public CastTiers.Plan currentPlan() { throw new AssertionError("inactive plan"); }
            public boolean wantsExtendedFrames() { throw new AssertionError("inactive negotiation"); }
            public void onFrame(String direction, int command, int bytes) { throw new AssertionError("inactive frame"); }
            public void onMediaClosed(String reason) { reasons.add(reason); }
        };
    }

    private static void closedMediaWorker() {
        List<String> reasons = new ArrayList<>();
        CastMediaChannel channel = new CastMediaChannel(inactiveMediaHost(reasons), new AtomicLong(1));
        channel.closeQuietly("replaced");
        StreamCountingSocket socket = new StreamCountingSocket();
        channel.serve(socket, 1);
        channel.closeQuietly("stopped");
        check(socket.isClosed() && socket.closes == 1, "10921 已关闭 worker 仍须关闭迟到 socket 一次");
        check(socket.inputAccesses == 0 && socket.outputAccesses == 0, "10921 已关闭 worker 不得获取 socket stream");
        check(reasons.equals(List.of("replaced")), "10921 迟到 worker 保留首次关闭原因且只回调一次");
    }

    private static void staleMediaWorker() {
        List<String> reasons = new ArrayList<>();
        CastMediaChannel channel = new CastMediaChannel(inactiveMediaHost(reasons), new AtomicLong(2));
        StreamCountingSocket socket = new StreamCountingSocket();
        channel.serve(socket, 1);
        channel.closeQuietly("stopped");
        check(socket.isClosed() && socket.closes == 1, "10921 旧 session worker 关闭迟到 socket 一次");
        check(socket.inputAccesses == 0 && socket.outputAccesses == 0, "10921 旧 session worker 不得获取 socket stream");
        check(reasons.equals(List.of("session_replaced")), "10921 旧 session 仅回调一次替换原因");
    }

    private static void configureWireGolden() throws Exception {
        // 全为合成字节；不使用 CaptureConfig.build 或 encoderReply 生成 oracle。
        byte[] request = {
                0x10, 0, 0x1e, 0, 0x21, 0x43, 0x65, (byte) 0x87,
                0x20, 3, (byte) 0xe0, 1, 0x1e, 0, 0, 0, 2, 0, 0, 0,
                0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18,
                0, 0, 0x20, 0, 0x21, 0x22, 0x23, 0x24, 0x25, 1
        };
        final CastTiers.Plan selected = new CastTiers.Plan(CastTiers.COMPATIBILITY,
                800, 480, 30, 2097152, 2, 256, "3.0", true, true);
        int[] configurations = {0};
        CastMediaChannel channel = new CastMediaChannel(new CastMediaChannel.Host() {
            public CastTiers.Plan onConfigure(CastWire.CaptureConfig config) {
                configurations[0]++;
                check(config.width == 800 && config.height == 480, "configure 字面字节宽高偏移");
                check(config.fps == 30 && config.encoder == 2, "configure 字面字节 fps/codec 偏移");
                check(config.bitrate == 2097152 && config.extended, "configure 字面字节 bitrate/extended 偏移");
                return selected;
            }
            public boolean onStartCasting() { throw new AssertionError("configure cannot start encoder"); }
            public CastTiers.Plan currentPlan() { return selected; }
            public boolean wantsExtendedFrames() { return true; }
            public void onFrame(String direction, int command, int bytes) { }
            public void onMediaClosed(String reason) { throw new AssertionError("valid configure closed: " + reason); }
        }, new AtomicLong(1));
        CastWire.MediaFrame frame = CastWire.MediaFrame.read(new ByteArrayInputStream(request));
        check(frame != null && frame.command == 16 && frame.serial == 0x87654321 && frame.body.length == 30,
                "configure 固定 header 使用 LE16 command/length 与带高位 serial");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Object result = CastLifecycleCase.call(channel, "dispatch",
                new Class[]{CastWire.MediaFrame.class, OutputStream.class}, frame, bytes);
        check(Boolean.TRUE.equals(result) && configurations[0] == 1, "configure 只应用一次并成功应答");
        checkBytes(bytes.toByteArray(), new byte[]{
                0x11, 0, 9, 0, 0x21, 0x43, 0x65, (byte) 0x87,
                2, 0, 0, 0, 0x20, 3, (byte) 0xe0, 1, 1
        }, "configure ACK 完整固定字节：codec/尺寸/extended 与 serial 原样回填");
    }

    private static void videoWireGoldens() throws Exception {
        // 直接验证生产 writeFrame 输出；expected 不调用 encode/decodeFramePacket。
        for (boolean extended : new boolean[]{false, true}) {
            CastEncoder.Frame[] frames = {
                    new CastEncoder.Frame(new byte[]{0, 0, 0, 1, 0x65, 42}, true, 1),
                    null,
                    new CastEncoder.Frame(new byte[]{0, 0, 0, 1, 0x41, 42}, false, 2)
            };
            int[] polled = {0};
            int[] sent = {0};
            int[] empty = {0};
            CastFramePuller puller = new CastFramePuller(new CastFramePuller.Host() {
                public boolean isCasting() { return true; }
                public CastEncoder.Frame pollFrame(long timeout) {
                    check(timeout == 25, "10920 拉帧等待契约为 25ms");
                    if (polled[0] >= frames.length) throw new AssertionError("unexpected extra poll");
                    return frames[polled[0]++];
                }
                public void requestKeyFrame() { throw new AssertionError("single empty cannot request IDR"); }
                public void onFrameSent(int count, boolean key) { sent[0]++; }
                public void onEmptyPull() { empty[0]++; }
                public void onDataClosed(String reason) { throw new AssertionError("valid pull closed: " + reason); }
            }, new AtomicLong(1));
            puller.setExtended(extended);
            byte[][] expected = extended ? new byte[][]{
                    {10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0x65, 42},
                    {0, 0, 0, 0},
                    {10, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 0x41, 42}
            } : new byte[][]{
                    {6, 0, 0, 0, 0, 0, 0, 1, 0x65, 42},
                    {0, 0, 0, 0},
                    {6, 0, 0, 0, 0, 0, 0, 1, 0x41, 42}
            };
            String mode = extended ? "extended" : "traditional";
            for (int i = 0; i < expected.length; i++) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                Object result = CastLifecycleCase.call(puller, "writeFrame",
                        new Class[]{OutputStream.class, long.class}, bytes, 1L);
                check(Boolean.TRUE.equals(result), mode + " 第 " + i + " 次 pull 保持连接");
                checkBytes(bytes.toByteArray(), expected[i], mode + " nonempty→empty→nonempty 独立字节 golden " + i);
            }
            check(polled[0] == 3 && sent[0] == 2 && empty[0] == 1, mode + " 空包与视频回调分别计数");
            check(puller.getFramesSent() == 2 && puller.getEmptyPulls() == 1 && puller.getKeyFramesSent() == 1,
                    mode + " 仅真实视频推进发送与关键帧统计");
        }
    }

    private static CastService service(String phase) throws Exception {
        CastService service = CastLifecycleCase.service(new MediaProjectionManager());
        CastLifecycleCase.set(service, "sessionActive", true);
        CastLifecycleCase.set(service, "sessionId", 1L);
        ((AtomicLong) CastLifecycleCase.field(service, "sessionSerial")).set(1);
        CastLifecycleCase.set(service, "phase", phase);
        return service;
    }

    private static final class QuietSocket extends Socket {
        final CountDownLatch reading = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        int timeout;
        public InputStream getInputStream() {
            return new InputStream() {
                public int read() {
                    reading.countDown();
                    try { closed.await(); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
                    return -1;
                }
            };
        }
        public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        public void setSoTimeout(int value) { timeout = value; }
        public void close() { closed.countDown(); }
    }

    private static void lateDataConnection() throws Exception {
        CastService service = service(CastService.PHASE_CASTING);
        CastEncoder encoder = encoder();
        QuietSocket socket = new QuietSocket();
        try {
            enqueue(encoder, true, 1);
            enqueue(encoder, false, 2);
            encoder.pollFrame(0); // 旧连接已取走 IDR，后续连接没有这条解码参考链。
            CastLifecycleCase.set(service, "encoder", encoder);
            service.onSocket(CastWire.PORT_DATA, socket);
            check(socket.reading.await(2, TimeUnit.SECONDS), "10920 生产 worker 已开始读请求");
            check(encoder.pollFrame(0) == null, "新数据连接不能继续旧连接的 P 帧参考链");
            check(socket.timeout == CastP2pLink.SO_TIMEOUT_DATA_CASTING, "后到的数据连接也使用推流读超时");
        } finally { socket.close(); service.onDestroy(); }
    }

    private static void lostMedia() throws Exception {
        CastService service = service(CastService.PHASE_READY);
        QuietSocket socket = new QuietSocket();
        try {
            service.onSocket(CastWire.PORT_MEDIA, socket);
            check(socket.reading.await(2, TimeUnit.SECONDS), "10921 生产 worker 已开始读请求");
            CastMediaChannel channel = (CastMediaChannel) CastLifecycleCase.field(service, "mediaChannel");
            channel.closeQuietly("peer_closed");
            ((Runnable) CastLifecycleCase.field(service, "mediaLostTask")).run();
            check(!CastService.isSessionActive() && CastErrors.VEHICLE_DISCONNECTED.equals(
                    CastService.statusSnapshot().optString("reason")), "媒体断开超过宽限期必须失败而非永久 ready");
        } finally { socket.close(); service.onDestroy(); }
    }

    private static void stalePull() throws Exception {
        AtomicLong serial = new AtomicLong(1);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CastFramePuller puller = new CastFramePuller(new CastFramePuller.Host() {
            public boolean isCasting() { return true; }
            public CastEncoder.Frame pollFrame(long timeout) {
                serial.incrementAndGet();
                return new CastEncoder.Frame(IDR, true, 1);
            }
            public void requestKeyFrame() { }
            public void onFrameSent(int count, boolean key) { throw new AssertionError("stale frame sent"); }
            public void onEmptyPull() { throw new AssertionError("stale empty sent"); }
            public void onDataClosed(String reason) { }
        }, serial);
        Object result = CastLifecycleCase.call(puller, "writeFrame",
                new Class[]{OutputStream.class, long.class}, bytes, 1L);
        check(Boolean.FALSE.equals(result) && bytes.size() == 0, "取帧过程中会话被替换后旧请求不能再写包");
    }

    private static void idleAndReplacedData() {
        AtomicLong serial = new AtomicLong(1);
        List<String> reasons = new ArrayList<>();
        CastFramePuller.Host host = new CastFramePuller.Host() {
            public boolean isCasting() { return true; }
            public CastEncoder.Frame pollFrame(long timeout) { throw new AssertionError("No pull request"); }
            public void requestKeyFrame() { }
            public void onFrameSent(int count, boolean key) { throw new AssertionError("Unexpected frame"); }
            public void onEmptyPull() { throw new AssertionError("Unexpected empty frame"); }
            public void onDataClosed(String reason) { reasons.add(reason); }
        };
        AtomicLong reads = new AtomicLong();
        Socket silent = new Socket() {
            public InputStream getInputStream() {
                return new InputStream() {
                    public int read() throws SocketTimeoutException {
                        if (reads.incrementAndGet() > 3) throw new AssertionError("Streaming read did not stop");
                        throw new SocketTimeoutException();
                    }
                };
            }
            public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
            public void setSoTimeout(int value) { }
        };
        new CastFramePuller(host, serial).serve(silent, 1);
        check(reads.get() == 3 && silent.isClosed(), "连续拉帧超时必须收尾，也不能首个超时就断开");
        check(reasons.equals(List.of("data_pull_timeout")), "向现有会话收尾报告拉帧超时");

        CastFramePuller replaced = new CastFramePuller(host, serial);
        replaced.closeQuietly("replaced");
        Socket lateWorkerSocket = new Socket();
        replaced.serve(lateWorkerSocket, 1);
        check(lateWorkerSocket.isClosed(), "被替换后才调度的 worker 也必须关闭自己的 socket");
        check(reasons.equals(List.of("data_pull_timeout", "replaced")), "被替换的 worker 不重复回调");
    }

    private static void unsupportedCodec() throws Exception {
        CastService service = service(CastService.PHASE_READY);
        try {
            CastMediaChannel channel = new CastMediaChannel(service, new AtomicLong(1));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            Object result = CastLifecycleCase.call(channel, "dispatch",
                    new Class[]{CastWire.MediaFrame.class, OutputStream.class},
                    new CastWire.MediaFrame(16, 7, CastWire.CaptureConfig.build(800, 480, 30, 1, 2097152, false)), bytes);
            check(Boolean.FALSE.equals(result) && bytes.size() == 0, "不对未实现的编码格式回成功配置 ACK");
            check(!CastService.isSessionActive() && "media_codec_unsupported".equals(
                    CastService.statusSnapshot().optString("reason")), "unsupported codec 向上层显式失败");
        } finally { service.onDestroy(); }
    }

    interface Case { void run() throws Exception; }
    public static void run() throws Exception {
        List<String> failures = new ArrayList<>();
        Case[] cases = {CastProtocolRegression::speedQuery, CastProtocolRegression::queueRecovery,
                CastProtocolRegression::queueLimits, CastProtocolRegression::firstFrame, CastProtocolRegression::lateDataConnection,
                CastProtocolRegression::lostMedia, CastProtocolRegression::stalePull,
                CastProtocolRegression::idleAndReplacedData, CastProtocolRegression::unsupportedCodec,
                CastProtocolRegression::closedMediaWorker, CastProtocolRegression::staleMediaWorker,
                () -> malformedAnnexBRecovery(new byte[]{0, 0, 1}, "三字节空 startcode"),
                () -> malformedAnnexBRecovery(new byte[]{0, 0, 0, 1}, "四字节空 startcode"),
                () -> malformedAnnexBRecovery(new byte[]{0, 0, 0, 1, 0x41, 42, 0, 0, 1}, "尾部悬空三字节 startcode"),
                () -> malformedAnnexBRecovery(new byte[]{0, 0, 0, 1, 0x41, 42, 0, 0, 0, 1}, "尾部悬空四字节 startcode"),
                CastProtocolRegression::avcc258Boundary, CastProtocolRegression::configureWireGolden,
                CastProtocolRegression::videoWireGoldens};
        for (Case test : cases) {
            try { test.run(); }
            catch (Exception | AssertionError error) { failures.add(error.toString()); }
        }
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("PASS Android cast production protocol/queue regression (" + checks + " assertions; Android/Socket mocks)");
    }
}
