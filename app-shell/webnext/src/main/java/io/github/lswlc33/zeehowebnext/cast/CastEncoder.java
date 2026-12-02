package io.github.lswlc33.zeehowebnext.cast;

import android.hardware.display.DisplayManager;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 屏幕采集 + H.264 编码（MediaProjection → VirtualDisplay → MediaCodec Surface）。
 *
 * <p>参数来源：{@code docs/CAST.md} §8，逐项对齐反编译 {@code h2.o()}（MediaFormat）与
 * {@code h2.s()}（取帧、补 SPS/PPS），另外补了两处 CAST.md 没写、但代码里确实存在的细节：
 * <ul>
 *   <li><b>AUD 补齐</b>：编码器输出若没有 NAL type 9（access unit delimiter），
 *       要在帧前插 {@code 00 00 00 01 09 10}（h2.l）。部分车机解码器靠 AUD 切帧。</li>
 *   <li><b>关键帧补参数集</b>：关键帧里没有 SPS(7)/PPS(8) 时，把 csd-0 + csd-1 拼到帧前；
 *       csd 在 INFO_OUTPUT_FORMAT_CHANGED 时缓存。</li>
 * </ul>
 *
 * <p>为什么码率模式只在高优先级档位设 CBR：S905L3AB 一类盒子对 VBR 的瞬时码率峰很敏感，
 * CBR 能让它的解码缓冲可预测；而 compatibility 档为了兼容性优先，只改 profile/level，
 * 不再动码率模式（h2.o 的 z9 参数）。
 */
public final class CastEncoder {

    private static final String TAG = "ZeehoCastEncoder";
    private static final int MAX_ENCODER_CANDIDATES = 6;

    /** H.264 MIME。 */
    public static final String MIME_AVC = "video/avc";
    /** COLOR_FormatSurface 的原始值（CAST.md §8；MediaFormat 用 int 传）。 */
    public static final int COLOR_FORMAT_SURFACE = 2130708361;
    /** KEY_BITRATE_MODE 的 CBR 常量值（MediaFormat 原生 2）。 */
    public static final int BITRATE_MODE_CBR_VALUE = 2;
    /** VirtualDisplay 的密度：Motexa 固定 160，不随屏幕 DPI 变（h2 里写死）。 */
    public static final int VIRTUAL_DISPLAY_DPI = 160;
    /** AUTO_MIRROR：把整屏镜像进这个 display。 */
    public static final int VIRTUAL_DISPLAY_FLAGS = DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR;
    /** 编码器关键帧间隔：1 秒（CAST.md §8）。 */
    public static final int I_FRAME_INTERVAL_SECONDS = 1;
    /** 拉队列上限：拉模型下留太多帧只会让画面滞后，4 帧≈130 ms。 */
    public static final int FRAME_QUEUE_LIMIT = 4;
    /** 待发编码数据总上限，避免少量超大关键帧挤占服务内存。 */
    public static final int FRAME_QUEUE_BYTES_LIMIT = 8 * 1024 * 1024;
    /** request-sync 限流（h2.y 的 300 ms）。 */
    public static final long SYNC_REQUEST_INTERVAL_MS = 300L;
    /** 出队等待（us）。 */
    private static final long DEQUEUE_TIMEOUT_US = 10000L;
    /** 缺 AUD 时补的 6 字节：起始码 + NAL type 9 + primary_pic_type 0（h2.l）。 */
    private static final byte[] AUD_PREFIX = new byte[]{0, 0, 0, 1, 9, 0x10};

    /** 一帧编码结果（Annex-B）。 */
    public static final class Frame {
        public final byte[] data;
        public final boolean keyframe;
        public final long presentationTimeUs;

        Frame(byte[] data, boolean keyframe, long presentationTimeUs) {
            this.data = data;
            this.keyframe = keyframe;
            this.presentationTimeUs = presentationTimeUs;
        }
    }

    /** 编码器事件（都在编码器自己的线程上回调）。 */
    public interface Listener {
        /** 输出格式确定（编码器名/实际 bitrateMode 已可读）。 */
        void onFormatChanged(int width, int height, String codecName, String bitrateMode);

