package io.github.lswlc33.zeehowebnext

import androidx.compose.runtime.*
import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import android.system.Os
import android.app.Activity
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.data.AppState as SharedAppState
import io.github.lswlc33.zeehocoui.platform.AndroidSecureAppStore
import io.github.lswlc33.zeehocoui.platform.SystemHostIdentity
import io.github.lswlc33.zeehocoui.platform.SystemHostPort
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import kotlin.coroutines.resume

/** Native services for the shared screens. No legacy UI or repository is instantiated. */
public class AndroidSystemHostPort(
    private val activity: ComponentActivity,
    override val repository: AppRepository,
    private val secureStore: AndroidSecureAppStore,
    private val archiveBridge: AndroidSystemArchiveBridge,
) : SystemHostPort, AutoCloseable {
    private val app = activity.applicationContext
    private val uiPreferences = app.getSharedPreferences("coui_ui", 0)
    private val messagePreferences = app.getSharedPreferences("coui_message_reads", 0)

    @Composable
    private fun <T> preference(prefs: SharedPreferences, key: String, read: () -> T): T {
        var value by remember(prefs, key) { mutableStateOf(read()) }
        DisposableEffect(prefs, key) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
                if (changed == null || changed == key) value = read()
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            value = read()
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return value
    }

    @Composable
    override fun aggregateVehicles(): Boolean = preference(uiPreferences, "acc_mode") {
        uiPreferences.getString("acc_mode", "separate") == "aggregate"
    }

    @Composable
    override fun nearbyVehicleRssi(identity: AppFeatureIdentity?, hidden: Boolean): Int? =
        rememberAndroidNearbyVehicleRssi(repository, identity, hidden)

    override suspend fun saveAggregateVehicles(identity: SystemHostIdentity, aggregate: Boolean): Boolean = withContext(Dispatchers.IO) {
        check(identity)
        uiPreferences.edit().putString("acc_mode", if (aggregate) "aggregate" else "separate").commit().also { check(identity) }
    }

    @Composable
    override fun messageReadIds(identity: SystemHostIdentity): Set<String> {
        if (!current(identity)) return emptySet()
        val key = repository.state.value.account?.userid?.takeIf(String::isNotBlank) ?: return emptySet()
        return preference(messagePreferences, key) { messagePreferences.getStringSet(key, emptySet())?.toSet().orEmpty() }
    }

    override fun markMessagesRead(identity: SystemHostIdentity, ids: Set<String>) {
        if (!current(identity)) return
        val key = repository.state.value.account?.userid?.takeIf(String::isNotBlank) ?: return
        val accepted = ids.filter { it.isNotBlank() && it.length <= 256 }
        if (accepted.isEmpty()) return
        val next = (messagePreferences.getStringSet(key, emptySet()).orEmpty() + accepted).toList().takeLast(1024).toSet()
        messagePreferences.edit().putStringSet(key, next).apply()
    }
    override val appVersionLabel = "Android ${BuildConfig.VERSION_NAME}"
    override val capabilities: Set<String> = setOf(
        "background", "notifications", "notification_history", "widgets", "logs", "logs.detail", "cache", "automation",
        "tasks", "tasks_native", "capture", "capture_manual", "messages", "services", "recovery",
    )
    private val taskLock = Mutex()
    private val automationBaselines = mutableMapOf<SystemHostIdentity, String>()
    private var vpnResult: CancellableContinuation<Boolean>? = null
    private var exportResult: CancellableContinuation<Uri?>? = null
    private var backupResult: CancellableContinuation<Uri?>? = null
    private data class Backup(val identity: SystemHostIdentity, val plan: CouiMigrationPlan, val expiresAt: Long)
    private val backups = mutableMapOf<String, Backup>()
    private val key = UUID.randomUUID().toString()
    private val vpn = activity.activityResultRegistry.register("system-vpn-" + key, ActivityResultContracts.StartActivityForResult()) { result ->
        vpnResult?.takeIf { it.isActive }?.resume(result.resultCode == Activity.RESULT_OK)
        vpnResult = null
    }
    private val export = activity.activityResultRegistry.register("system-log-" + key, ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        exportResult?.takeIf { it.isActive }?.resume(uri)
        exportResult = null
    }
    private val backupPicker = activity.activityResultRegistry.register("system-backup-" + key, ActivityResultContracts.OpenDocument()) { uri ->
        backupResult?.takeIf { it.isActive }?.resume(uri)
        backupResult = null
    }
    private val previewDelegate = lazy { WidgetPreview(activity) }
    private val preview by previewDelegate
    private fun current(identity: SystemHostIdentity) = identity.matches(repository.state.value)
    private fun check(identity: SystemHostIdentity) { check(current(identity)) { "SYSTEM_STALE_IDENTITY" } }
    private fun native(identity: SystemHostIdentity): NativeStore.Session {
        check(identity)
        val captured = NativeStore.snapshot(app)
        val state = repository.state.value
        check(captured.accountId == identity.accountId && captured.token == state.account?.token.orEmpty() && captured.vin == identity.vin) { "SYSTEM_NATIVE_IDENTITY_PENDING" }
        return captured
    }
    private fun checkNative(identity: SystemHostIdentity, captured: NativeStore.Session) {
        check(identity)
        check(NativeStore.sameAccount(app, captured) && NativeStore.sameVehicle(app, captured)) { "SYSTEM_STALE_IDENTITY" }
    }
    private fun json(value: JSONObject): JsonObject = Json.parseToJsonElement(value.toString()).jsonObject
    private fun empty() = JsonObject(emptyMap())
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.number(key: String) = text(key).toIntOrNull() ?: 0
    private fun safe(text: String) = CouiLogReader.safeText(app, text, repository.state.value.accounts.map { it.token })

    private data class MonitorScheduleRead(val scheduled: Boolean?, val failed: Boolean)

    private fun monitorScheduleRead(): MonitorScheduleRead {
        val scheduler = app.getSystemService(android.app.job.JobScheduler::class.java)
            ?: return MonitorScheduleRead(null, true)
        return try {
            MonitorScheduleRead(
                scheduler.allPendingJobs.any { it.service?.className == MonitorJobService::class.java.name },
                false,
            )
        } catch (_: Exception) {
            MonitorScheduleRead(null, true)
        }
    }

    /** Read existing permission and channels only; opening a summary never creates a channel. */
    private fun notificationReadback(): JsonObject {
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val allowed: Boolean? = runCatching { if (manager == null) null else Notify.allowed(app) }.getOrNull()
        fun channelAllowed(id: String): Boolean? = try {
            if (manager == null) null
            else if (Build.VERSION.SDK_INT < 26) true
            else {
                val channel = manager.getNotificationChannel(id)
                when {
                    channel == null -> null
                    channel.importance == android.app.NotificationManager.IMPORTANCE_NONE -> false
                    Build.VERSION.SDK_INT >= 28 && channel.group != null &&
                        manager.getNotificationChannelGroup(channel.group)?.isBlocked == true -> false
                    else -> true
                }
            }
        } catch (_: RuntimeException) { null }
        fun channelsFor(group: String): List<String> = when (group) {
            NativeStore.N_SERVICE -> listOf(Notify.CH_SERVICE)
            NativeStore.N_MESSAGE, NativeStore.N_AUTH -> listOf(Notify.CH_MSG)
            NativeStore.N_CHARGE_START, NativeStore.N_CHARGE_PROGRESS -> listOf(Notify.CH_CHARGE)
            NativeStore.N_CHARGE_FULL, NativeStore.N_CHARGE_STOP -> listOf(Notify.CH_CHARGE_EVENT)
            NativeStore.N_TASK -> listOf(Notify.CH_TASK)
            NativeStore.N_LOW, NativeStore.N_OFFLINE, NativeStore.N_TIRE -> listOf(Notify.CH_ALERTS)
            NativeStore.N_CAPTURE -> listOf(Notify.CH_CAPTURE_WAIT, Notify.CH_CAPTURE_DONE)
            NativeStore.N_ACTION -> listOf(Notify.CH_ACTION)
            else -> emptyList()
        }
        val groups = JSONObject()
        val channels = JSONObject()
        NativeStore.notifyGroupIds().forEach { group ->
            groups.put(group, NativeStore.notifyOn(app, group))
            val values = channelsFor(group).map(::channelAllowed)
            val available = when {
                values.isEmpty() -> null
                values.any { it == false } -> false
                values.any { it == null } -> null
                else -> true
            }
            channels.put(group, available ?: JSONObject.NULL)
        }
        return json(JSONObject().put("allowed", allowed ?: JSONObject.NULL).put("groups", groups).put("channels", channels))
    }

    override suspend fun read(section: String, identity: SystemHostIdentity, args: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        check(identity)
        val result = when (section) {
            "background" -> {
                val status = NativeStore.status(app)
                val overlay = BackgroundProtection.snapshot(app)
                val summary = MonitorSummary.read(app)
                val schedule = monitorScheduleRead()
                val rootStatus = runCatching { JSONObject(RootSupervisor.status(app)) }.getOrElse { JSONObject() }
                val rootReadError = !rootStatus.has("rootGranted") || !rootStatus.has("running") || !rootStatus.has("active")
                json(JSONObject().put("background", NativeStore.backgroundEnabled(app))
                    .put("running", MonitorService.isRunning()).put("foreground", MonitorService.isForeground())
                    .put("configured", NativeStore.monitorConfigured(app))
                    .put("notificationsAllowed", Notify.allowed(app))
                    .put("serviceNotificationsAllowed", Notify.allowed(app, Notify.CH_SERVICE))
                    .put("observedAt", System.currentTimeMillis())
                    .put("scheduled", schedule.scheduled ?: JSONObject.NULL).put("scheduleReadError", schedule.failed)
                    .put("overlay", overlay.enabled)
                    .put("overlayGranted", overlay.granted).put("overlayAttached", overlay.attached)
                    .put("overlayState", overlay.state).put("root", rootStatus).put("rootReadError", rootReadError)
                    .put("heartbeat", app.getSharedPreferences("webnext_keepalive", 0).getLong(Poller.NO_SECRET_HEARTBEAT, 0))
                    .put("lastPoll", NativeStore.lastPoll(app)).put("updatedAt", status.updatedAt)
                    .put("widgetBound", WidgetProviders.anyBound(app))
                    .put("batteryIgnoring", app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) ?: JSONObject.NULL)
                    .put("exactAlarm", AlarmScheduler.exactAllowed(app))
                    .put("currentVehicles", summary.currentVehicles).put("retainedAccounts", summary.retainedAccounts)
                    .put("retainedVehicles", summary.retainedVehicles).put("queued", summary.queued)
                    .put("runningCount", summary.running).put("retrying", summary.retrying).put("auth", summary.auth)
                    .put("lastSuccess", summary.lastSuccess).put("nextRetry", summary.nextRetry))
            }
            "notifications" -> notificationReadback()
            "notification_history" -> json(JSONObject().put("rows", JSONArray(NotifyLog.readForHistory(app,
                *repository.state.value.accounts.map { it.token }.toTypedArray()))))
            "widgets" -> synchronized(NativeStore.LOCK) {
                val rows = JSONArray()
                (listOf(0) + NativeStore.widgetIds(app).toList()).forEach { id ->
                    val size = widgetSize(id)
                    if (id > 0 && size.isEmpty()) return@forEach
                    rows.put(JSONObject().put("id", id).put("vin", NativeStore.widgetVin(app, id))
                        .put("vehicle", NativeStore.vehicleName(app, NativeStore.widgetEffectiveVin(app, id)))
                        .put("size", size)
                        .put("dark", NativeStore.widgetDark(app, id)).put("showName", NativeStore.widgetShowName(app, id))
                        .put("showTime", NativeStore.widgetShowTime(app, id)).put("timeMode", NativeStore.widgetTimeMode(app, id))
                        .put("tap", NativeStore.widgetTap(app, id))
                        .put("mediumArt", NativeStore.widgetToggle(app, id, "mediumArt"))
                        .put("largeArt", NativeStore.widgetToggle(app, id, "largeArt"))
                        .put("mediumControls", NativeStore.widgetToggle(app, id, "mediumControls"))
                        .put("largeControls", NativeStore.widgetToggle(app, id, "largeControls"))
                        .put("statsHidden", NativeStore.widgetStatsHidden(app, id))
                        .put("accent", NativeStore.widgetAccent(app, id))
                        .put("tripKm", NativeStore.widgetTripKm(app, id))
                        .put("reserveKm", NativeStore.widgetReserveKm(app, id))
                        .put("stats2x2", JSONArray(NativeStore.widgetStats(app, id, "2x2", false)))
                        .put("stats2x2Charging", JSONArray(NativeStore.widgetStats(app, id, "2x2", true)))
                        .put("stats4x4", JSONArray(NativeStore.widgetStats(app, id, "4x4", false)))
                        .put("stats4x2", JSONArray(NativeStore.widgetStats(app, id, "4x2", false)))
                        .put("stats4x4Charging", JSONArray(NativeStore.widgetStats(app, id, "4x4", true)))
                        .put("stats4x2Charging", JSONArray(NativeStore.widgetStats(app, id, "4x2", true))))
                }
                json(JSONObject().put("widgets", rows).put("pinSupported", AppWidgetManager.getInstance(app).isRequestPinAppWidgetSupported))
            }
            "widget_preview" -> readWidgetPreview(identity, args)
            "cache" -> {
                val rows = JSONArray()
                CouiUtilityStorage.measure(app).forEach { row -> rows.put(JSONObject().put("id", row.id)
                    .put("bytes", row.bytes ?: JSONObject.NULL).put("files", row.files ?: JSONObject.NULL)
                    .put("clearable", row.id in setOf("temporary", "battery", "charge", "estimate", "logs"))) }
                json(JSONObject().put("categories", rows))
            }
            "logs" -> {
                val query = args.text("search").trim()
                if (query.isNotEmpty()) {
                    var found: CouiLogSearch.Progress<CouiJournalRow>? = null
                    val caller = currentCoroutineContext()
                    CouiLogReader.search(app, query, repository.state.value.accounts.map { it.token },
                        current = { caller.isActive && current(identity) }, publish = { found = it })
                    check(identity)
                    val progress = found
                    return@withContext json(JSONObject().put("rows", JSONArray(progress?.matches.orEmpty().map { it.json }))
                        .put("next", "").put("generation", progress?.generation ?: -1).put("scanned", progress?.scanned ?: 0)
                        .put("limited", progress?.limited == true).put("detail", AppLog.detailEnabled(app))
                        .put("session", JSONObject(AppLog.sessionJson(app)).optString("sessionId")))
                }
                val page = CouiLogReader.read(app, args.text("after"), repository.state.value.accounts.map { it.token })
                json(JSONObject().put("rows", JSONArray(page.rows.map { it.json })).put("next", page.next)
                    .put("generation", page.generation).put("detail", AppLog.detailEnabled(app))
                    .put("session", JSONObject(AppLog.sessionJson(app)).optString("sessionId")))
            }
            "automation" -> automation(identity).also { automationBaselines[identity] = it.toString() }
            "tasks" -> if (repository.state.value.account == null) empty() else taskRead(identity)
            "capture" -> {
                val captured = JSONObject(NativeStore.captureJson(app))
                // The token remains transient and only enters addToken after the import button.
                json(JSONObject().put("state", captured.optString("state", "idle")).put("error", safe(captured.optString("error")))
                    .put("token", captured.optString("token")).put("running", AutoCaptureService.isRunning())
                    .put("diagnostics", safe(CaptureLog.read(app))))
            }
            "recovery" -> empty()
            else -> empty()
        }
        currentCoroutineContext().ensureActive()
        check(identity)
        result
    }

    override suspend fun perform(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
        currentCoroutineContext().ensureActive()
        check(identity)
        if (action.startsWith("recovery.")) return recover(action, identity, args)
        return withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            check(identity)
            when (action) {
                "background.set" -> {
                    val on = args.flag("enabled")
                    NativeStore.setBackgroundEnabled(app, on)
                    if (on) { MonitorScheduler.ensure(app); MonitorService.start(app) }
                    else { MonitorScheduler.cancel(app); MonitorService.stop(app) }
                    BackgroundProtection.refresh(app)
                    check(NativeStore.backgroundEnabled(app) == on)
                }
                "background.refresh" -> BackgroundProtection.refresh(app)
                "overlay.set" -> BackgroundProtection.setEnabled(app, args.flag("enabled"))
                "root.request" -> RootSupervisor.request(app)
                "notification.set" -> {
                    val group = args.text("group")
                    require(group in NativeStore.notifyGroupIds())
                    val on = args.flag("enabled")
                    NativeStore.setNotifyOn(app, group, on)
                    if (!on) Notify.cancelGroup(app, group)
                    else if (group == NativeStore.N_SERVICE && NativeStore.backgroundEnabled(app)) MonitorService.start(app)
                    StatusFeed.reconcileBackground(app)
                    check(NativeStore.notifyOn(app, group) == on)
                }
                "settings.overlay" -> settings(listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri())))
                "settings.battery" -> settings(listOf(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri()), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)))
                "settings.alarm" -> settings(if (Build.VERSION.SDK_INT >= 31) listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri())) else emptyList())
                "settings.notifications" -> settings(listOf(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)))
                "settings.autostart" -> settings(listOf(
                    Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
                    Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"))))
                "settings.app" -> settings(emptyList())
                "settings.vpn" -> settings(listOf(Intent("android.settings.VPN_SETTINGS")))
                "settings.wallpaper" -> settings(listOf(Intent(Intent.ACTION_SET_WALLPAPER)))
                "tile.add" -> withContext(Dispatchers.Main.immediate) {
                    check(Build.VERSION.SDK_INT >= 33)
                    val result = suspendCancellableCoroutine<Int> { continuation ->
                        activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
                            ComponentName(app, BackgroundTileService::class.java), app.getString(R.string.cbg_tile_title),
                            Icon.createWithResource(app, R.drawable.ic_background_sync), activity.mainExecutor) { value ->
                                if (continuation.isActive) continuation.resume(value)
                            }
                    }
                    check(result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED || result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) { "SYSTEM_TILE_DECLINED" }
                }
                "widget.set", "widget.stats", "widget.reset" -> {
                    val captured = native(identity)
                    synchronized(NativeStore.LOCK) {
                        checkNative(identity, captured)
                        val id = args.text("id").toInt()
                        require(id == 0 || NativeStore.widgetBound(app, id))
                        when (action) {
                            "widget.reset" -> NativeStore.clearWidgetConfig(app, id)
                            "widget.stats" -> {
                                val size = args.text("size")
                                require(id == 0 || widgetSize(id) == size)
                                val charging = args.getValue("charging").jsonPrimitive.boolean
                                val fields = args.getValue("fields").jsonArray.map { it.jsonPrimitive.content }
                                require(fields.isNotEmpty())
                                check(NativeStore.setWidgetStats(app, id, size, charging, fields))
                                check(NativeStore.widgetStats(app, id, size, charging) == fields) { "SYSTEM_WIDGET_READBACK" }
                            }
                            else -> setWidgetValue(id, args)
                        }
                        if (previewDelegate.isInitialized()) preview.configurationChanged()
                    }
                    withContext(Dispatchers.Main.immediate) { WidgetProviders.updateAll(app) }
                }
                "widget.refresh" -> withContext(Dispatchers.Main.immediate) { WidgetProviders.updateAll(app) }
                "widget.pin" -> withContext(Dispatchers.Main.immediate) {
                    val provider = WidgetProviders.classForSize(args.text("size")) ?: error("SYSTEM_WIDGET_SIZE")
                    val manager = AppWidgetManager.getInstance(app)
                    check(manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(ComponentName(app, provider), null, null))
                }
                "widget.preview" -> return@withContext readWidgetPreview(identity, args)
                "cache.clear" -> {
                    val captured = native(identity)
                    val selected = (args["ids"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }.distinct()
                    require(selected.isNotEmpty() && selected.all { it in setOf("temporary", "battery", "charge", "estimate", "logs") })
                    val cleared = JSONArray(); val failed = JSONArray()
                    for (id in selected) {
                        checkNative(identity, captured)
                        try { CouiUtilityStorage.clear(app, id, captured); cleared.put(id) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { failed.put(id) }
                    }
                    return@withContext json(JSONObject().put("cleared", cleared).put("failed", failed))
                }
                "logs.detail" -> AppLog.setDetailEnabled(app, args.flag("enabled"))
                "logs.clear" -> AppLog.clear(app)
                "logs.export" -> {
                    val version = BuildConfig.VERSION_NAME
                    val text = "App v$version (${BuildConfig.VERSION_CODE})\n" +
                        CouiLogReader.exportText(app, repository.state.value.accounts.map { it.token })
                    val uri = withContext(Dispatchers.Main.immediate) {
                        suspendCancellableCoroutine<Uri?> { continuation ->
                            check(exportResult == null)
                            exportResult = continuation
                            continuation.invokeOnCancellation { exportResult = null }
                            export.launch("zeeho-app-log-v$version-${System.currentTimeMillis()}.txt")
                        }
                    }
                    if (uri != null) {
                        check(identity)
                        app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                            ?: error("SYSTEM_EXPORT_FAILED")
                    }
                }
                "automation.save" -> saveAutomation(identity, args)
                "capture.open" -> {
                    val intent = app.packageManager.getLaunchIntentForPackage("com.cfmoto") ?: error("SYSTEM_OFFICIAL_APP_MISSING")
                    withContext(Dispatchers.Main.immediate) { activity.startActivity(intent) }
                }
                "capture.start" -> {
                    val officialIntent = app.packageManager.getLaunchIntentForPackage("com.cfmoto")
                        ?: error("SYSTEM_OFFICIAL_APP_MISSING")
                    val prepared = withContext(Dispatchers.Main.immediate) { VpnService.prepare(activity) }
                    val granted = prepared == null || withContext(Dispatchers.Main.immediate) {
                        suspendCancellableCoroutine<Boolean> { continuation ->
                            check(vpnResult == null)
                            vpnResult = continuation
                            continuation.invokeOnCancellation { vpnResult = null }
                            vpn.launch(prepared)
                        }
                    }
                    check(identity)
                    if (!granted) { NativeStore.setCaptureState(app, "denied", app.getString(R.string.ccap_vpn_denied)); error("SYSTEM_VPN_DENIED") }
                    CaptureLog.begin(app, "shared capture start")
                    NativeStore.setCaptureState(app, "waiting", null)
                    AutoCaptureService.start(app)
                    withContext(Dispatchers.Main.immediate) { activity.startActivity(officialIntent) }
                }
                "capture.stop" -> {
                    AutoCaptureService.stop(app)
                    withTimeout(5_000) {
                        while (AutoCaptureService.isRunning() || NativeStore.captureState(app) != "idle") delay(50)
                    }
                    check(!AutoCaptureService.isRunning()) { "SYSTEM_CAPTURE_STOP_FAILED" }
                    NativeStore.setCaptureState(app, "idle", null)
                }
                "capture.import" -> {
                    val raw = args.text("text").ifBlank { JSONObject(NativeStore.captureJson(app)).optString("token") }
                    repository.addToken(raw)
                    NativeStore.clearCapture(app)
                }
                "capture.clear" -> CaptureLog.clear(app)
                "capture.copy" -> withContext(Dispatchers.Main.immediate) {
                    app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Zeeho capture diagnostics", safe(CaptureLog.read(app))))
                }
                "task.sign", "task.quick", "task.claim", "task.single" -> return@withContext taskLock.withLock { taskAction(action, identity, args) }
                else -> error("SYSTEM_ACTION_UNAVAILABLE")
            }
            empty()
        }
    }

    private suspend fun recover(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
        return when (action) {
            "recovery.pick" -> {
                val uri = withContext(Dispatchers.Main.immediate) {
                    suspendCancellableCoroutine<Uri?> { continuation ->
                        check(backupResult == null)
                        backupResult = continuation
                        continuation.invokeOnCancellation { backupResult = null }
                        backupPicker.launch(arrayOf("application/zip", "application/json", "application/octet-stream", "text/plain"))
                    }
                } ?: return empty()
                check(identity)
                withContext(Dispatchers.IO) {
                    backups.values.forEach { it.plan.close() }; backups.clear()
                    val plan = CouiMigrationStore.backupPlan(app, uri)
                    try {
                        currentCoroutineContext().ensureActive(); check(identity)
                        val ticket = UUID.randomUUID().toString()
                        backups[ticket] = Backup(identity, plan, System.currentTimeMillis() + 300_000)
                        json(JSONObject().put("ticketId", ticket).put("accounts", plan.accounts.size)
                            .put("samples", plan.preview.samples).put("charges", plan.preview.charges)
                            .put("settings", plan.preview.settings).put("rides", plan.preview.rides)
                            .put("images", plan.preview.images).put("retained", plan.preview.retained)
                            .put("inductive", plan.preview.inductive).put("accountOnly", plan.accountOnly))
                    } catch (failure: Exception) { plan.close(); throw failure }
                }
            }
            "recovery.cancel" -> {
                withContext(Dispatchers.IO) { backups.remove(args.text("ticketId"))?.plan?.close() }
                empty()
            }
            "recovery.confirm" -> {
                val backup = backups.remove(args.text("ticketId")) ?: error("SYSTEM_CONFIRMATION_REQUIRED")
                try {
                    check(backup.identity == identity && backup.expiresAt > System.currentTimeMillis()) { "SYSTEM_STALE_IDENTITY" }
                    check(identity)
                    val captured = repository.captureFeatureIdentity()
                    repository.applyExternalSnapshot(captured) { before ->
                        // Store transaction owns categories, canonical/native authority and rollback.
                        val next = withContext(Dispatchers.IO) {
                            // Finish first-run legacy/source reconciliation before the archive bridge is armed.
                            // transaction() loads its before-image again; that load must not consume this import.
                            secureStore.read()
                            archiveBridge.arm(backup.plan, before)
                        }
                        try { AppSnapshotCodec.decode(secureStore.transaction(AppSnapshotCodec.encode(next))) }
                        finally { archiveBridge.disarm() }
                    }
                    empty()
                } finally { withContext(NonCancellable + Dispatchers.IO) { backup.plan.close() } }
            }
            else -> error("SYSTEM_ACTION_UNAVAILABLE")
        }
    }

    private fun widgetSize(id: Int): String = if (id == 0) "" else WidgetProviders.sizeForProvider(
        app, AppWidgetManager.getInstance(app).getAppWidgetInfo(id)?.provider,
    )

    private fun setWidgetValue(id: Int, args: JsonObject) {
        val field = args.text("field")
        val value = requireNotNull(args["value"]?.jsonPrimitive?.contentOrNull)
        when (field) {
            "vin" -> require(value.isEmpty() || repository.state.value.vehicles.any { it.vin == value })
            "showName", "showTime", "statsHidden", "mediumArt", "largeArt",
            "mediumControls", "largeControls" -> require(value == "0" || value == "1")
            "accent" -> require(value in setOf("auto", "mint", "blue", "amber"))
            else -> {
                val range = when (field) {
                    "dark" -> -1..3
                    "timeMode" -> 0..2
                    "tap" -> 0..1
                    "tripKm" -> 0..200
                    "reserveKm" -> 0..100
                    else -> error("SYSTEM_WIDGET_FIELD")
                }
                val number = value.toInt()
                require(number in range && value == number.toString())
            }
        }
        NativeStore.setWidgetFor(app, id, field, value)
        if (field == "showTime" && value == "1" && NativeStore.widgetTimeMode(app, id) == 2) {
            NativeStore.setWidgetFor(app, id, "timeMode", "0")
        }
        val actual = when (field) {
            "vin" -> NativeStore.widgetVin(app, id)
            "dark" -> NativeStore.widgetDark(app, id).toString()
            "showName" -> if (NativeStore.widgetShowName(app, id)) "1" else "0"
            "showTime" -> if (NativeStore.widgetShowTime(app, id)) "1" else "0"
            "timeMode" -> NativeStore.widgetTimeMode(app, id).toString()
            "tap" -> NativeStore.widgetTap(app, id).toString()
            "mediumArt", "largeArt", "mediumControls", "largeControls" ->
                if (NativeStore.widgetToggle(app, id, field)) "1" else "0"
            "statsHidden" -> if (NativeStore.widgetStatsHidden(app, id)) "1" else "0"
            "accent" -> NativeStore.widgetAccent(app, id)
            "tripKm" -> NativeStore.widgetTripKm(app, id).toString()
            "reserveKm" -> NativeStore.widgetReserveKm(app, id).toString()
            else -> error("SYSTEM_WIDGET_FIELD")
        }
        check(actual == value) { "SYSTEM_WIDGET_READBACK" }
    }

    /** Offscreen RemoteViews rendering reads cached data only; it never publishes or fetches. */
    private suspend fun readWidgetPreview(identity: SystemHostIdentity, args: JsonObject): JsonObject {
        val chargingArg = args["charging"]?.jsonPrimitive?.booleanOrNull
        val renderer = withContext(Dispatchers.Main.immediate) { preview }
        val ticket = renderer.begin(args.text("id").toInt(), args.text("size"), chargingArg)
        repeat(40) {
            currentCoroutineContext().ensureActive()
            check(identity)
            val reply = JSONObject(renderer.poll(ticket))
            if (reply.optBoolean("done")) return json(reply)
            delay(50)
        }
        error("SYSTEM_PREVIEW_TIMEOUT")
    }

    private fun packageUri() = Uri.parse("package:" + app.packageName)
    private suspend fun settings(candidates: List<Intent>) = withContext(Dispatchers.Main.immediate) {
        for (intent in candidates + Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri())) {
            try { activity.startActivity(intent); return@withContext }
            catch (_: android.content.ActivityNotFoundException) { }
            catch (_: SecurityException) { }
        }
        error("SYSTEM_SETTINGS_UNAVAILABLE")
    }

    private fun automation(identity: SystemHostIdentity): JsonObject {
        val captured = native(identity)
        return synchronized(NativeStore.LOCK) {
            checkNative(identity, captured)
            val rows = JSONArray()
            repository.state.value.accounts.forEach { account ->
                val entry = AccountPool.find(app, account.id)
                val valid = entry != null && entry.token == account.token && entry.uid == account.userid
                val settings = NativeStore.autoTaskSettings(app, account.id)
                rows.put(JSONObject().put("id", account.id).put("available", valid).put("participating", valid && entry!!.participating)
                    .put("sign", settings.sign).put("tasks", settings.tasks).put("content", settings.content)
                    .put("delete", settings.delete).put("gap", settings.gap))
            }
            json(JSONObject().put("enabled", NativeStore.autoEnabled(app)).put("time", NativeStore.autoTime(app))
                .put("random", NativeStore.autoRandomEnabled(app)).put("range", NativeStore.autoRandomRangeMinutes(app))
                .put("background", NativeStore.backgroundEnabled(app)).put("accounts", rows)
                .put("lastAt", NativeStore.autoLastAt(app)).put("lastResult", safe(NativeStore.autoLastResult(app))))
        }
    }

    private fun saveAutomation(identity: SystemHostIdentity, draft: JsonObject) {
        val captured = native(identity)
        synchronized(NativeStore.LOCK) {
            checkNative(identity, captured)
            val baseline = automationBaselines[identity] ?: error("SYSTEM_RELOAD_REQUIRED")
            check(automation(identity).toString() == baseline) { "SYSTEM_SETTINGS_CHANGED" }
            require(NativeStore.validTime(draft.text("time")))
            val rows = (draft["accounts"] as? JsonArray).orEmpty().map { it.jsonObject }
            // Validate every row before the first write.
            rows.forEach { row ->
                require(row.text("content").length <= 2000 && row.number("gap") in 0..60000)
                val account = repository.state.value.accounts.firstOrNull { it.id == row.text("id") } ?: error("SYSTEM_STALE_IDENTITY")
                val target = AccountPool.find(app, account.id) ?: error("SYSTEM_NATIVE_IDENTITY_PENDING")
                check(target.token == account.token && target.uid == account.userid)
            }
            rows.forEach { row ->
                val target = AccountPool.find(app, row.text("id")) ?: error("SYSTEM_STALE_IDENTITY")
                check(NativeStore.patchAutoScope(app, captured, target, JSONObject().put("accountId", row.text("id"))
                    .put("sign", row.flag("sign")).put("tasks", row.flag("tasks"))))
                check(NativeStore.patchAutoTaskParams(app, captured, target, JSONObject().put("accountId", row.text("id"))
                    .put("postContent", row.text("content")).put("deleteAfterPost", row.flag("delete")).put("gapMs", row.number("gap"))))
            }
            val oldEnabled = NativeStore.autoEnabled(app)
            val scheduleChanged = NativeStore.autoTime(app) != draft.text("time") || NativeStore.autoRandomEnabled(app) != draft.flag("random") ||
                NativeStore.autoRandomRangeMinutes(app) != draft.number("range")
            NativeStore.setAuto(app, draft.flag("enabled"), draft.text("time"), draft.flag("random"), draft.number("range"),
                NativeStore.autoContent(app), NativeStore.autoDelete(app), NativeStore.autoGap(app), NativeStore.autoLastResult(app))
            // A settings save never catches up or executes imported/pending work.
            if (draft.flag("enabled") && (!oldEnabled || scheduleChanged)) AutoTaskScheduler.scheduleTomorrow(app)
            if (!draft.flag("enabled") && oldEnabled) AutoTaskScheduler.cancel(app)
            val background = draft.flag("background")
            if (background != NativeStore.backgroundEnabled(app)) {
                NativeStore.setBackgroundEnabled(app, background)
                if (background) { MonitorScheduler.ensure(app); MonitorService.start(app) }
                else { MonitorScheduler.cancel(app); MonitorService.stop(app) }
            }
            automationBaselines[identity] = automation(identity).toString()
        }
    }

    private suspend fun taskRead(identity: SystemHostIdentity): JsonObject {
        val captured = native(identity)
        val api = ApiClient(captured.token, AppLog.scope(app, captured, "shared-tasks"))
        suspend fun call(operation: () -> ApiClient.Result): JSONObject {
            currentCoroutineContext().ensureActive()
            checkNative(identity, captured)
            val reply = operation()
            if (!currentCoroutineContext().isActive) { reply.discard("cancelled"); currentCoroutineContext().ensureActive() }
            if (!current(identity) || !NativeStore.sameAccount(app, captured) || !NativeStore.sameVehicle(app, captured)) {
                reply.discard("stale_identity"); error("SYSTEM_STALE_IDENTITY")
            }
            return JSONObject().put("ok", reply.ok && !reply.auth).put("auth", reply.auth).put("data", reply.data ?: JSONObject.NULL)
        }
        val count = call { api.signinCount() }
        val tasks = call { api.integralTasks(captured.uid) }
        val integral = call { api.integralTotal(captured.uid) }
        val day = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"))
        val sign = count.optJSONObject("data").takeIf { count.optBoolean("ok") }
        val days = ApiClient.nonNegativeInt(sign, "count")
        val status = ApiClient.nonNegativeInt(sign, "signStatus").takeIf { it in 0..9 }
        val remaining = if (days > 0 && days % 30 != 0) 30 - days % 30 else 30
        val estimate = if (days >= 0 && status != null) day.plusDays((remaining - if (status == 1) 0 else 1).toLong()).toString() else ""
        val claimed = NativeStore.prizeOn(app, captured.accountId, day.toString())
        checkNative(identity, captured)
        return json(JSONObject().put("count", count).put("tasks", tasks).put("integral", integral)
            .put("claimed", claimed).put("blindExpectedDate", estimate).put("readAt", System.currentTimeMillis()))
    }

    private suspend fun taskAction(action: String, identity: SystemHostIdentity, args: JsonObject): JsonObject {
        val captured = native(identity)
        val api = ApiClient(captured.token, AppLog.scope(app, captured, "shared-tasks"))
        val notes = JSONArray()
        suspend fun call(operation: () -> ApiClient.Result): ApiClient.Result {
            currentCoroutineContext().ensureActive()
            checkNative(identity, captured)
            val reply = operation()
            if (!currentCoroutineContext().isActive) { reply.discard("cancelled"); currentCoroutineContext().ensureActive() }
            if (!current(identity) || !NativeStore.sameAccount(app, captured) || !NativeStore.sameVehicle(app, captured)) {
                reply.discard("stale_identity"); error("SYSTEM_STALE_IDENTITY")
            }
            check(!reply.auth) { "SYSTEM_AUTH_EXPIRED" }
            return reply
        }
        fun note(reply: ApiClient.Result) { notes.put(safe(reply.message.ifBlank { if (reply.ok) app.getString(R.string.cat_task_verified) else app.getString(R.string.cat_task_verify_failed) })) }
        if (action == "task.sign" || action == "task.quick") {
            val count = call { api.signinCount() }
            if (!count.ok || ApiClient.obj(count)?.optInt("signStatus", -1) != 1) note(call { api.signin() })
        }
        if (action == "task.quick" || action == "task.single") {
            val tasks = call { api.integralTasks(captured.uid) }
            val rows = ApiClient.obj(tasks)?.optJSONArray("ps0003_01_002_VOList")
            check(tasks.ok && rows != null)
            val attempted = mutableSetOf<String>()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val code = row.optString("code")
                if (row.optString("completeFlag") == "0" || !attempted.add(code) ||
                    (action == "task.single" && code != args.text("code"))) continue
                checkNative(identity, captured)
                when (code) {
                    "1023" -> {
                        val content = args.text("content").trim().take(2000).ifBlank { app.getString(R.string.cat_task_default_post) }
                        val day = LocalDate.now().toString()
                        val gate = synchronized(NativeStore.LOCK) {
                            checkNative(identity, captured)
                            val prefs = app.getSharedPreferences("coui_manual_tasks", 0)
                            if (NativeStore.autoPostedOn(app, captured.accountId, day) || prefs.getString(captured.accountId, "") == day) false
                            else {
                                check(prefs.edit().putString(captured.accountId, day).commit())
                                NativeStore.setAutoPostDate(app, captured.accountId, day); true
                            }
                        }
                        if (!gate) continue
                        val before = call { api.postMine(captured.uid) }
                        val baseline = if (before.ok) SocialPosts.baseline(ApiClient.socialPosts(before)) else null
                        if (baseline == null) continue
                        val started = System.currentTimeMillis()
                        val published = call { api.publish(content) }
                        val ended = System.currentTimeMillis()
                        note(published)
                        if (!published.ok && published.http in 200..299 && published.code.isNotEmpty()) continue
                        // Delete only a uniquely proven new post; ambiguous evidence retains it.
                        var removed = false
                        for (attempt in 0 until SocialPosts.LOOKUP_ATTEMPTS) {
                            if (attempt > 0) delay(SocialPosts.LOOKUP_GAP_MS.toLong())
                            val after = call { api.postMine(captured.uid) }
                            if (!after.ok) continue
                            val match = SocialPosts.match(baseline, ApiClient.socialPosts(after), captured.uid, content, started, ended)
                            if (match.unsafe) break
                            if (match.id.isNullOrEmpty()) continue
                            note(call { api.deletePost(match.id) }); removed = true; break
                        }
                        if (!removed) notes.put(app.getString(R.string.cat_task_post_retained))
                    }
                    "1026", "1024" -> {
                        val square = call { api.postSquare() }
                        val post = ApiClient.squarePostId(square)
                        if (!square.ok || post.isNullOrBlank()) continue
                        if (code == "1026") note(call { api.like(post) })
                        else { val shared = call { api.share(post) }; note(shared); if (shared.ok) note(call { api.adjustShare() }) }
                    }
                    else -> continue
                }
                delay(1500)
            }
        }
        if (action == "task.claim" || action == "task.quick") {
            val day = AutoTaskRunner.beijingDay(System.currentTimeMillis())
            if (!NativeStore.prizeOn(app, captured.accountId, day)) {
                val count = call { api.signinCount() }
                val data = ApiClient.obj(count)
                val days = if (count.ok) ApiClient.nonNegativeInt(data, "count") else -1
                if (data?.optInt("signStatus", -1) == 1 && days > 0 && days % 30 == 0) {
                    val info = call { api.signinInfo(day.substring(0, 7)) }
                    if (info.ok && ApiClient.obj(info)?.optString("signPrizeDate") == day &&
                        day == AutoTaskRunner.beijingDay(System.currentTimeMillis())) {
                        val prize = call { api.supplementPrize(day) }
                        check(day == AutoTaskRunner.beijingDay(System.currentTimeMillis()))
                        val success = prize.ok && !ApiClient.isWafReject(prize) && prize.code == "10000"
                        if (success || (prize.already && !ApiClient.isWafReject(prize))) synchronized(NativeStore.LOCK) {
                            checkNative(identity, captured)
                            if (success) NativeStore.setPrize(app, captured.accountId, ApiClient.prizeName(prize), ApiClient.prizeIntegral(prize), ApiClient.prizeType(prize), day)
                            else NativeStore.setPrizeClaimed(app, captured.accountId, day)
                        }
                        note(prize)
                    }
                }
            }
        }
        val result = taskRead(identity).toMutableMap()
        // 单条完成必须按「选中的那一条」回读并明确给出结论，不能只把请求成功当完成。
        if (action == "task.single") {
            val code = args.text("code")
            val rows = ((result["tasks"] as? JsonObject)?.get("data") as? JsonObject)
                ?.get("ps0003_01_002_VOList") as? JsonArray
            val done = rows?.any { element ->
                val row = element as? JsonObject ?: return@any false
                val flag = (row["completeFlag"] as? JsonPrimitive)?.content?.trim()
                (row["code"] as? JsonPrimitive)?.contentOrNull == code &&
                    (flag == "0" || flag?.toDoubleOrNull() == 0.0)
            } == true
            notes.put(app.getString(if (done) R.string.cat_task_verified else R.string.cat_task_verify_failed))
        }
        result["notes"] = Json.parseToJsonElement(notes.toString())
        return JsonObject(result)
    }

    override fun close() {
        vpnResult?.cancel(); exportResult?.cancel(); backupResult?.cancel()
        vpn.unregister(); export.unregister(); backupPicker.unregister()
        backups.values.forEach { it.plan.close() }; backups.clear()
        if (previewDelegate.isInitialized()) preview.close()
        automationBaselines.clear()
    }
}

