package io.github.lswlc33.zeehocoui.data

/** Opaque account/vehicle selection. Contains no credentials; capture again after either epoch changes. */
public data class AppFeatureIdentity(
    val accountId: String, val ownerAccountId: String, val vin: String,
    val accountEpoch: Long, val vehicleEpoch: Long,
) { override fun toString(): String = "AppFeatureIdentity(redacted)" }

/** The Home long press authorizes only this identity and this in-memory BigMap entry. */
public class ParkingMapVisit internal constructor(
    private val identity: AppFeatureIdentity,
    private val current: (ParkingMapVisit) -> Boolean,
) {
    public fun allows(candidate: AppFeatureIdentity?): Boolean = candidate == identity && current(this)
}

/** A one-use, in-memory authorization. Preparing it never sends a request. */
public data class AppFeatureWriteTicket(
    val id: String, val identity: AppFeatureIdentity, val endpointId: String, val expiresAt: Long,
) { override fun toString(): String = "AppFeatureWriteTicket(endpoint=$endpointId,redacted)" }

/** Selected local bytes. Callers must not log, persist or change them after preparing an upload. */
public data class AppFeatureUploadFile(
    val fieldName: String, val fileName: String, val mime: String, val bytes: ByteArray,
) { override fun toString(): String = "AppFeatureUploadFile(redacted)" }

public class AppFeatureMultipart internal constructor(internal val fields: Map<String, String>, internal val files: List<AppFeatureUploadFile>) {
    override fun toString(): String = "AppFeatureMultipart(redacted)"
}