        /** 丢帧（拉模型下队列满会丢最老的帧）。 */
        void onFramesDropped(int dropped);

        /** 第一个关键帧就绪：此刻起车机才可能出画面。 */
        void onFirstKeyFrame();

        /** 致命错误（configure/start/编码异常），code 用 CastErrors。 */
        void onFatal(String code, String detail);

        /** MediaProjection 被系统/用户收回。 */
        void onProjectionStopped();
    }

    private final Listener listener;
    /** 发送端本机是否 S905L3A：只有它才加那组“高性能”编码键（v.d()，与档位/车机无关）。 */
    private final boolean highPerformanceKeys = CastTiers.isS905L3aSender();
    private final Object frameLock = new Object();
    private final ArrayDeque<Frame> frames = new ArrayDeque<Frame>();
    // 仅在 frameLock 内访问；新流和丢参考链后都必须从关键帧重新开始。
    private boolean waitingForKeyFrame = true;
    private int queuedBytes;
    private long queueGeneration;

    private MediaCodec codec;
    private Surface inputSurface;
    private Thread drainThread;

    private volatile boolean running;
    private volatile String codecName = "";
    private volatile String bitrateMode = "default";
    private volatile int width;
    private volatile int height;
    private volatile int fps;
    private volatile int bitrate;

    private volatile byte[] csd0 = new byte[0];
    private volatile byte[] csd1 = new byte[0];
    private boolean csdWarningLogged;
    private long lastSyncRequestAt;
    private boolean firstKeyFrameNotified;

    private long framesProduced;
    private long framesDropped;
    private long bytesProduced;
    private long keyFramesProduced;

    public CastEncoder(Listener listener) {
        this.listener = listener;
    }

    /* ================= 生命周期 ================= */

    /**
     * 起编码器并开始镜像屏幕。
     *
     * @param plan 档位规划后的实际参数；Surface 由服务接到唯一的 VirtualDisplay
     * @return false 表示失败，原因已经通过 {@link Listener#onFatal} 报出
     */
    public synchronized boolean start(final CastTiers.Plan plan) {
        if (running) {
            return true;
        }
        this.width = plan.width;
        this.height = plan.height;
        this.fps = plan.fps;
        this.bitrate = plan.bitrate;
        this.bitrateMode = "default";
        this.firstKeyFrameNotified = false;
        this.csd0 = new byte[0];
        this.csd1 = new byte[0];
        this.csdWarningLogged = false;
        resetFrameQueue();

        this.codecName = "";
        String failure = "no encoder for " + plan.width + "x" + plan.height;
        for (String selected : selectEncoders(buildFormat(plan, true))) {
            for (int attempt = 0; attempt < 2; attempt++) {
                MediaCodec candidate = null;
                Surface surface = null;
                try {
                    candidate = MediaCodec.createByCodecName(selected);
                    candidate.configure(buildFormat(plan, attempt == 0), null, null,
                            MediaCodec.CONFIGURE_FLAG_ENCODE);
                    surface = candidate.createInputSurface();
                    candidate.start();
                    // 启动成功前不发布候选，避免失败资源进入运行态。
                    codec = candidate;
                    inputSurface = surface;
                    codecName = selected;
                    bitrateMode = attempt == 0 ? "default" : "codec-default";
                    break;
                } catch (IOException | RuntimeException error) {
                    failure = selected + ": " + error;
                    Log.w(TAG, "encoder attempt failed (profile=" + (attempt == 0) + "): " + failure);
                } finally {
                    if (codec != candidate || candidate == null) {
                        releaseEncoderQuietly(candidate, surface);
                    }
                }
            }
            if (codec != null) {
                break;
            }
        }
        if (codec == null) {
            listener.onFatal(CastErrors.ENCODER_UNAVAILABLE, failure);
            return false;
        }

        // Projection / VirtualDisplay 只由服务拥有。编码器重建只换 Surface，不消费第二次授权。
        running = true;
        drainThread = new Thread(new Runnable() {
            @Override
            public void run() {
                drainLoop();
            }
        }, "zeeho-cast-encoder");
        drainThread.setDaemon(true);
        drainThread.start();
        listener.onFormatChanged(plan.width, plan.height, codecName, bitrateMode);
        return true;
    }