/** Full-archive participant in AndroidSecureAppStore's durable transaction.
 * The native migration codec still owns preflight, merge/deduplication and category mapping.
 * This outer journal retains its before-images until the KMP snapshot AND native readback commit.
 */
public class AndroidSystemArchiveBridge(context: Context, private val delegate: AndroidStorageBridge) : AndroidVerifiedStorageBridge, AndroidRetainedStorageBridge {
    private val app = context.applicationContext
    private val storage = CouiAccountStorage(app)
    private val stage = File(app.noBackupFilesDir, "kmp-system-archive-v1")
    private val lock = Any()
    private data class Armed(val plan: CouiMigrationPlan, val merged: CouiAccountStorage.MigrationMerge, val next: SharedAppState)
    private var armed: Armed? = null
    private val prefsNames = listOf("webnext_native", "coui_ui", "market_routes", "zeeho_cast", "zeeho_cast_learned", "coui_vehicle_style")

    internal fun arm(plan: CouiMigrationPlan, before: SharedAppState): SharedAppState = synchronized(lock) {
        check(armed == null) { "SYSTEM_ARCHIVE_BUSY" }
        val current = storage.load()
        check(current.accounts.map { Triple(it.id, it.token, it.userid) } == before.accounts.map { Triple(it.id, it.token, it.userid) } &&
            current.activeId == before.currentAccountId) { "SYSTEM_NATIVE_IDENTITY_PENDING" }
        val merged = CouiFullMigration.mergeSelection(plan, CouiAccountStorage.mergeMigration(current, plan.accounts, plan.active, plan.selectedVin))
        val members = merged.snapshot.vehicles.orEmpty()
        val selection = members.firstOrNull { it.vin == merged.snapshot.selectedVin && it.ownerAccountId == merged.snapshot.selectedVehicleAccountId }
            ?: members.filter { it.vin == merged.snapshot.selectedVin }.singleOrNull()
        val fixed = merged.copy(snapshot = merged.snapshot.copy(selectedVin = selection?.vin.orEmpty(), selectedVehicleAccountId = selection?.ownerAccountId.orEmpty()))
        val next = before.copy(accounts = fixed.snapshot.accounts.map { AppAccount(it.id, it.token, it.userid, it.name, it.confirmedName) },
            currentAccountId = fixed.snapshot.activeId, vehicles = members.map { AppVehicle(it.vin, it.name, it.ownerAccountId, Json.parseToJsonElement(it.raw.toString()).jsonObject) },
            selectedVin = selection?.vin.orEmpty(), selectedVehicleAccountId = selection?.ownerAccountId.orEmpty(), responses = emptyMap(), status = null, control = null)
        AppSnapshotCodec.encode(next) // Complete validation before any category write.
        armed = Armed(plan, fixed, next)
        next
    }
    internal fun disarm() { synchronized(lock) { armed = null } }
    override fun retainedAccountId(userId: String): String? =
        (delegate as? AndroidRetainedStorageBridge)?.retainedAccountId(userId)
    override fun prepareRevoked(transactionId: String, previousSnapshot: String?, nextSnapshot: String, accountIds: Set<String>): String = synchronized(lock) {
        check(armed == null) { "SYSTEM_ARCHIVE_BUSY" }
        val retained = delegate as? AndroidRetainedStorageBridge ?: error("SYSTEM_RETAINED_BRIDGE_REQUIRED")
        retained.prepareRevoked(transactionId, previousSnapshot, nextSnapshot, accountIds)
    }
    override fun prepareLegacySnapshot(source: String): String = delegate.prepareLegacySnapshot(source)
    override fun prepare(transactionId: String, previousSnapshot: String?, nextSnapshot: String): String =
        prepareVerified(transactionId, previousSnapshot, nextSnapshot, emptySet())

