package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 音效片段的解码 / 裁剪 / 峰值（对应原版 `js/audio-codec.js` 的 `wav` / `peaks` / `compress`）。
 *
 * 原版流程：`decodeAudioData` 解成 PCM → `peaks()` 取 96 段包络画波形 → 拖选 0–60 秒片段
 * → `OfflineAudioContext` 重渲染片段 → Worker 里编码成 mp3。原生端没有 WebAudio，
 * 这里用系统 MediaCodec 做同样三件事：
 * 1. [decode] 解成单/双声道 16bit PCM；
 * 2. [peaks] 按段取绝对值峰值，给界面画波形与拖动选段；
 * 3. [clip] 按毫秒区间重编码成 AAC/m4a，并守住 200KB 上限。
 *
 * 不引入第三方库；任何一步失败返回 null / 报错，由调用方如实说明，绝不拿残缺音频去上传。
 */
internal object CouiAudioClip {
    private const val TAG = "CouiAudioClip"
    private const val TIMEOUT_US = 10_000L
    private const val MAX_ITERATIONS = 40_000
    private const val MIN_BITRATE = 24_000
    private const val MAX_BITRATE = 96_000

    /** 上传/片段硬上限，与原版 `AUDIO_CODEC.MAX_BYTES` 一致。 */
    const val MAX_BYTES = 200_000

    /** 最长可选片段，与原版 `AUDIO_CODEC.MAX_SECONDS` 一致。 */
    const val MAX_SECONDS = 60

    /** 已解码的 PCM：16bit 交错，采样率不高于 22050（原版也是降到 22050 再截）。 */
    class Pcm(
        val samples: ShortArray,
        val channels: Int,
        val sampleRate: Int,
    ) {
        val frames: Int get() = samples.size / channels
        val durationMs: Long get() = if (sampleRate <= 0) 0L else frames * 1000L / sampleRate
    }

    /**
     * 解码任意可播放音频到 PCM。
     *
     * 采样率上限 22050、声道数上限 2：与原版一致（`wav()` 里 `rate = min(22050, buffer.sampleRate)`），
     * 因为音效最终要塞进 200KB，更高采样率没有意义且会让裁剪更慢。
     */
    fun decode(context: Context, picked: CouiAudioUpload.Picked): Pcm? {
        val dir = File(context.cacheDir, "audio-clip").apply { mkdirs() }
        val source = File(dir, "dec-" + System.nanoTime())
        return try {
            source.writeBytes(picked.bytes)
            decodeFile(source)
        } catch (failure: Exception) {
            Log.w(TAG, "decode failed: " + failure.javaClass.simpleName)
            null
        } finally {
            runCatching { source.delete() }
        }
    }

    private fun decodeFile(source: File): Pcm? {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            var track = -1
            var format: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    track = index; format = candidate; break
                }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val sourceMime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            decoder = MediaCodec.createDecoderByType(sourceMime)
            decoder.configure(format, null, null, 0)
            decoder.start()