    /**
     * 停编码器并释放全部资源。
     *
     * <p>顺序有讲究：先停 drain 线程，再停 codec（否则 dequeue 会一直抛 IllegalStateException），
     * 最后 release surface；绝不停止服务拥有的 Projection/VirtualDisplay。可重复调用。
     */
    public Surface getInputSurface() {
        return inputSurface;
    }

    public void stop() {
        running = false;
        synchronized (frameLock) {
            frames.clear();
            queuedBytes = 0;
            waitingForKeyFrame = true;
            queueGeneration++;
            frameLock.notifyAll();
        }
        Thread thread = drainThread;
        drainThread = null;
        // 不要在 drain 线程里 join 自己（onFatal 可能就从那里回调过来），否则白等一个超时
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(800);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        releaseCodecQuietly();
        codecName = "";
    }

    private void releaseCodecQuietly() {
        MediaCodec current = codec;
        Surface surface = inputSurface;
        codec = null;
        inputSurface = null;
        releaseEncoderQuietly(current, surface);
    }

    private static void releaseEncoderQuietly(MediaCodec current, Surface surface) {
        if (current != null) {
            try {
                current.stop();
            } catch (RuntimeException ignored) {
            }
            try {
                current.release();
            } catch (RuntimeException ignored) {
            }
        }
        if (surface != null) {
            try {
                surface.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public boolean isRunning() {
        return running && codec != null;
    }

    /** 是否已经拿到 SPS/PPS（车机没有参数集就是黑屏）。 */
    public boolean hasParameterSets() {
        return (containsNalType(csd0, NAL_SPS) || containsNalType(csd1, NAL_SPS))
                && (containsNalType(csd0, NAL_PPS) || containsNalType(csd1, NAL_PPS));
    }

    public String getCodecName() {
        return codecName;
    }

    public String getBitrateMode() {
        return bitrateMode;
    }

    /* ================= MediaFormat（h2.o） ================= */

    /**
     * 组 MediaFormat。
     *
     * @param withProfileLevel 首次尝试带 Baseline + level（CAST.md §8），失败后去掉再试
     */
    private MediaFormat buildFormat(CastTiers.Plan plan, boolean withProfileLevel) {
        MediaFormat format = MediaFormat.createVideoFormat(MIME_AVC, plan.width, plan.height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT_SURFACE);
        format.setInteger(MediaFormat.KEY_BIT_RATE, plan.bitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, plan.fps);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SECONDS);
        if (highPerformanceKeys || plan.fps > 30) {
            format.setInteger("operating-rate", plan.fps);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                format.setFloat("max-fps-to-encoder", (float) plan.fps);
            }
        }
        if (withProfileLevel) {
            format.setInteger(MediaFormat.KEY_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            format.setInteger(MediaFormat.KEY_LEVEL, plan.levelId);
        }
        // 这组键只在发送端本机命中 S905L3A 时加：桌面盒子的编码器认它们，手机 SoC 未必
        if (highPerformanceKeys) {
            format.setInteger(MediaFormat.KEY_BITRATE_MODE, BITRATE_MODE_CBR_VALUE);
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                format.setInteger("latency", 1);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                format.setInteger("prepend-sps-pps-to-idr-frames", 1);
            }
        }
        return format;
    }

    /** 系统首选 → 其它硬编 → 软编；软编至少留一席，总数有界。 */
    private List<String> selectEncoders(MediaFormat format) {
        List<String> selected = new ArrayList<String>();
        List<String> hardware = new ArrayList<String>();
        List<String> software = new ArrayList<String>();
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            try {
                String preferred = list.findEncoderForFormat(format);
                if (preferred != null) {
                    selected.add(preferred);
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "preferred encoder lookup failed: " + error);
            }
            for (MediaCodecInfo info : list.getCodecInfos()) {
                try {
                    if (!info.isEncoder()) {
                        continue;
                    }
                    for (String type : info.getSupportedTypes()) {
                        if (MIME_AVC.equalsIgnoreCase(type)) {
                            String name = info.getName();
                            List<String> target = isHardwareEncoder(info) ? hardware : software;
                            if (!selected.contains(name) && !target.contains(name)) {
                                target.add(name);
                            }
                            break;
                        }
                    }
                } catch (RuntimeException error) {
                    Log.w(TAG, "encoder info unavailable: " + error);
                }
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "selectEncoders failed: " + error);
        }
        int hardwareLimit = software.isEmpty() ? MAX_ENCODER_CANDIDATES : MAX_ENCODER_CANDIDATES - 1;
        for (String name : hardware) {
            if (selected.size() >= hardwareLimit) {
                break;
            }
            selected.add(name);
        }
        for (String name : software) {
            if (selected.size() >= MAX_ENCODER_CANDIDATES) {
                break;
            }
            selected.add(name);
        }
        return selected;
    }

