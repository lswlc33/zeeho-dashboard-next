package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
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
                "audio","cast","audio_market","tasks","accounts","phone","recovery","capture","big_map","location","catalog","update","vehicle_props","messages","ota","services","inductive")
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
            if (args.getString("polish") == "true") captures += homePolish(directory)
            if (args.getString("interactive") == "true") captures += interactions(directory)
            if (args.getString("transparency") == "true") captures += transparency(directory)
            out.putString("stream", "PASS UI matrix: $captures screen captures; offline debug demo only; $directory")
            finish(0, out)
        } catch (failure: Throwable) { out.putString("stream", "FAIL UI matrix: $failure"); finish(1,out) }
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
                    if (click(activity.getString(R.string.cui_home_charge_history))) { historyOpened = true; break }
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
