package io.github.lswlc33.zeehocoui.data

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
            if (fields.keys.any { it !in setOf("vinNo", "wallpaperName", "types") } || fields["wallpaperName"]?.trim()?.length !in 1..20 ||
                files.any { it.fieldName != "files" || it.mime != "image/jpeg" || !Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,100}").matches(it.fileName) })
                fail("FEATURE_UPLOAD_FIELDS")
            if (fields["types"] != null && fields["types"] != (if (files.size == 1) "2" else "2,1")) fail("FEATURE_UPLOAD_FIELDS")
            linkedMapOf("wallpaperName" to fields.getValue("wallpaperName").trim())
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
    fun wallpaperField(key: String, value: String) {
        text("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n")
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
            wallpaperField("wallpaperName", multipart.fields.getValue("wallpaperName"))
            for ((index, file) in multipart.files.withIndex()) {
                text("--$boundary\r\nContent-Disposition: form-data; name=\"files\"; filename=\""+file.fileName+"\"\r\nContent-Type: image/jpeg\r\n\r\n")
                chunks += file.bytes; text("\r\n")
                wallpaperField("types", if (index == 0) "2" else "1")
            }
        }
        else -> fail("FEATURE_UPLOAD_UNSUPPORTED")
    }
    text("--$boundary--\r\n")
    val bytes = ByteArray(chunks.sumOf { it.size })
    var offset = 0
    for (chunk in chunks) { chunk.copyInto(bytes, offset); offset += chunk.size }
    return AppFeatureMultipartBody("multipart/form-data; boundary=$boundary", bytes)
}