    private static boolean isHardwareEncoder(MediaCodecInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated();
        }
        String name = info.getName().toLowerCase(Locale.ROOT);
        return !name.startsWith("omx.google.") && !name.startsWith("omx.ffmpeg.")
                && !name.startsWith("c2.android.") && !name.startsWith("c2.google.")
                && !name.contains(".sw.") && !name.endsWith(".sw");
    }

    /* ================= 取帧（h2.s） ================= */

    private void drainLoop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (running) {
            MediaCodec current = codec;
            if (current == null) {
                return;
            }
            int index;
            try {
                index = current.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US);
            } catch (IllegalStateException error) {
                if (running) {
                    Log.w(TAG, "dequeue failed: " + error);
                    listener.onFatal(CastErrors.ENCODER_UNAVAILABLE, "dequeue: " + error);
                }
                return;
            } catch (RuntimeException error) {
                if (running) {
                    // drain 线程是唯一的出帧来源。它一旦退出而 running 仍为 true，
                    // isRunning() 会继续返回 true、拉帧线程一直回空包，页面显示“投屏中”
                    // 却永久黑屏。这里必须如实上报致命错误并停掉运行标志。
                    Log.w(TAG, "dequeue runtime: " + error);
                    running = false;
                    listener.onFatal(CastErrors.ENCODER_UNAVAILABLE, "dequeue: " + error);
                }
                return;
            }
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                readOutputFormat(current);
                continue;
            }
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                continue;
            }
            if (index < 0) {
                continue;
            }
            handleOutputBuffer(current, index, info);
        }
    }

    private void handleOutputBuffer(MediaCodec source, int index, MediaCodec.BufferInfo info) {
        try {
            if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                // 编码器把 csd 单独吐出来时也从这里取一次，作为 output-format 的补充
                ByteBuffer config = source.getOutputBuffer(index);
                if (config != null && info.size > 0) {
                    config.position(info.offset);
                    config.limit(info.offset + info.size);
                    byte[] bytes = new byte[info.size];
                    config.get(bytes);
                    cacheCsdFromCodecConfig(bytes);
                }
                return;
            }
            ByteBuffer buffer = source.getOutputBuffer(index);
            if (buffer == null || info.size <= 0) {
                return;
            }
            buffer.position(info.offset);
            buffer.limit(info.offset + info.size);
            byte[] data = new byte[info.size];
            buffer.get(data);

            data = toAnnexB(data);
            boolean hasIdr = containsNalType(data, NAL_IDR);
            boolean keyframe = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 || hasIdr;
            // 参数集也可能只随首个 IDR 内联输出，后续 IDR 仍需要它们。
            if (containsNalType(data, NAL_SPS) || containsNalType(data, NAL_PPS)) {
                cacheCsdFromCodecConfig(data);
            }
            if (keyframe && !hasSpsPps(data)) {
                data = prependParameterSets(data);
                if (!hasSpsPps(data)) {
                    framesDropped++;
                    listener.onFramesDropped(1);
                    // 丢掉中途的 IDR 后，其后的 P 帧同样不再有可用参考链。
                    resetForNewConsumer();
                    return;
                }
            }
            // 补完参数集后再放 AUD，确保通常的 IDR 包从 AUD 开始。
            data = ensureAccessUnitDelimiter(data);
            enqueue(new Frame(data, keyframe, info.presentationTimeUs));
        } catch (RuntimeException error) {
            Log.w(TAG, "handleOutputBuffer: " + error);
            // 被丢掉的输出也可能是后续 P 帧的参考帧，不能继续旧参考链。
            framesDropped++;
            listener.onFramesDropped(1);
            resetForNewConsumer();
        } finally {
            try {
                source.releaseOutputBuffer(index, false);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void readOutputFormat(MediaCodec source) {
        try {
            MediaFormat format = source.getOutputFormat();
            byte[] csd = toAnnexB(copyBuffer(format.getByteBuffer("csd-0")));
            byte[] csdPps = toAnnexB(copyBuffer(format.getByteBuffer("csd-1")));
            if (csd.length > 0) cacheCsdFromCodecConfig(csd);
            if (csdPps.length > 0) cacheCsdFromCodecConfig(csdPps);
            int actualWidth = format.containsKey(MediaFormat.KEY_WIDTH)
                    ? format.getInteger(MediaFormat.KEY_WIDTH) : width;
            int actualHeight = format.containsKey(MediaFormat.KEY_HEIGHT)
                    ? format.getInteger(MediaFormat.KEY_HEIGHT) : height;
            if (format.containsKey(MediaFormat.KEY_BITRATE_MODE)) {
                int mode = format.getInteger(MediaFormat.KEY_BITRATE_MODE);
                bitrateMode = mode == BITRATE_MODE_CBR_VALUE ? "cbr" : ("mode-" + mode);
            }
            listener.onFormatChanged(actualWidth, actualHeight, codecName, bitrateMode);
        } catch (RuntimeException error) {
            Log.w(TAG, "readOutputFormat: " + error);
        }
    }

    /** 有些编码器只在 BUFFER_FLAG_CODEC_CONFIG 帧里给 csd；按 NAL 拆一次，分别塞进 csd0/csd1。 */
    private void cacheCsdFromCodecConfig(byte[] bytes) {
        bytes = toAnnexB(bytes);
        List<int[]> starts = scanAnnexB(bytes);
        if (starts.isEmpty()) {
            if (csd0.length == 0) {
                csd0 = bytes;
            }
            return;
        }
        List<byte[]> sps = new ArrayList<byte[]>();
        List<byte[]> pps = new ArrayList<byte[]>();
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i)[0];
            int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : bytes.length;
            int header = starts.get(i)[1];
            int type = bytes[start + header] & 0x1F;
            byte[] nal = new byte[end - start];
            System.arraycopy(bytes, start, nal, 0, nal.length);
            if (type == NAL_SPS) {
                sps.add(nal);
            } else if (type == NAL_PPS) {
                pps.add(nal);
            }
        }
        if (!sps.isEmpty()) {
            csd0 = concat(sps);
        }
        if (!pps.isEmpty()) {
            csd1 = concat(pps);
        }
    }

    /**
     * 队列是连续参考链：溢出时整段丢弃，等新关键帧，不能把依赖旧参考帧的 P 帧发出去。
     * 关键帧本身触发溢出时可直接作为新链起点；帧数和字节数分别设上限。
     */
    private void enqueue(Frame frame) {
        if (frame == null || frame.data == null || frame.data.length == 0) return;
        int dropped = 0;
        boolean accepted = false;
        boolean needSync;
        synchronized (frameLock) {
            if (!running) return;
            if (frames.size() >= FRAME_QUEUE_LIMIT
                    || frame.data.length > FRAME_QUEUE_BYTES_LIMIT - queuedBytes) {
                dropped += frames.size();
                frames.clear();
                queuedBytes = 0;
                waitingForKeyFrame = true;
            }
            if (frame.data.length > FRAME_QUEUE_BYTES_LIMIT
                    || (waitingForKeyFrame && !frame.keyframe)) {
                dropped++;
            } else {
                frames.addLast(frame);
                queuedBytes += frame.data.length;
                waitingForKeyFrame = false;
                accepted = true;
                frameLock.notifyAll();
            }
            needSync = waitingForKeyFrame;
        }
        framesProduced++;
        bytesProduced += frame.data.length;
        if (dropped > 0) {
            framesDropped += dropped;
            listener.onFramesDropped(dropped);
        }
        if (needSync) requestKeyFrame();
        if (accepted && frame.keyframe) {
            keyFramesProduced++;
            if (!firstKeyFrameNotified) {
                firstKeyFrameNotified = true;
                listener.onFirstKeyFrame();
            }
        }
    }

    /** 新数据连接没有旧连接的解码参考链，清队列并请求一个新的 IDR。 */
    public void resetForNewConsumer() {
        int dropped = resetFrameQueue();
        if (dropped > 0) {
            framesDropped += dropped;
            listener.onFramesDropped(dropped);
        }
        requestKeyFrame();
    }

    private int resetFrameQueue() {
        synchronized (frameLock) {
            int dropped = frames.size();
            frames.clear();
            queuedBytes = 0;
            waitingForKeyFrame = true;
            queueGeneration++;
            frameLock.notifyAll();
            return dropped;
        }
    }

    /**
     * 取一帧；没有就等最多 {@code timeoutMs}。
     *
     * <p>拉模型下“等不到”是常态（车机拉得比编码快），返回 null 即可，不要抛。
     */
    public Frame pollFrame(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0, timeoutMs);
        synchronized (frameLock) {
            long generation = queueGeneration;
            while (frames.isEmpty()) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0 || !running || generation != queueGeneration) {
                    return null;
                }
                try {
                    frameLock.wait(remaining);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            if (!running || generation != queueGeneration) return null;
            Frame frame = frames.pollFirst();
            queuedBytes -= frame.data.length;
            return frame;
        }
    }

    /** 请求关键帧（限流 300 ms，h2.y）。 */
    public void requestKeyFrame() {
        MediaCodec current = codec;
        if (current == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastSyncRequestAt < SYNC_REQUEST_INTERVAL_MS) {
            return;
        }
        lastSyncRequestAt = now;
        try {
            Bundle params = new Bundle();
            params.putInt("request-sync", 0);
            current.setParameters(params);
        } catch (RuntimeException error) {
            Log.w(TAG, "request-sync failed: " + error);
        }
    }

    /* ================= H.264 工具 ================= */

    private static final int NAL_SPS = 7;
    private static final int NAL_PPS = 8;
    private static final int NAL_IDR = 5;
    private static final int NAL_AUD = 9;

    /** 编码输出可为 Annex-B 或四字节大端长度前缀；完整校验后才转换，拒绝截断帧。 */
    static byte[] toAnnexB(byte[] data) {
        if (data.length == 0) return data;
        int offset = 0;
        while (data.length - offset >= 4) {
            int length = ByteBuffer.wrap(data, offset, 4).getInt();
            if (length <= 0 || length > data.length - offset - 4) break;
            offset += 4 + length;
        }
        if (offset == data.length) {
            byte[] out = data.clone();
            for (offset = 0; offset < data.length;) {
                int length = ByteBuffer.wrap(data, offset, 4).getInt();
                out[offset] = out[offset + 1] = out[offset + 2] = 0;
                out[offset + 3] = 1;
                offset += 4 + length;
            }
            return out;
        }
        // 先校验长度前缀，避免将 256..511 字节的 AVCC NAL 误认成三字节起始码。
        List<int[]> starts = scanAnnexB(data);
        if (!starts.isEmpty() && starts.get(0)[0] == 0) {
            for (int i = 0; i < starts.size(); i++) {
                int[] start = starts.get(i);
                int end = i + 1 < starts.size() ? starts.get(i + 1)[0] : data.length;
                if (start[0] + start[1] >= end) {
                    throw new IllegalArgumentException("empty AVC NAL");
                }
            }
            return data;
        }
        throw new IllegalArgumentException("invalid AVC length");
    }

    /** 扫描起始码，返回 {start, headerLen} 列表。 */
    static List<int[]> scanAnnexB(byte[] data) {
        List<int[]> starts = new ArrayList<int[]>();
        if (data == null) {
            return starts;
        }
        for (int i = 0; i + 2 < data.length; i++) {
            if (data[i] != 0 || data[i + 1] != 0) {
                continue;
            }
            if (data[i + 2] == 1) {
                starts.add(new int[]{i, 3});
                i += 2;
            } else if (i + 3 < data.length && data[i + 2] == 0 && data[i + 3] == 1) {
                starts.add(new int[]{i, 4});
                i += 3;
            }
        }
        return starts;
    }

    static boolean containsNalType(byte[] data, int nalType) {
        List<int[]> starts = scanAnnexB(data);
        for (int i = 0; i < starts.size(); i++) {
            int start = starts.get(i)[0];
            int header = starts.get(i)[1];
            if (start + header < data.length && (data[start + header] & 0x1F) == nalType) {
                return true;
            }
        }
        return false;
    }

    /** 帧里是否同时有 SPS(7) 和 PPS(8)。 */
    static boolean hasSpsPps(byte[] data) {
        return containsNalType(data, NAL_SPS) && containsNalType(data, NAL_PPS);
    }

    private static byte[] ensureAccessUnitDelimiter(byte[] data) {
        if (containsNalType(data, NAL_AUD)) {
            return data;
        }
        byte[] out = new byte[AUD_PREFIX.length + data.length];
        System.arraycopy(AUD_PREFIX, 0, out, 0, AUD_PREFIX.length);
        System.arraycopy(data, 0, out, AUD_PREFIX.length, data.length);
        return out;
    }

    private byte[] prependParameterSets(byte[] data) {
        if (csd0.length == 0 && csd1.length == 0) {
            if (!csdWarningLogged) {
                csdWarningLogged = true;
                Log.w(TAG, "keyframe without SPS/PPS and no csd cached; vehicle may not decode");
            }
            return data;
        }
        byte[] prefix = new byte[csd0.length + csd1.length];
        System.arraycopy(csd0, 0, prefix, 0, csd0.length);
        System.arraycopy(csd1, 0, prefix, csd0.length, csd1.length);
        byte[] out = new byte[prefix.length + data.length];
        // 编码器已带 AUD 时，SPS/PPS 应插在该 AUD 后，避免参数集落入前一个 access unit。
        List<int[]> starts = scanAnnexB(data);
        int insertAt = 0;
        if (!starts.isEmpty() && starts.get(0)[0] == 0
                && (data[starts.get(0)[1]] & 0x1F) == NAL_AUD) {
            insertAt = starts.size() > 1 ? starts.get(1)[0] : data.length;
        }
        System.arraycopy(data, 0, out, 0, insertAt);
        System.arraycopy(prefix, 0, out, insertAt, prefix.length);
        System.arraycopy(data, insertAt, out, insertAt + prefix.length, data.length - insertAt);
        return out;
    }

    private static byte[] copyBuffer(ByteBuffer buffer) {
        if (buffer == null) {
            return new byte[0];
        }
        ByteBuffer duplicate = buffer.duplicate();
        byte[] out = new byte[duplicate.remaining()];
        duplicate.get(out);
        return out;
    }

    private static byte[] concat(List<byte[]> parts) {
        int total = 0;
        for (int i = 0; i < parts.size(); i++) {
            total += parts.get(i).length;
        }
        byte[] out = new byte[total];
        int offset = 0;
        for (int i = 0; i < parts.size(); i++) {
            System.arraycopy(parts.get(i), 0, out, offset, parts.get(i).length);
            offset += parts.get(i).length;
        }
        return out;
    }

    /* ================= 统计 ================= */

    public long getFramesProduced() {
        return framesProduced;
    }

    public long getFramesDropped() {
        return framesDropped;
    }

    public long getBytesProduced() {
        return bytesProduced;
    }

    public long getKeyFramesProduced() {
        return keyFramesProduced;
    }

    /** 队列里待取的帧数（诊断用）。 */
    public int getQueuedFrames() {
        synchronized (frameLock) {
            return frames.size();
        }
    }
}