    override fun prepareVerified(transactionId: String, previousSnapshot: String?, nextSnapshot: String, verifiedAccountIds: Set<String>): String = synchronized(lock) {
        if (stage.exists() && File(stage, "committed").isFile) deleteStage()
        val pending = armed
        if (pending == null) return@synchronized if (delegate is AndroidVerifiedStorageBridge)
            delegate.prepareVerified(transactionId, previousSnapshot, nextSnapshot, verifiedAccountIds)
            else delegate.prepare(transactionId, previousSnapshot, nextSnapshot)
        check(verifiedAccountIds.isEmpty()) { "SYSTEM_ARCHIVE_VERIFICATION" }
        check(AppSnapshotCodec.decode(nextSnapshot) == AppSnapshotCodec.decode(AppSnapshotCodec.encode(pending.next))) { "SYSTEM_ARCHIVE_SNAPSHOT" }
        if (stage.exists() && File(stage, "committed").isFile) deleteStage()
        check(!stage.exists()) { "SYSTEM_ARCHIVE_RECOVERY_REQUIRED" }
        check(stage.mkdir()); Os.chmod(stage.path, 0x1c0)
        try {
            BatteryHistory.migrationLocked { ChargeLog.migrationLocked { RideStore.migrationLocked {
                // Plan the exact same destination whitelist before creating the first before-image.
                val destinations = linkedSetOf<String>()
                val source = pending.plan.source
                if (source != null) {
                    File(source, "battery").listFiles().orEmpty().forEach { destinations += "battery/" + it.name }
                    File(source, "charge-history").listFiles().orEmpty().filter { it.name != "floor.json" }.forEach { file ->
                        val row = JSONObject(file.readText(Charsets.UTF_8))
                        val owner = pending.merged.ids[row.getString("ownerId")] ?: error("SYSTEM_ARCHIVE_OWNER")
                        destinations += "charge-history/" + ChargeLog.migrationName(owner, row.getString("ownerUid"), row.getString("vin"))
                    }
                    val writes = linkedMapOf<String, File>()
                    val scratch = File(stage, "scratch").also { check(it.mkdir()) }
                    CouiFullMigration.prepareExtras(app, pending.plan, pending.merged.snapshot, pending.merged.ids, writes, scratch)
                    destinations += writes.keys
                }
                // The canonical file participates too: CouiMigrationStore writes it before native projection.
                destinations += "coui_accounts_v1.json"
                val files = JSONArray(); var total = 0L
                for (relative in destinations) {
                    val target = target(relative)
                    val row = JSONObject().put("path", relative).put("present", target.exists())
                    if (target.exists()) {
                        check(target.isFile && !Files.isSymbolicLink(target.toPath()))
                        total += target.length(); check(total <= 512L * 1024 * 1024) { "SYSTEM_ARCHIVE_LIMIT" }
                        val copy = File(stage, "before-" + files.length())
                        copyAtomic(copy, target)
                        row.put("sha", FullMigrationArchive.sha(copy))
                    }
                    files.put(row)
                }
                val prefs = JSONObject()
                for (name in prefsNames) {
                    val values = JSONObject()
                    app.getSharedPreferences(name, 0).all.forEach { (key, value) -> values.put(key, encodePreference(value)) }
                    prefs.put(name, values)
                }
                val panel = JSONObject(PanelStore.all(app)) // A failed read is not an empty baseline.
                val journal = JSONObject().put("v", 1).put("id", transactionId).put("files", files).put("prefs", prefs).put("panel", panel)
                atomicText(File(stage, "journal.json"), journal.toString())
                val prepared = delegate.prepare(transactionId, previousSnapshot, nextSnapshot)
                CouiMigrationStore.apply(app, pending.plan, pending.merged.snapshot, pending.merged.ids, storage)
                // Prevent imported credentials from acquiring authority between prepare and shared readback.
                CouiAccountRetention.beginRecovery(app)
                prepared
            } } }
        } catch (failure: Exception) { throw failure } // Store invokes rollback, including partially prepared categories.
    }

