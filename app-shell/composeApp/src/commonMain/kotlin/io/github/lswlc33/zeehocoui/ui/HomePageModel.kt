package io.github.lswlc33.zeehocoui.ui.home

import kotlin.math.round

/** Account and vehicle owner are intentionally distinct identities. */
data class HomePageIdentity(val accountId: String, val vehicleOwnerAccountId: String, val vin: String)

/** A dated daily total. Null preserves a missing day separately from a measured zero. */
data class HomeRideDay(val label: String, val mileageKm: Double?)

/** Map only dated daily totals into the seven local calendar days ending at [today]. */
fun homeRideDays(samples: List<HomeRideDay>, today: String): List<HomeRideDay> {
    var date = HomeRideDate.parse(today) ?: return emptyList()
    val window = buildList {
        repeat(7) {
            add(date.iso)
            date = date.previous() ?: return emptyList()
        }
    }.reversed()
    val daily = mutableMapOf<String, Double>()
    samples.forEach { sample ->
        val key = HomeRideDate.parse(sample.label)?.iso ?: return@forEach
        val km = sample.mileageKm?.takeIf { it.isFinite() && it >= 0.0 } ?: return@forEach
        if (key in window) {
            // rideRecordList contains daily totals, not trips. Keep the fullest duplicate total.
            daily[key] = maxOf(daily[key] ?: 0.0, km)
        }
    }
    return window.map { HomeRideDay(it, daily[it]) }
}

internal data class HomeRideTrend(val weekKm: Double?, val changeKm: Double?, val peakKm: Double?)

internal fun homeRideTrend(days: List<HomeRideDay>, todayKm: Double?): HomeRideTrend {
    val values = days.map { it.mileageKm?.takeIf { km -> km.isFinite() && km >= 0.0 } }
    val reported = values.filterNotNull()
    val today = values.lastOrNull()
    val yesterday = values.getOrNull(values.lastIndex - 1)
    val delta = if (today != null && yesterday != null && todayKm != null &&
        round(today * 10) == round(todayKm * 10)) round((today - yesterday) * 10) / 10 else null
    return HomeRideTrend(reported.takeIf { it.size == 7 }?.sum(), delta, reported.maxOrNull()?.takeIf { it > 0 })
}

fun homeRideRequiredMonths(today: String): List<String> =
    homeRideDays(emptyList(), today).map { it.label.take(7) }.distinct()

/** A response is identified by its requested month, even when another page requests a different one. */
fun homeRideMonthResponseKey(month: String): String {
    val date = requireNotNull(HomeRideDate.parse("${month.replace('.', '-')}-01"))
    return "ride_month:${date.iso.take(7)}"
}

private data class HomeRideDate(val year: Int, val month: Int, val day: Int) {
    val iso: String get() = year.toString().padStart(4, '0') + "-" + month.toString().padStart(2, '0') + "-" + day.toString().padStart(2, '0')

    fun previous(): HomeRideDate? = when {
        day > 1 -> copy(day = day - 1)
        month > 1 -> copy(month = month - 1, day = daysInMonth(year, month - 1))
        year > 1 -> HomeRideDate(year - 1, 12, 31)
        else -> null
    }

