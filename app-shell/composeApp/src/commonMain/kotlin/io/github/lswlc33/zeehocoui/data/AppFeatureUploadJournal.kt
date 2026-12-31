package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** Durable tombstones contain only digests, never files or executable pending requests. */
internal object AppFeatureUploadJournal {
    const val KEY = "feature.upload-attempts.v1"
    private const val MAX = 4096

    fun decode(snapshot: String?): Set<String> = decodeRoot(snapshot?.let(AppSnapshotCodec::parseRoot))

    private val fingerprintPattern = Regex("[0-9a-f]{64}")
    fun decodeRoot(root: JsonObject?): Set<String> {
        val value = root?.get(KEY) ?: return emptySet()
        val rows = value as? JsonArray ?: fail("FEATURE_UPLOAD_JOURNAL")
        if (rows.size > MAX) fail("FEATURE_UPLOAD_JOURNAL")
        return rows.map { element ->
            val primitive = element as? JsonPrimitive ?: fail("FEATURE_UPLOAD_JOURNAL")
            primitive.takeIf { it.isString && fingerprintPattern.matches(it.content) }?.content ?: fail("FEATURE_UPLOAD_JOURNAL")
        }.toSet()
    }

    fun encode(snapshot: String, attempts: Set<String>): String {
        if (attempts.isEmpty()) return snapshot
        if (attempts.size > MAX) fail("FEATURE_UPLOAD_JOURNAL_LIMIT")
        val root = StrictJson.parse(snapshot, AppSnapshotCodec.MAX_BYTES) as? JsonObject ?: fail("SNAPSHOT_FIELDS")
        return JsonObject(root + (KEY to JsonArray(attempts.sorted().map(::JsonPrimitive)))).toString().also {
            AppSnapshotCodec.decode(it)
        }
    }

    fun add(attempts: Set<String>, fingerprint: String): Set<String> {
        if (fingerprint in attempts) fail("FEATURE_UPLOAD_ALREADY_ATTEMPTED")
        if (attempts.size >= MAX) fail("FEATURE_UPLOAD_JOURNAL_LIMIT")
        return attempts + fingerprint
    }

    fun fingerprint(platform: AppPlatform, endpoint: String, ownerUid: String, vin: String, multipart: AppFeatureMultipart): String {
        fun hash(bytes: ByteArray): String = platform.digest("SHA-256", bytes).also {
            if (it.size != 32) fail("FEATURE_UPLOAD_HASH")
        }.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val manifest = buildJsonObject {
            put("endpoint", endpoint); put("owner", ownerUid); put("vin", vin)
            put("fields", JsonObject(multipart.fields.mapValues { JsonPrimitive(it.value) }))
            put("files", JsonArray(multipart.files.map { file -> buildJsonObject {
                put("field", file.fieldName); put("sha256", hash(file.bytes))
            } }))
        }.toString()
        return hash(manifest.encodeToByteArray())
    }
}
