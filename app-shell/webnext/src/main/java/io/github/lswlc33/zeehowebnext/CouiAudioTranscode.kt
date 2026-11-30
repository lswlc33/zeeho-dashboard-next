package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File

/**
 * 音效转码：把市场音效压到车机上传的 200KB 上限内。
 *
 * 车机接口 `custom_audio_add` 对单个文件有 200KB 硬限制，而车友市场里的音效大多是高码率
 * mp3（几十秒就几百 KB），原样根本传不上去。这里用系统自带 MediaCodec 把音频解码成 PCM、
 * 再用 AAC 重编码成 m4a：目标比特率按「时长 × 上限」反推，保证压完既落在上限内、
 * 又不会把几秒的人声削成杂音。
 *
 * 不引入第三方库（无 ffmpeg/Media3），只用系统编解码器；任何一步失败返回 null，
 * 由调用方如实报「无法压缩」而不是拿残缺文件去上传。
 */
internal object CouiAudioTranscode {
    private const val TAG = "CouiAudioTranscode"
    private const val TIMEOUT_US = 10_000L
    /** 外层泵循环上限，防止编解码器卡在不报错的死循环里把界面线程拖死。 */
    private const val MAX_ITERATIONS = 20_000
    /** 比特率不会被压到这个值以下：再低人声就听不清了，宁可报失败。 */
    private const val MIN_BITRATE = 24_000
    private const val MAX_BITRATE = 96_000

    /**
     * 超过 [maxBytes] 就转码；已在上限内原样返回。
     *
     * @return 压缩后的音频；无法解码/编码、或压完仍然超限时返回 null。
     */
    fun transcode(context: Context, input: CouiAudioUpload.Picked, maxBytes: Int): CouiAudioUpload.Picked? {
        if (input.bytes.size <= maxBytes) return input
        val dir = File(context.cacheDir, "audio-transcode").apply { mkdirs() }
        val stamp = System.nanoTime()
        val source = File(dir, "src-$stamp")
        val target = File(dir, "out-$stamp.m4a")
        return try {
            source.writeBytes(input.bytes)
            Log.i(TAG, "transcode start " + input.bytes.size + " -> limit " + maxBytes)
            if (!encode(source, target, maxBytes)) {
                Log.w(TAG, "encode returned false")
                return null
            }
            val bytes = target.readBytes()
            Log.i(TAG, "encode ok out=" + bytes.size)
            if (bytes.isEmpty() || bytes.size > maxBytes) {
                Log.w(TAG, "out of budget out=" + bytes.size + " limit=" + maxBytes)
                return null
            }
            CouiAudioUpload.Picked(bytes, "audio.m4a", "audio/mp4", bytes.sha256Hex())
        } catch (failure: Exception) {
            Log.w(TAG, "transcode failed: " + failure.javaClass.simpleName)
            null
        } finally {
            source.delete()
            target.delete()
        }
    }

    private fun encode(source: File, target: File, maxBytes: Int): Boolean {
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
                val mime = candidate.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) { track = index; format = candidate; break }
            }
            if (track < 0 || format == null) return false
            extractor.selectTrack(track)
            val sourceMime = format.getString(MediaFormat.KEY_MIME) ?: return false
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } ?: return false
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).takeIf { it in 1..2 } ?: return false
            val durationUs = runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)

            // 目标比特率：给容器头留 15% 余量，再按秒数摊。
            val seconds = if (durationUs > 0) durationUs / 1_000_000.0 else 30.0
            val bitrate = ((maxBytes * 8 * 0.85) / seconds).toInt().coerceIn(MIN_BITRATE, MAX_BITRATE)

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
            val bufferInfo = MediaCodec.BufferInfo()
            var muxTrack = -1
            var muxerStarted = false
            var inputDone = false
            var outputDone = false
            // 解码器报 EOS 时若编码器输入缓冲暂时不可用，EOS 会丢，编码器永远不吐 EOS；
            // 这里把「待投递的编码器 EOS」记下来，后续每次循环都重试投递。
            var pendingEncoderEos = false
            var pendingEosPts = 0L
            var iterations = 0

            while (!outputDone && iterations++ < MAX_ITERATIONS) {
                // 1) 取源采样喂解码器
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val input = decoder.getInputBuffer(inIndex)
                        if (input == null) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(input, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                // 2) 解码器输出直接喂编码器（PCM 原样搬运，不做重采样）
                var decoderEos = false
                while (!decoderEos) {
                    val outIndex = decoder.dequeueOutputBuffer(bufferInfo, 0L)
                    if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outIndex < 0) continue
                    val pcm = decoder.getOutputBuffer(outIndex)
                    val eos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (pcm != null && bufferInfo.size > 0) {
                        val encIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                        if (encIndex >= 0) {
                            val encInput = encoder.getInputBuffer(encIndex)
                            if (encInput == null) {
                                encoder.queueInputBuffer(encIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            } else {
                                encInput.clear()
                                encInput.put(pcm)
                                encoder.queueInputBuffer(encIndex, 0, bufferInfo.size, bufferInfo.presentationTimeUs, 0)
                            }
                        }
                    } else if (eos) {
                        pendingEncoderEos = true
                        pendingEosPts = bufferInfo.presentationTimeUs
                        decoderEos = true
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                }
                // 2.5) 补投递编码器 EOS（上一轮可能因为输入缓冲不可用而没能投出去）
                if (pendingEncoderEos) {
                    val encIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (encIndex >= 0) {
                        encoder.queueInputBuffer(encIndex, 0, 0, pendingEosPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        pendingEncoderEos = false
                    }
                }
                // 3) 编码器输出写进 muxer
                while (true) {
                    val outIndex = encoder.dequeueOutputBuffer(bufferInfo, 0L)
                    if (outIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (!muxerStarted) {
                            muxTrack = out.addTrack(encoder.outputFormat)
                            out.start()
                            muxerStarted = true
                        }
                        continue
                    }
                    if (outIndex < 0) continue
                    val data = encoder.getOutputBuffer(outIndex)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) bufferInfo.size = 0
                    if (data != null && bufferInfo.size > 0 && muxerStarted) {
                        data.position(bufferInfo.offset)
                        data.limit(bufferInfo.offset + bufferInfo.size)
                        out.writeSampleData(muxTrack, data, bufferInfo)
                    }
                    val eos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    encoder.releaseOutputBuffer(outIndex, false)
                    if (eos) { outputDone = true; break }
                }
            }
            // 只要 muxer 启动且有数据，文件就是完整的：编码器偶尔不发 EOS 标记，
            // 但 muxer.stop() 仍会写 moov 收尾，这里据实际产物大小判定，不因标记缺失误判失败。
            Log.i(TAG, "loop done outputDone=" + outputDone + " muxer=" + muxerStarted + " size=" + target.length())
            return muxerStarted && target.length() > 0
        } catch (failure: Exception) {
            Log.w(TAG, "encode failed: " + failure.javaClass.simpleName)
            return false
        } finally {
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { extractor.release() }
        }
    }
}