    override fun isReconciled(snapshot: String): Boolean = synchronized(lock) {
        if (armed != null || stage.exists()) return@synchronized false
        delegate.isReconciled(snapshot)
    }

    override fun commit(transactionId: String, nextSnapshot: String) = synchronized(lock) {
        val journal = readJournal(transactionId)
        // The shared snapshot already passed durable readback. Canonical validation must precede
        // native projection, whose readback consults the recovery gate.
        io.github.lswlc33.zeehocoui.data.publishAndroidRecovery(
            recoveryRequired = journal != null,
            restoreBeforePublication = {},
            validateCanonicalAndReopen = { CouiAccountRetention.completeRecovery(app) },
            reblock = { CouiAccountRetention.beginRecovery(app) },
        ) {
            delegate.commit(transactionId, nextSnapshot)
            if (journal != null) atomicText(File(stage, "committed"), transactionId)
        }
        if (journal != null) {
            // Once committed, cleanup failure must not turn successful imports into a replay.
            runCatching { deleteStage() }
        }
    }

    override fun rollback(transactionId: String, previousSnapshot: String?) = synchronized(lock) {
        val journal = readJournal(transactionId)
        io.github.lswlc33.zeehocoui.data.publishAndroidRecovery(
            recoveryRequired = journal != null,
            restoreBeforePublication = {
                if (journal != null) {
                    CouiAccountRetention.beginRecovery(app)
                    BatteryHistory.migrationLocked { ChargeLog.migrationLocked { RideStore.migrationLocked {
                        // Recover the interrupted inner transaction, then restore the complete outer baseline.
                        CouiMigrationStore.recover(app)
                        CouiAccountRetention.beginRecovery(app)
                        val files = journal.getJSONArray("files")
                        for (i in 0 until files.length()) {
                            val row = files.getJSONObject(i); val target = target(row.getString("path"))
                            if (row.getBoolean("present")) {
                                val copy = File(stage, "before-" + i)
                                check(copy.isFile && FullMigrationArchive.sha(copy) == row.getString("sha")) { "SYSTEM_ARCHIVE_RECOVERY_REQUIRED" }
                                copyAtomic(target, copy)
                            } else {
                                Files.deleteIfExists(target.toPath())
                                Files.deleteIfExists(File(target.path + ".bak").toPath())
                                Files.deleteIfExists(File(target.path + ".new").toPath())
                            }
                        }
                        val before = journal.getJSONObject("panel")
                        val now = JSONObject(PanelStore.all(app))
                        val removes = JSONArray(now.keys().asSequence().filter { !before.has(it) }.toList())
                        check(PanelStore.commit(app, JSONObject().put("puts", before).put("removes", removes).toString()))
                        val prefs = journal.getJSONObject("prefs")
                        for (name in prefsNames) restorePreferences(app.getSharedPreferences(name, 0), prefs.getJSONObject(name))
                    } } }
                }
            },
            validateCanonicalAndReopen = { CouiAccountRetention.completeRecovery(app) },
            reblock = { CouiAccountRetention.beginRecovery(app) },
        ) {
            delegate.rollback(transactionId, previousSnapshot)
            if (stage.exists()) deleteStage()
        }
    }

