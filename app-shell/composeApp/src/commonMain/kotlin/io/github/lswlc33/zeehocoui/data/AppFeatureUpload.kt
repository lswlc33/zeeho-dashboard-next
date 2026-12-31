package io.github.lswlc33.zeehocoui.data

/** Official upload MIME selection by file extension (png, jpeg, webp, otherwise the image wildcard). */
internal fun wallpaperUploadMime(fileName: String): String = when {
    fileName.endsWith(".png", ignoreCase = true) -> "image/png"
    fileName.endsWith(".jpg", ignoreCase = true) || fileName.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
    fileName.endsWith(".webp", ignoreCase = true) -> "image/webp"
    else -> "image/*"
}

/** Immutable copies are retained only by an in-memory confirmation ticket. Never a retry queue. */
internal fun appFeaturePrepareMultipart(
    endpointId: String, fields: Map<String, String>, files: List<AppFeatureUploadFile>, vin: String,
): AppFeatureMultipart {
    if (files.isEmpty() || files.size > 2 || files.any { it.bytes.isEmpty() || it.bytes.size > 8 * 1024 * 1024 } ||
        files.sumOf { it.bytes.size.toLong() } > 16 * 1024 * 1024L) fail("FEATURE_UPLOAD_SIZE")
    if (fields.any { (k,v) -> k.length !in 1..64 || v.length > 256 || (k+v).any { it.code < 32 || it.code == 127 } }) fail("FEATURE_UPLOAD_FIELDS")
    if (fields["vinNo"] != null && fields["vinNo"] != vin) fail("FEATURE_IDENTITY_MISMATCH")
    val preparedFields = when (endpointId) {
        "custom_audio_add" -> {
            if (fields.keys.any { it !in setOf("vinNo", "name") } || fields["name"]?.trim()?.length !in 1..20 ||
                files.size != 1 || files.single().fieldName != "file" || files.single().bytes.size > 200_000) fail("FEATURE_UPLOAD_FIELDS")
            linkedMapOf("vinNo" to vin, "name" to fields.getValue("name").trim())
        }
        "wallpaper_save" -> {
            val name = fields["wallpaperName"]?.trim()?.takeIf { it.length in 1..15 } ?: fail("FEATURE_UPLOAD_FIELDS")
            val types = fields["types"]?.split(',')?.map { it.trim() } ?: fail("FEATURE_UPLOAD_FIELDS")
            // 固定两槽：files 与 types 同序，只允许 [2]（仅主页）或 [2,1]（主页+速度卡）；3/4 号槽从不上传。
            val expected = listOf("2", "1").take(files.size)
            if (fields.keys.any { it !in setOf("vinNo", "wallpaperName", "types") } || types != expected ||
                files.any { it.fieldName != "files" || it.mime != wallpaperUploadMime(it.fileName) || !Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,100}").matches(it.fileName) })
                fail("FEATURE_UPLOAD_FIELDS")
            // vinNo/wallpaperName travel in the official query string; types become ordered text/plain parts.
            linkedMapOf("wallpaperName" to name, "types" to types.joinToString(","))
        }
        else -> fail("FEATURE_UPLOAD_UNSUPPORTED")
    }
    return AppFeatureMultipart(preparedFields, files.map { it.copy(bytes = it.bytes.copyOf()) })
}

internal class AppFeatureMultipartBody(val contentType: String, val bytes: ByteArray)

/** Audio is deliberately unsigned; wallpaper signs only vinNo query, exactly as the original clients. */
internal fun appFeatureMultipartBody(id: String, multipart: AppFeatureMultipart, boundary: String): AppFeatureMultipartBody {
    if (!Regex("[A-Za-z0-9-]{16,100}").matches(boundary)) fail("FEATURE_UPLOAD_FIELDS")
    val chunks = mutableListOf<ByteArray>()
    fun text(value: String) { chunks += value.encodeToByteArray() }
    fun audioField(key: String, value: String) {
        val bytes = value.encodeToByteArray()
        text("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n" +
            "Content-Transfer-Encoding: binary\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "+bytes.size+"\r\n\r\n")
        chunks += bytes; text("\r\n")
    }
    fun typeField(value: String) {
        text("--$boundary\r\nContent-Disposition: form-data; name=\"types\"\r\nContent-Type: text/plain\r\n\r\n$value\r\n")
    }
    when (id) {
        "custom_audio_add" -> {
            val file = multipart.files.single()
            text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"soundEffect.mp3\"\r\n" +
                "Content-Type: multipart/form-data\r\nContent-Length: "+file.bytes.size+"\r\n\r\n")
            chunks += file.bytes; text("\r\n")
            audioField("vinNo", multipart.fields.getValue("vinNo"))
            audioField("name", multipart.fields.getValue("name"))
        }
        "wallpaper_save" -> {
            for (file in multipart.files) {
                text("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\""+file.fileName+"\"\r\nContent-Type: "+file.mime+"\r\n\r\n")
                chunks += file.bytes; text("\r\n")
            }
            for (type in multipart.fields.getValue("types").split(',')) typeField(type)
        }
        else -> fail("FEATURE_UPLOAD_UNSUPPORTED")
    }
    text("--$boundary--\r\n")
    val bytes = ByteArray(chunks.sumOf { it.size })
    var offset = 0
    for (chunk in chunks) { chunk.copyInto(bytes, offset); offset += chunk.size }
    return AppFeatureMultipartBody("multipart/form-data; boundary=$boundary", bytes)
}
