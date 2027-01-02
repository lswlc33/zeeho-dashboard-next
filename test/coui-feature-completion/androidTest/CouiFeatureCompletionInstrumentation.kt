package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import org.json.JSONObject

/** 显式启用的隔离包；仅本地合成轨迹/空账号/临时小组件，无正式数据。 */
class CouiFeatureCompletionInstrumentation : Instrumentation() {
    private val report = StringBuilder()
    private var fixesOnly = false
    private var dualOnly = false
    private var refactorOnly = false
    private var rideChartOnly = false
    private var batteryChartOnly = false
    override fun onCreate(arguments: Bundle?) {
        fixesOnly = arguments?.getString("suite") == "fixes"
        dualOnly = arguments?.getString("suite") == "dual"
        refactorOnly = arguments?.getString("suite") == "refactor"
        rideChartOnly = arguments?.getString("suite") == "ride-chart"
        batteryChartOnly = arguments?.getString("suite") == "battery-chart"
        super.onCreate(arguments)
        start()
    }
    override fun onStart() {
        var host: AppWidgetHost? = null
        try {
            check(targetContext.packageName == "io.github.lswlc33.zeehocoui.featureprobe")
            if (rideChartOnly || batteryChartOnly) {
                if (rideChartOnly) runRideChartProbes() else runBatteryChartProbes()
                finish(0, Bundle().apply { putString("stream", report.toString()) })
                return
            }
            if (refactorOnly) {
                runRefactorProbes()
                finish(0, Bundle().apply { putString("stream", report.toString()) })
                return
            }
            if (dualOnly) {
                runDualProbes()
                finish(0, Bundle().apply { putString("stream", report.toString()) })
                return
            }
            if (fixesOnly) {
                runFixProbes()
                finish(0, Bundle().apply { putString("stream", report.toString()) })
                return
            }
            host = AppWidgetHost(targetContext, 20261127)
            val manager = AppWidgetManager.getInstance(targetContext)
            val small = host.allocateAppWidgetId()
            val large = host.allocateAppWidgetId()
            check(manager.bindAppWidgetIdIfAllowed(small, ComponentName(targetContext, requireNotNull(WidgetProviders.classForSize("4x2")))))
            check(manager.bindAppWidgetIdIfAllowed(large, ComponentName(targetContext, requireNotNull(WidgetProviders.classForSize("4x4")))))
            NativeStore.clearWidgetConfig(targetContext, 0)
            screen("gauge", false) { capture("gauge-light"); requireText(s(R.string.cg_unknown)) }
            screen("widgets", false) {
                requireText(s(R.string.cws_preview_sample))
                capture("widgets-light")
                scrollTo(s(R.string.cws_tap))
                click(s(R.string.cws_tap))
                click(s(R.string.cws_tap_refresh))
                eventually { NativeStore.widgetTap(targetContext, 0) == 1 }
                check(NativeStore.widgetTap(targetContext, small) == 1 && NativeStore.widgetTap(targetContext, large) == 1) { "Global defaults did not reach unmodified instances" }
                capture("widget-options")
            }
            screen("widgets", false) {
                click(s(R.string.cws_target))
                click(targetContext.getString(R.string.cws_instance, small, "4×2"))
                scrollTo(s(R.string.cws_tap))
                click(s(R.string.cws_tap))
                click(s(R.string.cws_tap_open))
                eventually { NativeStore.widgetTap(targetContext, small) == 0 }
                check(NativeStore.widgetTap(targetContext, 0) == 1 && NativeStore.widgetTap(targetContext, large) == 1)
                report.append("PASS real widget global/instance write-readback isolation\n")
            }
            screen("widgets", true) { requireText(s(R.string.cws_preview_sample)); capture("widgets-dark") }
            screen("tracks", false) { activity ->
                val play = s(R.string.ctr_play); val pause = s(R.string.ctr_pause)
                requireText(s(R.string.ctr_title)); requireText(s(R.string.coui_back))
                requireText(play)
                click(play); requireText(pause)
                SystemClock.sleep(400)
                val slider = nodes().firstOrNull { it.rangeInfo != null && it.actionList.any { action -> action.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id } }
                    ?: error("No accessible progress slider")
                check(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, Bundle().apply {
                    val range = requireNotNull(slider.rangeInfo)
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, (range.min + range.max) / 2f)
                }))
                requireText(play); requireText("00:30")
                capture("track-preview")
                click(targetContext.getString(R.string.ctr_rate_value, "1"))
                requireText(targetContext.getString(R.string.ctr_rate_value, "1.5"))
                click(s(R.string.ctr_zoom_in)); click(s(R.string.ctr_fit))
                capture("track-rate")
                click(s(R.string.ctr_replay)); requireText(pause)
                runOnMainSync { activity.showTrack = false }
                eventually { allTexts().none { it == play || it == pause } }
                runOnMainSync { activity.showTrack = true }
                requireText(play)
                report.append("PASS playback, seek-pauses, rate, zoom/fit, replay and composition disposal\n")
            }
            screen("tracks", true) { requireText(s(R.string.ctr_title)); requireText(s(R.string.ctr_play)); capture("track-dark") }
            screen("tracks-landscape", false, landscape = true) { activity ->
                requireText(s(R.string.ctr_title))
                listOf(R.string.ctr_zoom_in, R.string.ctr_fit, R.string.ctr_zoom_out, R.string.ctr_play).forEach { id ->
                    requireText(s(id))
                    check(nodes().any { node ->
                        (node.text?.toString() ?: node.contentDescription?.toString()) == s(id) &&
                            node.isVisibleToUser && android.graphics.Rect().also(node::getBoundsInScreen).let { bounds ->
                                !bounds.isEmpty && bounds.top >= 0 && bounds.bottom <= targetContext.resources.displayMetrics.heightPixels
                            }
                    }) { "Landscape control clipped: " + s(id) }
                }
                click(s(R.string.ctr_zoom_out)); click(s(R.string.ctr_fit))
                click(s(R.string.ctr_play)); requireText(s(R.string.ctr_pause))
                capture("track-landscape")
                click(s(R.string.coui_back)); eventually { activity.isFinishing }
                report.append("PASS landscape controls and toolbar back\n")
            }
            finish(0, Bundle().apply { putString("stream", report.toString()) })
        } catch (error: Throwable) {
            report.append("FAIL ").append(error.stackTraceToString()).append('\n')
            finish(1, Bundle().apply { putString("stream", report.toString()) })
        } finally {
            host?.deleteHost()
        }
    }
    private fun runRideChartProbes() {
        val chartTitle = s(R.string.rdv_speed_soc_chart)
        val energy = s(R.string.rd_trip_energy)
        val average = s(R.string.rd_avg_speed)
        val preview = s(R.string.rdv_preview_accessibility)
        val elapsedStart = targetContext.getString(R.string.ctr_elapsed, "0:00:00", "0:01:00")
        fun rate(value: Double) = targetContext.getString(R.string.ctr_rate_value, couiHistoryNumber(value, 1))
        fun chart(count: Int) = targetContext.getString(R.string.ch_chart_accessibility, chartTitle, count)
        for (dark in listOf(false, true)) {
            val mode = if (dark) "dark" else "light"
            for (missing in listOf(false, true)) {
                val variant = if (missing) "missing" else "duplicate"
                screen(if (missing) "ride-soc-missing" else "ride-soc", dark) { activity ->
                    // Six speeds; two SOC edge samples on each side plus five valid in-trip times.
                    val desc = chart(if (missing) 6 else 15)
                    scrollTo(desc)
                    requireText(desc)
                    requireText(s(R.string.rd_soc_chart) + " (" + s(R.string.ch_percent) + ")")
                    capture("ride-chart-" + variant + "-" + mode)
                    scrollTo(energy)
                    val energyBounds = visibleBounds(energy)
                    val averages = nodes().filter { it.isVisibleToUser && it.text?.toString() == average }
                    check(averages.any { node ->
                        val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                        bounds.right < energyBounds.left && kotlin.math.abs(bounds.centerY() - energyBounds.centerY()) < bounds.height()
                    }) { "Expected Average speed beside Trip energy used, under the chart" }
                    val expected = if (missing) s(R.string.ch_no_value) else couiHistoryNumber(4.0, 1)
                    check(nodes().any { node ->
                        val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                        node.isVisibleToUser && node.text?.toString() == expected &&
                            bounds.left == energyBounds.left && bounds.top in energyBounds.bottom..energyBounds.bottom + energyBounds.height() * 2
                    }) { "Wrong trip energy for " + variant + "; visible=" + allTexts().joinToString("; ") }
                    capture("ride-summary-" + variant + "-" + mode)
                    if (!missing) {
                        scrollTo(s(R.string.rdv_expand_track))
                        click(s(R.string.rdv_expand_track))
                        scrollTo(preview)
                        val expectedHeight = (200 * targetContext.resources.displayMetrics.density).toInt()
                        var stableBounds: android.graphics.Rect? = null
                        var stableFrames = 0
                        eventually {
                            val bounds = runCatching { visibleBounds(preview) }.getOrNull()
                                ?.takeIf { it.height() >= expectedHeight - 2 }
                            stableFrames = if (bounds != null && bounds == stableBounds) stableFrames + 1 else 0
                            stableBounds = bounds
                            stableFrames >= 3
                        }
                        val map = checkNotNull(stableBounds)
                        // The lower part may contain the tile retry control; tap the route surface itself.
                        tapAt(map.exactCenterX(), map.top + map.height() * 0.25f)
                        requireText(s(R.string.ctr_title))
                        requireText(elapsedStart)
                        requireText(s(R.string.ctr_play))
                        scrollTo(rate(1.0), inReplayPanel = true)
                        tap(rate(1.0))
                        requireText(rate(1.5))
                        capture("ride-rate-menu-" + mode)
                        tap(rate(1.5))
                        eventually { allTexts().contains(rate(1.5)) && !allTexts().contains(rate(0.5)) }
                        scrollTo(s(R.string.ctr_replay), up = true, inReplayPanel = true)
                        tap(s(R.string.ctr_replay))
                        requireText(s(R.string.ctr_pause))
                        eventually { allTexts().none { it.contains(elapsedStart) } }
                        tap(s(R.string.ctr_pause))
                        requireText(s(R.string.ctr_play))
                        capture("ride-replay-" + mode)
                        check(activity.unexpectedFixtureRequests.isEmpty())
                    }
                }
            }
            report.append("PASS real ride SOC duplicate/missing, inline average/energy, preview tap, rate popup and replay ").append(mode).append('\n')
        }
    }

    private fun runBatteryChartProbes() {
        fun number(value: Double, digits: Int = 1) = couiHistoryNumber(value, digits)
        fun fitted(soc: Int, voltage: Double) = targetContext.getString(R.string.cb_ocv_probe, soc.toString(), number(voltage))
        val idle = s(R.string.cb_ocv_soc_axis)
        val cell = targetContext.getString(R.string.cb_ocv_cell, number(3.75, 3))
        screen("battery-ocv", false) { activity ->
            scrollTo(idle)
            requireText(fitted(20, 64.0))
            requireText(fitted(50, 75.0))
            requireText(fitted(70, 75.0))
            requireText(fitted(90, 84.0))
            capture("battery-ocv-fit")
            val lo = visibleBounds(number(64.0) + " V")
            // Axis labels occupy a row below the plot. The two fitted points share one X coordinate.
            val axis = nodes().filter { it.isVisibleToUser && it.text?.toString() == number(84.0) + " V" }
                .map { android.graphics.Rect().also(it::getBoundsInScreen) }
                .first { it.top == lo.top }
            val density = targetContext.resources.displayMetrics.density
            val inset = 6f * density
            val x = lo.left + inset + 0.55f * (axis.right - lo.left - 2 * inset)
            val bottom = lo.top - inset
            val height = 180f * density - 2 * inset
            val from = bottom - height * 0.50f
            val to = bottom - height * 0.70f
            val down = SystemClock.uptimeMillis()
            fun pointer(action: Int, y: Float) {
                val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { sendPointerSync(event) } finally { event.recycle() }
            }
            pointer(android.view.MotionEvent.ACTION_DOWN, from)
            try {
                requireText(fitted(50, 75.0) + cell)
                capture("battery-ocv-long-press")
                repeat(10) {
                    SystemClock.sleep(25)
                    pointer(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * (it + 1) / 10f)
                }
                requireText(fitted(70, 75.0) + cell)
                capture("battery-ocv-drag")
            } finally { pointer(android.view.MotionEvent.ACTION_UP, to) }
            requireText(idle)
            check(activity.unexpectedFixtureRequests.isEmpty())
        }
        screen("charge-chart", false) {
            requireText(targetContext.getString(R.string.ch_chart_accessibility, "SOC", 7))
            capture("charge-chart-narrow-portrait")
        }
    }

    private fun runRefactorProbes() {
        val messagePrefs = targetContext.getSharedPreferences("coui_message_reads", 0)
        val user = CouiFeatureCompletionActivity.SYNTHETIC_MESSAGE_USER
        val previous = messagePrefs.getStringSet(user, null)?.toSet()
        val visibilityKey = "zeeho.map-visibility.v1"
        val visibilityBefore = PanelStore.get(targetContext, visibilityKey)
        val realIds = setOf(CouiFeatureCompletionActivity.SYNTHETIC_MESSAGE_A, CouiFeatureCompletionActivity.SYNTHETIC_MESSAGE_B)
        fun reads() = messagePrefs.getStringSet(user, emptySet())?.toSet().orEmpty()
        fun clearReads() { check(messagePrefs.edit().remove(user).commit()) }
        fun noEyes() {
            check(allTexts().none { it == s(R.string.cp_show_track) || it == s(R.string.cp_hide_track) }) { "Ride retained an eye privacy control" }
        }
        try {
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                // Separate launches distinguish explicit mark-all from automatic close; neither can mask the other.
                for (close in listOf("mark-all", "back", "unmount")) {
                    clearReads()
                    screen("refactor-messages", dark) { activity ->
                        eventually { activity.actualDark == dark && activity.messageProbeRepository != null }
                        waitForIdleSync()
                        check(!activity.showMessages && activity.syntheticMessageLoads == 0) { "Message fixture opened before the explicit test action" }
                        runOnMainSync { activity.showMessages = true }
                        eventually { activity.syntheticMessageLoads > 0 &&
                            activity.messageProbeRepository?.state?.value?.obj("msg_list")?.optJSONArray("list")?.length() == 3 }
                        eventually(attempts = 100) {
                            val visible = allTexts()
                            listOf("SYNTHETIC MESSAGE A", "SYNTHETIC MESSAGE B").all { title ->
                                visible.any { it.contains(title) }
                            }
                        }
                        requireText(s(R.string.cms_read_all)); requireText(s(R.string.cms_refresh))
                        val labels = listOf(s(R.string.cms_read_all), s(R.string.cms_title), s(R.string.cms_refresh))
                        eventually {
                            val snapshot = nodes()
                            val bounds = labels.map { label -> snapshot.firstOrNull {
                                it.isVisibleToUser && (it.text?.toString() ?: it.contentDescription?.toString()) == label
                            }?.let { android.graphics.Rect().also(it::getBoundsInScreen) } }
                            val (mark, title, refresh) = bounds
                            mark != null && title != null && refresh != null &&
                                mark.centerX() < title.centerX() && title.centerX() < refresh.centerX() &&
                                kotlin.math.abs(mark.centerY() - refresh.centerY()) <= maxOf(mark.height(), refresh.height())
                        }
                        check(reads().isEmpty()) { "Messages became read before user interaction or closing" }
                        capture("refactor-messages-header-" + close + "-" + mode)
                        when (close) {
                            "mark-all" -> click(s(R.string.cms_read_all))
                            "back" -> sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                            else -> runOnMainSync { activity.mountMessages = false }
                        }
                        eventually { reads() == realIds }
                        if (close == "back") eventually { !activity.showMessages }
                        if (close == "mark-all") {
                            check(activity.showMessages) { "Read-all unexpectedly dismissed message panel" }
                            capture("refactor-messages-read-" + mode)
                        }
                        check(activity.unexpectedFixtureRequests.isEmpty()) { "Fixture attempted a non-read API: " + activity.unexpectedFixtureRequests }
                    }
                    check(reads() == realIds) { "Loaded real IDs were not durable after Activity exit; idless row must not create a fallback key" }
                    report.append("PASS production message header left read-all, exact id/messageId durable after ").append(close).append("; no server mark-all\n")
                }
                screen("ride-chart", dark) { activity ->
                    eventually { activity.actualDark == dark }
                    val title = s(R.string.rdv_speed_soc_chart)
                    val chart = targetContext.getString(R.string.ch_chart_accessibility, title, 6)
                    requireText(chart)
                    requireText(s(R.string.rd_speed_chart) + " (" + s(R.string.ch_kmh) + ")")
                    requireText(s(R.string.rd_soc_chart) + " (" + s(R.string.ch_percent) + ")")
                    check(nodes().count { it.contentDescription?.toString() == chart } == 1) { "Expected one combined speed/SOC canvas" }
                    noEyes(); capture("refactor-ride-dual-axis-" + mode)
                }
                val visibility = "{\"home\":false,\"ride\":true}"
                check(PanelStore.put(targetContext, visibilityKey, visibility))
                screen("ride", dark) { activity ->
                    eventually { activity.actualDark == dark }
                    requireText(s(R.string.rd_mileage)); noEyes()
                    capture("refactor-ride-initial-" + mode)
                    scrollTo(s(R.string.rdv_expand_track))
                    check(allTexts().none { it.contains("SYNTHETIC START") || it.contains("SYNTHETIC END") })
                    noEyes(); capture("refactor-ride-collapsed-" + mode)
                    click(s(R.string.rd_track))
                    scrollTo(s(R.string.rdv_preview_accessibility))
                    requireText(s(R.string.rdv_preview_accessibility)); noEyes()
                    capture("refactor-ride-expanded-" + mode)
                    scrollTo("SYNTHETIC END"); requireText("SYNTHETIC START")
                    scrollTo(s(R.string.rdv_collapse_track), up = true)
                    click(s(R.string.rd_track)); requireText(s(R.string.rdv_expand_track))
                    eventually { allTexts().none { it == s(R.string.rdv_preview_accessibility) || it.contains("SYNTHETIC START") || it.contains("SYNTHETIC END") } }
                    noEyes()
                    check(PanelStore.get(targetContext, visibilityKey) == visibility) { "Ride expansion changed Home/global visibility" }
                    report.append("PASS production ride combined chart, collapse/expand removes position subtree, no eyes; Home visibility untouched\n")
                }
                screen("migration", dark) { activity ->
                    eventually { activity.actualDark == dark }
                    requireText(s(R.string.cm_title)); scrollTo(s(R.string.cm_backup_pick))
                    requireText(s(R.string.cm_backup_scope))
                    check(allTexts().none { it.contains("root", ignoreCase = true) || it.contains("一键迁移") }) { "Migration still exposes Root migration" }
                    capture("refactor-migration-saf-only-" + mode)
                    // Intercept the actual platform SAF launch, cancel before any URI is supplied.
                    val filter = android.content.IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*") }
                    val monitor = addMonitor(filter, Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null), true)
                    try {
                        click(s(R.string.cm_backup_pick))
                        eventually { monitor.hits == 1 }
                    } finally { removeMonitor(monitor) }
                    requireText(s(R.string.cm_backup_pick))
                    check(activity.unexpectedFixtureRequests.isEmpty())
                    report.append("PASS production migration ACTION_OPEN_DOCUMENT launch/cancel; no Root button, no import performed\n")
                }
                screen("external", dark) { activity ->
                    eventually { activity.actualDark == dark && activity.externalProbe != null }
                    requireText(s(R.string.cext_title)); requireText(s(R.string.cext_vehicle_required))
                    val external = requireNotNull(activity.externalProbe).state.value
                    check(!external.vehicleAvailable && !external.scanning && external.remembered == null && external.activeDevice == null)
                    check(external.connection != ExternalConnectionState.CONNECTED && external.devices.isEmpty()) { "No-VIN fixture invented a device/connection" }
                    check(allTexts().none { it == s(R.string.cext_connected) })
                    capture("refactor-bluetooth-current-vin-empty-" + mode)
                    report.append("PASS production Bluetooth no-VIN empty state; no scan, remembered device, or fabricated connection\n")
                }
            }
        } finally {
            val editor = messagePrefs.edit()
            if (previous == null) editor.remove(user) else editor.putStringSet(user, previous)
            check(editor.commit())
            check(if (visibilityBefore == null) PanelStore.remove(targetContext, visibilityKey) else PanelStore.put(targetContext, visibilityKey, visibilityBefore))
        }
    }
    private fun runDualProbes() {
        val key = "zeeho.cap.v1.dual"
        val a = CouiFeatureCompletionActivity.SYNTHETIC_DUAL_A
        val b = CouiFeatureCompletionActivity.SYNTHETIC_DUAL_B
        val previous = PanelStore.get(targetContext, key)
        fun put(aValue: Any, bValue: Any = false) {
            val raw = JSONObject().put(a, aValue).put(b, bValue).toString()
            // This is the production durable write, not a fake listener or remembered scale.
            check(PanelStore.put(targetContext, key, raw)) { "Canonical dual preference did not persist" }
            check(PanelStore.get(targetContext, key) == raw) { "Canonical dual readback mismatch" }
        }
        try {
            verifyChargeCurveProjection()
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                put(false)
                screen("dual", dark) { activity ->
                    eventually { activity.actualDark == dark && activity.dualMount != null }
                    val mount = requireNotNull(activity.dualMount)
                    fun verify(vin: String, scale: Int, evidence: String) {
                        eventually {
                            val texts = allTexts().toSet()
                            val expected = listOf("vin=" + vin, "scale=" + scale,
                                "a=" + scale, "w=" + scale, "ah=" + scale, "kwh=" + scale,
                                "soc=50", "v=72", "temp=25", "cycles=7",
                                "unknown-a=—", "unknown-w=—", "unknown-ah=—", "unknown-kwh=—")
                            expected.all { it in texts }
                        }
                        check(!activity.isFinishing && activity.dualMount === mount) { "Dual page remounted during preference/VIN change" }
                        // Reject stale projected values coexisting in the accessibility tree.
                        val stale = if (scale == 2) 1 else 2
                        check(allTexts().none { it in listOf("scale=" + stale, "a=" + stale, "w=" + stale,
                            "ah=" + stale, "kwh=" + stale) }) { "Stale battery projection retained" }
                        capture("dual-" + evidence + "-" + mode)
                    }
                    verify(a, 1, "initial-off")
                    put(true)
                    verify(a, 2, "on")
                    put(false)
                    verify(a, 1, "off")
                    report.append("PASS mounted production Compose canonical PanelStore.put 1 -> 2 -> 1; unknown remains dash ").append(mode).append('\n')
                    put(true)
                    verify(a, 2, "a-on")
                    runOnMainSync { activity.dualVin = b }
                    verify(b, 1, "b-isolated")
                    // A's setting stays true while B is explicitly toggled on then off.
                    put(true, true)
                    verify(b, 2, "b-on")
                    put(true, false)
                    verify(b, 1, "b-off")
                    runOnMainSync { activity.dualVin = a }
                    verify(a, 2, "a-restored")
                    put("true")
                    verify(a, 1, "string-true-rejected")
                    put(true)
                    verify(a, 2, "boolean-true-restored")
                    put(false)
                    verify(a, 1, "final-off")
                    report.append("PASS exact VIN A/B isolation, same composition, string true rejected, boolean true accepted ").append(mode).append('\n')
                }
            }
        } finally {
            check(if (previous == null) PanelStore.remove(targetContext, key) else PanelStore.put(targetContext, key, previous)) {
                "Could not restore isolated dual preference"
            }
        }
    }
    private fun verifyChargeCurveProjection() {
        val points = listOf(
            JSONObject().put("t", 1000L).put("w", 12.0).put("a", 2.0).put("v", 8.0).put("soc", 20),
            JSONObject().put("t", 2000L).put("a", 5.0).put("v", 8.0).put("soc", 50),
            JSONObject().put("t", 3000L).put("w", JSONObject.NULL).put("a", JSONObject.NULL)
                .put("v", JSONObject.NULL).put("soc", JSONObject.NULL),
            JSONObject().put("t", 4000L).put("w", 0.0).put("a", 0.0).put("v", 8.0).put("soc", 100),
        )
        val before = points.map { it.toString() }
        for (scale in listOf(1, 2, 1)) {
            val expected = mapOf(
                "w" to listOf(12.0 * scale, 40.0 * scale, null, 0.0),
                "a" to listOf(2.0 * scale, 5.0 * scale, null, 0.0),
                "soc" to listOf(20.0, 50.0, null, 100.0),
                "v" to listOf(8.0, 8.0, null, 8.0),
            )
            for ((field, values) in expected) {
                val result = chargeCurvePoints(points, field, scale)
                check(result.map { it.timeMs } == listOf(1000L, 2000L, 3000L, 4000L)) { "Curve time changed: " + field }
                check(result.map { it.value } == values) { "Production curve projection mismatch: " + field + " scale=" + scale }
                check(result[2].value == null && result[2].gapBefore && result[3].gapBefore) { "Unknown curve gap lost: " + field }
                check(points.map { it.toString() } == before) { "Production curve mutated raw JSON: " + field }
            }
        }
        report.append("PASS production chargeCurvePoints explicit w, v*a fallback, a scaling, unchanged soc/v, null gap, zero and immutable raw JSON; scales 1/2/1\n")
    }
    private fun runFixProbes() {
        val preferences = targetContext.getSharedPreferences("coui_ui", 0)
        val previousProvider = preferences.getString("map_provider", null)
        try {
            for (dark in listOf(false, true)) {
                val mode = if (dark) "dark" else "light"
                screen("signin", dark) { activity ->
                    eventually { activity.actualDark == dark }
                    listOf(R.string.cp_legend_signed, R.string.cp_legend_gift, R.string.cp_legend_supplement,
                        R.string.cp_legend_missed, R.string.cp_legend_unknown).forEach { requireText(s(it)) }
                    capture("fix-signin-five-states-" + mode)
                    report.append("PASS production theme controller isDark=").append(dark).append('\n')
                }
                screen("messages", dark) {
                    requireText(s(R.string.cms_title)); requireText(s(R.string.cms_refresh))
                    val title = visibleBounds(s(R.string.cms_title))
                    val refresh = visibleBounds(s(R.string.cms_refresh))
                    check(refresh.centerY() in title.top - title.height()..title.bottom + title.height()) {
                        "Message refresh did not stay beside header"
                    }
                    click(s(R.string.cms_refresh)); requireText(s(R.string.home_msg_empty))
                    capture("fix-message-header-" + mode)
                }
                screen("updates", dark) { activity ->
                    runOnMainSync { activity.openSyntheticUpdate() }
                    requireText("SYNTHETIC NOTES END")
                    capture("fix-update-notes-" + mode)
                    click(s(R.string.update_action_download))
                    requireText(s(R.string.update_copy_link_pick))
                    requireText(s(R.string.update_action_copy)); requireText(s(R.string.update_action_download))
                    var choosing = false
                    runOnMainSync { choosing = activity.updateDialogs.notes == null && activity.updateDialogs.choice != null && activity.updateDialogs.selectedSourceId == null }
                    check(choosing) { "Notes confirmation did not transfer to an unselected source choice" }
                    capture("fix-update-singlechoice-" + mode)
                    // Choosing a line only updates local selection. Neither action button is activated here.
                    val sources = JSONObject(UpdateChecker.sourcesJson(targetContext)).getJSONArray("sources")
                    check(sources.length() > 0) { "Source picker has no configured choices" }
                    val source = sources.getJSONObject(0)
                    click(source.getString("name"))
                    eventually { activity.updateDialogs.selectedSourceId == source.getString("id") }
                    runOnMainSync { choosing = activity.updateDialogs.notes == null && activity.updateDialogs.choice != null && activity.updateDialogs.progress < -1f }
                    check(choosing && !UpdateChecker.downloadInProgress()) { "Selecting a source started or dismissed the download flow" }
                    capture("fix-update-selected-" + mode)
                    sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                    eventually { activity.updateDialogs.choice == null && activity.updateDialogs.notes == null && activity.updateDialogs.selectedSourceId == null }
                    runOnMainSync { activity.openSyntheticUpdate() }
                    requireText("SYNTHETIC NOTES END")
                    click(s(android.R.string.cancel))
                    report.append("PASS production notes -> explicit source selection, Back cancellation and reopen; no copy/download action\n")
                }
                screen("ride", dark) {
                    // First viewport must contain primary metrics, before scrolling to the chart.
                    requireText(s(R.string.rd_mileage)); visibleBounds(s(R.string.rd_mileage))
                    capture("fix-ride-initial-top-" + mode)
                    scrollTo(s(R.string.rd_speed_chart))
                    requireText(targetContext.getString(R.string.ch_chart_accessibility, s(R.string.rd_speed_chart), 6))
                    capture("fix-ride-speed-independent-" + mode)
                    scrollTo(s(R.string.rdv_expand_track)); requireText(s(R.string.rdv_expand_track))
                    check(allTexts().none { it.contains("SYNTHETIC START") || it.contains("SYNTHETIC END") })
                    capture("fix-ride-default-collapsed-" + mode)
                    // Exercise production privacy toggle; fixture has only synthetic coordinates.
                    if (allTexts().any { it == s(R.string.cp_show_track) }) click(s(R.string.cp_show_track))
                    requireText(s(R.string.cp_hide_track))
                    click(s(R.string.rd_track)); scrollTo("SYNTHETIC START")
                    requireText("SYNTHETIC END"); capture("fix-ride-expanded-" + mode)
                    scrollTo(s(R.string.rdv_collapse_track), up = true); click(s(R.string.rd_track))
                    requireText(s(R.string.rdv_expand_track))
                    report.append("PASS synthetic ride metrics initially visible, independent speed chart, collapsed/expanded track\n")
                }
                screen("map", dark) {
                    requireText(s(R.string.map_mode_car))
                    for (source in listOf("amap", "amap2")) {
                        // Same mounted production map observes source changes; no Activity recreation.
                        runOnMainSync { check(preferences.edit().putString("map_provider", source).commit()) }
                        SystemClock.sleep(2200)
                        capture("fix-map-" + source + "-before-" + mode)
                        dragMap("fix-map-" + source + "-held-" + mode)
                        check(preferences.getString("map_provider", null) == source) { "Drag switched map provider" }
                        capture("fix-map-" + source + "-released-" + mode)
                        report.append("PASS ").append(source).append(" drag kept source; visual style/inertia requires screenshot review\n")
                    }
                }
            }
        } finally {
            runOnMainSync {
                val edit = preferences.edit()
                if (previousProvider == null) edit.remove("map_provider") else edit.putString("map_provider", previousProvider)
                edit.commit()
            }
        }
    }
    private fun visibleBounds(text: String): android.graphics.Rect {
        val node = nodes().firstOrNull { it.isVisibleToUser &&
            (it.text?.toString() ?: it.contentDescription?.toString()).orEmpty().contains(text) }
            ?: error("Missing visible control: " + text)
        return android.graphics.Rect().also(node::getBoundsInScreen).also { bounds ->
            check(!bounds.isEmpty && bounds.top >= 0 && bounds.bottom <= targetContext.resources.displayMetrics.heightPixels) {
                "Control clipped: " + text
            }
        }
    }
    private fun dragMap(heldScreenshot: String) {
        val metrics = targetContext.resources.displayMetrics
        val fromX = metrics.widthPixels * 0.3f
        val toX = metrics.widthPixels * 0.65f
        val y = metrics.heightPixels * 0.38f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, x: Float) {
            val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { sendPointerSync(event) } finally { event.recycle() }
        }
        send(android.view.MotionEvent.ACTION_DOWN, fromX)
        try {
            repeat(14) { step ->
                SystemClock.sleep(20)
                send(android.view.MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * (step + 1) / 14f)
            }
            SystemClock.sleep(150)
            capture(heldScreenshot)
        } finally { send(android.view.MotionEvent.ACTION_UP, toX) }
        SystemClock.sleep(1000)
    }
    private fun s(id: Int) = targetContext.getString(id)
    private fun screen(page: String, dark: Boolean, landscape: Boolean = false, body: (CouiFeatureCompletionActivity) -> Unit) {
        val activity = startActivitySync(Intent().setClassName(targetContext.packageName, CouiFeatureCompletionActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", page).putExtra("dark", dark).putExtra("landscape", landscape)) as CouiFeatureCompletionActivity
        try { SystemClock.sleep(1600); body(activity); report.append("PASS ").append(page).append(if (dark) " dark" else " light").append('\n') }
        catch (error: Throwable) {
            if (page == "refactor-messages") {
                val state = activity.messageProbeRepository?.state?.value
                val reply = state?.responses?.get("msg_list")
                report.append("MESSAGE DIAGNOSTIC loads=").append(activity.syntheticMessageLoads)
                    .append(" cacheOk=").append(reply?.ok).append(" cacheCode=").append(reply?.code)
                    .append(" rows=").append(reply?.obj()?.optJSONArray("list")?.length())
                    .append(" shown=").append(activity.showMessages).append(" mounted=").append(activity.mountMessages)
                    .append(" unexpected=").append(activity.unexpectedFixtureRequests).append('\n')
            }
            capture(page + "-failure"); report.append("VISIBLE ").append(allTexts().joinToString("; ")).append('\n'); throw error
        }
        finally {
            runOnMainSync { activity.finish() }
            if (refactorOnly) {
                // An old panel disposal must complete before the next case clears its synthetic local reads.
                waitForIdleSync()
                eventually { activity.isDestroyed }
                waitForIdleSync()
            } else SystemClock.sleep(200)
        }
    }
    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = uiAutomation.rootInActiveWindow ?: return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) { result += node; repeat(node.childCount) { node.getChild(it)?.let(::visit) } }
        visit(root); return result
    }
    private fun allTexts() = nodes().mapNotNull { it.text?.toString() ?: it.contentDescription?.toString() }
    private fun eventually(attempts: Int = 30, condition: () -> Boolean) {
        repeat(attempts) { if (condition()) return; SystemClock.sleep(100) }
        check(condition()) { "Timed out waiting for local state" }
    }
    private fun requireText(text: String) {
        repeat(30) {
            if (allTexts().any { it.contains(text) }) return
            SystemClock.sleep(100)
        }
        check(allTexts().any { it.contains(text) }) { "Expected text: " + text }
    }
    private fun scrollTo(text: String, up: Boolean = false, inReplayPanel: Boolean = false) {
        repeat(12) {
            if (nodes().any { (it.text?.toString() ?: it.contentDescription?.toString()).orEmpty().contains(text) && android.graphics.Rect().also(it::getBoundsInScreen).let { bounds -> !bounds.isEmpty && bounds.centerY() in 100..(targetContext.resources.displayMetrics.heightPixels - 150) } }) return
            run {
                val metrics = targetContext.resources.displayMetrics
                // Ride charts own in-card gestures; scroll through the outer list gutter.
                val x = if (inReplayPanel) metrics.widthPixels * 0.50f else if (fixesOnly || refactorOnly || rideChartOnly || batteryChartOnly) metrics.widthPixels * 0.025f else metrics.widthPixels / 2f
                val top = if (inReplayPanel) 0.60f else 0.28f
                val bottom = if (inReplayPanel) 0.88f else 0.78f
                val from = metrics.heightPixels * if (up) top else bottom
                val to = metrics.heightPixels * if (up) bottom else top
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, y: Float) {
                    val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    try { sendPointerSync(event) } finally { event.recycle() }
                }
                send(android.view.MotionEvent.ACTION_DOWN, from)
                repeat(12) { step -> SystemClock.sleep(20); send(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * (step + 1) / 12f) }
                send(android.view.MotionEvent.ACTION_UP, to)
            }
            SystemClock.sleep(250)
        }
        capture("widgets-scroll-failure"); error("Could not scroll to " + text + "; visible=" + allTexts().joinToString("; "))
    }
    private fun click(text: String) {
        val action = nodes().asSequence().filter { (it.text?.toString() ?: it.contentDescription?.toString()) == text }
            .mapNotNull { node -> generateSequence(node) { it.parent }.firstOrNull { it.isClickable } }.firstOrNull()
            ?: error("Missing clickable control: " + text + "; visible=" + allTexts().joinToString("; "))
        if (!action.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val node = nodes().firstOrNull { it.isVisibleToUser && (it.text?.toString() ?: it.contentDescription?.toString()) == text } ?: error("Control is not visible: " + text)
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            val down = SystemClock.uptimeMillis()
            for (type in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), type, bounds.exactCenterX(), bounds.exactCenterY(), 0)
                try { sendPointerSync(event) } finally { event.recycle() }; SystemClock.sleep(50)
            }
        }
        SystemClock.sleep(400)
    }
    private fun tap(text: String) {
        val bounds = visibleBounds(text)
        tapAt(bounds.exactCenterX(), bounds.exactCenterY())
    }
    private fun tapAt(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                x, y, 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { sendPointerSync(event) } finally { event.recycle() }
            SystemClock.sleep(50)
        }
        SystemClock.sleep(350)
    }
    private fun capture(name: String) {
        val target = File(targetContext.getExternalFilesDir(null), "feature-completion/" + name + ".png")
        target.parentFile?.mkdirs()
        val bitmap = uiAutomation.takeScreenshot() ?: error("Screenshot unavailable")
        target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        try {
            if (name == "track-dark") {
                // 手势画布会遮挡下层文字的辅助语义，直接检查其屏幕边界内的底部提示区域。
                val mapLabel = targetContext.getString(R.string.ctr_map_accessibility, 6)
                val mapNode = nodes().firstOrNull { it.contentDescription?.toString() == mapLabel }
                    ?: error("Missing accessible synthetic map")
                val bounds = android.graphics.Rect().also(mapNode::getBoundsInScreen)
                check(!bounds.isEmpty && bounds.left >= 0 && bounds.top >= 0 && bounds.right <= bitmap.width && bounds.bottom <= bitmap.height)
                val inset = bounds.width() / 10
                bounds.left += inset; bounds.right -= inset
                bounds.top = bounds.bottom - (bounds.height() / 20).coerceAtLeast(1)
                var bright = 0; var total = 0
                for (y in bounds.top until bounds.bottom step (bounds.height() / 12).coerceAtLeast(1)) {
                    for (x in bounds.left until bounds.right step (bounds.width() / 60).coerceAtLeast(1)) {
                        if (android.graphics.Color.luminance(bitmap.getPixel(x, y)) > 0.6f) bright++
                        total++
                    }
                }
                check(bright < total / 2) { "Dark basemap notice rendered with a light background" }
                report.append("PASS rendered dark basemap notice background\n")
            }
        } finally { bitmap.recycle() }
        if (refactorOnly || rideChartOnly || batteryChartOnly) {
            val tree = org.json.JSONArray()
            nodes().forEach { node ->
                val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
                tree.put(JSONObject().put("text", node.text?.toString().orEmpty())
                    .put("description", node.contentDescription?.toString().orEmpty())
                    .put("visible", node.isVisibleToUser).put("clickable", node.isClickable)
                    .put("enabled", node.isEnabled).put("bounds", bounds.flattenToString()))
            }
            File(target.parentFile, name + ".accessibility.json").writeText(tree.toString(2))
        }
        report.append("SCREENSHOT ").append(target.name).append('\n')
    }
}
