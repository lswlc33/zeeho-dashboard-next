package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.media_cmc_cast_starting
import io.github.lswlc33.zeehocoui.resources.media_cmc_profile_unavailable
import io.github.lswlc33.zeehocoui.resources.media_cmc_wifi_verified
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_adapting
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_casting
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_failed
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_handshaking
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_provisioning
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_ready
import io.github.lswlc33.zeehocoui.resources.media_cm_phase_stopping
import io.github.lswlc33.zeehocoui.resources.media_meter_wifi_disconnected
import kotlinx.serialization.json.JsonObject

/** Pure compatibility policies shared by protocol tests and the unified projection host. */
internal enum class MediaCastStage(val label: org.jetbrains.compose.resources.StringResource) {
    Unavailable(Res.string.media_cmc_profile_unavailable),
    Disconnected(Res.string.media_meter_wifi_disconnected),
    Connecting(Res.string.media_cm_phase_provisioning),
    WifiReady(Res.string.media_cmc_wifi_verified),
    Starting(Res.string.media_cmc_cast_starting),
    Handshaking(Res.string.media_cm_phase_handshaking),
    Waiting(Res.string.media_cm_phase_ready),
    Casting(Res.string.media_cm_phase_casting),
    Adapting(Res.string.media_cm_phase_adapting),
    Stopping(Res.string.media_cm_phase_stopping),
    Failed(Res.string.media_cm_phase_failed),

    ;
    val canConnect get() = this == Disconnected || this == Failed
    val canStart get() = this == WifiReady
}

internal fun mediaCastStage(status: JsonObject): MediaCastStage {
    val phase = status.text("phase")
    if (status.text("sessionActive") == "true") return when (phase) {
        "handshaking" -> MediaCastStage.Handshaking
        "ready" -> MediaCastStage.Waiting
        "casting", "active" -> MediaCastStage.Casting
        "adapting" -> MediaCastStage.Adapting
        "stopping" -> MediaCastStage.Stopping
        else -> MediaCastStage.Starting
    }
    return when {
        status.text("wifiVerified") == "true" -> MediaCastStage.WifiReady
        status.text("profileAvailable") != "true" -> MediaCastStage.Unavailable
        phase == "connecting" || phase == "provisioning" -> MediaCastStage.Connecting
        phase == "failed" -> MediaCastStage.Failed
        else -> MediaCastStage.Disconnected
    }
}

internal data class MediaCarLifeArea(val left: Int = 0, val right: Int = 0, val top: Int = 0, val bottom: Int = 0) {
    fun validFor(width: Int, height: Int): Boolean = width > 0 && height > 0 &&
        left >= 0 && right >= 0 && top >= 0 && bottom >= 0 &&
        left.toLong() + right <= (width - MIN_SIZE).coerceAtLeast(0) &&
        top.toLong() + bottom <= (height - MIN_SIZE).coerceAtLeast(0)

    fun json(): JsonObject = mediaJson("left" to left, "right" to right, "top" to top, "bottom" to bottom)

    companion object {
        const val MIN_SIZE = 320
        fun from(status: JsonObject) = MediaCarLifeArea(
            status.text("left").toIntOrNull() ?: 0,
            status.text("right").toIntOrNull() ?: 0,
            status.text("top").toIntOrNull() ?: 0,
            status.text("bottom").toIntOrNull() ?: 0,
        )
    }
}

internal data class MediaCarLifeRect(val left: Float, val top: Float, val width: Float, val height: Float)

internal fun mediaCarLifePreviewRect(
    width: Int,
    height: Int,
    sourceWidth: Int,
    sourceHeight: Int,
    area: MediaCarLifeArea,
    rotation: Int = 0,
    scale: String = "FIT",
): MediaCarLifeRect {
    require(area.validFor(width, height) && sourceWidth > 0 && sourceHeight > 0)
    val innerWidth = width - area.left - area.right
    val innerHeight = height - area.top - area.bottom
    if (scale == "STRETCH") return MediaCarLifeRect(area.left.toFloat(), area.top.toFloat(), innerWidth.toFloat(), innerHeight.toFloat())
    val sourceWidthAdjusted = if (rotation % 180 == 0) sourceWidth else sourceHeight
    val sourceHeightAdjusted = if (rotation % 180 == 0) sourceHeight else sourceWidth
    val ratio = if (scale == "CROP") {
        maxOf(innerWidth.toFloat() / sourceWidthAdjusted, innerHeight.toFloat() / sourceHeightAdjusted)
    } else {
        minOf(innerWidth.toFloat() / sourceWidthAdjusted, innerHeight.toFloat() / sourceHeightAdjusted)
    }
    val renderedWidth = sourceWidthAdjusted * ratio
    val renderedHeight = sourceHeightAdjusted * ratio
    return MediaCarLifeRect(
        area.left + (innerWidth - renderedWidth) / 2,
        area.top + (innerHeight - renderedHeight) / 2,
        renderedWidth,
        renderedHeight,
    )
}