    private fun readJournal(id: String): JSONObject? {
        if (!stage.exists()) return null
        check(!Files.isSymbolicLink(stage.toPath()) && stage.isDirectory) { "SYSTEM_ARCHIVE_RECOVERY_REQUIRED" }
        val file = File(stage, "journal.json")
        if (!file.exists()) return null
        check(!Files.isSymbolicLink(file.toPath()) && file.length() <= 32L * 1024 * 1024)
        val row = AtomicFile(file).openRead().use { JSONObject(it.reader(Charsets.UTF_8).readText()) }
        check(row.optInt("v") == 1 && row.getString("id") == id) { "SYSTEM_ARCHIVE_TRANSACTION" }
        return row
    }

    private fun target(relative: String): File {
        require(relative == "coui_accounts_v1.json" || relative.matches(Regex("battery/hist-[0-9a-f]{16}[.]bin")) ||
            relative.matches(Regex("charge-history/charge-[0-9a-f]{64}[.]json")) || CouiFullMigration.destination(relative))
        val root = (if (relative.startsWith("private-vault/")) app.noBackupFilesDir else app.filesDir).canonicalFile
        val output = File(root, relative.removePrefix("private-vault/"))
        check(output.canonicalPath.startsWith(root.path + File.separator))
        var ancestor: File? = output
        while (ancestor != null && ancestor != root) { check(!Files.isSymbolicLink(ancestor.toPath())); ancestor = ancestor.parentFile }
        return output
    }
    private fun copyAtomic(output: File, input: File) {
        check(!Files.isSymbolicLink(input.toPath()) && input.isFile && input.length() <= 64L * 1024 * 1024)
        output.parentFile!!.mkdirs()
        check(!Files.isSymbolicLink(output.toPath()) && !Files.isSymbolicLink(output.parentFile!!.toPath()))
        val atomic = AtomicFile(output); var stream: FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            input.inputStream().use { inputStream -> inputStream.copyTo(checkNotNull(stream)) }
            stream.flush(); stream.fd.sync(); atomic.finishWrite(stream); stream = null
            Os.chmod(output.path, 0x180)
            check(FullMigrationArchive.sha(output) == FullMigrationArchive.sha(input))
        } catch (failure: Exception) { if (stream != null) atomic.failWrite(stream); throw failure }
    }
    private fun atomicText(output: File, value: String) {
        val atomic = AtomicFile(output); var stream: FileOutputStream? = null
        try {
            stream = atomic.startWrite(); stream.write(value.toByteArray(Charsets.UTF_8)); stream.flush(); stream.fd.sync()
            atomic.finishWrite(stream); stream = null; Os.chmod(output.path, 0x180)
            check(atomic.openRead().use { it.reader(Charsets.UTF_8).readText() } == value)
        } catch (failure: Exception) { if (stream != null) atomic.failWrite(stream); throw failure }
    }
    private fun encodePreference(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Long -> JSONObject().put("type", "long").put("value", value)
        is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
        is String -> JSONObject().put("type", "string").put("value", value)
        is Set<*> -> JSONObject().put("type", "set").put("value", JSONArray(value.toList()))
        else -> error("SYSTEM_ARCHIVE_PREFERENCE")
    }
    private fun restorePreferences(preferences: SharedPreferences, rows: JSONObject) {
        val editor = preferences.edit().clear()
        for (key in rows.keys()) {
            val row = rows.getJSONObject(key)
            when (row.getString("type")) {
                "boolean" -> editor.putBoolean(key, row.getBoolean("value"))
                "int" -> editor.putInt(key, row.getInt("value"))
                "long" -> editor.putLong(key, row.getLong("value"))
                "float" -> editor.putFloat(key, row.getDouble("value").toFloat())
                "string" -> editor.putString(key, row.getString("value"))
                "set" -> editor.putStringSet(key, row.getJSONArray("value").let { values -> (0 until values.length()).map { values.getString(it) }.toSet() })
                else -> error("SYSTEM_ARCHIVE_PREFERENCE")
            }
        }
        check(editor.commit()) { "SYSTEM_ARCHIVE_RECOVERY_REQUIRED" }
    }
    private fun deleteStage() {
        check(stage.canonicalFile == File(app.noBackupFilesDir, "kmp-system-archive-v1").canonicalFile && !Files.isSymbolicLink(stage.toPath()))
        check(stage.deleteRecursively()) { "SYSTEM_ARCHIVE_CLEANUP" }
    }
}

