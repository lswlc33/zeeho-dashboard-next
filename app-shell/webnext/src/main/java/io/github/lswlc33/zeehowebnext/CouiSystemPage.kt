package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.graphics.drawable.Icon
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private data class SystemSnapshot(
    /** 首次读取完成前不显示「未允许」这类判断，避免把默认值当成检测结果。 */
    val loaded: Boolean = false,
    val background: Boolean = false,
    val running: Boolean = false,
    val foreground: Boolean = false,
    val scheduled: Boolean = false,
    val notifications: Map<String, Boolean> = emptyMap(),
    val notificationsAllowed: Boolean = false,
    val batteryIgnoring: Boolean = false,
    val exactAlarm: Boolean = false,
    val lastPoll: Long = 0,
    val updatedAt: Long = 0,
    val widgetBound: Boolean = false,
    val overlay: BackgroundProtection.Snapshot? = null,
    val root: org.json.JSONObject = org.json.JSONObject(),
    val heartbeat: Long = 0,
    val coolingDown: Boolean = false,
    val monitor: MonitorSummary = MonitorSummary(),
)

private val couiNotifyGroups = linkedMapOf(
    "service" to R.string.cs_notify_service, "message" to R.string.cs_notify_message,
    "charge_start" to R.string.cs_notify_charge_start, "charge_progress" to R.string.cs_notify_charge_progress,
    "charge_full" to R.string.cs_notify_charge_full, "charge_stop" to R.string.cs_notify_charge_stop,
    "task" to R.string.cs_notify_task, "low" to R.string.cs_notify_low, "offline" to R.string.cs_notify_offline,
    "tire" to R.string.cs_notify_tire, "auth" to R.string.cs_notify_auth,
    "capture" to R.string.cs_notify_capture, "action" to R.string.cs_notify_action,
)

/** 每个分组的说明（与网页 NOTIFY_GROUPS 的 desc 同义：什么时候会发）。key 必须与上面一致。 */
private val couiNotifyHints = mapOf(
    "service" to R.string.cs_notify_service_desc, "message" to R.string.cs_notify_message_desc,
    "charge_start" to R.string.cs_notify_charge_start_desc, "charge_progress" to R.string.cs_notify_charge_progress_desc,
    "charge_full" to R.string.cs_notify_charge_full_desc, "charge_stop" to R.string.cs_notify_charge_stop_desc,
    "task" to R.string.cs_notify_task_desc, "low" to R.string.cs_notify_low_desc, "offline" to R.string.cs_notify_offline_desc,
    "tire" to R.string.cs_notify_tire_desc, "auth" to R.string.cs_notify_auth_desc,
    "capture" to R.string.cs_notify_capture_desc, "action" to R.string.cs_notify_action_desc,
)

/** 0 表示从没记录过；不能把它格式化成 1970 年。 */
@Composable
internal fun CouiNotificationHistoryPage(demo: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var rows by remember(demo) { mutableStateOf<List<org.json.JSONObject>?>(null) }
    LaunchedEffect(demo) { rows = if (demo) emptyList() else withContext(Dispatchers.IO) { NotifyLog.read(context) } }
    val snapshot = rows
    val never = stringResource(R.string.cs_never)
    CouiPage(title = stringResource(R.string.cs_notify_history), onBack = onBack, modifier = modifier) {
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                CardListGroup {
                    if (snapshot.isNullOrEmpty()) item { BasicComponent(summary = stringResource(
                        if (snapshot == null) R.string.cbg_loading else R.string.cs_notify_history_empty)) }
                    else snapshot.forEachIndexed { i, row -> item(key = i) { NotificationHistoryRow(row, never) } }
                }
            }
        }
    }
}

@Composable
private fun NotificationHistoryRow(row: org.json.JSONObject, never: String) {
    val content = row.optString("text").trim().ifBlank {
        stringResource(R.string.cs_notify_history_content_empty)
    }
    val status = if (row.optBoolean("ok")) {
        stringResource(R.string.cs_notify_history_status_sent)
    } else {
        row.optString("reason").trim().ifBlank {
            stringResource(R.string.cs_notify_history_status_failed)
        }
    }
    BasicComponent(
        title = row.optString("title").ifBlank { row.optString("kind") },
        summary = listOf(
            stringResource(R.string.cs_notify_history_content, content),
            stringResource(R.string.cs_notify_history_status, status),
            stringResource(R.string.cs_notify_history_time, couiSystemTime(row.optLong("at"), never)),
        ).joinToString("\n"),
    )
}

