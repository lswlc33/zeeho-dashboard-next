package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Emulator-only, opt-in source set. Captures real production pages with synthetic private data. */
class CouiUiAcceptanceInstrumentation : Instrumentation() {
    private val report = StringBuilder("ISOLATED SYNTHETIC UI ACCEPTANCE — NOT REAL ACCOUNT/VEHICLE/VENDOR VALIDATION\n")
    private val failures = mutableListOf<String>()
    private val strings: Context by lazy {
        val configuration = android.content.res.Configuration(targetContext.resources.configuration)
        configuration.setLocale(java.util.Locale.SIMPLIFIED_CHINESE)
        targetContext.createConfigurationContext(configuration)
    }
    private var mockInstalled = false
    private var selectedScenes: Set<String>? = null
    private val startedScenes = mutableSetOf<String>()
    private val output: File get() = File(targetContext.filesDir, "ui-acceptance-20261128")
    private val location: LocationManager get() = targetContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        selectedScenes = arguments?.getString("scenes")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.toSet()
        start()
    }

    override fun onStart() {
        var successful = false
        try {
            check(targetContext.packageName == ACCEPTANCE_PACKAGE) { "Refusing a non-isolated application" }
            check(targetContext.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED)
            check(Build.FINGERPRINT.contains("generic") || Build.FINGERPRINT.contains("emulator") ||
                Build.MODEL.contains("sdk") || Build.PRODUCT.contains("sdk")) { "Use the dedicated zeeho_probe emulator only" }
            check(output.isDirectory || output.mkdirs())
            check(selectedScenes?.isNotEmpty() != false) { "The scenes filter must not be empty" }
            val accessibility = uiAutomation.serviceInfo
            accessibility.flags = accessibility.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            uiAutomation.serviceInfo = accessibility
            check(firmwareCheckStatus(true) == FirmwareCheckStatus.Available)
            check(firmwareCheckStatus(false) == FirmwareCheckStatus.Current)
            check(firmwareCheckStatus(null) == FirmwareCheckStatus.Unknown)
            check(firmwareCheckStatus("false") == FirmwareCheckStatus.Unknown)
            report.append("PASS strict boolean firmware mapping\n")
            if (selectedScenes?.any { it == "map-light" || it == "map-dark" } != false) installSyntheticLocation()
            for (dark in listOf(false, true)) runTheme(dark)
            screen("firmware-current", false) { a -> checkFirmware(a, R.string.fwc_current, "firmware-current") }
            screen("firmware-unknown", false) { a -> checkFirmware(a, R.string.fwc_unknown, "firmware-unknown") }
            screen("wallpaper", false, landscape = true) { checkWallpaper("wallpaper-landscape") }
            screen("replay", true, landscape = true) { checkReplay("replay-dark-landscape") }
            check(startedScenes.isNotEmpty() && selectedScenes?.let { it == startedScenes } != false) {
                "Unknown or unstarted scenes: ${selectedScenes.orEmpty() - startedScenes}"
            }
            successful = failures.isEmpty()
        } catch (error: Throwable) {
            failures += error.stackTraceToString()
        } finally {
            if (mockInstalled) runCatching { location.removeTestProvider(LocationManager.GPS_PROVIDER) }
            report.append(if (successful) "PASS ALL AUTOMATED CHECKS\n" else "FAILED AUTOMATED CHECKS\n")
            failures.forEach { report.append(it).append('\n') }
            report.append("MANUAL REVIEW REQUIRED: visual geometry, chart interpolation/raw probe, replay center/zoom continuity, IME and clipping.\n")
            report.append("Network tiles/reverse-geocoding, external navigation, account, vehicle and firmware push remain UNVERIFIED.\n")
            runCatching { output.mkdirs(); File(output, "report.txt").writeText(report.toString()) }
            finish(if (successful) 0 else 1, Bundle().apply { putString("stream", report.toString()) })
        }
    }

    private fun runTheme(dark: Boolean) {
        val theme = if (dark) "dark" else "light"
        screen("map-hidden", dark) {
            check(allTexts().none { it.contains("SYNTHETIC VEHICLE LOCATION") })
            check(allTexts().none { it == s(R.string.map_nav_title) }) { "Navigation must not render while private" }
            capture("map-hidden-" + theme)
        }
        screen("map", dark) {
            requireText(s(R.string.map_nav_title))
            capture("map-car-" + theme)
            requireText(s(R.string.map_recenter_vehicle))
            click(s(R.string.map_recenter_vehicle))
            capture("map-car-recenter-" + theme)
            click(s(R.string.map_nav_title))
            requireText(s(R.string.map_nav_amap)); requireText(s(R.string.map_nav_baidu))
            requireText(s(R.string.map_nav_tencent)); requireText(s(R.string.map_nav_google))
            capture("map-navigation-" + theme)
            back(); waitForPopupDismissed(s(R.string.map_nav_amap), s(R.string.map_mode_both))
            refreshSyntheticLocation()
            click(s(R.string.map_mode_both))
            requireVehicleDistance()
            capture("map-both-" + theme)
            click(s(R.string.map_mode_me)); requireVehicleDistance()
            requireText(s(R.string.map_recenter_me))
            click(s(R.string.map_recenter_me))
            requireVehicleDistance()
            capture("map-me-" + theme)
            click(s(R.string.map_nav_title))
            requireText(s(R.string.map_nav_amap)); requireText(s(R.string.map_nav_baidu))
            requireText(s(R.string.map_nav_tencent)); requireText(s(R.string.map_nav_google))
            capture("map-me-navigation-" + theme)
            back(); waitForPopupDismissed(s(R.string.map_nav_amap), s(R.string.map_recenter_me))
            requireText(s(R.string.map_recenter_me))
        }
        screen("ride-month", dark) { a ->
            eventually { "ride_month" in a.fixtureRequests && "analyse" in a.fixtureRequests }
            requireText(s(R.string.ch_ride_tab_year))
            capture("ride-month-" + theme)
            click(s(R.string.ch_ride_tab_year))
            eventually(100) { a.fixtureRequests.count { it == "ride_month" } >= 12 }
            SystemClock.sleep(500)
            capture("ride-year-" + theme)
            swipe(up = false); capture("ride-year-lower-" + theme)
        }
        screen("ride-day", dark) { a ->
            eventually { "ride_track" in a.fixtureRequests }
            SystemClock.sleep(500)
            capture("ride-day-top-" + theme)
            scrollTo(s(R.string.ch_ride_trips))
            SystemClock.sleep(800)
            capture("ride-day-" + theme)
            swipe(up = false); capture("ride-day-trips-" + theme)
            scrollTo(s(R.string.ch_more_stats)); click(s(R.string.ch_more_stats))
            scrollTo(s(R.string.ch_bend_short))
            val expectedStats = setOf(s(R.string.ch_accel_short), s(R.string.ch_brake_short), s(R.string.ch_bend_short))
            eventually(100) {
                val frame = nodes().filter { it.isVisibleToUser && visibleArea(it) != null }
                val metrics = frame.filter { text(it) in expectedStats }
                if (metrics.map(::text).toSet() != expectedStats) false else {
                    val statsTop = metrics.minOf { bounds(it).top }
                    val statsLabels = frame.filter { bounds(it).top >= statsTop }
                        .map(::text).filter(String::isNotBlank).filterNot { Regex("[0-9.,+−—-]+").matches(it) }.toSet()
                    statsLabels == expectedStats
                }
            }
            capture("ride-day-stats-" + theme)
        }
        screen("ride-detail", dark) { a ->
            eventually { "ride_track" in a.fixtureRequests }
            scrollTo(s(R.string.rd_speed_chart)); capture("ride-detail-chart-" + theme)
            longPressChart("ride-detail-chart-probe-" + theme)
            swipe(up = false); capture("ride-detail-chart-lower-" + theme)
        }
        screen("tire", dark) {
            val title = s(R.string.ch_wheel_metric, s(R.string.ch_front), s(R.string.ch_tire_pressure))
            val emptyDescription = s(R.string.ch_chart_accessibility, title, 0)
            val prefix = emptyDescription.substringBefore("0")
            val suffix = emptyDescription.substringAfter("0")
            eventually(160) { nodes().any { node ->
                val description = node.contentDescription?.toString().orEmpty()
                node.isVisibleToUser && description.startsWith(prefix) && description.endsWith(suffix) &&
                    (description.removePrefix(prefix).removeSuffix(suffix).trim().toIntOrNull() ?: 0) >= 2
            } }
            requireText(title); capture("tire-chart-" + theme)
            longPressChart("tire-chart-probe-" + theme)
            swipe(up = false); capture("tire-chart-lower-" + theme)
        }
        screen("battery-history", dark) { capture("battery-history-" + theme); swipe(up = false); capture("battery-history-lower-" + theme) }
        screen("battery-ocv", dark) {
            scrollTo(s(R.string.cb_ocv_soc_axis)); capture("battery-ocv-" + theme)
            longPressChart("battery-ocv-probe-" + theme)
        }
        screen("firmware", dark) { a ->
            checkFirmware(a, R.string.fwc_available, "firmware-" + theme)
            click(s(R.string.fwc_advanced))
            eventually { a.lastDestination == "ota_push" }
            capture("firmware-push-settings-entry-" + theme)
            click(s(R.string.cmota_settings)); eventually { a.lastDestination == "ota_settings" }
            capture("firmware-settings-via-toolbar-" + theme)
        }
        screen("ota_settings", dark) { capture("firmware-advanced-settings-" + theme) }
        screen("wallpaper", dark) { checkWallpaper("wallpaper-" + theme) }
        screen("wallpaper-framing", dark) { checkWallpaperFraming(it, "wallpaper-framing-" + theme) }
        screen("replay", dark) { checkReplay("replay-" + theme) }
    }

    private fun requireVehicleDistance() {
        val prefixes = listOf(s(R.string.map_distance_meters, "SYNTHETIC"), s(R.string.map_distance_km, "SYNTHETIC"))
            .map { it.substringBefore("SYNTHETIC") }.filter(String::isNotBlank)
        eventually(160) { allTexts().any { value -> prefixes.any(value::startsWith) } }
        check(allTexts().none { it.contains("12.003") || it.contains("8.002") }) { "My location coordinates leaked" }
    }

    private fun checkFirmware(activity: CouiUiAcceptanceActivity, expected: Int, name: String) {
        requireText(s(R.string.fwc_hint))
        val firmwareEndpoints = setOf("ota_info", "ota_content", "ota_check_version")
        check(activity.fixtureRequests.none { it in firmwareEndpoints }) { "Firmware read was automatic" }
        capture(name + "-idle")
        click(s(R.string.fwc_check))
        requireText(s(expected))
        check(firmwareEndpoints.all { endpoint -> activity.fixtureRequests.count { it == endpoint } == 1 })
        check(activity.firmwareTargets.single() == "SW.1.03.91")
        requireText("fixture-meter.bin")
        requireText("fixture-official.bin")
        check(allTexts().none { it.contains("fixture-secret") }) { "Signed package URL was displayed" }
        capture(name + "-result")
    }

    private fun checkWallpaper(name: String) {
        requireText(s(R.string.cw_preview_title))
        val before = visibleBounds(s(R.string.cw_preview_title))
        capture(name + "-top")
        scrollTo(s(R.string.cw_upload_send))
        val after = visibleBounds(s(R.string.cw_preview_title))
        check(kotlin.math.abs(before.centerY() - after.centerY()) <= 3) { "Preview moved with settings list" }
        requireDisabledControl(s(R.string.cw_upload_send))
        capture(name + "-submit")
        scrollTo("SYNTHETIC WALLPAPER", up = true)
        waitForIdleSync()
        eventually(80) {
            val input = nodes().firstOrNull { it.isEditable && it.isEnabled && visibleArea(it) != null &&
                it.windowId == uiAutomation.rootInActiveWindow?.windowId }
            input?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        eventually(80) { uiAutomation.windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } }
        SystemClock.sleep(600)
        requireText(s(R.string.cw_preview_title))
        eventually(80) {
            val input = nodes().firstOrNull { it.isEditable && it.isEnabled && it.isVisibleToUser }
            val inputArea = input?.let(::visibleArea)
            val preview = visibleBounds(s(R.string.cw_preview_title))
            val unobscured = input != null && inputArea != null && inputArea.height() >= bounds(input).height() && inputArea.bottom <= preview.top
            if (!unobscured) input?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            unobscured
        }
        capture(name + "-ime")
        back()
    }

    private fun checkWallpaperFraming(activity: CouiUiAcceptanceActivity, name: String) {
        val right = s(R.string.cwp_framing_right)
        val done = s(R.string.cwp_framing_done)
        val align = s(R.string.cwp_align_speed)
        fun openSpeed() {
            scrollTo(s(R.string.cw_speed_area))
            click(s(R.string.cw_speed_area))
            requireText(s(R.string.cwp_framing_gestures))
        }
        fun holdRight() {
            scrollTo(right)
            val area = visibleBounds(right)
            val down = SystemClock.uptimeMillis()
            pointer(MotionEvent.ACTION_DOWN, down, area.exactCenterX(), area.exactCenterY())
            try { SystemClock.sleep(1050) }
            finally { pointer(MotionEvent.ACTION_UP, down, area.exactCenterX(), area.exactCenterY()) }
        }
        fun commit() { scrollTo(done); click(done); requireText(s(R.string.cw_preview_title)) }

        openSpeed()
        requireText(s(R.string.cwp_framing_move_step))
        requireText(s(R.string.cwp_framing_zoom_step))
        capture(name + "-speed")
        click(right)
        click(s(R.string.cwp_framing_in))
        commit()
        check(activity.wallpaperEdits == (WallpaperTransform() to WallpaperTransform(zoom = 1.01, panX = 1.0)))

        openSpeed()
        holdRight()
        back()
        requireText(s(R.string.cw_preview_title))
        check(activity.wallpaperEdits.second.panX == 1.0) { "Back committed staged framing" }

        openSpeed()
        holdRight()
        SystemClock.sleep(1100)
        commit()
        check(activity.wallpaperEdits.second.panX in 3.0..13.0) { "Hold failed to repeat or continued after release" }
        check(activity.wallpaperEdits.first == WallpaperTransform())

        openSpeed()
        scrollTo(align)
        click(align)
        commit()
        val expected = WallpaperFraming(WallpaperCanvas(1024, 600), WallpaperLayer.MAIN, WallpaperTransform())
            .alignSpeed(WallpaperSourceSize(1600, 1000))
        check(activity.wallpaperEdits == (WallpaperTransform() to expected)) { "Alignment changed the wrong draft" }
    }

    private fun rate(value: Double) = s(R.string.ctr_rate_value, couiHistoryNumber(value, 1))

    private fun checkReplay(name: String) {
        requireText(s(R.string.ctr_zoom_in)); requireText(s(R.string.ctr_fit))
        capture(name + "-fit")
        click(s(R.string.ctr_zoom_in)); click(s(R.string.ctr_zoom_in))
        capture(name + "-zoom-before")
        val anchor = visibleBounds(rate(1.0))
        click(rate(1.0)); requireText(rate(0.5)); requireText(rate(16.0))
        val menu = visibleBounds(rate(0.5))
        check(kotlin.math.abs(menu.centerX() - anchor.centerX()) < targetContext.resources.displayMetrics.widthPixels / 2)
        capture(name + "-rate-menu")
        back(); waitForPopupDismissed(rate(0.5), rate(1.0))
        click(rate(1.0)); requireText(rate(16.0)); click(rate(16.0))
        waitForPopupDismissed(rate(0.5), rate(16.0))
        click(s(R.string.ctr_play))
        SystemClock.sleep(2400)
        capture(name + "-zoom-follow")
        click(s(R.string.ctr_pause))
        click(rate(16.0)); requireText(rate(0.5)); click(rate(0.5))
        waitForPopupDismissed(rate(16.0), rate(0.5))
        capture(name + "-rate-half")
        click(rate(0.5))
        tap(targetContext.resources.displayMetrics.widthPixels * 0.05f, targetContext.resources.displayMetrics.heightPixels * 0.18f)
        waitForPopupDismissed(rate(16.0), rate(0.5))
        click(s(R.string.ctr_fit)); capture(name + "-refit")
    }

    @Suppress("DEPRECATION")
    private fun installSyntheticLocation() {
        check(Build.VERSION.SDK_INT >= 28)
        uiAutomation.grantRuntimePermission(ACCEPTANCE_PACKAGE, Manifest.permission.ACCESS_COARSE_LOCATION)
        uiAutomation.grantRuntimePermission(ACCEPTANCE_PACKAGE, Manifest.permission.ACCESS_FINE_LOCATION)
        shell("appops set " + ACCEPTANCE_PACKAGE + " android:mock_location allow")
        shell("cmd location set-location-enabled true")
        location.addTestProvider(LocationManager.GPS_PROVIDER, false, false, false, false, true, true, true,
            Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
        mockInstalled = true
        location.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
        refreshSyntheticLocation()
    }

    private fun refreshSyntheticLocation() {
        check(mockInstalled)
        location.setTestProviderLocation(LocationManager.GPS_PROVIDER, Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 8.002; longitude = 12.003; accuracy = 3f
            time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
    }

    private fun shell(command: String) {
        uiAutomation.executeShellCommand(command).use { descriptor ->
            val result = android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            check(!result.contains("Exception") && !result.contains("Error:")) { result }
        }
    }

    private fun screen(page: String, dark: Boolean, landscape: Boolean = false, body: (CouiUiAcceptanceActivity) -> Unit) {
        var activity: CouiUiAcceptanceActivity? = null
        val name = page + (if (dark) "-dark" else "-light") + (if (landscape) "-landscape" else "")
        if (selectedScenes?.contains(name) == false) return
        check(startedScenes.add(name))
        var bodyPassed = false
        try {
            activity = startActivitySync(Intent().setClassName(ACCEPTANCE_PACKAGE, CouiUiAcceptanceActivity::class.java.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("page", page).putExtra("dark", dark).putExtra("landscape", landscape)) as CouiUiAcceptanceActivity
            val opened = activity
            eventually { opened.actualDark == dark }
            SystemClock.sleep(1400)
            body(opened)
            check(opened.unexpectedFixtureRequests.isEmpty()) { "Unexpected fixture requests: " + opened.unexpectedFixtureRequests }
            bodyPassed = true
        } catch (error: Throwable) {
            failures += name + ": " + error.stackTraceToString()
            runCatching {
                if (uiAutomation.rootInActiveWindow?.packageName?.toString() == ACCEPTANCE_PACKAGE) {
                    capture(name + "-failure")
                }
            }
        } finally {
            val opened = activity
            val cleanedUp = runCatching {
                opened?.let { runOnMainSync { it.finish() }; eventually(150) { it.isDestroyed } }
                waitForIdleSync()
            }.onFailure { failures += "$name teardown: ${it.stackTraceToString()}" }.isSuccess
            if (bodyPassed && cleanedUp && opened != null) {
                report.append("PASS ").append(name).append(" requests=").append(opened.fixtureRequests.joinToString(",")).append('\n')
            }
        }
    }

    private fun s(id: Int, vararg args: Any) = if (args.isEmpty()) strings.getString(id) else strings.getString(id, *args)
    private fun text(node: AccessibilityNodeInfo) = node.text?.toString()?.takeIf(String::isNotBlank) ?: node.contentDescription?.toString().orEmpty()
    private fun matches(node: AccessibilityNodeInfo, value: String) = node.text?.toString() == value || node.contentDescription?.toString() == value
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = uiAutomation.rootInActiveWindow ?: return emptyList()
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) { result += node; repeat(node.childCount) { node.getChild(it)?.let(::visit) } }
        visit(root); return result
    }
    private fun allTexts() = nodes().map(::text).filter(String::isNotBlank)
    private fun eventually(attempts: Int = 40, condition: () -> Boolean) {
        repeat(attempts) { if (condition()) return; SystemClock.sleep(100) }
        check(condition()) { "Timed out waiting for synthetic UI state" }
    }
    private fun requireText(value: String) = eventually(160) { allTexts().any { it.contains(value) } }
    private fun visibleBounds(value: String): Rect = nodes().firstOrNull { text(it) == value && it.isVisibleToUser && !bounds(it).isEmpty }
        ?.let(::bounds) ?: error("Missing visible control: " + value)
    private fun visibleArea(node: AccessibilityNodeInfo): Rect? {
        if (!node.isVisibleToUser) return null
        val metrics = targetContext.resources.displayMetrics
        return bounds(node).takeIf { it.intersect(0, 0, metrics.widthPixels, metrics.heightPixels) && !it.isEmpty }
    }
    private fun hasClickAction(node: AccessibilityNodeInfo) = node.isClickable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
    private fun actionNode(label: AccessibilityNodeInfo, snapshot: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val labelArea = visibleArea(label) ?: return null
        val metrics = targetContext.resources.displayMetrics
        val maxArea = metrics.widthPixels.toLong() * metrics.heightPixels / 2
        fun encloses(node: AccessibilityNodeInfo): Boolean {
            val area = visibleArea(node) ?: return false
            return node.windowId == label.windowId && hasClickAction(node) && area.contains(labelArea) &&
                area.width().toLong() * area.height() < maxArea // Never resolve a label to a full-window popup dismiss layer.
        }
        return generateSequence(label) { it.parent }.take(32).firstOrNull(::encloses)
            ?: snapshot.filter(::encloses).minByOrNull { bounds(it).width().toLong() * bounds(it).height() }
    }
    private fun controlEnabled(label: AccessibilityNodeInfo, action: AccessibilityNodeInfo) =
        generateSequence(label) { it.parent }.take(32).all { it.isEnabled } &&
            generateSequence(action) { it.parent }.take(32).all { it.isEnabled }
    private fun controls(value: String, snapshot: List<AccessibilityNodeInfo>) = snapshot
        .filter { matches(it, value) && visibleArea(it) != null }
        .mapNotNull { label -> actionNode(label, snapshot)?.let { label to it } }
    private fun requireDisabledControl(value: String) {
        eventually(80) {
            val found = controls(value, nodes())
            found.isNotEmpty() && found.all { (label, action) -> !action.isEnabled && !controlEnabled(label, action) }
        }
    }
    private fun click(value: String) {
        var selected: Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? = null
        eventually(80) {
            selected = controls(value, nodes()).firstOrNull { (label, action) -> controlEnabled(label, action) }
            selected != null
        }
        val (label, action) = selected ?: error("Missing enabled reachable control: " + value)
        check(controlEnabled(label, action)) { "Refusing disabled control: " + value }
        if (!action.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val fresh = controls(value, nodes()).firstOrNull { (caption, control) -> controlEnabled(caption, control) }
                ?: error("Control became disabled or unreachable: " + value)
            val area = visibleArea(fresh.first) ?: error("Control label is not visible: " + value)
            val target = visibleArea(fresh.second) ?: error("Control is not visible: " + value)
            check(fresh.second.windowId == uiAutomation.rootInActiveWindow?.windowId && area.intersect(target))
            tap(area.exactCenterX(), area.exactCenterY())
        }
        SystemClock.sleep(350)
    }
    private fun waitForPopupDismissed(absent: String, ready: String) {
        var stable = 0
        var lastArea: Rect? = null
        eventually(100) {
            val snapshot = nodes()
            val next = controls(ready, snapshot).firstOrNull { (label, action) -> controlEnabled(label, action) }
            val area = next?.second?.let(::visibleArea)
            val gone = snapshot.none { matches(it, absent) && it.isVisibleToUser }
            if (gone && area != null) {
                stable = if (area == lastArea) stable + 1 else 1
                lastArea = area
            } else { stable = 0; lastArea = null }
            stable >= 6
        }
        waitForIdleSync()
    }
    private fun back() { sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); SystemClock.sleep(400) }
    private fun pointer(action: Int, down: Long, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { sendPointerSync(event) } finally { event.recycle() }
    }
    private fun tap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, down, x, y); SystemClock.sleep(50); pointer(MotionEvent.ACTION_UP, down, x, y)
    }
    private fun swipe(up: Boolean) {
        val metrics = targetContext.resources.displayMetrics
        val x = metrics.widthPixels * 0.025f // Outer list gutter: do not intercept chart/map gesture canvases.
        val from = metrics.heightPixels * if (up) 0.28f else 0.72f
        val to = metrics.heightPixels * if (up) 0.72f else 0.28f
        val down = SystemClock.uptimeMillis()
        pointer(MotionEvent.ACTION_DOWN, down, x, from)
        repeat(14) { index -> SystemClock.sleep(20); pointer(MotionEvent.ACTION_MOVE, down, x, from + (to - from) * (index + 1) / 14) }
        pointer(MotionEvent.ACTION_UP, down, x, to); SystemClock.sleep(350)
    }
    private fun scrollTo(value: String, up: Boolean = false) {
        repeat(16) {
            if (nodes().any { text(it).contains(value) && it.isVisibleToUser && !bounds(it).isEmpty }) return
            swipe(up)
        }
        error("Cannot scroll to: " + value)
    }
    private fun longPressChart(name: String) {
        val metrics = targetContext.resources.displayMetrics
        val chart = nodes().firstOrNull { it.contentDescription?.toString()?.let { description -> description.contains("chart", true) || description.contains("曲线") || description.contains("图表") } == true && it.isVisibleToUser }
        val area = chart?.let(::bounds)
        val x = area?.exactCenterX() ?: (metrics.widthPixels * 0.55f)
        val y = area?.exactCenterY() ?: (metrics.heightPixels * 0.55f)
        val down = SystemClock.uptimeMillis()
        try { pointer(MotionEvent.ACTION_DOWN, down, x, y); SystemClock.sleep(800); capture(name) }
        finally { pointer(MotionEvent.ACTION_UP, down, x, y) }
    }
    private fun capture(name: String) {
        check(targetContext.packageName == ACCEPTANCE_PACKAGE)
        val bitmap = uiAutomation.takeScreenshot() ?: error("Screenshot unavailable")
        try { File(output, name + ".png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
        val tree = JSONArray()
        nodes().forEach { node -> tree.put(JSONObject().put("text", node.text?.toString().orEmpty())
            .put("description", node.contentDescription?.toString().orEmpty()).put("visible", node.isVisibleToUser)
            .put("enabled", node.isEnabled).put("clickable", node.isClickable).put("bounds", bounds(node).flattenToString())) }
        File(output, name + ".accessibility.json").writeText(tree.toString(2))
        report.append("CAPTURE ").append(name).append('\n')
    }
}
