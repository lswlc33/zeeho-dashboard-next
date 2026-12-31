package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.number
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.profile.ProfileUpdateModel
import io.github.lswlc33.zeehocoui.profile.ProfileUpdatePhase
import io.github.lswlc33.zeehocoui.ui.home.HomeTireReading
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal const val HOME_DATA_STALE_AFTER_MS = 15 * 60 * 1000L

internal enum class HomeNotice { FRONT_TIRE, REAR_TIRE, UPDATE }

internal data class HomeTires(
    val front: HomeTireReading? = null,
    val rear: HomeTireReading? = null,
    val warnings: Map<HomeNotice, Boolean> = emptyMap(),
)

internal fun homeTires(reply: AppReply?, vin: String, nowMs: Long): HomeTires {
    if (reply == null || !reply.ok || vin.isBlank()) return HomeTires()
    val data = reply.data as? JsonObject
    fun JsonObject.matchesVehicle() = text("vinNo", "vin").let { it.isBlank() || it == vin }
    if (data != null && !data.matchesVehicle()) return HomeTires()
    val rows = reply.data as? JsonArray ?: data?.get("realTimeData") as? JsonArray
        ?: data?.get("wheels") as? JsonArray ?: data?.get("tireList") as? JsonArray ?: return HomeTires()
    val fresh = reply.live && reply.receivedAt > 0 && nowMs - reply.receivedAt in 0 until HOME_DATA_STALE_AFTER_MS
    val warnings = mutableMapOf<HomeNotice, Boolean>()
    fun wheel(position: Int, notice: HomeNotice): HomeTireReading? {
        val row = rows.filterIsInstance<JsonObject>().firstOrNull {
            it.number("sensorPosition") == position.toDouble() && it.matchesVehicle()
        } ?: return null
        val flag = row.number("warningType")
        val warning = flag != null && flag >= 1.0
        if (fresh && (warning || flag == 0.0)) warnings[notice] = warning
        return HomeTireReading(row.number("tirePressure", "pressure") ?: return null,
            row.number("tireTemp", "temp", "temperature"), warning)
    }
    val front = wheel(1, HomeNotice.FRONT_TIRE)
    val rear = wheel(2, HomeNotice.REAR_TIRE)
    return HomeTires(front, rear, warnings)
}

internal data class HomeNoticeQueue(
    private val active: List<HomeNotice> = emptyList(),
    private val dismissed: Set<HomeNotice> = emptySet(),
) {
    fun observe(warnings: Map<HomeNotice, Boolean>): HomeNoticeQueue {
        // A missing reading hides the alert but cannot confirm that the fault cleared.
        val present = warnings.filterValues { it }.keys
        return HomeNoticeQueue(active.filter { it in present } + (present - active),
            dismissed.filterNot { warnings[it] == false }.toSet())
    }

    fun dismissTire(notice: HomeNotice) = copy(dismissed = dismissed + notice)

    fun visible(update: ProfileUpdateModel?, inApp: Boolean, dismissedVersion: String, downloadError: String): List<HomeNotice> {
        val tires = active - dismissed
        val actionable = update != null && when {
            update.ciChannel -> update.releasePage.isNotBlank()
            else -> update.canDownload && inApp
        }
        return when {
            !actionable -> tires
            update.phase == ProfileUpdatePhase.DOWNLOADING || downloadError.isNotBlank() -> listOf(HomeNotice.UPDATE) + tires
            update.phase == ProfileUpdatePhase.AVAILABLE && update.availableVersion != dismissedVersion -> tires + HomeNotice.UPDATE
            else -> tires
        }.take(2)
    }
}
