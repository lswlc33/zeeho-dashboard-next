package io.github.lswlc33.zeehowebnext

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
import androidx.core.view.WindowInsetsCompat
import java.io.File

/** 可复现页面截图矩阵；只允许独立uiprobe包，禁止操作真实账号、车辆或系统权限。 */
class CouiUiPolishInstrumentation : Instrumentation() {
    private var args = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); args = arguments ?: Bundle(); start() }
    override fun onStart() {
        val out = Bundle()
        try {
            check(targetContext.packageName.endsWith(".uiprobe"))
            val directory = File(targetContext.getExternalFilesDir(null), "ui-matrix").apply { mkdirs() }
            val screens = args.getString("screens")?.split(',')?.filter(String::isNotBlank) ?: listOf("home","profile","settings","battery","ride","charge","tire","ride_detail",
                "background","widgets","logs","cache","automation","vehicle_model","vehicle_share","vehicle_nfc","wallpapers","wallpaper_experimental",
                "audio","cast","audio_market","tasks","accounts","phone","recovery","capture","big_map","location","catalog","update","messages","ota","services","inductive")
            var captures = 0
            for (variant in listOf("light", "dark-large")) for (screen in screens) {
                val activity = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("screen", screen)
                    .putExtra("dark", variant.startsWith("dark")).putExtra("font", if (variant.startsWith("dark")) 1.3f else 1f))
                Thread.sleep(650)
                waitForIdleSync()
                val image = checkNotNull(uiAutomation.takeScreenshot())
                File(directory, "$variant-$screen.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                image.recycle()
                captures++
                runOnMainSync { activity.finish() }
                sendStatus(0, Bundle().apply { putString("stream", "Captured $captures $variant/$screen") })
            }
            if (args.getString("homeWallpaper") == "true") captures += verifyHomeWallpaper(directory)
            if (args.getString("layoutNavigation") == "true") captures += layoutNavigation(directory)
            if (args.getString("authValidation") == "true") captures += authValidation(directory)
            if (args.getString("polish") == "true") captures += homePolish(directory)
            if (args.getString("interactive") == "true") captures += interactions(directory)
            if (args.getString("transparency") == "true") captures += transparency(directory)
            val followup = args.getString("followup") == "true"
            if (followup || args.getString("startupUpdate") == "true") captures += startupUpdate(directory)
            if (followup) captures += followup(directory)
            if (args.getString("navigationFeedback") == "true") captures += navigationFeedback(directory)
            if (args.getString("messageSheet") == "true") captures += messageSheet(directory)
            if (args.getString("rideNavigation") == "true") captures += rideNavigation(directory)
            if (args.getString("chargePanel") == "true") captures += chargePanel(directory)
            if (args.getString("profileCards") == "true") captures += profileCards(directory)
            if (args.getString("mapGestures") == "true") captures += mapGestures(directory)
            if (args.getString("systemDialogs") == "true") captures += systemDialogs(directory)
            if (args.getString("notificationsAccent") == "true") captures += notificationsAccent(directory)
            val inlineUpdateEnabled = args.getString("inlineUpdate") == "true"
            val updateNotesEnabled = args.getString("updateNotes") == "true"
            if (inlineUpdateEnabled) captures += inlineUpdate(directory)
            if (args.getString("updateLayout") == "true") captures += updateLayout(directory)
            if (updateNotesEnabled) captures += updateNotes(directory)
            val boundary = when {
                inlineUpdateEnabled -> "real main activity with bounded offline HTTPS APK fixture; cancelled before EOF; no real network/accounts/vehicles/installer"
                updateNotesEnabled -> "offline update-manifest fixture; isolated debug package"
                else -> "offline debug layout/demo only"
            }
            out.putString("stream", "PASS UI matrix: $captures screen captures; $boundary; $directory")
            finish(0, out)
        } catch (failure: Throwable) { out.putString("stream", "FAIL UI matrix: $failure"); finish(1,out) }
    }
    private fun probeNodes(): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo) {
            add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        uiAutomation.rootInActiveWindow?.let(::visit)
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun awaitProbe(message: String, timeout: Long = 3_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeout
        while (!condition()) {
            check(SystemClock.uptimeMillis() < end) { message }
            Thread.sleep(50)
        }
    }

    private fun probeNode(label: String) = probeNodes().firstOrNull {
        it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
    }

    private fun tapAt(x: Int, y: Int) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                check(uiAutomation.injectInputEvent(event, true)) { "Unable to inject probe tap" }
            } finally { event.recycle() }
        }
    }

    // COUI 的图标和文字可能是单独节点；实际点屏幕，避免 ACTION_CLICK 返回已派发却没触发目标。
    private fun tapProbe(label: String) {
        awaitProbe("Probe target missing: $label") { probeNode(label) != null }
        val target = bounds(checkNotNull(probeNode(label)))
        check(!target.isEmpty) { "Probe target has no visible bounds: $label" }
        tapAt(target.centerX(), target.centerY())
    }

    private fun saveProbeImage(directory: File, name: String) {
        val image = checkNotNull(uiAutomation.takeScreenshot())
        try {
            File(directory, "$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }

    private fun launchProbe(screen: String, dark: Boolean = false, configure: Intent.() -> Unit = {}): CouiUiProbeActivity =
        (startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("screen", screen).putExtra("dark", dark)
            .putExtra("font", if (dark) 1.3f else 1f).apply(configure)) as CouiUiProbeActivity).also { waitForIdleSync() }

    // Shared by inlineUpdate and updateNotes: URL factories can be installed only once per process.
    private val updateHttps by lazy { UpdateHttpsFixture().also { it.install() } }

    private class ControlledApk(val knownLength: Boolean) : java.io.InputStream() {
        val total = 1_048_576
        val delivered = java.util.concurrent.atomic.AtomicInteger()
        val closed = java.util.concurrent.atomic.AtomicBoolean()
        private val permitted = java.util.concurrent.atomic.AtomicInteger(total / 4)
        private val wake = java.util.concurrent.Semaphore(0)
        private val deadline by lazy { SystemClock.elapsedRealtime() + 45_000 }
        fun advanceToHalf() { permitted.set(total / 2); wake.release() }
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (true) {
                if (closed.get()) throw java.io.IOException("Isolated APK fixture closed")
                check(SystemClock.elapsedRealtime() < deadline) { "Isolated APK fixture exceeded 45 seconds" }
                val count = minOf(length, permitted.get() - delivered.get(), 16_384)
                if (count > 0) {
                    bytes.fill(0x5a.toByte(), offset, offset + count)
                    delivered.addAndGet(count)
                    return count
                }
                wake.tryAcquire(100, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }
        // No EOF, even after advancing: UI cancellation must precede APK verification/installation.
        override fun close() { closed.set(true); wake.release() }
    }

    private class UpdateHttpsFixture {
        val manifest = java.util.concurrent.atomic.AtomicReference(ByteArray(0))
        val apk = java.util.concurrent.atomic.AtomicReference<ControlledApk?>(null)
        val apkUrls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val rejected = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val connections = java.util.concurrent.atomic.AtomicInteger()
        val selectedUrl = "https://raw.githubusercontent.com/lswlc33/zeeho-3d-models/main/app/zhbnext.apk"
        fun install() {
            java.net.URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "https" && protocol != "http") null else object : java.net.URLStreamHandler() {
                    override fun openConnection(url: java.net.URL): java.net.URLConnection {
                        val allowedHosts = setOf("raw.githubusercontent.com", "lswlc33.github.io", "ghfast.top",
                            "gh-proxy.com", "cdn.jsdelivr.net", "zhb.xn--fiqz59cpva341l.top")
                        val accepted = url.protocol == "https" && url.host in allowedHosts && connections.incrementAndGet() <= 64
                        val stream: java.io.InputStream
                        val size: Long
                        when {
                            accepted && url.path.endsWith("/app/version3.json") -> {
                                val bytes = manifest.get(); stream = java.io.ByteArrayInputStream(bytes); size = bytes.size.toLong()
                            }
                            accepted && url.path.endsWith("/app/notices.json") -> {
                                val bytes = "{\"notice\":{}}".toByteArray(Charsets.UTF_8)
                                stream = java.io.ByteArrayInputStream(bytes); size = bytes.size.toLong()
                            }
                            accepted && url.path.endsWith("/app/zhbnext.apk") -> {
                                apkUrls.add(url.toString())
                                val pending = apk.get()
                                if (url.toString() != selectedUrl || pending == null) {
                                    rejected.add("unexpected APK source or unarmed transfer")
                                    throw java.io.IOException("Isolated fixture rejects this APK request")
                                }
                                stream = pending; size = if (pending.knownLength) pending.total.toLong() else -1L
                            }
                            else -> {
                                rejected.add("unexpected protocol/host/path or request limit")
                                throw java.io.IOException("Isolated fixture rejects all other requests")
                            }
                        }
                        return object : java.net.HttpURLConnection(url) {
                            override fun connect() {}
                            override fun disconnect() { stream.close() }
                            override fun usingProxy() = false
                            override fun getResponseCode() = 200
                            override fun getContentLengthLong() = size
                            override fun getContentLength() = size.toInt()
                            override fun getInputStream() = stream
                        }
                    }
                }
            }
        }
        fun publish(packageName: String, code: Int, notes: String) {
            manifest.set(org.json.JSONObject().put("versionCode", code).put("versionName", "Synthetic update")
                .put("packageName", packageName).put("notes", notes).toString().toByteArray(Charsets.UTF_8))
        }
        fun assertBounded() { check(rejected.isEmpty()) { "Unexpected request blocked by isolated HTTPS fixture: $rejected" } }
    }

    private fun scrollToProbe(label: String) {
        repeat(12) {
            if (probeNode(label) != null) return
            val window = bounds(checkNotNull(uiAutomation.rootInActiveWindow))
            val x = window.centerX()
            android.os.ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand(
                "input swipe $x ${window.top + window.height() * 3 / 4} $x ${window.top + window.height() * 7 / 20} 420",
            )).use { it.readBytes() }
            Thread.sleep(180); waitForIdleSync()
        }
        check(probeNode(label) != null) { "Scrolled target missing: $label" }
    }

    private fun controlBounds(label: String): Rect {
        var node = checkNotNull(probeNode(label)) { "Control missing: $label" }
        repeat(5) {
            if (node.isClickable || node.rangeInfo != null) return bounds(node)
            node = node.parent ?: return bounds(node)
        }
        return bounds(node)
    }

    private fun assertStackedUpdate(progressLabel: String, cancelLabel: String, notesLabel: String, density: Float,
        expectedWidth: Float? = null) {
        // COUI fling keeps moving after the input command and looper become idle.
        // Compare one settled layout rather than positions sampled from different animation frames.
        var snapshot: List<Rect>? = null
        var stable = 0
        awaitProbe("Inline update layout did not settle", 5_000) {
            val next = listOf(bounds(checkNotNull(probeNode(progressLabel))),
                controlBounds(cancelLabel), bounds(checkNotNull(probeNode(notesLabel))))
            stable = if (next == snapshot) stable + 1 else 0
            snapshot = next
            Thread.sleep(100)
            stable >= 2
        }
        val (progress, cancel, notes) = checkNotNull(snapshot)
        val tolerance = (3 * density).toInt().coerceAtLeast(2)
        check(progress.height() >= (47 * density).toInt()) { "Progress capsule is below 48dp: $progress" }
        check(kotlin.math.abs(progress.left - cancel.left) <= tolerance && kotlin.math.abs(progress.right - cancel.right) <= tolerance) {
            "Progress and secondary cancel are not the same full width: $progress / $cancel"
        }
        expectedWidth?.let { check(kotlin.math.abs(progress.width() - it) <= tolerance) { "Progress is not full content width: $progress / $it" } }
        check(progress.bottom <= cancel.top && cancel.bottom <= notes.top) { "Expected progress, cancel, then inline notes: $progress / $cancel / $notes" }
    }

    /** Real production host/parser/downloader/singleton poller; only transport is bounded and offline. */
    private fun inlineUpdate(directory: File): Int {
        check(BuildConfig.DEBUG && targetContext.packageName.endsWith(".uiprobe"))
        val saved = CouiAccountStorage(targetContext).load()
        check(saved.accounts.isEmpty() && saved.selectedVin.isEmpty() && saved.vehicles.orEmpty().isEmpty()) {
            "inlineUpdate requires a clean, account-free isolated package; never clear an existing account store"
        }
        val session = NativeStore.snapshot(targetContext)
        check(session.token.isEmpty() && session.vehicleToken.isEmpty() && session.vin.isEmpty()) { "Native account/vehicle session must be empty" }
        val fixture = updateHttps
        targetContext.getSharedPreferences("coui_welcome", 0).edit()
            .putString("accepted_install", startupInstallStamp(targetContext)).commit()
        targetContext.getSharedPreferences("coui_ui", 0).edit().putString("theme_mode", "light").commit()
        val line = UpdateChecker.softwareLine(targetContext)
        val epoch = RemoteSources.lineEpoch()
        val notes = "Synthetic bounded APK transfer.\nNo real account, vehicle or installer."
        fixture.publish(targetContext.packageName, BuildConfig.VERSION_CODE + 7, notes)
        val installAttempts = java.util.concurrent.atomic.AtomicInteger()
        val installMonitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action in setOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE,
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) {
                    installAttempts.incrementAndGet()
                    return Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null)
                }
                return null
            }
        }
        addMonitor(installMonitor)
        fun launchMain(): CouiMainActivity = (startActivitySync(Intent(targetContext, CouiMainActivity::class.java)
            .setAction(Intent.ACTION_MAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as CouiMainActivity).also { main ->
            waitForIdleSync()
            try {
                awaitProbe("Real main navigation did not settle", 10_000) { probeNode(main.getString(R.string.coui_me)) != null }
            } catch (failure: Throwable) {
                saveProbeImage(directory, "inline-update-main-not-ready")
                throw IllegalStateException("Real main not ready: " + probeNodes().filter { it.isVisibleToUser }
                    .mapNotNull { node -> node.text?.toString()?.takeIf(String::isNotBlank) }.take(24), failure)
            }
        }
        fun openMyPage(main: CouiMainActivity) {
            val label = main.getString(R.string.coui_me)
            awaitProbe("My navigation label is not ready", 5_000) { probeNode(label) != null }
            var node = checkNotNull(probeNode(label))
            repeat(6) { if (!node.isClickable) node = checkNotNull(node.parent) }
            check(node.isClickable) { "My navigation tab is not actionable" }
            val target = bounds(node)
            tapAt(target.centerX(), target.centerY())
            awaitProbe("My destination did not replace the Home page", 8_000) {
                probeNodes().count { it.isVisibleToUser && it.text?.toString() == label } >= 2 &&
                    probeNode(main.getString(R.string.cuu_home_available)) == null
            }
            waitForIdleSync()
        }
        var captures = 0
        try {
            // Prepare a saved non-default source through the production API, before creating the real host.
            // Source-picker appearance is covered separately; this fixture tests transfer/state ownership.
            check(UpdateChecker.setPreferredApkSource(targetContext, "raw"))
            check(UpdateChecker.preferredApkSource(targetContext) == "raw")
            check(UpdateChecker.softwareLine(targetContext) == line && RemoteSources.lineEpoch() == epoch) { "APK source selection changed manifest line/epoch" }
            for (known in listOf(true, false)) {
                fixture.publish(targetContext.packageName, BuildConfig.VERSION_CODE + if (known) 8 else 9, notes)
                val transfer = ControlledApk(known)
                fixture.apk.set(transfer)
                val main = launchMain()
                try {
                    val update = main.getString(R.string.cuu_home_update)
                    val cancel = main.getString(R.string.cuu_cancel_download)
                    val heading = main.getString(R.string.cuu_notes)
                    awaitProbe("Real main activity did not show startup update", 10_000) { probeNode(update) != null }
                    val root = checkNotNull(uiAutomation.rootInActiveWindow)
                    val windowId = root.windowId
                    fun sameWindow() {
                        val active = checkNotNull(uiAutomation.rootInActiveWindow)
                        check(active.windowId == windowId && active.packageName?.toString() == targetContext.packageName) {
                            "Download opened a picker, notes dialog, progress dialog or external activity"
                        }
                        check(probeNode(main.getString(R.string.update_action_copy)) == null &&
                            probeNode(main.getString(R.string.cuu_route_cloudflare)) == null) { "Unexpected download-source dialog" }
                    }
                    val requestCount = fixture.apkUrls.size
                    tapProbe(update)
                    val first = if (known) main.getString(R.string.cuu_downloading_percent, 25) else main.getString(R.string.cuu_busy)
                    awaitProbe("Home update did not directly reach the selected bounded APK stream", 10_000) {
                        fixture.apkUrls.size == requestCount + 1 && transfer.delivered.get() == transfer.total / 4 && probeNode(first) != null
                    }
                    sameWindow()
                    check(fixture.apkUrls.last() == fixture.selectedUrl) { "Saved non-default APK URL was ignored" }
                    check(probeNode(notes) != null) { "Home download omitted current manifest notes" }
                    assertStackedUpdate(first, cancel, heading, main.resources.displayMetrics.density)
                    if (known) {
                        val range = checkNotNull(probeNode(first)?.rangeInfo) { "Known progress has no accessibility range" }
                        check(kotlin.math.abs(range.current - 0.25f) < 0.01f)
                        transfer.advanceToHalf()
                    } else {
                        check(probeNode(first)?.rangeInfo == null) { "Unknown progress exposes a fake fraction" }
                        check(probeNodes().none { it.isVisibleToUser && (it.text?.contains('%') == true || it.contentDescription?.contains('%') == true) }) {
                            "Unknown download displayed a fabricated percentage"
                        }
                    }
                    val second = if (known) main.getString(R.string.cuu_downloading_percent, 50) else first
                    awaitProbe("Byte-driven progress was not rendered", 5_000) { probeNode(second) != null }
                    sameWindow()
                    saveProbeImage(directory, "inline-update-home-${if (known) "known" else "unknown"}"); captures++
                    openMyPage(main)
                    scrollToProbe(cancel)
                    scrollToProbe(notes)
                    awaitProbe("My page did not share the active progress and retained notes", 5_000) {
                        probeNode(second) != null && probeNode(notes) != null && probeNode(heading) != null
                    }
                    sameWindow()
                    assertStackedUpdate(second, cancel, heading, main.resources.displayMetrics.density)
                    if (known) check(kotlin.math.abs(checkNotNull(probeNode(second)?.rangeInfo).current - 0.5f) < 0.01f)
                    saveProbeImage(directory, "inline-update-my-${if (known) "known" else "unknown"}"); captures++
                    tapProbe(cancel)
                    awaitProbe("Cancel did not close the stream and release the real updater", 5_000) {
                        transfer.closed.get() && UpdateChecker.composeDownloadGeneration(main) == 0 && probeNode(cancel) == null
                    }
                    check(transfer.delivered.get() < transfer.total) { "Fixture unexpectedly completed an APK" }
                    check(probeNode(notes) != null && probeNode(heading) != null) { "Cancellation lost this release's inline notes" }
                    check(fixture.apkUrls.size == requestCount + 1) { "Cancellation retried or switched download source" }
                    check(installAttempts.get() == 0) { "Updater attempted an installer or install-permission activity" }
                    sameWindow()
                    saveProbeImage(directory, "inline-update-cancelled-${if (known) "known" else "unknown"}"); captures++
                } catch (failure: Throwable) {
                    saveProbeImage(directory, "inline-update-transfer-failure-${if (known) "known" else "unknown"}")
                    throw failure
                } finally {
                    runOnMainSync { UpdateChecker.composeCancelDownload(main); main.finish() }
                    transfer.close(); fixture.apk.set(null); waitForIdleSync()
                }
            }
            fixture.assertBounded()
            check(CouiAccountStorage(targetContext).load().accounts.isEmpty())
            sendStatus(0, Bundle().apply { putString("stream", "PASS inlineUpdate: real CouiMainActivity; saved raw URL; byte-driven 25/50 and unknown; shared My notes; cancel before EOF; no installer; HTTPS fixture only") })
        } finally { removeMonitor(installMonitor); fixture.apk.getAndSet(null)?.close() }
        return captures
    }

    /** Layout evidence only: real reusable components, not a download/host acceptance test. */
    private fun updateLayout(directory: File): Int {
        var captures = 0
        for (dark in listOf(false, true)) for (font in listOf(1f, 1.3f)) for (progress in listOf(0.43f, -1f, 1f)) {
            val page = launchProbe("update_inline_layout", dark) {
                putExtra("font", font); putExtra("widthDp", 320); putExtra("progress", progress)
            }
            try {
                val label = if (progress < 0) page.probeText(R.string.cuu_busy) else page.getString(R.string.cuu_downloading_percent, (progress * 100).toInt())
                val cancel = page.probeText(R.string.cuu_cancel_download)
                val heading = page.probeText(R.string.cuu_notes)
                awaitProbe("Static inline component layout missing") { page.updateLayoutBounds != null && probeNode(label) != null && probeNode(heading) != null }
                val density = page.resources.displayMetrics.density
                val width = checkNotNull(page.updateLayoutBounds).width()
                check(kotlin.math.abs(width / density - 320f) < 2f) { "Layout matrix requires a screen at least 320dp wide" }
                assertStackedUpdate(label, cancel, heading, density, width - 72 * density)
                val state = probeNode(label)?.rangeInfo
                if (progress < 0) check(state == null && !label.contains('%')) else
                    check(state != null && kotlin.math.abs(state.current - progress) < 0.01f)
                saveProbeImage(directory, "update-layout-320-${if (dark) "dark" else "light"}-font$font-progress$progress"); captures++
                tapProbe(cancel)
                awaitProbe("Static cancel callback did not fire") { page.dialogResult == true }
            } finally { runOnMainSync { page.finish() } }
        }
        sendStatus(0, Bundle().apply { putString("stream", "PASS updateLayout: static real components only; 320dp; light/dark; font 1.0/1.3; 43%, unknown, 100%; stacked full-width controls") })
        return captures
    }

    private fun updateNotes(directory: File): Int {
        val fixture = updateHttps
        val notes = "Synthetic release note one.\nSynthetic release note two.\nSynthetic release note three."
        for (hasUpdate in listOf(false, true)) for (dark in listOf(false, true)) {
            fixture.publish(targetContext.packageName, BuildConfig.VERSION_CODE + if (hasUpdate) 1 else 0, notes)
            val page = launchProbe("update", dark)
            try {
                val checkLabel = page.probeText(R.string.cuu_check)
                val idleWidth = controlBounds(checkLabel).width()
                val expectedWidth = page.resources.displayMetrics.widthPixels - 72 * page.resources.displayMetrics.density
                check(kotlin.math.abs(idleWidth - expectedWidth) < 4 * page.resources.displayMetrics.density) { "Idle check is not full width" }
                tapProbe(checkLabel)
                val action = if (hasUpdate) R.string.cuu_download else R.string.cuu_latest
                awaitProbe("Fixture update check did not finish", 10_000) { probeNode(page.probeText(action)) != null }
                if (hasUpdate) check(kotlin.math.abs(controlBounds(page.probeText(action)).width() - idleWidth) < 4) { "Download-ready action is not full width" }
                scrollToProbe(notes)
                check(probeNode(page.probeText(R.string.cuu_notes)) != null) { "Inline release-notes heading missing" }
                saveProbeImage(directory, "update-notes-${if (hasUpdate) "new" else "latest"}-${if (dark) "dark-large" else "light"}")
            } finally { runOnMainSync { page.finish() } }
        }
        fixture.assertBounded()
        return 4
    }

    private fun navigationFeedback(directory: File): Int {
        val message = "Offline navigation feedback"
        val page = launchProbe("navigation") { putExtra("empty", true); putExtra("feedback", message) }
        try {
            val tab = page.probeText(R.string.coui_settings)
            awaitProbe("Feedback or navigation is missing") { probeNode(message) != null && probeNode(tab) != null }
            val feedback = bounds(checkNotNull(probeNode(message)))
            val navigation = bounds(checkNotNull(probeNode(tab)))
            check(feedback.bottom < navigation.top) { "Feedback overlaps navigation: $feedback vs $navigation" }
            tapAt(navigation.centerX(), navigation.centerY())
            awaitProbe("Navigation tap blocked by feedback") { probeNode(page.probeText(R.string.cv_no_vehicle)) != null }
            saveProbeImage(directory, "navigation-feedback")
        } finally { runOnMainSync { page.finish() } }
        return 1
    }

    private fun messageSheet(directory: File): Int {
        val user = "ui_messages_${SystemClock.elapsedRealtime()}"
        fun open(name: String) = launchProbe("navigation") {
            putExtra("messageCount", 3)
            putExtra("messageFixtureUser", name)
        }
        val page = open(user)
        val openSheet = { tapProbe(page.probeText(R.string.home_topbar_messages)) }
        val unread = page.probeText(R.string.home_msg_unread_row)
        val read = page.probeText(R.string.home_msg_read_row)
        val confirm = page.probeText(R.string.coui_confirm)
        fun hasBoth() = probeNode(read) != null && probeNode(unread) != null
        try {
            openSheet()
            awaitProbe("Read / unread rows are not distinct", 7000) { hasBoth() }
            check(probeNode(page.probeText(R.string.cs_notify_history)) == null)
            saveProbeImage(directory, "vehicle-messages")
            tapProbe("Offline message 1")
            awaitProbe("Plain message did not open") { probeNode("Offline details 1") != null && probeNode(confirm) != null }
            saveProbeImage(directory, "vehicle-message-text")
            tapProbe(confirm)
            awaitProbe("Confirm should dismiss only the dialog") { probeNode("Offline details 1") == null && hasBoth() }
            tapProbe("Offline message 2")
            awaitProbe("Image message or its image did not appear") {
                probeNode("Offline details 2") != null && probeNodes().any { it.contentDescription?.toString() == "Offline message 2" } && probeNode(confirm) != null
            }
            saveProbeImage(directory, "vehicle-message-guide")
            tapProbe(confirm)
            awaitProbe("Opening the unread message did not clear its unread label") { probeNode("Offline details 2") == null && !hasBoth() }
        } finally { runOnMainSync { page.finish() } }
        for ((name, expectedUnread) in listOf(user to false, "$user-other" to true)) {
            val reopened = open(name)
            try {
                tapProbe(reopened.probeText(R.string.home_topbar_messages))
                awaitProbe("Single-message read state leaked or was lost on reopen", 7000) {
                    probeNode("Offline message 2") != null && (probeNode(unread) != null) == expectedUnread
                }
            } finally { runOnMainSync { reopened.finish() } }
        }
        return 3
    }

    private fun rideNavigation(directory: File): Int {
        val page = launchProbe("navigation") { putExtra("rideFixture", true) }
        try {
            tapProbe(page.probeText(R.string.home_recent_ride))
            val month = page.probeText(R.string.ch_ride_title)
            val day = java.time.LocalDate.now().withDayOfMonth(1)
            val dayTitle = java.time.format.DateTimeFormatter.ofPattern("MM.dd EEE").format(day)
            val tripList = page.probeText(R.string.ch_ride_trips)
            val track = page.probeText(R.string.rd_track)
            awaitProbe("Ride month did not load") { probeNode(month) != null }
            tapProbe(dayTitle)
            awaitProbe("Ride day should be a separate page") { probeNode(tripList) != null && probeNode(month) == null }
            saveProbeImage(directory, "ride-day-entry")
            tapProbe("08:00–08:12")
            awaitProbe("Ride track did not load in its own destination") { probeNode(track) != null && probeNode(tripList) == null }
            saveProbeImage(directory, "ride-trip-entry")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitProbe("System back did not restore the day page") { probeNode(tripList) != null && probeNode(track) == null }
            tapProbe(page.probeText(R.string.coui_back))
            awaitProbe("Toolbar back did not restore the month page") { probeNode(month) != null }
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitProbe("Month did not return to Home") { probeNode(page.probeText(R.string.coui_home)) != null }
        } finally { runOnMainSync { page.finish() } }
        return 2
    }

    private fun chargePanel(directory: File): Int {
        val page = launchProbe("charge_panel")
        try {
            val records = page.probeText(R.string.cb_records)
            val detail = page.probeText(R.string.cb_session)
            val back = page.probeText(R.string.cb_back_records)
            awaitProbe("Charge history did not open") { probeNode(records) != null }
            Thread.sleep(850) // 底部面板完成弹入后再取点击坐标。
            val row = probeNodes().first { it.text?.toString()?.contains("20% → 80%") == true }
            var target: AccessibilityNodeInfo? = row
            while (target != null && !target.isClickable) target = target.parent
            val tap = bounds(checkNotNull(target))
            tapAt(tap.centerX(), tap.centerY())
            try {
                awaitProbe("Charge detail did not expose header back") { probeNode(back) != null && probeNode(detail) != null }
            } catch (failure: IllegalStateException) {
                saveProbeImage(directory, "charge-history-header-failed")
                throw IllegalStateException("${failure.message}: ${probeNodes().mapNotNull { it.text ?: it.contentDescription }.take(25)}", failure)
            }
            check(bounds(checkNotNull(probeNode(back))).intersect(bounds(checkNotNull(probeNode(detail))).apply {
                left = 0; right = page.resources.displayMetrics.widthPixels
            })) { "Charge back and title are not aligned" }
            saveProbeImage(directory, "charge-history-header-back")
            tapProbe(back)
            awaitProbe("Header back did not restore charge history") { probeNode(records) != null && probeNode(detail) == null }
        } finally { runOnMainSync { page.finish() } }
        return 1
    }

    private fun mapGestures(directory: File): Int {
        val sources = listOf(CouiMapProvider.AMAP2, CouiMapProvider.AMAP, CouiMapProvider.normalize("tianditu")).distinct()
        for (provider in sources) {
            val page = launchProbe("big_map") { putExtra("mapProvider", provider) }
            try {
                val height = page.resources.displayMetrics.heightPixels
                fun marker() = mapMarkerPixels()
                awaitProbe("Missing synthetic vehicle marker for $provider") { marker() != null }
                val initial = checkNotNull(marker())
                val x = initial.x
                val y = initial.y - height / 12
                val dragStarted = SystemClock.uptimeMillis()
                fun dragEvent(action: Int, position: Int) {
                    val event = MotionEvent.obtain(dragStarted, SystemClock.uptimeMillis(), action, position.toFloat(), y.toFloat(), 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    try { check(uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                dragEvent(MotionEvent.ACTION_DOWN, x)
                for (step in 1..10) {
                    Thread.sleep(24)
                    dragEvent(MotionEvent.ACTION_MOVE, x + 15 * step)
                }
                dragEvent(MotionEvent.ACTION_UP, x + 150)
                Thread.sleep(400)
                val before = checkNotNull(marker())
                if (before.x < x + 60) {
                    saveProbeImage(directory, "map-drag-failed-$provider")
                    error("Map drag was lost for $provider; marker $initial to $before, input ($x, $y)")
                }
                pinchAt(before.x - 115, y, 35, 72)
                awaitProbe("Map pinch did not move the off-center marker for $provider") {
                    (marker()?.x ?: 0) > before.x + 35
                }
                saveProbeImage(directory, "map-gestures-$provider")
            } finally { runOnMainSync { page.finish() } }
        }
        return sources.size
    }

    private fun mapMarkerPixels(): android.graphics.Point? {
        val image = uiAutomation.takeScreenshot() ?: return null
        try {
            val row = IntArray(image.width)
            var count = 0
            var totalX = 0
            var totalY = 0
            for (y in image.height / 3 until image.height * 2 / 3) {
                image.getPixels(row, 0, image.width, 0, y, image.width, 1)
                row.forEachIndexed { x, pixel ->
                    if (pixel and 0xFFFFFF == 0x16A34A) {
                        count++
                        totalX += x
                        totalY += y
                    }
                }
            }
            return if (count >= 8) android.graphics.Point(totalX / count, totalY / count) else null
        } finally { image.recycle() }
    }

    private fun pinchAt(x: Int, y: Int, start: Int, end: Int) {
        val time = SystemClock.uptimeMillis()
        val properties = Array(2) { index -> MotionEvent.PointerProperties().apply {
            id = index
            toolType = MotionEvent.TOOL_TYPE_FINGER
        } }
        fun inject(action: Int, count: Int, distance: Int) {
            val coordinates = Array(count) { index -> MotionEvent.PointerCoords().apply {
                this.x = (x + if (index == 0) -distance else distance).toFloat()
                this.y = y.toFloat()
                pressure = 1f
                size = 1f
            } }
            val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, count, properties, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        inject(MotionEvent.ACTION_DOWN, 1, start)
        inject(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, start)
        for (step in 1..10) {
            Thread.sleep(24)
            inject(MotionEvent.ACTION_MOVE, 2, start + (end - start) * step / 10)
        }
        inject(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, end)
        inject(MotionEvent.ACTION_UP, 1, end)
    }

    private fun profileCards(directory: File): Int {
        val page = launchProbe("profile")
        try {
            val labels = listOf(R.string.me_bg_guard, R.string.me_bg_tasks, R.string.me_bg_notify).map(page::probeText)
            val metrics = page.resources.displayMetrics
            repeat(4) {
                if (labels.any { probeNode(it) == null }) {
                    val x = metrics.widthPixels / 2
                    val height = metrics.heightPixels
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        uiAutomation.executeShellCommand("input swipe $x ${height * 4 / 5} $x ${height * 41 / 100} 480"),
                    ).use { it.readBytes() }
                    Thread.sleep(250)
                }
            }
            val status = page.probeText(R.string.cf_unknown)
            val statusBounds = probeNodes().filter { it.isVisibleToUser && it.text?.toString() == status }.map(::bounds)
            for (label in labels) {
                val row = bounds(checkNotNull(probeNode(label)) { "Missing background task: $label" })
                check(statusBounds.any { it.left > row.right && it.top < row.bottom && it.bottom > row.top }) {
                    "Background task has no trailing status: $label"
                }
            }
            val label = bounds(checkNotNull(probeNode(page.probeText(R.string.coui_vin))))
            val vin = CouiDemo.read(page).selectedVin
            val value = bounds(checkNotNull(probeNode(vin)))
            check(value.left > label.right && value.top < label.bottom && value.bottom > label.top) { "VIN is not right-aligned" }
            tapProbe(page.probeText(R.string.me_vehicle_props))
            check(probeNode(vin) != null && probeNode(page.probeText(R.string.coui_back)) == null) { "Vehicle properties opened another page" }
            saveProbeImage(directory, "profile-cards")
        } finally { runOnMainSync { page.finish() } }
        return 1
    }

    private fun startupUpdate(directory: File): Int {
        var captures = 0
        for (dark in listOf(false, true)) {
            val page = launchProbe("home_update", dark) { putExtra("empty", true) }
            try {
                val message = page.probeText(R.string.cuu_home_available)
                val button = page.probeText(R.string.cuu_home_update)
                awaitProbe("Startup tip absent without an account") { probeNode(message) != null && probeNode(button) != null }
                val emptyState = bounds(checkNotNull(probeNode(page.probeText(R.string.home_no_account))))
                check(bounds(checkNotNull(probeNode(message))).top > emptyState.bottom) { "Update tip displaced the home header" }
                saveProbeImage(directory, "followup-update-${if (dark) "dark" else "light"}"); captures++
                tapProbe("Close")
                awaitProbe("Startup tip did not dismiss") { probeNode(message) == null && probeNode(button) == null }
            } finally { runOnMainSync { page.finish() } }
        }
        return captures
    }

    private fun followup(directory: File): Int {
        var captures = 0
        val nav = launchProbe("navigation")
        try {
            val wallpaper = nav.probeText(R.string.cv_tool_wallpaper)
            val experiment = nav.probeText(R.string.cw_exp_entry)
            val meter = nav.probeText(R.string.cv_meter)
            tapProbe(nav.probeText(R.string.coui_settings))
            Thread.sleep(500)
            var expanded = false
            repeat(12) {
                if (probeNode(wallpaper) == null) {
                    if (!expanded && probeNode(meter) != null) {
                        tapProbe(meter)
                        expanded = true
                        Thread.sleep(350)
                        return@repeat
                    }
                    val metrics = nav.resources.displayMetrics
                    val x = metrics.widthPixels / 2
                    val h = metrics.heightPixels
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        uiAutomation.executeShellCommand("input swipe $x ${h * 3 / 4} $x ${h / 3} 460"),
                    ).use { it.readBytes() }
                    Thread.sleep(250)
                }
            }
            tapProbe(wallpaper)
            for (systemBack in listOf(true, false)) {
                tapProbe(experiment)
                val canvas = nav.probeText(R.string.cwp_canvas)
                awaitProbe("Experimental wallpaper did not open") { probeNode(canvas) != null }
                saveProbeImage(directory, "followup-wallpaper-${if (systemBack) "system" else "toolbar"}"); captures++
                if (systemBack) sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) else tapProbe(nav.probeText(R.string.coui_back))
                awaitProbe("Experimental wallpaper did not return to wallpaper tabs") {
                    probeNode(nav.probeText(R.string.cw_tab_mine)) != null && probeNode(canvas) == null
                }
            }
        } finally { runOnMainSync { nav.finish() } }
        return captures
    }

    private fun notificationsAccent(directory: File): Int {
        val page = launchProbe("navigation") { putExtra("empty", true) }
        try {
            tapProbe(page.probeText(R.string.home_topbar_messages))
            Thread.sleep(650); waitForIdleSync()
            awaitProbe("Messages not reachable from zero unread") {
                probeNode(page.probeText(R.string.cs_notify_history)) == null &&
                    probeNode(page.probeText(R.string.home_msg_refresh)) != null
            }
            saveProbeImage(directory, "home-zero-unread-messages")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            Thread.sleep(550); waitForIdleSync()
            tapProbe(page.probeText(R.string.home_topbar_theme))
            Thread.sleep(650); waitForIdleSync()
            val prefs = page.getSharedPreferences("coui_ui", 0)
            val key = prefs.getString("accent", "blue") ?: "blue"
            val label = accentPresets.firstOrNull { it.first == key } ?: accentPresets.first()
            tapProbe(page.probeText(label.second))
            val next = if (key == "cyan") "blue" else "cyan"
            val nextLabel = page.probeText(accentPresets.first { it.first == next }.second)
            awaitProbe("Accent menu did not open") { probeNode(nextLabel) != null }
            Thread.sleep(400); waitForIdleSync()
            saveProbeImage(directory, "accent-menu")
            tapProbe(nextLabel)
            awaitProbe("Accent was not saved") { prefs.getString("accent", "") == next }
            return 2
        } finally { runOnMainSync { page.finish() } }
    }

    private fun systemDialogs(directory: File): Int {
        var captures = 0
        for (dark in listOf(false, true)) {
            val suffix = if (dark) "dark" else "light"
            val welcome = launchProbe("welcome", dark)
            try {
                val intro = welcome.probeText(R.string.cuu_welcome_body)
                val confirm = welcome.probeText(R.string.cuu_welcome_continue)
                awaitProbe("User statement is missing") { probeNode(intro) != null && probeNode(confirm) != null }
                for (permission in listOf(
                    R.string.cuu_permission_network, R.string.cuu_permission_nearby,
                    R.string.cuu_permission_location, R.string.cuu_permission_notifications,
                    R.string.cuu_permission_projection, R.string.cuu_permission_microphone,
                )) {
                    check(probeNode(welcome.probeText(permission)) == null) {
                        "Permission details are absent from the declaration"
                    }
                }
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                tapAt(welcome.resources.displayMetrics.widthPixels / 2, 32)
                check(probeNode(confirm) != null && welcome.dialogResult == null) { "Welcome can be skipped" }
                saveProbeImage(directory, "system-welcome-$suffix"); captures++
                tapProbe(confirm)
                awaitProbe("User statement did not confirm") { welcome.dialogResult == true }
            } finally { runOnMainSync { welcome.finish() } }
            val longTitle = "离线合成公告标题：验证大字体下的多行排版，以及长标题尾部仍然可以完整阅读"
            val notice = launchProbe("announcement", dark) {
                if (dark) {
                    putExtra("noticeTitle", longTitle)
                    putExtra("noticeText", "离线合成正文，用于验证长内容滚动时，取消和确认按钮仍然可见。".repeat(30))
                }
            }
            try {
                val remember = notice.probeText(R.string.cuu_notice_remember)
                val confirm = notice.probeText(R.string.cuu_notice_done)
                val cancel = notice.probeText(android.R.string.cancel)
                awaitProbe("Announcement checkbox or actions missing") {
                    probeNode(remember) != null && probeNode(confirm) != null && probeNode(cancel) != null
                }
                tapAt(notice.resources.displayMetrics.widthPixels / 2, 32)
                check(probeNode(remember) != null && notice.dialogResult == null) { "Outside tap dismissed announcement" }
                val cancelBounds = bounds(checkNotNull(probeNode(cancel)))
                val confirmBounds = bounds(checkNotNull(probeNode(confirm)))
                val navigation = WindowInsetsCompat.toWindowInsetsCompat(
                    checkNotNull(notice.window.decorView.rootWindowInsets),
                ).getInsets(WindowInsetsCompat.Type.navigationBars())
                val safeBounds = Rect(navigation.left, navigation.top,
                    notice.resources.displayMetrics.widthPixels - navigation.right,
                    notice.resources.displayMetrics.heightPixels - navigation.bottom)
                check(safeBounds.contains(cancelBounds) && safeBounds.contains(confirmBounds)) {
                    "Announcement footer overlaps navigation bars: $cancelBounds / $confirmBounds / $safeBounds"
                }
                if (dark) {
                    val titleBounds = bounds(checkNotNull(probeNode(longTitle)))
                    check(titleBounds.height() > confirmBounds.height()) { "Long announcement title did not wrap" }
                }
                check(if (cancelBounds.bottom > confirmBounds.top && confirmBounds.bottom > cancelBounds.top)
                    cancelBounds.right <= confirmBounds.left else confirmBounds.bottom <= cancelBounds.top) {
                    "Announcement actions must put Cancel before the trailing Main action: $cancelBounds / $confirmBounds"
                }
                tapProbe(remember)
                saveProbeImage(directory, "system-notice-$suffix"); captures++
                tapProbe(confirm)
                awaitProbe("Announcement did not return the checkbox selection") { notice.dialogResult == true }
            } finally { runOnMainSync { notice.finish() } }
            for (cancelByBack in listOf(false, true)) {
                val dismissed = launchProbe("announcement", dark)
                try {
                    val remember = dismissed.probeText(R.string.cuu_notice_remember)
                    awaitProbe("Announcement dismissal probe missing") { probeNode(remember) != null }
                    tapProbe(remember)
                    if (cancelByBack) sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    else tapProbe(dismissed.probeText(android.R.string.cancel))
                    awaitProbe("Announcement did not close through Cancel/Back") { probeNode(remember) == null }
                    check(dismissed.dialogResult == null) { "Cancel/Back committed announcement preference" }
                } finally { runOnMainSync { dismissed.finish() } }
            }

            targetContext.getSharedPreferences("coui_update", android.content.Context.MODE_PRIVATE).edit().clear().commit()
            val line = launchProbe("update", dark)
            try {
                val sources = listOf(
                    R.string.cuu_route_cloudflare, R.string.cuu_route_github_file, R.string.cuu_route_github_page,
                    R.string.cuu_route_ghfast, R.string.cuu_route_ghproxy, R.string.cuu_route_jsdelivr,
                ).map(line::probeText)
                tapProbe(line.probeText(R.string.cuu_source))
                awaitProbe("Update source list did not show every flat route") {
                    sources.all { probeNode(it) != null }
                }
                // COUI also exposes a decorative RadioButton child without checkable state.
                val radios = probeNodes().filter {
                    it.isVisibleToUser && it.isCheckable && it.className?.toString()?.endsWith("RadioButton") == true
                }
                saveProbeImage(directory, "system-update-sources-$suffix"); captures++
                check(radios.size == sources.size && radios.first().isChecked && radios.drop(1).none { it.isChecked }) {
                    "Cloudflare must be the only initially selected update source; states=${radios.map { it.isChecked }}"
                }
                val sourceTops = sources.map { bounds(checkNotNull(probeNode(it))).top }
                check(sourceTops.zipWithNext().all { (first, second) -> first < second }) {
                    "Update sources must keep Cloudflare, official files, then mirrors in visual order"
                }
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                awaitProbe("Update source list did not close") { probeNode(sources[1]) == null }
            } finally { runOnMainSync { line.finish() } }

            val progress = launchProbe("update_progress", dark)
            try {
                awaitProbe("Download progress not rendered") { probeNode("已下载 43%") != null }
                saveProbeImage(directory, "system-update-progress-$suffix"); captures++
                tapProbe(progress.probeText(android.R.string.cancel))
                awaitProbe("Download cancellation not delivered") { progress.dialogResult == true }
            } finally { runOnMainSync { progress.finish() } }
        }
        return captures
    }

    private fun layoutNavigation(directory: File): Int {
        var captures = 0
        fun capture(name: String) {
            Thread.sleep(450); waitForIdleSync()
            saveProbeImage(directory, "layout2-$name"); captures++
            File(directory, "layout2-$name.txt").writeText(probeNodes().joinToString("\n") {
                "${it.text} | ${it.contentDescription} | ${bounds(it)}"
            })
        }
        for (dark in listOf(false, true)) for (tires in listOf(false, true)) {
            val activity = launchProbe("home", dark) {
                putExtra("polish", true); putExtra("icons", 0); putExtra("tires", tires)
                putExtra("location", true); putExtra("layoutFixture", true)
            }
            try {
                capture("hero-${if (dark) "dark-large" else "light"}-${if (tires) "tires" else "plain"}")
                val nodes = probeNodes()
                val tireNodes = nodes.filter { it.text?.toString() == "bar" }
                check(tireNodes.size == if (tires) 2 else 0) { "Unexpected tire readings" }
                if (tires) {
                    val readings = nodes.filter { it.text?.toString() == "82.8" || it.contentDescription?.toString() == "68" }
                    check(readings.size >= 2 && readings.maxOf { bounds(it).bottom } < tireNodes.minOf { bounds(it).top }) {
                        "Hero main readings overlap tires"
                    }
                }
                val labels = listOf(R.string.home_location, R.string.home_recent_ride).map(activity::probeText)
                val headers = labels.map { label -> bounds(checkNotNull(probeNode(label)) { "Card header missing: $label" }) }
                check(headers[0].top == headers[1].top && headers[0].bottom == headers[1].bottom) { "Card titles not aligned" }
                fun cardOf(node: AccessibilityNodeInfo, header: Rect): Rect {
                    var current = node.parent
                    while (current != null) {
                        val area = bounds(current)
                        if (current.isClickable && area.height() > header.height() * 3) return area
                        current = current.parent
                    }
                    error("Home card container missing")
                }
                val cards = labels.zip(headers) { label, header -> cardOf(checkNotNull(probeNode(label)), header) }
                check(cards[0].top == cards[1].top && cards[0].bottom == cards[1].bottom) { "Home cards not equal in height" }
                val expectedSuffix = "第128号停车位"
                // 缺坐标时占位图和底部地址都带同一文案；只核对位置最靠下的地址行。
                val address = nodes.filter { it.text?.toString()?.endsWith(expectedSuffix) == true }
                    .maxByOrNull { bounds(it).top } ?: error("Long synthetic address missing")
                check(bounds(address).height() < 80) { "Address wrapped to multiple lines" }
                check(probeNode(activity.probeText(R.string.home_avg_speed)) != null && probeNode("km/h") == null) { "Home ride unit was not removed" }
            } finally { runOnMainSync { activity.finish() } }
        }
        val navigation = launchProbe("navigation")
        try {
            val task = navigation.probeText(R.string.cat_task_title)
            val settings = navigation.probeText(R.string.cu_automation)
            val notices = navigation.probeText(R.string.cbs_notifications_title)
            val tapBack = navigation.probeText(R.string.coui_back)
            fun visible(label: String) = probeNode(label) != null
            tapProbe(navigation.probeText(R.string.coui_me))
            tapProbe(navigation.probeText(R.string.me_tasks))
            awaitProbe("Tasks did not open") { visible(task) }; capture("tasks")
            tapProbe(navigation.probeText(R.string.me_bg_tasks))
            awaitProbe("Task settings did not open") { visible(settings) }; capture("tasks-settings")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitProbe("System Back did not return from settings to tasks") { visible(task) && !visible(settings) }
            capture("returned-tasks")
            tapProbe(navigation.probeText(R.string.me_bg_notify))
            awaitProbe("Task notifications did not open") { visible(notices) }; capture("task-notifications")
            check(!visible(navigation.probeText(R.string.cbg_overlay))) { "Notifications page contains background protection" }
            tapProbe(tapBack)
            awaitProbe("Toolbar Back did not return from notifications to tasks") { visible(task) && !visible(notices) }
            capture("returned-tasks-from-notifications")
            sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitProbe("Tasks did not return to the original profile tab") { visible(navigation.probeText(R.string.me_tasks)) && !visible(task) }
            capture("returned-profile")
        } finally { runOnMainSync { navigation.finish() } }
        return captures
    }

    private fun authValidation(directory: File): Int {
        var captures = 0
        val accountFile = File(targetContext.filesDir, "coui_accounts_v1.json")
        val before = accountFile.takeIf(File::isFile)?.readBytes()
        fun checkNoWrite() {
            val after = accountFile.takeIf(File::isFile)?.readBytes()
            check(if (before == null) after == null else after != null && before.contentEquals(after)) {
                "Cancelled or timed-out requests changed the account store"
            }
        }
        fun submit() {
            // 这个 token 只在隔离进程内使用；绝不请求真实账号或服务端。
            val action = AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT
            awaitProbe("Token input missing") { probeNodes().any { it.isEditable && action in it.actionList } }
            val editor = probeNodes().first { it.isEditable && action in it.actionList }
            check(editor.performAction(action.id, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "OFFLINE_UI_FIXTURE_TOKEN")
            })) { "Could not set synthetic token" }
        }
        for (mode in listOf("button", "tab", "system-back", "toolbar-back", "timeout")) {
            val activity = launchProbe("auth_validation")
            try {
                val validate = activity.probeText(R.string.coui_verify_save)
                val cancel = activity.probeText(R.string.cauth_cancel)
                val form = activity.probeText(R.string.coui_add_account)
                submit()
                Thread.sleep(250)
                tapProbe(validate)
                awaitProbe("Progress or request not observed for $mode") {
                    probeNode(cancel) != null && activity.authVehicleRequests.get() == 1
                }
                saveProbeImage(directory, "auth-$mode-pending"); captures++
                when (mode) {
                    "button" -> {
                        tapProbe(cancel)
                        awaitProbe("Validation did not return to idle") { probeNode(validate) != null && probeNode(cancel) == null }
                    }
                    "tab" -> {
                        tapProbe(activity.probeText(R.string.coui_login_phone))
                        awaitProbe("Phone tab did not replace token form") { probeNode(activity.probeText(R.string.cat_phone_title)) != null }
                    }
                    "system-back" -> sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    "toolbar-back" -> tapProbe(activity.probeText(R.string.coui_back))
                    "timeout" -> awaitProbe("No timeout message or retry affordance", 12_000) {
                        probeNode(activity.probeText(R.string.cauth_timeout)) != null && probeNode(validate) != null
                    }
                }
                awaitProbe("Held vehicle request was not cancelled for $mode") { activity.authVehicleCancelled.get() == 1 }
                if (mode.endsWith("back")) {
                    awaitProbe("Leaving during validation did not close the account form") { activity.isFinishing && probeNode(form) == null }
                } else {
                    saveProbeImage(directory, "auth-$mode-result"); captures++
                }
                check(activity.authVehicleRequests.get() == 1) { "Repeated request without explicit retry" }
                checkNoWrite()
                sendStatus(0, Bundle().apply { putString("stream", "PASS auth $mode: cancelled transport; account store unchanged") })
            } finally { runOnMainSync { activity.finish() } }
        }
        return captures
    }
    private fun homePolish(directory: File): Int {
        var captures = 0
        fun nodes(): List<android.view.accessibility.AccessibilityNodeInfo> {
            val all = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            fun visit(node: android.view.accessibility.AccessibilityNodeInfo) {
                all += node
                for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
            }
            uiAutomation.rootInActiveWindow?.let(::visit)
            return all
        }
        fun click(label: String, contains: Boolean = false): Boolean {
            fun find() = nodes().firstOrNull { (if (contains) it.text?.toString()?.contains(label) == true else it.text?.toString() == label) || it.contentDescription?.toString() == label }
            var node = find()
            val deadline = android.os.SystemClock.uptimeMillis() + 2000
            while (node == null && android.os.SystemClock.uptimeMillis() < deadline) { Thread.sleep(100); node = find() }
            repeat(8) {
                val current = node ?: return false
                if (current.isClickable && current.isEnabled) return current.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                node = current.parent
            }
            return false
        }
        fun capture(name: String) {
            Thread.sleep(600); waitForIdleSync()
            val image = checkNotNull(uiAutomation.takeScreenshot())
            File(directory, "polish-$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
            image.recycle(); captures++
            val rows = nodes().map { node ->
                val bounds = android.graphics.Rect(); node.getBoundsInScreen(bounds)
                "${node.text?.toString().orEmpty()} | ${node.contentDescription?.toString().orEmpty()} | $bounds | click=${node.isClickable} scroll=${node.isScrollable}"
            }
            File(directory,"polish-$name.txt").writeText(rows.joinToString("\n"))
        }
        fun scroll(): Boolean {
            // 通过实际手势滚动主列表，避免把弹层退出期间的旧无障碍节点当作当前列表。
            val start = android.os.SystemClock.uptimeMillis()
            val image = checkNotNull(uiAutomation.takeScreenshot())
            val x = image.width * 0.5f; val from = image.height * 0.78f; val to = image.height * 0.32f
            image.recycle()
            for (step in 0..12) {
                val event = android.view.MotionEvent.obtain(start, start + step * 20L,
                    when(step) { 0 -> android.view.MotionEvent.ACTION_DOWN; 12 -> android.view.MotionEvent.ACTION_UP; else -> android.view.MotionEvent.ACTION_MOVE },
                    x, from + (to - from) * step / 12, 0)
                uiAutomation.injectInputEvent(event, true); event.recycle()
            }
            return true
        }
        for (dark in listOf(false, true)) for (icons in 0..2) {
            targetContext.getSharedPreferences("coui_ui",0).edit().putString("hero_metric","voltage").commit()
            val activity = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("screen","home").putExtra("polish",true).putExtra("icons",icons).putExtra("dark",dark).putExtra("font",if(dark) 1.3f else 1f))
            Thread.sleep(800); waitForIdleSync()
            capture("${if(dark) "dark-large" else "light"}-icons$icons")
            if (icons == 2) {
                check(click(activity.getString(R.string.home_topbar_settings))) { "APP settings button is not clickable" }
                capture("accounts-${if(dark) "dark" else "light"}")
                check(nodes().any { it.text?.toString() == "另一个已确认用户名" }) { "Unselected account username is missing" }
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); Thread.sleep(450)
                if (!click(activity.getString(R.string.home_topbar_messages))) {
                    capture("notification-unavailable")
                    error("Notification button is not clickable after closing settings")
                }
                capture("messages-${if(dark) "dark" else "light"}")
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); Thread.sleep(450)
            }
            if (!dark && icons == 0) {
                val toggle = activity.getString(R.string.cui_home_metric_toggle)
                check(click(toggle)); capture("metric-range")
                check(click(toggle)); capture("metric-hidden")
                check(click(toggle)); capture("metric-voltage")
                check(click(activity.getString(R.string.home_topbar_theme))); capture("theme")
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); Thread.sleep(450)
                var historyOpened = false
                for (attempt in 0..8) {
                    if (click(activity.getString(R.string.home_charging), true)) {
                        Thread.sleep(550)
                        historyOpened = click(activity.getString(R.string.home_charge_open_history))
                        break
                    }
                    if (!scroll()) break
                    Thread.sleep(200)
                }
                if (!historyOpened) capture("history-missing")
                check(historyOpened) { "Charge history entry missing" }; capture("charge-history")
                check(nodes().none { it.text?.toString() == activity.getString(R.string.cb_settings) }) { "Charge history opened full battery details" }
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); Thread.sleep(450)
                var versionVisible = false
                for (attempt in 0..8) {
                    if (nodes().any { it.text?.toString()?.contains("V"+BuildConfig.VERSION_NAME) == true }) { versionVisible = true; break }
                    if (!scroll()) break
                    Thread.sleep(200)
                }
                check(versionVisible) { "Version footer missing" }
                repeat(2) { check(click("V"+BuildConfig.VERSION_NAME,true)); Thread.sleep(80) }
                check(nodes().none { it.text?.toString() == activity.getString(R.string.cui_home_speed_title) }) { "Speed sheet opened before third tap" }
                check(click("V"+BuildConfig.VERSION_NAME,true)); capture("speed-confirm")
                check(nodes().any { it.text?.toString() == activity.getString(R.string.cui_home_speed_title) }) { "Third tap did not open speed confirmation" }
                // 不点击确认，不产生任何车辆写操作。
                sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); Thread.sleep(450)
            }
            runOnMainSync { activity.finish() }
        }
        for (dark in listOf(false,true)) {
            val battery = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("screen","battery").putExtra("dark",dark).putExtra("font",if(dark) 1.3f else 1f))
            Thread.sleep(650); waitForIdleSync()
            check(click(battery.getString(R.string.cb_settings))) { "Battery settings entry missing" }
            capture("battery-settings-${if(dark) "dark" else "light"}")
            check(nodes().any { it.text?.toString() == battery.getString(R.string.crp_source) }) { "Range source is not in battery settings" }
            check(nodes().none { it.text?.toString() == battery.getString(R.string.crp_title) }) { "Range readout must stay in the hero" }
            runOnMainSync { battery.finish() }
        }
        val empty = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("screen","home").putExtra("empty",true))
        Thread.sleep(650); waitForIdleSync(); capture("empty-home")
        check(nodes().none { it.packageName?.toString()?.contains("permissioncontroller") == true }) { "Empty account requested a system permission" }
        runOnMainSync { empty.finish() }
        return captures
    }
    private fun interactions(directory: File): Int {
        fun launch(screen: String) = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("screen", screen).putExtra("fixture", true)
            .putExtra("dark", true).putExtra("font", 1.3f)).also { Thread.sleep(600); waitForIdleSync() }
        fun click(text: String): Boolean {
            val root = uiAutomation.rootInActiveWindow ?: return false
            fun search(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
                if (node.text?.toString() == text) return node
                for (i in 0 until node.childCount) node.getChild(i)?.let { search(it)?.let { found -> return found } }
                return null
            }
            var node = search(root)
            repeat(6) {
                val current = node ?: return false
                if (current.isClickable && current.isEnabled && current.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return true
                node = current.parent
            }
            return false
        }
        fun capture(name: String) {
            Thread.sleep(850); waitForIdleSync()
            val image = checkNotNull(uiAutomation.takeScreenshot())
            File(directory, name + ".png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
            image.recycle()
        }
        val share = launch("vehicle_share")
        check(click(share.getString(R.string.cap_share_add))) { "Share add entry missing" }
        capture("interactive-share-form")
        check(click(share.getString(R.string.cap_phone_hint))) { "Share phone editor missing" }
        capture("interactive-share-keyboard")
        check(click(share.getString(R.string.cap_cancel))) { "Share cancel hidden by keyboard" }
        capture("interactive-share-cancelled")
        runOnMainSync { share.finish() }
        val nfc = launch("vehicle_nfc")
        check(click(nfc.getString(R.string.cap_nfc_rename))) { "NFC rename missing" }
        capture("interactive-nfc-form")
        check(click("较长的NFC卡片名称用于布局检查")) { "NFC editor missing" }
        capture("interactive-nfc-keyboard")
        check(click(nfc.getString(R.string.cap_cancel))) { "NFC cancel hidden by keyboard" }
        capture("interactive-nfc-cancelled")
        runOnMainSync { nfc.finish() }
        val social = launch("social")
        capture("interactive-social-open")
        sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        Thread.sleep(650)
        check(click("重新打开明细")) { "Social popup left a blocking touch layer" }
        capture("interactive-social-reopened")
        runOnMainSync { social.finish() }
        return 8
    }

    private fun transparency(directory: File): Int {
        val activity = startActivitySync(Intent(targetContext, CouiUiProbeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("screen", "model_stage"))
        Thread.sleep(15_000); waitForIdleSync()
        fun find(view: android.view.View): android.webkit.WebView? {
            if (view is android.webkit.WebView) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        val done = java.util.concurrent.CountDownLatch(1)
        var response = ""
        var nativeOpaque = true
        var nativeState = ""
        runOnMainSync {
            val web = checkNotNull(find(activity.window.decorView)) { "Actual model WebView missing" }
            nativeOpaque = web.isOpaque
            nativeState = "size="+web.width+"x"+web.height+",shown="+web.isShown+",alpha="+web.alpha+",layer="+web.layerType+",hardware="+web.isHardwareAccelerated
            web.evaluateJavascript("JSON.stringify({html:getComputedStyle(document.documentElement).backgroundColor,body:getComputedStyle(document.body).backgroundColor,model:getComputedStyle(document.getElementById('mv')).backgroundColor,loaded:!!document.getElementById('mv').loaded,rect:{w:document.getElementById('mv').getBoundingClientRect().width,h:document.getElementById('mv').getBoundingClientRect().height},viewport:{w:window.innerWidth,h:window.innerHeight},dimensions:document.getElementById('mv').getDimensions&&document.getElementById('mv').getDimensions(),orbit:document.getElementById('mv').getCameraOrbit&&document.getElementById('mv').getCameraOrbit(),target:document.getElementById('mv').getCameraTarget&&document.getElementById('mv').getCameraTarget(),canvases:Array.from(document.getElementById('mv').shadowRoot.querySelectorAll('canvas')).map(c=>({w:c.width,h:c.height,display:getComputedStyle(c).display,opacity:getComputedStyle(c).opacity,rect:{w:c.getBoundingClientRect().width,h:c.getBoundingClientRect().height}}))})") {
                response = it; done.countDown()
            }
        }
        check(done.await(5,java.util.concurrent.TimeUnit.SECONDS))
        val json = org.json.JSONObject(org.json.JSONArray("[" + response + "]").getString(0))
        for (key in listOf("html","body","model")) check(json.getString(key) == "rgba(0, 0, 0, 0)") { "$key is opaque: $json" }
        json.put("nativeOpaque", nativeOpaque).put("nativeState", nativeState)
        check(!nativeOpaque) { "Native WebView is opaque: $json" }
        File(directory,"model-transparency.json").writeText(json.toString())
        val frameDrawn = java.util.concurrent.CountDownLatch(1)
        runOnMainSync {
            val web = checkNotNull(find(activity.window.decorView))
            web.evaluateJavascript("document.getElementById('mv').requestUpdate(); document.body.style.background='transparent'") { frameDrawn.countDown() }
        }
        check(frameDrawn.await(5,java.util.concurrent.TimeUnit.SECONDS))
        Thread.sleep(800)
        val image = checkNotNull(uiAutomation.takeScreenshot())
        File(directory,"model-transparency.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        image.recycle()
        runOnMainSync { activity.finish() }
        return 1
    }

}
