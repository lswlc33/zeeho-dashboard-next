package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*

internal data class AndroidDeviceShareRow(
    val id: String, val phone: String, val userId: String, val name: String,
    val positioning: Boolean, val rideHistory: Boolean,
    val abnormalRide: Boolean = false, val scalingRatio: Double = 15.0, val avatar: String = "",
)
internal data class AndroidDeviceNfcRow(val id: String, val slot: String, val name: String, val createdAt: String)

/** Read already-captured replies only. A missing, failed or malformed list remains unknown. */
private fun deviceAccessRows(state: AppState?, endpoint: String): List<JsonObject>? {
    state ?: return null
    val account = state.account ?: return null
    val vehicle = state.vehicle ?: return null
    val owner = state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return null
    if (vehicle.shared || vehicle.vin.isBlank() || account.token.isBlank() || account.userid.isBlank() ||
        owner.token.isBlank() || owner.userid.isBlank()) return null
    val reply = state.responses[endpoint]?.takeIf { it.ok && !it.auth && it.code != "STALE" } ?: return null
    val values = reply.data as? JsonArray ?: return null
    val rows = values.map { it as? JsonObject ?: return null }
    if (rows.any { row -> row.text("vinNo", "vin").let { it.isNotBlank() && it != vehicle.vin } }) return null
    return rows
}

internal fun androidDeviceShareRow(row: JsonObject): AndroidDeviceShareRow =
    AndroidDeviceShareRow(row.text("id"), row.text("sharePhone"), row.text("shareUserId"),
        row.text("shareName", "shareUserNickName", "nickName", "userName"),
        row.text("positioning") in setOf("1", "true"), row.text("rideHistory") in setOf("1", "true"),
        row.text("abnormalRideStatus") in setOf("1", "true"),
        row.text("scalingRatio").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 15.0, row.text("userAvatar"))

internal fun androidDeviceNfcRow(row: JsonObject): AndroidDeviceNfcRow =
    AndroidDeviceNfcRow(row.text("id"), row.text("nfcNo"), row.text("nfcName"), row.text("createDate"))

internal fun androidDeviceShares(state: AppState?): List<AndroidDeviceShareRow>? =
    deviceAccessRows(state, "car_share_list")?.map(::androidDeviceShareRow)

internal fun androidDeviceNfcKeys(state: AppState?): List<AndroidDeviceNfcRow>? =
    deviceAccessRows(state, "nfc_list")?.map(::androidDeviceNfcRow)

internal data class AndroidDeviceFirmwarePackage(
    val name: String, val sizeBytes: Long?, val url: String = "", val sha256: String = "",
    val version: String = "", val models: List<String> = emptyList(), val notes: String = "", val testStatus: String = "",
    val archive: Boolean = false, val mirrors: List<String> = emptyList(), val localOnly: Boolean = false,
) {
    override fun toString() = "FirmwarePackage(size=$sizeBytes)"
}
internal fun androidDevicePayload(data: JsonElement?): JsonObject? = (data as? JsonObject)?.let { (it["data"] as? JsonObject) ?: it }
internal fun androidDeviceFirmwarePackages(data: JsonElement?, vararg fields: String): List<AndroidDeviceFirmwarePackage> {
    fun objects(element: JsonElement?): List<JsonObject> = when (element) {
        is JsonArray -> element.mapNotNull { it as? JsonObject }
        is JsonObject -> listOf(element)
        else -> emptyList()
    }
    val root = androidDevicePayload(data)
    val fieldsToRead = fields.toList().ifEmpty { listOf("fileInfo", "otaFileInfo", "fileInfoList") }
    val rows = if (data is JsonArray) objects(data) else fieldsToRead.flatMap { objects(root?.get(it)) }
        .ifEmpty { listOfNotNull(root?.takeIf { it.text("fileName", "filename", "firmwareName", "name", "fileUrl").isNotBlank() }) }
    return rows.mapNotNull { row ->
        val file = row["fileInfo"] as? JsonObject ?: row
        val name = file.text("fileName", "filename", "firmwareName", "name").substringAfterLast('/').substringAfterLast('\\')
        val url = file.text("fileUrl", "fileURL", "url", "downloadUrl", "fileDownloadUrl")
        val label = name.ifBlank { url.substringBefore("?").substringAfterLast("/") }.substringBefore("?").take(96)
        if (label.isBlank()) null else AndroidDeviceFirmwarePackage(
            label, file.text("fileSize", "size", "fileLength").toLongOrNull()?.takeIf { it > 0 }, url,
            file.text("sha256", "sha256Hash").lowercase(),
            file.text("version", "fileVersion", "softwareVersion", "otaVersion", "targetVersion")
                .ifBlank { row.text("version", "otaVersion", "targetVersion") }
                .ifBlank { firmwareVersionIn(label) },
            notes = row.text("notes", "releaseNotes", "description", "upgradeContent")
                .ifBlank { file.text("notes", "releaseNotes", "description", "upgradeContent") }.take(2000),
        )
    }.distinct()
}
internal data class AndroidDeviceTirePoint(val timeMs: Long, val value: Double?, val displayedValue: Double? = null)
internal fun androidDeviceTirePoints(data: JsonElement?): List<AndroidDeviceTirePoint> = (data as? JsonArray).orEmpty().take(10000).mapNotNull { value ->
    val row = value as? JsonObject ?: return@mapNotNull null
    val seconds = row.text("time").toDoubleOrNull()?.takeIf { it.isFinite() && it in 946_684_800.0..4_102_444_800.0 && it % 1.0 == 0.0 } ?: return@mapNotNull null
    val number = row.text("value").toDoubleOrNull()?.takeIf(Double::isFinite)
    val displayed = row.text("displayedValue").toDoubleOrNull()?.takeIf(Double::isFinite)
    AndroidDeviceTirePoint((seconds * 1000).toLong(), number, displayed)
}.associateBy { it.timeMs }.values.sortedBy { it.timeMs }

internal fun androidDeviceMaskPhone(value: String): String {
    val text = value.trim()
    return if (text.matches(Regex("[0-9]{11}"))) text.take(3) + "****" + text.takeLast(4) else text
}

internal fun androidDeviceMeterModel(state: AppState?): String {
    val vehicle = state?.vehicle ?: return ""
    val home = state.responses["vehicle_home"]?.obj()
    return (home?.text("vehicleType")?.takeIf { home.text("vinNo") == vehicle.vin && it.isNotBlank() }
        ?: vehicle.raw.text("vehicleType")).filterNot(Char::isWhitespace).uppercase()
}

internal fun androidDeviceVehicleReady(state: AppState?): Boolean = state?.vehicle?.let { vehicle ->
    vehicle.vin.isNotBlank() && state.accounts.any { it.id == vehicle.ownerAccountId && it.token.isNotBlank() && it.userid.isNotBlank() }
} == true

internal fun androidDeviceOwnedMeter(state: AppState?): Boolean = state?.vehicle?.shared == false && androidDeviceVehicleReady(state)
