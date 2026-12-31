package io.github.lswlc33.zeehocoui.ui.home

/** UI-only wheel reading. The host retains ownership of telemetry and history. */
data class HomeTireReading(val pressure: Double, val temperature: Double? = null, val warning: Boolean = false)

data class HomeChargingModel(
    val title: String,
    val subtitle: String? = null,
    val powerW: Double? = null,
    val temperatureC: Double? = null,
    val currentA: Double? = null,
)

/** All readings are snapshots; this model never creates an account, vehicle or network operation. */
data class HomeDashboardModel(
    val vehicle: HomePageModel,
    val vehicleName: String = "",
    val previewNotice: String? = null,
    val hideSeatStatus: Boolean = false,
    val hideSeatAction: Boolean = false,
    val anomalyLabel: String? = null,
    val frontTire: HomeTireReading? = null,
    val rearTire: HomeTireReading? = null,
    val charging: HomeChargingModel? = null,
    val locationText: String = "",
    val locationMeta: String? = null,
    val nearbyPresent: Boolean = false,
    val footer: String? = null,
    val locationTitle: String? = null,
    val footerTip: String? = null,
)

/** Optional callbacks keep unavailable entries visible, with the original disabled appearance. */
class HomeDashboardActions(
    val onPrimaryMetric: (() -> Unit)? = null,
    val onBatterySettings: (() -> Unit)? = null,
    val onAnomaly: (() -> Unit)? = null,
    val onHorn: (() -> Unit)? = null,
    val onLoudHorn: (() -> Unit)? = null,
    val onLock: (() -> Unit)? = null,
    val onSeat: (() -> Unit)? = null,
    val onLocation: (() -> Unit)? = null,
    val onParkingDetail: (() -> Unit)? = null,
    val onToggleLocation: (() -> Unit)? = null,
    val onRide: (() -> Unit)? = null,
    val onLatestRide: (() -> Unit)? = null,
    val onCharging: (() -> Unit)? = null,
    val onTire: (() -> Unit)? = null,
    val onFooter: (() -> Unit)? = null,
    val onEditDashboard: (() -> Unit)? = null,
)

/** Exact Geometry Home dimensions from Android CouiHomeLayoutPolicy. */
object HomeDashboardLayout {
    data class Hero(val readoutHeight: Float, val artHeight: Float, val tireReserve: Float) {
        val stageHeight get() = artHeight + tireReserve
        val contentGap get() = 6f
    }
    val locationTextGap = 2f
    private fun scale(value: Float) = value.takeIf { it.isFinite() }?.coerceIn(1f, 2f) ?: 1f
    @Suppress("UNUSED_PARAMETER")
    fun hero(hasTires: Boolean, fontScale: Float): Hero {
        val scale = scale(fontScale)
        // Tire bubbles overlay the fixed artwork stage; telemetry presence never changes card geometry.
        return Hero(108f + (scale - 1f) * 77f, 132f + (scale - 1f) * 90f, tireReserve = 0f)
    }
    fun artWidthFraction(width: Float, fontScale: Float): Float = when {
        width / scale(fontScale) >= 300f -> 0.64f
        width / scale(fontScale) >= 260f -> 0.56f
        else -> 0.46f
    }
    fun duoHeight(cardWidth: Float, fontScale: Float): Float = cardWidth * (1.04f + (scale(fontScale) - 1f) * 0.12f)
}
