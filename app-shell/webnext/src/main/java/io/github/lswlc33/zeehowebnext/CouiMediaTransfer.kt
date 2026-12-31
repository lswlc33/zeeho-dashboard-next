package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** 先拒绝非法文件；开流后仍限制实际读取量，防止检查长度后文件继续增长。 */
internal fun readMediaAudioFile(
    file: java.io.File,
    openInput: (java.io.File) -> java.io.InputStream = { it.inputStream() },
): ByteArray? {
    if (!file.isFile || file.length() !in 1L..CouiMediaTransfer.MAX_AUDIO_BYTES) return null
    return openInput(file).use { it.takeBoundedBytes(CouiMediaTransfer.MAX_AUDIO_BYTES.toInt()) }
}

/** 只接已知契约。multipart 的文件 part 名尚缺抓包证据，因此没有可发送的上传方法。 */
internal object CouiMediaTransfer {
    const val MAX_AUDIO_BYTES = 200_000L
    const val MAX_AUDIO_SECONDS = 60L
    private const val MAX_EDIT_BYTES = 10 * 1024 * 1024L

    data class SelectedAudio(
        val uri: Uri,
        val fileName: String,
        val bytes: Long,
        val durationMs: Long,
        val valid: Boolean,
    )

    /**
     * 把录音产物（本机缓存文件）按同一口径校验成 (展示用, 上传用)。
     *
     * 录音文件是我们自己写的，仍然走一遍校验：MediaRecorder 在异常中断时可能留下 0 字节或
     * 只有头部没有音频的 m4a，直接当可上传文件会拿空音频覆盖车机上的设置。
     */
    suspend fun inspectFile(
        context: Context,
        file: java.io.File,
    ): Pair<SelectedAudio, CouiAudioUpload.Picked>? = withContext(Dispatchers.IO) {
        runCatching {
            if (!file.isFile || file.length() !in 1L..MAX_EDIT_BYTES) return@runCatching null
            val bytes = file.inputStream().use { it.takeBoundedBytes(MAX_EDIT_BYTES.toInt()) }
            if (bytes.isEmpty() || !CouiAudioClip.looksLikeAudio(bytes)) return@runCatching null
            val retriever = MediaMetadataRetriever()
            val duration = try {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { runCatching { retriever.release() } }
            if (duration <= 0L || duration > 300_000L) return@runCatching null
            val display = SelectedAudio(
                Uri.fromFile(file), file.name, bytes.size.toLong(), duration, valid = true,
            )
            display to CouiAudioUpload.Picked(bytes, file.name, "audio/mp4", bytes.sha256Hex())
        }.getOrNull()
    }

    /** 文件读取在 IO 线程且有上限；不依赖不可信 Provider 报出的长度。 */
    suspend fun inspect(context: Context, uri: Uri): SelectedAudio = withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty().take(200) else ""
            }.orEmpty()
            var total = 0L
            resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(8192)
            while (total <= MAX_EDIT_BYTES) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                }
            } ?: return@withContext SelectedAudio(uri, name, 0, 0, false)
            if (total <= 0 || total > MAX_EDIT_BYTES) return@withContext SelectedAudio(uri, name, total, 0, false)
            val mime = resolver.getType(uri).orEmpty()
            val audioType = mime.startsWith("audio/", ignoreCase = true) ||
                name.substringAfterLast('.', "").lowercase() in setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")
            if (!audioType) return@withContext SelectedAudio(uri, name, total, 0, false)
            val retriever = MediaMetadataRetriever()
            val duration = try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { runCatching { retriever.release() } }
            SelectedAudio(uri, name, total, duration, duration in 1..300_000L)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { SelectedAudio(uri, "", 0, 0, false) }
    }

    suspend fun delete(repository: CouiRepository, audioId: String, vin: String): CouiReply {
        require(audioId.matches(Regex("[0-9]{1,30}")) && audioId.any { it != '0' })
        return repository.call(
            "custom_audio_delete",
            body = JSONObject().put("vinNo", vin).put("audioId", audioId).put("cacheAudioId", ""),
        )
    }
}
