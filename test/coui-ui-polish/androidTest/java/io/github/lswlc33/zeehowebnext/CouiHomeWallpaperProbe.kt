package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/** Synthetic files and UI only, in the existing isolated .uiprobe package. */
internal fun Instrumentation.verifyHomeWallpaper(directory: File): Int {
    check(targetContext.packageName.endsWith(".uiprobe"))
    val prefs = targetContext.getSharedPreferences("coui_ui", 0)
    fun nodes(): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo) {
            add(node)
            for (index in 0 until node.childCount) node.getChild(index)?.let(::visit)
        }
        uiAutomation.rootInActiveWindow?.let(::visit)
    }
    fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 6_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < end) { message }
            Thread.sleep(80)
        }
    }
    fun tap(x: Int, y: Int) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
        }
    }
    fun click(label: String) {
        repeat(60) {
            val node = nodes().firstOrNull { it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label) }
            if (node != null) {
                val rect = Rect().also(node::getBoundsInScreen)
                tap(rect.centerX(), rect.centerY())
                Thread.sleep(350)
                waitForIdleSync()
                return
            }
            // A transient snackbar can obscure a preference from accessibility.
            // Wait for it rather than scrolling the horizontal home pager underneath the sheet.
            Thread.sleep(200)
        }
        error("Wallpaper target missing: $label")
    }
    fun capture(name: String) {
        Thread.sleep(500)
        waitForIdleSync()
        val image = checkNotNull(uiAutomation.takeScreenshot())
        try { File(directory, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { image.recycle() }
    }
    val source = File(targetContext.cacheDir, "home-wallpaper-fixture.png")
    val fixture = Bitmap.createBitmap(600, 1200, Bitmap.Config.ARGB_8888)
    Canvas(fixture).apply {
        drawColor(Color.rgb(24, 44, 78))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (row in 0 until 12) for (column in 0 until 6) {
            paint.color = if ((row + column) % 2 == 0) Color.rgb(40, 135, 152) else Color.rgb(129, 67, 123)
            drawCircle(column * 100f + 50f, row * 100f + 50f, 35f, paint)
        }
    }
    source.outputStream().use { check(fixture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    fixture.recycle()
    val invalid = File(targetContext.cacheDir, "home-wallpaper-invalid.txt").apply { writeText("synthetic invalid image") }
    var selected = Uri.fromFile(source)
    var pickerLaunches = 0
    val monitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
            pickerLaunches++
            return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(selected))
        }
    }
    addMonitor(monitor)
    fun assertDisabled(label: String) {
        var node = nodes().firstOrNull { it.isVisibleToUser && it.text?.toString() == label }
        checkNotNull(node) { "Disabled wallpaper preference missing: $label" }
        while (node != null && node.isEnabled) node = node.parent
        check(node != null) { "Wallpaper preference still enabled: $label" }
    }
    fun assertControlsDisabled(hasImage: Boolean) {
        for (resource in listOf(R.string.home_wallpaper_choose, R.string.home_wallpaper_alpha, R.string.home_wallpaper_blur) +
            if (hasImage) listOf(R.string.home_wallpaper_remove) else emptyList()) {
            assertDisabled(targetContext.getString(resource))
        }
        val before = prefs.all
        val launches = pickerLaunches
        click(targetContext.getString(R.string.home_wallpaper_choose))
        if (hasImage) click(targetContext.getString(R.string.home_wallpaper_remove))
        click(targetContext.getString(R.string.home_wallpaper_blur))
        val slider = checkNotNull(nodes().firstOrNull { it.rangeInfo != null && it.isVisibleToUser })
        slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.8f)
        })
        waitForIdleSync()
        check(pickerLaunches == launches) { "Disabled choose preference launched the picker" }
        check(prefs.all == before) { "A disabled wallpaper control changed preferences" }
    }
    var captures = 0
    try {
        prefs.edit().remove("home_wallpaper_filename").remove("home_wallpaper_enabled")
            .putFloat("home_surface_alpha", 1f).putBoolean("home_surface_blur", false).commit()
        for (dark in listOf(false, true)) {
            val page = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("screen", "home_showcase")
                .putExtra("polish", true).putExtra("dark", dark))
            try {
                waitForIdleSync()
                val mode = if (dark) "dark" else "light"
                capture("wallpaper-$mode-default"); captures++
                click(targetContext.getString(R.string.home_topbar_theme))
                capture("wallpaper-theme-entry")
                click(targetContext.getString(R.string.app_custom_wallpaper_title))
                assertControlsDisabled(hasImage = false)
                capture("wallpaper-$mode-disabled-empty"); captures++
                click(targetContext.getString(R.string.home_wallpaper_enabled))
                await("Wallpaper master switch not enabled") { prefs.getBoolean("home_wallpaper_enabled", false) }
                click(targetContext.getString(R.string.home_wallpaper_choose))
                await("Selected wallpaper not persisted") { prefs.getString("home_wallpaper_filename", null) == "home_wallpaper_image" }
                check(File(targetContext.filesDir, "home_wallpaper_image").readBytes().contentEquals(source.readBytes()))
                selected = Uri.fromFile(invalid)
                click(targetContext.getString(R.string.home_wallpaper_choose))
                await("Invalid wallpaper error not visible") { nodes().any { it.text?.toString() == targetContext.getString(R.string.home_wallpaper_import_error) } }
                check(File(targetContext.filesDir, "home_wallpaper_image").readBytes().contentEquals(source.readBytes())) { "Invalid import replaced the last valid wallpaper" }
                selected = Uri.fromFile(source)
                val slider = nodes().firstOrNull { it.rangeInfo != null && it.isVisibleToUser }
                checkNotNull(slider) { "Wallpaper opacity slider missing" }
                check(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, Bundle().apply {
                    putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.35f)
                }))
                await("Opacity not saved") { kotlin.math.abs(prefs.getFloat("home_surface_alpha", 1f) - 0.35f) < 0.05f }
                capture("wallpaper-$mode-settings"); captures++
                uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                capture("wallpaper-$mode-transparent"); captures++
                click(targetContext.getString(R.string.home_topbar_theme))
                click(targetContext.getString(R.string.app_custom_wallpaper_title))
                click(targetContext.getString(R.string.home_wallpaper_blur))
                await("Blur not saved") { prefs.getBoolean("home_surface_blur", false) }
                uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                capture("wallpaper-$mode-blur"); captures++
                for ((tabTitle, tabName) in listOf(R.string.coui_settings to "vehicle-settings", R.string.coui_me to "profile")) {
                    click(targetContext.getString(tabTitle))
                    capture("wallpaper-$mode-$tabName"); captures++
                    click(targetContext.getString(R.string.home_topbar_theme))
                    click(targetContext.getString(R.string.app_custom_wallpaper_title))
                    await("Wallpaper settings page missing from $tabName") {
                        nodes().any { it.text?.toString() == targetContext.getString(R.string.home_wallpaper_choose) }
                    }
                    uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                }
                click(targetContext.getString(R.string.coui_home))
                capture("wallpaper-$mode-return-home"); captures++
                click(targetContext.getString(R.string.home_topbar_theme))
                click(targetContext.getString(R.string.app_custom_wallpaper_title))
                val retainedImage = File(targetContext.filesDir, "home_wallpaper_image").readBytes()
                val retainedAlpha = prefs.getFloat("home_surface_alpha", 1f)
                click(targetContext.getString(R.string.home_wallpaper_enabled))
                await("Wallpaper master switch not disabled") { !prefs.getBoolean("home_wallpaper_enabled", true) }
                assertControlsDisabled(hasImage = true)
                check(File(targetContext.filesDir, "home_wallpaper_image").readBytes().contentEquals(retainedImage))
                check(prefs.getFloat("home_surface_alpha", 1f) == retainedAlpha && prefs.getBoolean("home_surface_blur", false))
                capture("wallpaper-$mode-disabled-settings"); captures++
                uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                capture("wallpaper-$mode-disabled-home"); captures++
                for ((tabTitle, tabName) in listOf(R.string.coui_settings to "vehicle-settings", R.string.coui_me to "profile")) {
                    click(targetContext.getString(tabTitle))
                    capture("wallpaper-$mode-disabled-$tabName"); captures++
                }
                click(targetContext.getString(R.string.coui_home))
                click(targetContext.getString(R.string.home_topbar_theme))
                click(targetContext.getString(R.string.app_custom_wallpaper_title))
                click(targetContext.getString(R.string.home_wallpaper_enabled))
                await("Wallpaper master switch not re-enabled") { prefs.getBoolean("home_wallpaper_enabled", false) }
                check(File(targetContext.filesDir, "home_wallpaper_image").readBytes().contentEquals(retainedImage))
                check(prefs.getFloat("home_surface_alpha", 1f) == retainedAlpha && prefs.getBoolean("home_surface_blur", false))
                uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                capture("wallpaper-$mode-reenabled-home"); captures++
                // Simulate an upgraded install whose image predates the master-switch key.
                prefs.edit().remove("home_wallpaper_enabled").commit()
                click(targetContext.getString(R.string.home_topbar_theme))
                click(targetContext.getString(R.string.app_custom_wallpaper_title))
                click(targetContext.getString(R.string.home_wallpaper_remove))
                await("Wallpaper removal not saved") { prefs.getString("home_wallpaper_filename", null) == null }
                check(prefs.getBoolean("home_wallpaper_enabled", false)) { "Legacy removal lost the displayed master state" }
                uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                capture("wallpaper-$mode-removed-home"); captures++
                click(targetContext.getString(R.string.home_topbar_theme))
                click(targetContext.getString(R.string.app_custom_wallpaper_title))
                check(prefs.getBoolean("home_wallpaper_enabled", false)) { "Reopening changed the legacy master state" }
                check(prefs.getFloat("home_surface_alpha", 1f) == retainedAlpha && prefs.getBoolean("home_surface_blur", false))
                uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            } catch (failure: Throwable) {
                capture("wallpaper-failure")
                File(directory, "wallpaper-failure.txt").writeText(nodes().joinToString("\n") { node ->
                    val rect = Rect().also(node::getBoundsInScreen)
                    "text=${node.text} description=${node.contentDescription} visible=${node.isVisibleToUser} scroll=${node.isScrollable} bounds=$rect"
                })
                throw failure
            } finally { runOnMainSync { page.finish() } }
            prefs.edit().remove("home_wallpaper_filename").remove("home_wallpaper_enabled")
            .putFloat("home_surface_alpha", 1f).putBoolean("home_surface_blur", false).commit()
        }
    } finally {
        removeMonitor(monitor)
        source.delete()
        invalid.delete()
        File(targetContext.filesDir, "home_wallpaper_image").delete()
        prefs.edit().remove("home_wallpaper_filename").remove("home_wallpaper_enabled")
            .remove("home_wallpaper_revision").remove("home_surface_alpha").remove("home_surface_blur").commit()
    }
    return captures
}
