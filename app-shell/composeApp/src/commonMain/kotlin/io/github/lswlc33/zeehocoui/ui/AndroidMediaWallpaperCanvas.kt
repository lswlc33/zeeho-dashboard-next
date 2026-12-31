package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text

import kotlin.math.min
import kotlin.math.roundToInt

/** 固定旧版 eb693559 settings-model.js / media.js 的尺寸策略；不凭系列名猜歧义仪表。 */
internal data class AndroidMediaWallpaperCanvas(val width: Int, val height: Int, val model: String = "") {
    val speed: AndroidMediaWallpaperSpeedBox get() {
        val known = width == 1024 && height == 600 || width == 800 && height == 480
        val scale = if (known) width / 1024.0 else min(width / 1024.0, height / 600.0)
        val ae6 = known && (Regex("^AE6(?:(?:20)?26年?款|MY(?:20)?26)?$").matches(model) || model.startsWith("AE3"))
        val ae4Max = known && Regex("^AE4MAX(?:MY(?:20)?[0-9]{2}|(?:20)?[0-9]{2}年?款)?$").matches(model)
        val w = (if (ae6) 354 else 307) * scale
        val h = (if (ae6) 506 else 460) * scale
        val top = if (!known) (height - h) / 2 else (if (ae6) 44 else if (ae4Max) 56 else 60) * scale
        return AndroidMediaWallpaperSpeedBox(w, h, (width - w) / 2, top)
    }
}
internal data class AndroidMediaWallpaperSpeedBox(val width: Double, val height: Double, val left: Double, val top: Double) {
    val pixelWidth: Int get() = width.roundToInt().coerceAtLeast(1)
    val pixelHeight: Int get() = height.roundToInt().coerceAtLeast(1)
}

internal object AndroidMediaWallpaperCanvasPolicy {
    private data class Screen(val models: Set<String>, val width: Int, val height: Int)
    private val screens = listOf(
        Screen(setOf("AE8S+", "AE8S+MY25"), 0, 0),
        Screen(setOf("AE8S+", "AE8S+MY24"), 800, 480),
        Screen(setOf("AE7", "AE7PRO"), 1024, 600),
        Screen(setOf("AE6", "AE6旧款"), 0, 0),
        Screen(setOf("AE6", "AE626款"), 1024, 600),
        Screen(setOf("AE4", "AE4旧款"), 0, 0),
        Screen(setOf("AE4", "AE4MY25"), 0, 0),
        Screen(setOf("AE4PROMY25", "AE4MAXMY25"), 1024, 600),
        Screen(setOf("AE4PRO2"), 800, 480),
        Screen(setOf("AE4PRO2+", "AE4MAX2", "AE4MAX2+"), 1024, 600),
        Screen(setOf("AE4SE+", "AE4SE+旧款"), 0, 0),
        Screen(setOf("AE4SE+", "AE4SE+升级版"), 800, 480),
        Screen(setOf("AE3PRO"), 800, 480),
        Screen(setOf("AE2PRO"), 800, 480),
        Screen(setOf("AE3LR"), 0, 0),
        Screen(setOf("AE3IPRO"), 0, 0),
        Screen(setOf("AE4IPRO+"), 1024, 600),
        Screen(setOf("AE5", "AE5I"), 1024, 600),
        Screen(setOf("AE5IPRO"), 1024, 600),
        Screen(setOf("AEONE"), 800, 480),
        Screen(setOf("EZ3"), 0, 0),
        Screen(setOf("EZ4"), 0, 0),
        Screen(setOf("EZ4PRO", "EZ4MAX", "EZ4MAXLI"), 1024, 600),
        Screen(setOf("EZ1I"), 0, 0),
        Screen(setOf("EZ2I"), 0, 0),
        Screen(setOf("MO1"), 0, 0),
        Screen(setOf("MO1I"), 0, 0),
        Screen(setOf("MO3"), 0, 0),
        Screen(setOf("MO3PRO"), 800, 480),
        Screen(setOf("MO2I"), 0, 0)
    )
    private val year = Regex("(?:MY(?:20)?([0-9]{2})|(?:20)?([0-9]{2})年?款)$")
    private fun family(model: String) = model.replace(year, "")
    private fun yearName(model: String) = year.replace(model) { (it.groupValues[1].ifEmpty { it.groupValues[2] }) + "款" }
    private fun dimension(value: Any?): Int? = value?.toString()?.toDoubleOrNull()?.takeIf {
        it.isFinite() && it >= 1 && it <= 4096 && it % 1 == 0.0
    }?.toInt()
    private fun unspecified(value: Any?) = value == null || value.toString().isEmpty() || value.toString().toDoubleOrNull() == 0.0

    fun resolve(modelValue: String, rawWidth: Any?, rawHeight: Any?, supported: Boolean? = null): AndroidMediaWallpaperCanvas? {
        if (supported == false) return null
        val model = modelValue.uppercase().replace(Regex("""\s+"""), "").replace(Regex("^AE6(?:20)?26$"), "AE626款")
        var w = dimension(rawWidth)
        var h = dimension(rawHeight)
        if (unspecified(rawWidth) && unspecified(rawHeight)) {
            val direct = screens.filter { model in it.models }
            var preset = direct.singleOrNull()
            val presetModel = when (model) {
                "AE5I26" -> "AE5I26款"
                "AE5IPRO26" -> "AE5IPRO26款"
                else -> model
            }
            val family = family(presetModel)
            if (direct.isEmpty() && family == "AE5") preset = screens.first { "AE5I" in it.models }
            else if (direct.isEmpty() && family != model) {
                val sameYear = screens.filter { it.models.any { name -> yearName(name) == yearName(presetModel) } }
                preset = (sameYear.ifEmpty { screens.filter { it.models.any { name -> family(name) == family } } }).singleOrNull()
            }
            w = preset?.width?.takeIf { it > 0 }
            h = preset?.height?.takeIf { it > 0 }
        }
        return if (w != null && h != null) AndroidMediaWallpaperCanvas(w, h, model) else null
    }
}

/** Use the original experimental policy only for the currently selected vehicle's real model. */
internal fun androidMediaExperimentalWallpaperCanvas(state: AppState): AndroidMediaWallpaperCanvas? {
    val vehicle = state.vehicle ?: return null
    if (state.account == null) return null
    val model = androidMediaVehicleHome(state).text("vehicleType").ifBlank { vehicle.raw.text("vehicleType") }
    return AndroidMediaWallpaperCanvasPolicy.resolve(model, null, null)
}
