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
            if (args.getString("interactive") == "true") captures += interactions(directory)
            if (args.getString("transparency") == "true") captures += transparency(directory)
            out.putString("stream", "PASS UI matrix: $captures screen captures; offline debug demo only; $directory")
            finish(0, out)
        } catch (failure: Throwable) { out.putString("stream", "FAIL UI matrix: $failure"); finish(1,out) }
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