private fun couiSystemTime(at: Long, never: String): String =
    if (at <= 0) never else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(at))

@Composable
fun CouiSystemPage(id: String, repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val title = stringResource(when (id) {
        "widgets" -> R.string.coui_widgets
        "notifications" -> R.string.cbs_notifications_title
        else -> R.string.cbs_background_title
    })
    if (state.demo) {
        CouiPage(title = title, onBack = onBack, modifier = modifier) {
            item { io.github.suqi8.coui.kmp.basic.EmptyState(title = stringResource(R.string.coui_demo_readonly)) }
        }
        return
    }
    if (id == "widgets") {
        CouiWidgetSettingsPage(repository, onBack, modifier)
        return
    }
    val scope = rememberCoroutineScope()
    val snackbar = remember(id) { SnackbarHostState() }
    var snapshot by remember(id) { mutableStateOf(SystemSnapshot()) }
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember(id) { mutableStateOf(false) }
    var confirmBackground by remember(id) { mutableStateOf(false) }
    var confirmOverlay by remember(id) { mutableStateOf(false) }
    var confirmRoot by remember(id) { mutableStateOf(false) }
    var showRecentsHelp by remember(id) { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycleOwner, id) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (event == Lifecycle.Event.ON_RESUME) {
                if (id == "background") BackgroundProtection.refresh(context)
                revision++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 只在此页可见时核对运行态，返回系统授权页后也重新读取权限。
    LaunchedEffect(id, resumed) {
        if (id == "background" && resumed) while (true) { delay(2000); revision++ }
    }
    // 通知历史面板：直接读 NotifyLog 落盘的记录（最新在前），与原版 rawSheet 同源。
    var notifyHistory by remember(id) { mutableStateOf(false) }
    var historyRows by remember(id) { mutableStateOf<List<org.json.JSONObject>>(emptyList()) }
    var historyLoaded by remember(id) { mutableStateOf(false) }
    val failed = stringResource(R.string.cs_failed)
    val settingsFailed = stringResource(R.string.cs_settings_failed)
    val never = stringResource(R.string.cs_never)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    // 面板打开时读一次落盘记录（IO 线程，别在主线程解析 54KB JSON）。
    LaunchedEffect(id, notifyHistory) {
        if (id != "notifications" || !notifyHistory) return@LaunchedEffect
        historyRows = withContext(Dispatchers.IO) { NotifyLog.read(context) }
        historyLoaded = true
    }
    LaunchedEffect(id, revision, state.currentAccountId, state.selectedVin) {
        snapshot = withContext(Dispatchers.IO) {
            // 通知页只回读通知与挂件事实，不触发后台保护刷新、root 检测或额外轮询。
            if (id == "notifications") return@withContext SystemSnapshot(
                loaded = true,
                notifications = couiNotifyGroups.keys.associateWith { NativeStore.notifyOn(context, it) },
                notificationsAllowed = Notify.allowed(context),
                widgetBound = WidgetProviders.anyBound(context),
            )
            val power = context.getSystemService(PowerManager::class.java)
            val status = NativeStore.status(context)
            SystemSnapshot(
                loaded = true,
                overlay = BackgroundProtection.snapshot(context),
                root = org.json.JSONObject(RootSupervisor.status(context)),
                heartbeat = context.getSharedPreferences("webnext_keepalive", 0).getLong(Poller.NO_SECRET_HEARTBEAT, 0),
                coolingDown = android.os.SystemClock.elapsedRealtime() < maxOf(MonitorService.supervisorRetryAt(), RootSupervisor.retryAt()),
                background = NativeStore.backgroundEnabled(context), running = MonitorService.isRunning(),
                foreground = MonitorService.isForeground(), scheduled = MonitorScheduler.isScheduled(context),
                // 系统电池优化白名单与精确闹钟都是「系统检测到的事实」，不是本应用的状态位。
                batteryIgnoring = power?.isIgnoringBatteryOptimizations(context.packageName) == true,
                exactAlarm = AlarmScheduler.exactAllowed(context),
                lastPoll = NativeStore.lastPoll(context), updatedAt = status.updatedAt,
                monitor = MonitorSummary.read(context),
                widgetBound = WidgetProviders.anyBound(context),
            )
        }
    }
    fun save(action: () -> Unit) {
        scope.launch {
            busy = true
            try { withContext(Dispatchers.IO) { action() }; revision++ }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbar.showSnackbar(failed) }
            finally { busy = false }
        }
    }
    fun background(on: Boolean) = save {
        NativeStore.setBackgroundEnabled(context, on)
        if (on) { MonitorScheduler.ensure(context); MonitorService.start(context) }
        else { MonitorScheduler.cancel(context); MonitorService.stop(context) }
        BackgroundProtection.refresh(context)
    }
    // 厂商菜单不是 Android 公共 API：逐个候选尝试，最后退到应用详情；全都打不开才提示，不假装跳转成功。
    fun openSystemSettings(candidates: List<Intent>) {
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        for (intent in candidates + fallback) {
            try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return }
            catch (_: ActivityNotFoundException) { }
            catch (_: SecurityException) { }
        }
        scope.launch { snackbar.showSnackbar(settingsFailed) }
    }
    fun openOverlaySettings() = openSystemSettings(listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))))
    fun addTile() {
        if (Build.VERSION.SDK_INT < 33 || context !is Activity) {
            scope.launch { snackbar.showSnackbar(context.getString(R.string.cbg_tile_manual)) }
            return
        }
        try {
            context.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(context, BackgroundTileService::class.java), context.getString(R.string.cbg_tile_title),
                Icon.createWithResource(context, R.drawable.ic_background_sync), context.mainExecutor,
            ) { result ->
                val message = when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.cbg_tile_added
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.cbg_tile_exists
                    else -> R.string.cbg_tile_declined
                }
                scope.launch { snackbar.showSnackbar(context.getString(message)) }
            }
        } catch (_: RuntimeException) { scope.launch { snackbar.showSnackbar(context.getString(R.string.cbg_tile_manual)) } }
    }
    fun openAutostart() = openSystemSettings(listOf(
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
    ))
    fun openBatterySettings() {
        val appUri = Uri.parse("package:${context.packageName}")
        val candidates = buildList {
            // 还没豁免时先请求本应用的白名单，打不开再退到标准列表让用户自己找。
            if (!snapshot.batteryIgnoring) add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri))
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        openSystemSettings(candidates)
    }
    fun openExactAlarmSettings() {
        val candidates = buildList {
            // 「闹钟和提醒」是单应用特殊权限页；Android 11 及以下没有这项权限，直接退到应用详情。
            if (Build.VERSION.SDK_INT >= 31) {
                add(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
            }
        }
        openSystemSettings(candidates)
    }
    fun openNotificationSettings() {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= 26) {
                add(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        }
        openSystemSettings(candidates)
    }
    CouiPage(
        title = title,
        modifier = modifier, onBack = onBack, snackbarHostState = snackbar,
        overlays = {
            // 通知历史：原版 rawSheet 的内容——按时间倒序逐条列 kind / 标题 / 正文，失败的带原因。
            CouiBottomSheet(
                show = id == "notifications" && notifyHistory,
                title = stringResource(R.string.cs_notify_history),
                subtitle = if (historyLoaded) stringResource(R.string.cs_notify_history_hint, historyRows.size)
                    else stringResource(R.string.cbs_notify_history_description),
                onDismiss = { notifyHistory = false },
            ) {
                if (!historyLoaded) {
                    Text(
                        stringResource(R.string.cbg_loading),
                        Modifier.fillMaxWidth().padding(20.dp),
                        style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                } else if (historyRows.isEmpty()) {
                    Text(
                        stringResource(R.string.cs_notify_history_empty),
                        Modifier.fillMaxWidth().padding(20.dp),
                        style = COUITheme.textStyles.bodyM,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                } else {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        CardListGroup {
                            historyRows.forEachIndexed { index, row ->
                                item(key = "${row.optLong("at")}_$index") {
                                    NotificationHistoryRow(row, never)
                                }
                            }
                        }
                    }
                    androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
                }
            }
            CouiOverlayDialog(show = confirmBackground, title = stringResource(R.string.cs_enable_confirm), summary = stringResource(R.string.cs_enable_body), onDismissRequest = { confirmBackground = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmBackground = false }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), recommended = true, onClick = { confirmBackground = false; background(true) }),
                )
            }
            CouiOverlayDialog(show = confirmOverlay, title = stringResource(R.string.cbg_overlay_confirm), summary = stringResource(R.string.cbg_overlay_body), onDismissRequest = { confirmOverlay = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmOverlay = false }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), recommended = true, onClick = {
                        confirmOverlay = false; BackgroundProtection.setEnabled(context, true); revision++
                        if (!Settings.canDrawOverlays(context)) openOverlaySettings()
                    }),
                )
            }
            CouiOverlayDialog(show = confirmRoot, title = stringResource(R.string.crp_confirm), summary = stringResource(R.string.crp_confirm_body), onDismissRequest = { confirmRoot = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmRoot = false }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), recommended = true, onClick = {
                        confirmRoot = false; RootSupervisor.request(context); revision++
                    }),
                )
            }
            CouiOverlayDialog(show = showRecentsHelp, title = stringResource(R.string.cbg_recents), summary = stringResource(R.string.cbg_recents_body), onDismissRequest = { showRecentsHelp = false }) {
                DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(R.string.cbg_done), recommended = true, onClick = { showRecentsHelp = false }))
            }
        },
    ) {
        if (id == "background") {
            item("background") {
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item { SwitchPreference(title = stringResource(R.string.cs_background_enabled), summary = stringResource(R.string.cs_background_hint), checked = snapshot.background, enabled = snapshot.loaded && !busy && state.account != null, onCheckedChange = { if (it) confirmBackground = true else background(false) }) }
                        item { BasicComponent(title = stringResource(R.string.cs_service_state), summary = if (!snapshot.loaded) stringResource(R.string.cbg_loading) else stringResource(when {
                            !snapshot.background -> R.string.cbg_disabled
                            snapshot.coolingDown -> R.string.cbg_cooldown
                            snapshot.foreground -> R.string.cbg_foreground
                            snapshot.running -> R.string.cbg_running
                            else -> R.string.cbg_not_running
                        })) }
                        item { BasicComponent(title = if (!snapshot.loaded) stringResource(R.string.cbg_loading) else stringResource(if (snapshot.scheduled) R.string.cs_scheduled else R.string.cs_not_scheduled)) }
                        item { BasicComponent(title = stringResource(R.string.monitor_scope_title), summary = if (!snapshot.loaded) stringResource(R.string.cbg_loading) else stringResource(R.string.monitor_scope_values, snapshot.monitor.currentVehicles, snapshot.monitor.retainedAccounts, snapshot.monitor.retainedVehicles, snapshot.monitor.leaseMinutes)) }
                        item { BasicComponent(title = stringResource(R.string.monitor_queue_title), summary = stringResource(R.string.monitor_queue_values, snapshot.monitor.running, snapshot.monitor.queued, snapshot.monitor.retrying, snapshot.monitor.auth)) }
                        item { BasicComponent(title = stringResource(R.string.monitor_success_title), summary = couiSystemTime(snapshot.monitor.lastSuccess, never)) }
                        item { BasicComponent(title = stringResource(R.string.monitor_retry_title), summary = couiSystemTime(snapshot.monitor.nextRetry, never)) }
                        item { BasicComponent(title = stringResource(R.string.cs_refresh), enabled = !busy, onClick = { BackgroundProtection.refresh(context); revision++ }) }
                    }
                }
            }
            item("background_protection") {
                val overlay = snapshot.overlay
                if (overlay != null) CouiBackgroundProtectionCards(
                    overlay = overlay, root = snapshot.root, loaded = snapshot.loaded, busy = busy,
                    onOverlay = { if (it) confirmOverlay = true else { BackgroundProtection.setEnabled(context, false); revision++ } },
                    onPermission = { openOverlaySettings() }, onTile = { addTile() },
                    onRootRequest = { confirmRoot = true },
                )
            }
            item("runtime") {
                PreferenceCategory(title = stringResource(R.string.cs_runtime_details))
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item { BasicComponent(title = stringResource(R.string.cbg_heartbeat), summary = couiSystemTime(snapshot.heartbeat, never)) }
                        // 心跳与成功采样分别显示，网络失败不能被误判为进程停止。
                        item { BasicComponent(title = stringResource(R.string.cs_last_poll), summary = couiSystemTime(snapshot.lastPoll, never)) }
                        item { BasicComponent(title = stringResource(R.string.cs_updated_at), summary = couiSystemTime(snapshot.updatedAt, never)) }
                        item { BasicComponent(title = stringResource(R.string.cs_widget_bound), summary = stringResource(if (snapshot.widgetBound) R.string.cs_widget_bound_yes else R.string.cs_widget_bound_no)) }
                    }
                }
            }
            item("system") {
                PreferenceCategory(title = stringResource(R.string.cbg_system))
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item { ArrowPreference(title = stringResource(R.string.cs_battery_optimization), summary = stringResource(if (!snapshot.loaded) R.string.cbg_loading else if (snapshot.batteryIgnoring) R.string.cs_battery_ignoring else R.string.cs_battery_not_ignoring), onClick = { openBatterySettings() }) }
                        item { ArrowPreference(title = stringResource(R.string.cs_exact_alarm), summary = stringResource(when {
                            Build.VERSION.SDK_INT < 31 -> R.string.cs_exact_not_required
                            !snapshot.loaded -> R.string.cbg_loading
                            snapshot.exactAlarm -> R.string.cs_exact_allowed
                            else -> R.string.cs_exact_denied
                        }), onClick = { openExactAlarmSettings() }) }
                        item { ArrowPreference(title = stringResource(R.string.cbg_autostart), summary = stringResource(R.string.cbg_autostart_hint), onClick = { openAutostart() }) }
                        item { ArrowPreference(title = stringResource(R.string.cbg_recents), summary = stringResource(R.string.cbg_recents_hint), onClick = { showRecentsHelp = true }) }
                        item { ArrowPreference(title = stringResource(R.string.cs_system_settings), onClick = { openSystemSettings(emptyList()) }) }
                    }
                }
            }
        } else if (id == "notifications") {
            item("notification_permission") {
                PreferenceCategory(title = stringResource(R.string.cbs_notification_permission))
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.cs_permission),
                                summary = stringResource(if (!snapshot.loaded) R.string.cbg_loading
                                    else if (snapshot.notificationsAllowed) R.string.cs_notify_allowed else R.string.cs_notify_denied),
                                enabled = snapshot.loaded && !busy,
                                onClick = {
                                    // 只有用户点击才申请通知权限；已授权或旧系统跳到本应用通知设置。
                                    if (Build.VERSION.SDK_INT >= 33 && !snapshot.notificationsAllowed) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    else openNotificationSettings()
                                },
                            )
                        }
                    }
                }
            }
            item("notify_history_entry") {
                PreferenceCategory(title = stringResource(R.string.cs_notify_history))
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.cs_notify_history),
                                summary = if (historyLoaded) stringResource(R.string.cs_notify_history_hint, historyRows.size)
                                    else stringResource(R.string.cbs_notify_history_description),
                                onClick = { historyLoaded = false; notifyHistory = true },
                            )
                        }
                    }
                }
            }
            item("notifications") {
                PreferenceCategory(title = stringResource(R.string.cs_notification_groups))
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (snapshot.loaded && !snapshot.notificationsAllowed) {
                            item(key = "notify_allowed") { BasicComponent(summary = stringResource(R.string.cs_notify_denied_hint)) }
                        }
                        couiNotifyGroups.forEach { (group, title) ->
                            item(key = group) {
                                SwitchPreference(
                                    title = stringResource(title),
                                    summary = stringResource(couiNotifyHints.getValue(group)),
                                    checked = snapshot.notifications[group] == true,
                                    enabled = snapshot.loaded && !busy,
                                    onCheckedChange = { on ->
                                        save {
                                            NativeStore.setNotifyOn(context, group, on)
                                            // 关组时必须真的撤掉已弹出的那几张卡：光写偏好只是「以后不再发」，
                                            // 已经挂在通知栏里的（尤其 startForeground 的常驻通知）不会自己消失。
                                            if (!on) Notify.cancelGroup(context, group)
                                            else if (group == NativeStore.N_SERVICE && NativeStore.backgroundEnabled(context)) MonitorService.start(context)
                                            StatusFeed.reconcileBackground(context)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