    companion object {
        private val pattern = Regex("([0-9]{4})([.-])([0-9]{1,2})\\2([0-9]{1,2})")
        fun parse(raw: String): HomeRideDate? {
            val parts = pattern.matchEntire(raw.trim())?.groupValues ?: return null
            val year = parts[1].toInt()
            val month = parts[3].toInt()
            val day = parts[4].toInt()
            return if (year in 1..9999 && month in 1..12 && day in 1..daysInMonth(year, month)) HomeRideDate(year, month, day) else null
        }
        private fun daysInMonth(year: Int, month: Int): Int = when (month) {
            2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
    }
}

/** Display ride duration as decimal hours, rounded to at most two places without zero padding. */
internal fun homeRideDurationHours(minutes: Double?): String {
    val value = minutes?.takeIf { it.isFinite() && it >= 0.0 } ?: return "—"
    val hundredths = round(value / 60.0 * 100.0)
    if (!hundredths.isFinite() || hundredths >= Long.MAX_VALUE.toDouble()) return "—"
    val total = hundredths.toLong()
    val fraction = (total % 100).toString().padStart(2, '0').trimEnd('0')
    return (total / 100).toString() + if (fraction.isEmpty()) "" else "." + fraction
}

/** Keep zero-mileage days visible as a small baseline bar and scale positive values to the real peak. */
internal fun homeRideBarHeightFraction(mileageKm: Double?, peakKm: Double): Float {
    if (mileageKm == null || !mileageKm.isFinite() || mileageKm < 0.0 || !peakKm.isFinite() || peakKm <= 0.0) return 0.08f
    return (mileageKm / peakKm).toFloat().coerceIn(0.08f, 1f)
}

/** Five ride analysis metrics use two cells above and three below; other counts keep pairs. */
fun <T> homeRideMetricRows(items: List<T>): List<List<T>> =
    if (items.size == 5) listOf(items.take(2), items.drop(2)) else items.chunked(2)

/** Production snapshot; networking, persistence and confirmation tickets remain in the host. */
data class HomePageModel(
    val identity: HomePageIdentity? = null,
    val accountEpoch: Long = 0,
    val vehicleEpoch: Long = 0,
    val active: Boolean = true,
    val busy: Boolean = false,
    val readOnly: Boolean = false,
    val locationVisible: Boolean = false,
    val onlineStatus: String? = null,
    val chargeState: String? = null,
    val headLock: String? = null,
    val seatLock: String? = null,
    val soc: Double? = null,
    val primaryMetricTitle: String = "",
    val primaryMetricValue: String = "—",
    val primaryMetricUnit: String = "",
    val primaryMetricHidden: Boolean = false,
    val primaryMetricKnown: Boolean = false,
    val totalMileage: String = "—",
    val signal: String? = null,
    val syncedAt: String? = null,
    val todayMileageKm: Double? = null,
    val monthMileageKm: Double? = null,
    val monthRideMinutes: Double? = null,
    val averageSpeed: Double? = null,
    val rideDays: List<HomeRideDay> = emptyList(),
) {
    val charging: Boolean get() = chargeState == "1"
    val validSoc: Double? get() = soc?.takeIf { it.isFinite() && it in 0.0..100.0 }
    val canInteract: Boolean get() = active && !busy && !readOnly

    fun matchesCapture(captured: HomePageModel): Boolean =
        identity != null && identity == captured.identity &&
            accountEpoch == captured.accountEpoch && vehicleEpoch == captured.vehicleEpoch
}

/** Reserve title width from the real window/container and the measured top-bar actions. */
internal fun homeVehicleHeaderTitleWidthPx(
    availableWidthPx: Int,
    windowWidthPx: Int,
    actionWidthPx: Int,
    startInsetPx: Int,
    actionGapPx: Int,
): Int {
    val available = availableWidthPx.coerceAtLeast(0)
    val window = windowWidthPx.takeIf { it > 0 } ?: available
    return (minOf(available, window) - actionWidthPx.coerceAtLeast(0) -
        startInsetPx.coerceAtLeast(0) - actionGapPx.coerceAtLeast(0)).coerceAtLeast(0)
}

/** Single taps never navigate; a double tap opens Gauge only while its captured identity is current. */
internal fun <Identity> homeGaugeArtDoubleTapAllowed(
    isDoubleTap: Boolean,
    capturedIdentity: Identity?,
    currentIdentity: Identity?,
    active: Boolean,
    busy: Boolean,
    currentBusy: Boolean,
    demo: Boolean,
    readOnly: Boolean,
): Boolean = isDoubleTap && active && !busy && !currentBusy && !demo && !readOnly &&
    capturedIdentity != null && capturedIdentity == currentIdentity
