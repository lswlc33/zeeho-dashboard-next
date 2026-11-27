package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** Android platform runner only: no JUnit, Espresso, UiAutomator or permission automation. */
class ExternalDeviceUiInstrumentation : Instrumentation() {
    private var arguments = Bundle()
    private lateinit var output: File
    private var current: ExternalDeviceUiProbeActivity? = null
    private val evidence = JSONArray()
    private val assertions = JSONArray()

    override fun onCreate(arguments: Bundle?) {
        this.arguments = Bundle(arguments ?: Bundle())
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        super.onStart()
        val result = Bundle()
        try {
            check(targetContext.packageName.endsWith(".externalprobe"))
            val runName = arguments.getString("runName") ?: "run-" + System.currentTimeMillis()
            require(runName.matches(Regex("[A-Za-z0-9._-]{1,80}")) && runName != "." && runName != "..")
            output = File(checkNotNull(targetContext.getExternalFilesDir(null)), "external-ui/" + runName)
            check(!output.exists()) { "Evidence directory already exists; choose a new -e runName" }
            check(output.mkdirs())
            main { ExternalDeviceUiFixtures.controllerChecks(targetContext) }.forEach { assertions.put(it) }
            val routes = (arguments.getString("routes") ?: "empty,preview,devices").split(',').map { it.trim() }
            require(routes.isNotEmpty() && routes.all { it in setOf("empty", "preview", "devices") })
            val styles = (arguments.getString("styles") ?: "light:1.0,dark:1.3").split(',').map { style ->
                val parts = style.trim().split(':')
                require(parts.size == 2 && parts[0] in setOf("light", "dark"))
                val scale = parts[1].toFloat()
                require(scale in 1f..2f)
                parts[0] to scale
            }
            require(styles.isNotEmpty())
            for ((theme, scale) in styles) {
                for (route in routes) {
                    runRoute(route, theme == "dark", scale)
                }
            }
            main { ExternalDeviceUiFixtures.requireIsolated(targetContext) }
            assertions.put("isolated_store_still_empty_after_all_routes")
            writeSummary(true, null)
            result.putString("stream", "External UI probe passed; evidence: " + output.absolutePath + "\n")
            result.putString("externalUiDir", output.absolutePath)
            result.putInt("screenshots", evidence.length())
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            if (::output.isInitialized) {
                runCatching { if (current != null) capture("failure", "failure") }
                runCatching { writeSummary(false, failure) }
                result.putString("externalUiDir", output.absolutePath)
            }
            result.putString("stream", "External UI probe FAILED: " + failure.stackTraceToString() + "\n")
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            current?.let { activity -> runCatching { main { activity.finish() } } }
            current = null
        }
    }

    private fun runRoute(route: String, dark: Boolean, font: Float) {
        val activity = startActivitySync(Intent(targetContext, ExternalDeviceUiProbeActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("route", route)
            putExtra("dark", dark)
            putExtra("font", font)
        }) as ExternalDeviceUiProbeActivity
        current = activity
        try {
            await("render route " + route) { activity.ready && activity.actualRoute.startsWith(route + "/") }
            settle()
            if (route == "preview") {
                sixLabels(activity)
                assertions.put(route + "/six_labels/" + styleTag(activity))
            }
            if (route == "empty") {
                main {
                    val state = checkNotNull(activity.currentController).state.value
                    check(!state.vehicleAvailable && state.remembered == null && state.activeDevice == null && state.devices.isEmpty())
                    check(state.reading == ExternalReading() && !state.scanning)
                    ExternalDeviceUiFixtures.assertNoRadio(checkNotNull(activity.currentController))
                }
                checkVisible(activity.getString(R.string.cext_vehicle_required))
                capture(route, "top")
                reveal(activity.getString(R.string.cext_vehicle_required))
                capture(route, "empty-list")
                assertions.put("real_no_vehicle_empty_no_scan/" + styleTag(activity))
            } else if (route == "preview") {
                listOf("76.80", "4.20", "323", "18", "29.5", activity.getString(R.string.cext_discharging)).forEach(::checkVisible)
                capture(route, "six-values")
                assertions.put("shared_card_six_synthetic_values/" + styleTag(activity))
            } else {
                main { ExternalDeviceUiFixtures.assertNoRadio(checkNotNull(activity.currentController)) }
                val name = activity.getString(R.string.external_probe_device_name)
                reveal(name)
                capture(route, "synthetic-list")
                tap(name)
                val title = activity.getString(R.string.cext_connect_title)
                await("family dialog") { visible(title) }
                checkVisible(activity.getString(R.string.cext_family))
                checkVisible(activity.getString(R.string.cext_select_family))
                capture(route, "family-dialog")
                // Never click the connect action, request permissions or change system settings.
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("family dialog system BACK") { !visible(title) }
                settle()
                check(!activity.isFinishing && activity.pageBackCalls.get() == 0) { "System back escaped the family dialog" }
                checkVisible(name)
                main {
                    val controller = checkNotNull(activity.currentController)
                    check(controller.state.value.remembered == null && controller.state.value.connection == ExternalConnectionState.DISCONNECTED)
                    ExternalDeviceUiFixtures.assertNoRadio(controller)
                    ExternalDeviceUiFixtures.requireIsolated(targetContext)
                }
                capture(route, "family-back")
                assertions.put("family_dialog_back_dismisses_without_page_back_or_store_write/" + styleTag(activity))
            }
            main { activity.currentController?.let(ExternalDeviceUiFixtures::assertNoRadio) }
        } catch (failure: Throwable) {
            runCatching { capture(route, "failure") }
            throw failure
        } finally {
            main { activity.finish() }
            waitForIdleSync()
            current = null
        }
    }

