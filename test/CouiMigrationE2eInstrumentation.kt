package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt-in isolated fixture only. Production backupPlan/importMigration and all native stores are real. */
class CouiMigrationE2eInstrumentation : Instrumentation() {
    private var args = Bundle()
    private val report = StringBuilder()
    private val vin = "SYNTHETIC_FIXTURE_V4"
    private val oldVin = "SYNTHETIC_FIXTURE_V3"
    private fun requireFixture(ok: Boolean, code: String) { if (!ok) throw AssertionError(code); report.append("PASS $code\n") }
    private fun eventually(code: String, predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 90_000
        var matched = false
        while (SystemClock.uptimeMillis() < end) { if (predicate()) { matched = true; break }; SystemClock.sleep(200) }
        requireFixture(matched, code)
    }
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }
    override fun onStart() {
        var exit = 1
        try {
            requireFixture(targetContext.packageName == "io.github.lswlc33.zeehocoui.migrationprobe", "FIXTURE_PACKAGE_GUARD")
            requireFixture(args.getString("offline") == "true", "ROOT_MUST_DISABLE_NETWORK_AND_PASS_OFFLINE_TRUE")
            if (Build.VERSION.SDK_INT >= 31) (targetContext.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).setApplicationNightMode(
                if (args.getString("dark") == "true") UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO)
            when (args.getString("mode", "import")) {
                "ui" -> uiImport(false)
                "ui-accounts" -> uiImport(true)
                "verify" -> verifyConsumers()
                "import" -> nativeImport()
                "corrupt" -> corruptRefusal()
                "rollback" -> rollbackRecovery()
                "prepare" -> { targetContext.getExternalFilesDir(null); evidence() }
                else -> throw AssertionError("FIXTURE_MODE_INVALID")
            }
            exit = 0
        } catch (error: Throwable) {
            report.append("FAIL FIXTURE_").append(error.javaClass.simpleName).append('\n')
            if (error is AssertionError && error.message.orEmpty().matches(Regex("[A-Z0-9_]+"))) report.append(error.message).append('\n')
            if (error is CouiMigrationFailure && error.reason in setOf("ACCOUNT_CONFLICT", "SOURCE_INVALID", "WRITE_FAILED", "RECOVERY_REQUIRED", "SOURCE_LIMIT", "ACCOUNT_LIMIT", "MIGRATION_IDENTITY_CHANGED", "BACKUP_INVALID")) report.append(error.reason).append('\n')
        }
        finish(exit, Bundle().apply { putString("stream", report.toString()) })
    }
    private fun evidence(): File = File(targetContext.cacheDir, "android-migration-e2e").apply { mkdirs() }
    private fun archive(): File = File(requireNotNull(targetContext.getExternalFilesDir(null)), "zeeho-fixture-migration.zip").also {
        requireFixture(it.isFile && it.length() > 128, "ROOT_TRANSFERRED_SOURCE_ARCHIVE_REQUIRED")
    }
    private fun offlineRepository() = CouiRepository(targetContext, CouiTransport { throw IOException("FIXTURE_NETWORK_DISABLED") })
    private fun nativeImport() = runBlocking {
        val file = archive()
        val sourceHash = sha(file)
        val repository = offlineRepository()
        repository.initialize()
        val plan = CouiMigrationStore.backupPlan(targetContext, Uri.fromFile(file))
        val sourceWidgets = requireNotNull(plan.source).listFiles().orEmpty().filter { it.name.startsWith("widget_car_custom_") && it.extension == "png" }
        requireFixture(sourceWidgets.size <= 1, "REAL_SOURCE_OPTIONAL_WIDGET_CARDINALITY")
        val sourceWidget = sourceWidgets.singleOrNull()
        if (args.getString("widget") == "true") requireFixture(sourceWidget != null, "SOURCE_WIDGET_PROJECTION_FIXTURE_REQUIRED")
        val sourceWidgetName = sourceWidget?.name.orEmpty()
        val sourceWidgetHash = sourceWidget?.let { sha(it) }.orEmpty()
        try {
            requireFixture(!plan.accountOnly && plan.accounts.size == 1, "REAL_SOURCE_PLAN_ACCOUNT")
            requireFixture(plan.preview.samples >= 4 && plan.preview.charges >= 1 && plan.preview.rides >= 1 && (plan.preview.materials >= 1 || plan.preview.retainedStyles >= 1), "REAL_SOURCE_PLAN_NATIVE_CATEGORIES")
            val result = repository.importMigration(plan)
            requireFixture(result.accounts >= 1, "REAL_REPOSITORY_APPLIED")
        } finally { plan.close() }
        syncCouiWidgetCar(targetContext, repository.state.value) { repository.state.value }
        val owner = requireNotNull(NativeStore.vehicleSession(targetContext, vin))
        val widgetHash = FullMigrationArchive.sha(org.json.JSONArray().put(owner.vehicleAccountId).put(owner.vehicleUid).put(vin).toString().toByteArray(Charsets.UTF_8))
        val widget = File(targetContext.filesDir, "widget_car_custom_$widgetHash.png")
        requireFixture(widget.isFile && android.graphics.BitmapFactory.decodeFile(widget.path) != null, "REAL_WIDGET_PROJECTION_READABLE")
        if (sourceWidget != null) requireFixture(sha(widget) != sourceWidgetHash, "REAL_WIDGET_PROJECTION_REGENERATES_SOURCE_IMAGE")
        val projectedHash = sha(widget)
        val before = verifyConsumers()
        val again = CouiMigrationStore.backupPlan(targetContext, Uri.fromFile(file))
        val retainedWidget = sourceWidget?.let { File(targetContext.filesDir, "migration-retained/${again.bundleId}/$sourceWidgetName") }
        try { repository.importMigration(again) } finally { again.close() }
        requireFixture(before == verifyConsumers(), "DUPLICATE_IMPORT_SEMANTIC_IDEMPOTENCE")
        requireFixture(sha(widget) == projectedHash, "DUPLICATE_IMPORT_PRESERVES_PROJECTION")
        if (retainedWidget != null) requireFixture(retainedWidget.isFile && sha(retainedWidget) == sourceWidgetHash, "DUPLICATE_IMPORT_RETAINS_SOURCE_WIDGET")
        requireFixture(sourceHash == sha(file), "TRANSFERRED_ARCHIVE_UNCHANGED")
        verifyRideRecoveryCompatibility()
        corruptRefusal()
        rollbackRecovery()
    }
    private fun verifyRideRecoveryCompatibility() {
        val directory = File(evidence(), "synthetic-ride-recovery").apply { mkdirs() }
        try {
            val id = "00000000-0000-4000-8000-000000000099"
            val header = JSONObject().put("type", "header").put("version", 1).put("recordingId", id).put("startedAt", 1).toString() + "\n"
            val source = File(directory, "source/$id.jsonl").apply { parentFile!!.mkdirs(); writeText(header) }
            val current = File(directory, "target/$id.jsonl").apply { parentFile!!.mkdirs(); writeText(header) }
            val parse = RideStore::class.java.getDeclaredMethod("parse", File::class.java, java.lang.Long.TYPE).apply { isAccessible = true }
            parse.invoke(null, current, 8L * 1024 * 1024)
            val marker = JSONObject(current.readLines().last { it.isNotBlank() })
            requireFixture(current.length() > source.length() && marker.optString("state") == "interrupted" && marker.optString("reason") == "unfinished_record", "REAL_RIDE_PARSER_APPENDS_RECOVERY_MARKER")
            val matches = CouiFullMigration::class.java.getDeclaredMethod("recoveredRide", File::class.java, File::class.java).apply { isAccessible = true }
            requireFixture(matches.invoke(CouiFullMigration, current, source) == true, "REAL_RIDE_RECOVERY_APPEND_ACCEPTED_WITH_ORIGINAL_PREFIX")
            val recoveredHash = sha(current)
            parse.invoke(null, current, 8L * 1024 * 1024)
            requireFixture(sha(current) == recoveredHash, "REAL_RIDE_RECOVERY_MARKER_NOT_REPEATED")
            current.appendText("{}\n")
            requireFixture(matches.invoke(CouiFullMigration, current, source) == false && source.readText() == header, "EXTRA_RIDE_EDIT_REJECTED_SOURCE_COPY_UNCHANGED")
        } finally { directory.deleteRecursively() }
    }
    private fun verifyConsumers(): String {
        val storage = CouiAccountStorage(targetContext).load()
        requireFixture(storage.accounts.size == 1 && storage.accounts.single().userid == "SYNTHETIC_FIXTURE_UID", "REAL_ACCOUNT_STORAGE_OWNER")
        requireFixture(storage.selectedVin == vin && storage.vehicles.orEmpty().any { it.vin == vin }, "REAL_SELECTED_VEHICLE_REBOUND")
        val current = BatteryHistory.chargeSamples(targetContext, vin, 0, System.currentTimeMillis())
        val legacy = BatteryHistory.chargeSamples(targetContext, oldVin, 0, System.currentTimeMillis())
        requireFixture(current.length() == 2 && legacy.length() == 2, "REAL_BATTERY_V4_AND_SOURCE_DECRYPTED_V3_POINTS")
        val session = NativeStore.vehicleSession(targetContext, vin)
        requireFixture(session != null && session.vehicleReady(), "REAL_NATIVE_OWNER_ROUTE")
        val charges = JSONObject(ChargeLog.historySnapshot(targetContext, session)).optJSONArray("sessions")
        requireFixture(charges != null && charges.length() == 1 && charges.getJSONObject(0).optBoolean("ended"), "REAL_CHARGE_CONSUMER_BOUNDARY")
        RideStore.requestRecords(targetContext, session)
        eventually("REAL_RIDE_CONSUMER_ONE_RECORD") { RideStore.recordsSnapshot(targetContext, session).optJSONArray("records")?.length() == 1 }
        val rides = RideStore.recordsSnapshot(targetContext, session).getJSONArray("records")
        val art = CouiVehicleArtStore.read(targetContext, vin, false)
        val bytes = CouiVehicleArtStore.stream(targetContext, vin, false)
        requireFixture(art != null && art.size > 0 && bytes != null && android.graphics.BitmapFactory.decodeFile(bytes.path) != null, "REAL_ART_CONSUMER_DECODES_INDEXEDDB_PNG")
        val style = JSONObject(targetContext.getSharedPreferences("coui_vehicle_style", 0).getString(vin, "{}").orEmpty())
        requireFixture(style.optString("kind") == "custom", "REAL_STYLE_CONSUMER_CUSTOM_SELECTED")
        return listOf(storage.accounts.size, storage.selectedVin, current.toString(), legacy.toString(), charges.toString(), rides.toString(), sha(requireNotNull(bytes))).joinToString("|")
    }
    private fun businessHash(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (name in listOf("battery", "charge-history", "rides-v1", "vehicle-art")) {
            val dir = File(targetContext.filesDir, name)
            dir.walkTopDown().filter { it.isFile }.sortedBy { it.relativeTo(dir).path }.forEach {
                digest.update(it.relativeTo(dir).path.toByteArray()); digest.update(it.readBytes())
            }
        }
        digest.update(PanelStore.all(targetContext).toByteArray())
        digest.update(targetContext.getSharedPreferences("coui_vehicle_style", 0).all.toSortedMap().toString().toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun corruptRefusal() {
        val before = businessHash()
        val accountsBefore = CouiAccountStorage(targetContext).load().accounts
        val bad = File(evidence(), "synthetic-corrupt-fixture.zip")
        val original = archive().readBytes(); bad.writeBytes(original.copyOf(original.size / 2))
        var refused = false
        try { CouiMigrationStore.backupPlan(targetContext, Uri.fromFile(bad)).close() } catch (_: Exception) { refused = true }
        requireFixture(refused, "CORRUPT_ARCHIVE_PREFLIGHT_REFUSED")
        requireFixture(before == businessHash() && accountsBefore == CouiAccountStorage(targetContext).load().accounts, "CORRUPT_REFUSAL_PRESERVES_DESTINATION")
        requireFixture(!File(targetContext.noBackupFilesDir, "coui-migration-transaction-v1").exists(), "NO_ORPHAN_TRANSACTION")
        bad.delete()
    }
    /** Crash simulation uses the production recovery journal schema; does not claim an injected mid-write I/O failure. */
    private fun rollbackRecovery() {
        val before = businessHash()
        val battery = File(targetContext.filesDir, "battery").listFiles().orEmpty().first { it.name.endsWith(".bin") }
        val transaction = File(targetContext.noBackupFilesDir, "coui-migration-transaction-v1")
        requireFixture(!transaction.exists() && transaction.mkdir(), "ROLLBACK_FIXTURE_ISOLATED_JOURNAL")
        battery.copyTo(File(transaction, "before-0"))
        val row = JSONObject().put("path", "battery/" + battery.name).put("present", true).put("backup", "before-0")
        File(transaction, "journal.json").writeText(JSONObject().put("version", 1).put("files", org.json.JSONArray().put(row)).put("panel", JSONObject()).put("prefs", JSONObject()).toString())
        battery.writeBytes(byteArrayOf(0x46, 0x49, 0x58))
        CouiMigrationStore.recover(targetContext)
        requireFixture(before == businessHash() && !transaction.exists(), "REAL_INTERRUPTED_JOURNAL_ROLLBACK_RESTORES_BYTES")
        verifyConsumers()
    }
    private fun uiImport(accountsOnly: Boolean) {
        val semanticBefore = if (accountsOnly) verifyConsumers() else null
        val storageBefore = CouiAccountStorage(targetContext).load()
        if (args.getString("fresh") == "true") requireFixture(storageBefore.accounts.isEmpty(), "FIRST_IMPORT_STARTS_WITH_NO_ACCOUNTS")
        val prefix = if (accountsOnly) "target-accounts" else "target"
        targetContext.getSharedPreferences("coui_welcome", Context.MODE_PRIVATE).edit().putString("accepted_install", startupInstallStamp(targetContext)).commit()
        val activity = startActivitySync(Intent(targetContext, CouiMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            waitForIdleSync(); click(s("home_topbar_settings"))
            scrollToVisible(s("cm_title")); click(s("cm_title"))
            eventually("REAL_MIGRATION_PAGE") { has(s("cm_backup_pick")) }
            shot("$prefix-migration-page")
            val filename = args.getString("filename", if (accountsOnly) "zeeho-fixture-accounts.json" else "zeeho-fixture-migration.zip")!!
            requireFixture(filename.length <= 100 && filename.matches(Regex("zeeho-fixture-[A-Za-z0-9_-]+[.](json|zip)")) && filename.endsWith(if (accountsOnly) ".json" else ".zip"), "FIXTURE_FILENAME_VALID")
            fun openPreview() {
                scrollToVisible(s("cm_backup_pick")); click(s("cm_backup_pick"))
                eventually("REAL_OPEN_DOCUMENT_PICKER") { uiAutomation.rootInActiveWindow?.packageName.toString().contains("documentsui") }
                shot("$prefix-open-document")
                // Actual DocumentsUI; lead may navigate to Downloads during this bounded wait.
                eventually("DOCUMENTSUI_SOURCE_FILE_VISIBLE") { has(filename) }; click(filename)
                eventually("REAL_PREFLIGHT_PREVIEW") { has(s("cm_preview_title")) || has(s("cm_import_confirm")) }
            }
            val beforeCancel = businessHash()
            val accountsBeforeCancel = CouiAccountStorage(targetContext).load()
            openPreview(); shot("$prefix-preview")
            scrollToVisible(s("cm_import_confirm"))
            requireFixture(visible(s("cm_import_cancel")), "REAL_PREVIEW_BOTH_ACTIONS_VISIBLE")
            shot("$prefix-preview-bottom")
            click(s("cm_import_cancel"))
            awaitAppNodes("CANCEL_APP_ROOT_STABLE")
            eventually("REAL_PREAPPLY_PREVIEW_CANCELLED") {
                val snapshot = appNodesOrNull()
                snapshot != null && snapshot.any { matches(it, s("cm_backup_pick")) || it.isScrollable } &&
                    snapshot.none { matches(it, s("cm_import_confirm")) || matches(it, s("cm_preview_title")) }
            }
            requireFixture(beforeCancel == businessHash() && CouiAccountStorage(targetContext).load().hasSameContentAs(accountsBeforeCancel), "PREAPPLY_CANCEL_PRESERVES_BUSINESS_STATE")
            shot("$prefix-cancelled")
            openPreview(); scrollToVisible(s("cm_import_confirm")); shot("$prefix-confirm-bottom")
            click(s("cm_import_confirm"))
            eventually("REAL_UI_IMPORT_COMPLETE") { !has(s("cm_import_confirm")) && has(s("cm_migration_status")) }
            scrollToVisible(s("cm_migration_status"))
            val successPrefix = s("cm_success").substringBefore('%').trim()
            requireFixture(successPrefix.isNotEmpty() && nodes().any { it.text?.toString()?.startsWith(successPrefix) == true }, if (accountsOnly) "REAL_UI_ACCOUNTS_IMPORT_SUCCESS" else "REAL_UI_FULL_IMPORT_SUCCESS")
            shot("$prefix-applied")
            val semanticAfter = verifyConsumers()
            requireFixture(semanticAfter.isNotBlank(), "REAL_UI_APPLY_NATIVE_ASSERTIONS")
            if (accountsOnly) requireFixture(semanticBefore == semanticAfter && CouiAccountStorage(targetContext).load().hasSameContentAs(storageBefore), "ACCOUNTS_UI_IMPORT_PRESERVES_FULL_NATIVE_SEMANTICS")
        } finally { runOnMainSync { activity.finish() } }
    }
    private fun visible(text: String, snapshot: List<AccessibilityNodeInfo> = appNodesOrNull().orEmpty()): Boolean {
        if (snapshot.isEmpty()) return false
        val resources = targetContext.resources
        val navId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val navHeight = if (navId == 0) 0 else resources.getDimensionPixelSize(navId)
        val screen = uiAutomation.takeScreenshot() ?: throw AssertionError("VISIBILITY_SCREEN_UNAVAILABLE")
        val safeBottom = screen.height - navHeight - (8 * resources.displayMetrics.density).toInt()
        screen.recycle()
        return snapshot.any { node ->
            val matches = node.text?.toString() == text || node.contentDescription?.toString() == text
            var region = node
            if (text == s("cm_import_confirm") || text == s("cm_import_cancel")) {
                while (!region.isClickable && region.parent != null) region = region.parent
            }
            val bounds = android.graphics.Rect(); region.getBoundsInScreen(bounds)
            matches && node.isVisibleToUser && !bounds.isEmpty && bounds.top >= 0 && bounds.bottom <= safeBottom
        }
    }
    private fun matches(node: AccessibilityNodeInfo, text: String) = node.text?.toString() == text || node.contentDescription?.toString() == text
    private fun appNodesOrNull(): List<AccessibilityNodeInfo>? {
        val root = uiAutomation.rootInActiveWindow ?: return null
        if (root.packageName?.toString() != targetContext.packageName) return null
        val bounds = android.graphics.Rect(); root.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return null
        return nodes(root).takeIf { list -> list.size > 1 && list.any { it.isVisibleToUser } }
    }
    private fun awaitAppNodes(code: String, deadline: Long = SystemClock.uptimeMillis() + 15_000): List<AccessibilityNodeInfo> {
        var previous: String? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val snapshot = appNodesOrNull()
            val signature = snapshot?.joinToString("|") { node ->
                val bounds = android.graphics.Rect(); node.getBoundsInScreen(bounds)
                node.className.toString() + ":" + bounds.flattenToString() + ":" + node.isVisibleToUser + ":" + node.isScrollable
            }
            // 只观察真实应用树；截图/重组期间的空窗口不能当作取消或滚动成功。
            if (snapshot != null && signature == previous) return snapshot
            previous = signature
            SystemClock.sleep(200)
        }
        throw AssertionError(code + "_TIMEOUT")
    }
    private fun scrollToVisible(text: String) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        var actions = 0
        var snapshot = emptyList<AccessibilityNodeInfo>()
        while (SystemClock.uptimeMillis() < deadline && actions < 16) {
            snapshot = awaitAppNodes("SCROLL_APP_ROOT_STABLE", deadline)
            if (visible(text, snapshot)) return
            val scrollable = snapshot.firstOrNull { it.isScrollable }
            val target = snapshot.firstOrNull { matches(it, text) }
            val bounds = android.graphics.Rect(); target?.getBoundsInScreen(bounds)
            val action = if (text == s("cm_backup_pick") || (target != null && bounds.top < 0)) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if (scrollable == null) { SystemClock.sleep(200); continue }
            scrollable.performAction(action); actions++
            SystemClock.sleep(800)
        }
        snapshot = awaitAppNodes("SCROLL_FINAL_APP_ROOT_STABLE", deadline)
        val available = visible(text, snapshot)
        if (!available) {
            val targetBounds = snapshot.filter { matches(it, text) }.joinToString("|") { node -> val bounds = android.graphics.Rect(); node.getBoundsInScreen(bounds); node.className.toString() + ":" + bounds.flattenToString() + ":visible=" + node.isVisibleToUser }
            val scrollBounds = snapshot.filter { it.isScrollable }.joinToString("|") { node -> val bounds = android.graphics.Rect(); node.getBoundsInScreen(bounds); node.className.toString() + ":" + bounds.flattenToString() }
            report.append("SCROLL_DIAGNOSTIC target=").append(targetBounds.ifEmpty { "none" }).append(" scroll=").append(scrollBounds.ifEmpty { "none" }).append('\n')
        }
        requireFixture(available, "SCROLL_VISIBLE_TARGET_AVAILABLE")
    }
    private fun s(name: String): String { val id = targetContext.resources.getIdentifier(name, "string", targetContext.packageName); if (id == 0) throw AssertionError("FIXTURE_RESOURCE_MISSING"); return targetContext.getString(id) }
    private fun nodes(root: AccessibilityNodeInfo? = uiAutomation.rootInActiveWindow): List<AccessibilityNodeInfo> = buildList {
        if (root != null) { add(root); for (i in 0 until root.childCount) addAll(nodes(root.getChild(i))) }
    }
    private fun has(text: String) = nodes().any { it.text?.toString() == text || it.contentDescription?.toString() == text }
    private fun click(text: String) {
        eventually("CLICK_TARGET_AVAILABLE") { has(text) }
        var node = nodes().first { it.text?.toString() == text || it.contentDescription?.toString() == text }
        while (!node.isClickable && node.parent != null) node = node.parent
        requireFixture(node.performAction(AccessibilityNodeInfo.ACTION_CLICK), "CLICK_TARGET_ACCEPTED")
        SystemClock.sleep(400)
    }
    private fun scrollTo(text: String) {
        repeat(12) { if (has(text)) return; nodes().firstOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); SystemClock.sleep(250) }
        requireFixture(has(text), "SCROLL_TARGET_AVAILABLE")
    }
    private fun shot(name: String) {
        val frames = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            val choreographer = Choreographer.getInstance()
            choreographer.postFrameCallback { choreographer.postFrameCallback { frames.countDown() } }
        }
        requireFixture(frames.await(3, TimeUnit.SECONDS), "SCREENSHOT_TWO_FRAMES_SETTLED_" + name)
        SystemClock.sleep(450)
        val shot = uiAutomation.takeScreenshot(); requireFixture(shot != null, "SCREENSHOT_" + name)
        val fileName = name + if (args.getString("dark") == "true") "-dark.png" else "-light.png"
        val externalRoot = targetContext.getExternalFilesDir(null) ?: throw AssertionError("SCREENSHOT_EXTERNAL_DIR_UNAVAILABLE")
        val externalEvidence = File(externalRoot, "android-migration-e2e").apply { requireFixture(isDirectory || mkdirs(), "SCREENSHOT_EXTERNAL_DIR_READY") }
        listOf(evidence(), externalEvidence).distinct().forEach { directory ->
            File(directory, fileName).outputStream().use { requireNotNull(shot).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        shot?.recycle()
    }
    private fun sha(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) }
}