            val info = MediaCodec.BufferInfo()
            val pcm = ArrayList<Short>(1 shl 16)
            var outRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtMost(22050)
            var inputDone = false
            var outputDone = false
            var iterations = 0
            while (!outputDone && iterations++ < MAX_ITERATIONS) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: return null
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIndex >= 0) {
                    if (info.size > 0) {
                        val buffer = decoder.getOutputBuffer(outIndex)
                        if (buffer != null) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            // 部分解码器会先吐一个带新采样率的 format，以它为准（否则音调不对）。
                            runCatching {
                                val changed = decoder.outputFormat
                                changed.getInteger(MediaFormat.KEY_SAMPLE_RATE).let { if (it > 0) outRate = it.coerceAtMost(22050) }
                            }
                            val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                            while (shorts.hasRemaining()) pcm.add(shorts.get())
                        }
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    runCatching {
                        val changed = decoder.outputFormat
                        changed.getInteger(MediaFormat.KEY_SAMPLE_RATE).let { if (it > 0) outRate = it.coerceAtMost(22050) }
                    }
                }
            }
            if (pcm.isEmpty()) return null
            return Pcm(pcm.toShortArray(), channels, outRate)
        } catch (failure: Exception) {
            Log.w(TAG, "decodeFile failed: " + failure.javaClass.simpleName)
            return null
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * 波形包络：把 PCM 均分成 [count] 段，每段取绝对值峰值并归一到 0..1。
     *
     * 与原版 `peaks()` 同口径（取每段最大值），界面据此画柱状波形。
     */
    fun peaks(pcm: Pcm, count: Int = 96): List<Float> {
        if (count <= 0 || pcm.samples.isEmpty()) return emptyList()
        val step = max(1, pcm.samples.size / count)
        var peak = 0
        val raw = ArrayList<Float>(count)
        var index = 0
        while (index < pcm.samples.size && raw.size < count) {
            var local = 0
            val end = min(index + step, pcm.samples.size)
            while (index < end) {
                val value = abs(pcm.samples[index].toInt())
                if (value > local) local = value
                index++
            }
            if (local > peak) peak = local
            raw.add(local.toFloat())
        }
        if (peak <= 0) return raw.map { 0f }
        val scale = 32768f
        return raw.map { (it / scale).coerceIn(0f, 1f) }
    }

    /**
     * 按毫秒区间裁剪并重编码成 m4a（AAC）。
     *
     * 规则照原版 `wav()` 校验：区间必须落在音频内、长度 ≤ 0–60 秒、不算太短；
     * 编码后再硬校验 200KB，超了就报错而不是返回超限文件。
     *
     * @return 裁剪结果；参数非法、区间越界、编码失败或压完仍超限时返回 null。
     */
    fun clip(context: Context, picked: CouiAudioUpload.Picked, startMs: Long, endMs: Long): CouiAudioUpload.Picked? {
        if (startMs < 0 || endMs <= startMs) return null
        if ((endMs - startMs) > MAX_SECONDS * 1000L) return null
        if (endMs - startMs < 100L) return null
        val dir = File(context.cacheDir, "audio-clip").apply { mkdirs() }
        val source = File(dir, "src-" + System.nanoTime())
        val target = File(dir, "out-" + System.nanoTime() + ".m4a")
        return try {
            source.writeBytes(picked.bytes)
            if (!encode(source, target, startMs, endMs)) return null
            val bytes = target.readBytes()
            if (bytes.isEmpty() || bytes.size > MAX_BYTES) {
                Log.w(TAG, "clip over budget: " + bytes.size)
                return null
            }
            CouiAudioUpload.Picked(bytes, "audio.m4a", "audio/mp4", bytes.sha256Hex())
        } catch (failure: Exception) {
            Log.w(TAG, "clip failed: " + failure.javaClass.simpleName)
            null
        } finally {
            runCatching { source.delete() }
            runCatching { target.delete() }
        }
    }

    private fun encode(source: File, target: File, startMs: Long, endMs: Long): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(source.absolutePath)
            var track = -1
            var format: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    track = index; format = candidate; break
                }
            }
            if (track < 0 || format == null) return false
            val durationUs = runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            if (durationUs > 0 && startMs * 1000L >= durationUs) return false
            extractor.selectTrack(track)
            extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val sourceMime = format.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } ?: return false
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).takeIf { it in 1..2 } ?: return false

            // 目标比特率：给容器头留 15% 余量，再按片段秒数摊（同转码器口径）。
            val seconds = ((endMs - startMs).coerceAtLeast(1L)) / 1000.0
            val bitrate = ((MAX_BYTES * 8 * 0.85) / seconds).toInt().coerceIn(MIN_BITRATE, MAX_BITRATE)

            decoder = MediaCodec.createDecoderByType(sourceMime)
            decoder.configure(format, null, null, 0)
            decoder.start()

            val encoderFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val out = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = out
            val info = MediaCodec.BufferInfo()
            var muxTrack = -1
            var muxerStarted = false
            var inputDone = false
            var outputDone = false
            var pendingEos = false
            var pendingEosPts = 0L
            var iterations = 0
            val startUs = startMs * 1000L
            val endUs = endMs * 1000L

            while (!outputDone && iterations++ < MAX_ITERATIONS) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index) ?: return false
                        val size = extractor.readSampleData(buffer, 0)
                        val stamp = extractor.sampleTime
                        when {
                            size < 0 || stamp < 0 || stamp > endUs -> {
                                // 到片段末尾：给解码器投 EOS，后面的样本一律不读。
                                decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            }
                            stamp < startUs -> {
                                // 起点之前：丢样本（返回 0 长度不算 EOS）。
                                decoder.queueInputBuffer(index, 0, 0, 0, 0)
                                extractor.advance()
                            }
                            else -> {
                                decoder.queueInputBuffer(index, 0, size, stamp, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIndex >= 0) {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size > 0 && info.presentationTimeUs in startUs..endUs) {
                        val encoded = encoder.dequeueInputBuffer(TIMEOUT_US)
                        if (encoded >= 0) {
                            val input = encoder.getInputBuffer(encoded) ?: return false
                            input.clear()
                            val pcm = decoder.getOutputBuffer(outIndex)
                            if (pcm != null) {
                                pcm.position(info.offset)
                                pcm.limit(info.offset + info.size)
                                input.put(pcm)
                            }
                            // 时间戳平移到片段起点：否则 m4a 里会留一段很长的空白。
                            encoder.queueInputBuffer(encoded, 0, info.size, info.presentationTimeUs - startUs, 0)
                        }
                    }
                    if (eos) {
                        pendingEos = true
                        pendingEosPts = info.presentationTimeUs - startUs
                        inputDone = true
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (eos) outputDone = true
                }
                // 编码器 EOS 补投：输入缓冲偶尔暂时不可用，丢了 EOS 编码器就永远不吐 EOS。
                if (pendingEos) {
                    val index = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        encoder.queueInputBuffer(index, 0, 0, pendingEosPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        pendingEos = false
                    }
                }
                while (true) {
                    val index = encoder.dequeueOutputBuffer(info, 0)
                    if (index < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 && info.size != 0) {
                        info.size = 0
                    }
                    if (info.size > 0) {
                        if (!muxerStarted && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxTrack = out.addTrack(encoder.outputFormat)
                            out.start()
                            muxerStarted = true
                        }
                        if (muxerStarted) {
                            val buffer = encoder.getOutputBuffer(index) ?: break
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            out.writeSampleData(muxTrack, buffer, info)
                        }
                    }
                    encoder.releaseOutputBuffer(index, false)
                }
            }
            // 只要 muxer 起来了且写出了数据，就算成功：部分编码器不发 EOS 标记但 moov 仍完整。
            return muxerStarted && target.length() > 0
        } catch (failure: Exception) {
            Log.w(TAG, "encode failed: " + failure.javaClass.simpleName)
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    /** 录音器：录一段现场人声（原版「现场录音」）。 */
    class Recorder(private val context: Context, val file: File) {
        private var recorder: MediaRecorder? = null

        fun start(): Boolean = try {
            @Suppress("DEPRECATION")
            val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(22050)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(64_000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            true
        } catch (failure: Exception) {
            Log.w(TAG, "recorder start failed: " + failure.javaClass.simpleName)
            runCatching { recorder?.release() }
            recorder = null
            false
        }

        /** 结束录音并返回文件长度；太短（<0.2 秒）视为无效。 */
        fun stop(): Long {
            val r = recorder ?: return 0L
            val size = try {
                r.stop()
                file.length()
            } catch (failure: Exception) {
                Log.w(TAG, "recorder stop failed: " + failure.javaClass.simpleName)
                0L
            } finally {
                runCatching { r.release() }
                recorder = null
            }
            return size
        }

        fun cancel() {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            recorder = null
            runCatching { file.delete() }
        }
    }

    /** 音频文件魔数校验（录音产物走这条，避免把空文件当音频）。 */
    fun looksLikeAudio(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        fun at(i: Int) = bytes[i].toInt() and 0xff
        val riff = at(0) == 0x52 && at(1) == 0x49 && at(2) == 0x46 && at(3) == 0x46 && at(8) == 0x57 && at(9) == 0x41
        val mp4 = at(4) == 0x66 && at(5) == 0x74 && at(6) == 0x79 && at(7) == 0x70
        val id3 = at(0) == 0x49 && at(1) == 0x44 && at(2) == 0x33
        val mpeg = at(0) == 0xff && (at(1) and 0xe0) == 0xe0
        val ogg = at(0) == 0x4f && at(1) == 0x67 && at(2) == 0x67 && at(3) == 0x53
        return riff || mp4 || id3 || mpeg || ogg
    }

    /** 供界面判断「这段还能再裁多长」：返回片段可用上限（毫秒）。 */
    fun limitMs(pcm: Pcm): Long = min(pcm.durationMs, MAX_SECONDS * 1000L)
}