    private fun sixLabels(activity: Activity) {
        listOf(R.string.cext_voltage, R.string.cext_current, R.string.cext_power,
            R.string.cext_delta, R.string.cext_temperature, R.string.cext_charge_state)
            .map(activity::getString).forEach(::checkVisible)
    }

    private fun styleTag(activity: ExternalDeviceUiProbeActivity): String =
        (if (activity.probeDark) "dark" else "light") + "-font-" + activity.probeFont.toString().replace('.', '_')

    private fun capture(requestedRoute: String, step: String) {
        settle()
        val activity = checkNotNull(current)
        val foreground = checkNotNull(uiAutomation.rootInActiveWindow) { "No foreground accessibility window" }
        check(foreground.packageName?.toString() == targetContext.packageName) {
            "Screenshot would capture another package: " + foreground.packageName
        }
        val name = requestedRoute + "-" + styleTag(activity) + "-" + step
        val image = checkNotNull(uiAutomation.takeScreenshot()) { "UiAutomation screenshot unavailable" }
        val png = File(output, name + ".png")
        try { png.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { image.recycle() }
        val nodes = JSONArray()
        val root = uiAutomation.rootInActiveWindow
        if (root != null) walk(root) { node ->
            if (node.isVisibleToUser && nodes.length() < 600) {
                val rect = Rect().also(node::getBoundsInScreen)
                nodes.put(JSONObject().put("text", node.text?.toString().orEmpty())
                    .put("description", node.contentDescription?.toString().orEmpty())
                    .put("class", node.className?.toString().orEmpty())
                    .put("package", node.packageName?.toString().orEmpty())
                    .put("bounds", rect.flattenToString()).put("enabled", node.isEnabled)
                    .put("clickable", node.isClickable))
            }
        }
        File(output, name + ".nodes.json").writeText(nodes.toString(2))
        val digest = MessageDigest.getInstance("SHA-256").digest(png.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }
        val record = JSONObject().put("requestedRoute", requestedRoute).put("actualRoute", activity.actualRoute)
            .put("activity", activity.javaClass.name).put("package", activity.packageName)
            .put("theme", if (activity.probeDark) "dark" else "light").put("fontScale", activity.probeFont.toDouble())
            .put("step", step).put("screenshot", png.name).put("sha256", digest)
            .put("width", android.graphics.BitmapFactory.Options().also { options ->
                options.inJustDecodeBounds = true
                android.graphics.BitmapFactory.decodeFile(png.absolutePath, options)
            }.outWidth)
            .put("synthetic", requestedRoute != "empty").put("capturedAtMs", System.currentTimeMillis())
        evidence.put(record)
        File(output, "routes.jsonl").appendText(record.toString() + "\n")
    }

    private fun writeSummary(passed: Boolean, error: Throwable?) {
        File(output, "result.json").writeText(JSONObject()
            .put("passed", passed).put("package", targetContext.packageName)
            .put("scope", "UI + isolated controller contracts; no hardware/account validation")
            .put("assertions", assertions).put("screenshots", evidence)
            .put("error", error?.stackTraceToString() ?: JSONObject.NULL).toString(2))
    }

    private fun visible(text: String): Boolean = find(text) != null
    private fun checkVisible(text: String) { await("visible label/value: " + text) { visible(text) } }
    private fun find(text: String): AccessibilityNodeInfo? {
        val root = uiAutomation.rootInActiveWindow ?: return null
        var match: AccessibilityNodeInfo? = null
        walk(root) { node ->
            if (match == null && node.isVisibleToUser &&
                (node.text?.toString()?.contains(text) == true || node.contentDescription?.toString()?.contains(text) == true)) match = node
        }
        return match
    }
    private fun walk(node: AccessibilityNodeInfo, action: (AccessibilityNodeInfo) -> Unit) {
        action(node)
        for (index in 0 until node.childCount) node.getChild(index)?.let { walk(it, action) }
    }
    private fun reveal(text: String) {
        repeat(14) {
            if (visible(text)) return
            val root = checkNotNull(uiAutomation.rootInActiveWindow)
            var scrolled = false
            walk(root) { node ->
                if (!scrolled && node.isVisibleToUser && node.isScrollable) {
                    scrolled = node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                }
            }
            // A successful previous scroll can reach the end before its new semantics are published.
            if (!scrolled) { checkVisible(text); return }
            settle()
        }
        checkVisible(text)
    }
    private fun tap(text: String) {
        val node = checkNotNull(find(text)) { "Cannot tap missing fixture: " + text }
        val bounds = Rect().also(node::getBoundsInScreen)
        require(!bounds.isEmpty)
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { check(uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        settle()
    }
    private fun settle() { waitForIdleSync(); SystemClock.sleep(650) }
    private fun await(description: String, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 10_000L
        while (!condition() && SystemClock.uptimeMillis() < until) SystemClock.sleep(60)
        check(condition()) { "Timed out: " + description }
    }
    private fun <T> main(block: () -> T): T {
        val value = AtomicReference<T>()
        val failure = AtomicReference<Throwable>()
        runOnMainSync { try { value.set(block()) } catch (error: Throwable) { failure.set(error) } }
        failure.get()?.let { throw it }
        return value.get()
    }
}
