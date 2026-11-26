package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.appwidget.AppWidgetManager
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
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * 一个桌面小组件实例的只读快照。
 *
 * id=0 是「全局默认」：它没有自己的真实尺寸，但 4×2 与 4×4 两套默认值在原生侧是
 * **分开存**的（widget_stats_v1 / widget_stats_4x2_v1），所以两套顺序都要读回来，
 * 编辑时由页面上的尺寸选择决定写哪一套。
 */
private data class WidgetSnapshot(
    val id: Int,
    val size: String,
    val vin: String,
    val vehicle: String,
    val showName: Boolean,
    val showTime: Boolean,
    val dark: Int,
    val stats4x4: List<String>,
    val stats4x2: List<String>,
) {
    /** 某尺寸当前生效的统计格顺序；实例没单独配过时原生已经回退到全局默认。 */
    fun stats(size: String): List<String> = if (size == "4x2") stats4x2 else stats4x4
}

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
    val widgets: List<WidgetSnapshot> = emptyList(),
    val overlay: BackgroundProtection.Snapshot? = null,
    val root: org.json.JSONObject = org.json.JSONObject(),
    val heartbeat: Long = 0,
    val coolingDown: Boolean = false,
)

/** 正在编辑的统计格：哪个实例、哪个尺寸、第几格。 */
private data class StatTarget(val widgetId: Int, val size: String, val slot: Int)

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
    BasicComponent(title = row.optString("title").ifBlank { row.optString("kind") },
        summary = listOf(row.optString("text"), if (row.optBoolean("ok")) "" else row.optString("reason"),
            couiSystemTime(row.optLong("at"), never)).filter(String::isNotBlank).joinToString(" · "))
}

private fun couiSystemTime(at: Long, never: String): String =
    if (at <= 0) never else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(at))

/**
 * 「恢复默认」必须回读确认：清掉实例覆盖后它继承的是**全局默认**（不一定是内置值），
 * 全局默认则回到内置值。桥返回 void/boolean 只代表调用成功，不代表配置真的变了。
 */
private fun couiWidgetResetMatches(context: Context, id: Int): Boolean {
    if (id > 0 && !NativeStore.widgetBound(context, id)) return false
    val global = id == 0
    val wantName = if (global) true else NativeStore.widgetShowName(context, 0)
    val wantTime = if (global) true else NativeStore.widgetShowTime(context, 0)
    val wantDark = if (global) -1 else NativeStore.widgetDark(context, 0)
    // 实例字段没配过时原生本来就回退到全局键，所以这里比的是**回退后的值**，
    // 不是"实例上必须没有这个键"——否则全局设了固定车辆，实例恢复默认会被误判失败。
    val wantVin = if (global) "" else NativeStore.widgetVin(context, 0)
    if (NativeStore.widgetShowName(context, id) != wantName) return false
    if (NativeStore.widgetShowTime(context, id) != wantTime) return false
    if (NativeStore.widgetDark(context, id) != wantDark) return false
    if (NativeStore.widgetVin(context, id) != wantVin) return false
    // 两套统计格都要核对：恢复默认会把 4×4 与 4×2 的键一起清掉。
    for (size in arrayOf("4x4", "4x2")) {
        val slots = NativeStore.statSlots(size)
        val want = if (global) WidgetStats.defaults(slots) else NativeStore.widgetStats(context, 0, size)
        if (NativeStore.widgetStats(context, id, size) != want) return false
    }
    return true
}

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
    // 恢复默认会清掉整个实例的覆盖配置，先确认再动手；0 是合法的全局默认，所以用 -1 表示没有待确认项。
    var confirmReset by remember(id) { mutableIntStateOf(-1) }
    // 全局默认没有真实尺寸：编辑统计格前要选编 4×2 还是 4×4 那一套（原生两套分开存）。
    var defaultSize by remember(id) { mutableStateOf("4x4") }
    var statTarget by remember(id) { mutableStateOf<StatTarget?>(null) }
    // 通知历史面板：直接读 NotifyLog 落盘的记录（最新在前），与原版 rawSheet 同源。
    var notifyHistory by remember(id) { mutableStateOf(false) }
    var historyRows by remember(id) { mutableStateOf<List<org.json.JSONObject>>(emptyList()) }
    var historyLoaded by remember(id) { mutableStateOf(false) }
    val failed = stringResource(R.string.cs_failed)
    val settingsFailed = stringResource(R.string.cs_settings_failed)
    val resetDone = stringResource(R.string.cs_widget_reset_done)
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
            val ids = listOf(0) + NativeStore.widgetIds(context).toList()
            val manager = AppWidgetManager.getInstance(context)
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
                // 挂件存在时会取消常驻通知（见 MonitorService.refreshServiceNotification）。
                widgetBound = WidgetProviders.anyBound(context),
                widgets = ids.map { widget ->
                    val info = if (widget > 0) manager.getAppWidgetInfo(widget) else null
                    val vin = NativeStore.widgetVin(context, widget)
                    WidgetSnapshot(
                        id = widget,
                        size = if (widget == 0) "" else WidgetProviders.sizeForProvider(context, info?.provider),
                        vin = vin,
                        vehicle = NativeStore.vehicleName(context, NativeStore.widgetEffectiveVin(context, widget)),
                        showName = NativeStore.widgetShowName(context, widget),
                        showTime = NativeStore.widgetShowTime(context, widget),
                        dark = NativeStore.widgetDark(context, widget),
                        stats4x4 = NativeStore.widgetStats(context, widget, "4x4"),
                        stats4x2 = NativeStore.widgetStats(context, widget, "4x2"),
                    )
                },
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
    fun resetWidget(widgetId: Int) {
        scope.launch {
            busy = true
            try {
                val done = withContext(Dispatchers.IO) {
                    NativeStore.clearWidgetConfig(context, widgetId)
                    WidgetProviders.updateAll(context)
                    couiWidgetResetMatches(context, widgetId)
                }
                if (!done) throw IllegalStateException("widget reset readback failed")
                revision++
                snackbar.showSnackbar(resetDone)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbar.showSnackbar(failed) }
            finally { busy = false }
        }
    }
    /**
     * 写入某一格的指标。与网页一致：选到别处已有的指标就**交换两个位置**，
     * 选当前指标则什么都不改（避免无意义的落盘和回读）。
     */
    fun pickStat(target: StatTarget, fieldId: String) {
        statTarget = null
        save {
            val slots = NativeStore.statSlots(target.size)
            val ids = NativeStore.widgetStats(context, target.widgetId, target.size).toMutableList()
            if (slots <= 0 || ids.size != slots) throw IllegalStateException("widget stats slots")
            val used = ids.indexOf(fieldId)
            if (used != target.slot) {
                if (used >= 0) ids[used] = ids[target.slot]
                ids[target.slot] = fieldId
                if (!NativeStore.setWidgetStats(context, target.widgetId, target.size, ids)) {
                    throw IllegalStateException("widget stats write rejected")
                }
                // boolean 只代表调用成功：回读必须真的等于写入值，否则界面会显示没落盘的配置。
                if (NativeStore.widgetStats(context, target.widgetId, target.size) != ids) {
                    throw IllegalStateException("widget stats readback failed")
                }
                WidgetProviders.updateAll(context)
            }
        }
    }
    // 位置标签：4×2 只有上下两行，4×4 是 3×2 的六个方位（与网页 statPositions 一致）。
    val positionsTwo = listOf(stringResource(R.string.cs_pos_top), stringResource(R.string.cs_pos_bottom))
    val positionsSix = listOf(
        stringResource(R.string.cs_pos_tl), stringResource(R.string.cs_pos_tc), stringResource(R.string.cs_pos_tr),
        stringResource(R.string.cs_pos_bl), stringResource(R.string.cs_pos_bc), stringResource(R.string.cs_pos_br),
    )
    fun positionsOf(slots: Int) = if (slots == WidgetStats.SLOTS_4X2) positionsTwo else positionsSix
    fun statTitle(fieldId: String) = WidgetStats.byId(fieldId)?.title(context) ?: fieldId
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
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), onClick = { confirmBackground = false; background(true) }),
                )
            }
            CouiOverlayDialog(show = confirmOverlay, title = stringResource(R.string.cbg_overlay_confirm), summary = stringResource(R.string.cbg_overlay_body), onDismissRequest = { confirmOverlay = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmOverlay = false }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), onClick = {
                        confirmOverlay = false; BackgroundProtection.setEnabled(context, true); revision++
                        if (!Settings.canDrawOverlays(context)) openOverlaySettings()
                    }),
                )
            }
            CouiOverlayDialog(show = confirmRoot, title = stringResource(R.string.crp_confirm), summary = stringResource(R.string.crp_confirm_body), onDismissRequest = { confirmRoot = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmRoot = false }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), onClick = {
                        confirmRoot = false; RootSupervisor.request(context); revision++
                    }),
                )
            }
            CouiOverlayDialog(show = showRecentsHelp, title = stringResource(R.string.cbg_recents), summary = stringResource(R.string.cbg_recents_body), onDismissRequest = { showRecentsHelp = false }) {
                DialogButtonBar(negative = null, positive = DialogButtonBarAction(stringResource(R.string.cbg_done), onClick = { showRecentsHelp = false }))
            }
            val resetId = confirmReset
            CouiOverlayDialog(show = resetId >= 0, title = stringResource(R.string.cs_widget_reset_confirm), summary = stringResource(R.string.cs_widget_reset_body), onDismissRequest = { confirmReset = -1 }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmReset = -1 }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), onClick = { confirmReset = -1; resetWidget(resetId) }),
                )
            }
            val editTarget = statTarget
            val editWidget = editTarget?.let { target -> snapshot.widgets.firstOrNull { it.id == target.widgetId } }
            val editSlots = editTarget?.let { NativeStore.statSlots(it.size) } ?: 0
            val editPositions = positionsOf(editSlots)
            CouiBottomSheet(
                show = editTarget != null && editWidget != null,
                title = if (editTarget == null) "" else stringResource(R.string.cs_stat_pick_title, editPositions.getOrElse(editTarget.slot) { "" }),
                subtitle = if (editTarget == null || editWidget == null) "" else {
                    val current = editWidget.stats(editTarget.size).getOrNull(editTarget.slot)
                    if (current == null) "" else stringResource(R.string.cs_stat_pick_sub, statTitle(current))
                },
                onDismiss = { statTarget = null },
            ) {
                if (editTarget != null && editWidget != null) {
                    val current = editWidget.stats(editTarget.size)
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        CardListGroup {
                            WidgetStats.ALL.forEach { field ->
                                if (!field.retired) item(key = field.id) {
                                    val used = current.indexOf(field.id)
                                    RadioButtonPreference(
                                        title = field.title(context),
                                        // 已放在别处的指标提示「交换」；当前格的指标不必再提示。
                                        summary = if (used >= 0 && used != editTarget.slot) stringResource(R.string.cs_stat_swap_with, editPositions.getOrElse(used) { "" }) else "",
                                        selected = used == editTarget.slot,
                                        enabled = !busy,
                                        onClick = { pickStat(editTarget, field.id) },
                                    )
                                }
                            }
                        }
                    }
                }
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
                            // 挂了桌面小组件时原生会直接取消「后台常驻通知」（见 MonitorService），
                            // 开关这时没有意义，置灰并说明原因，别让用户拨一个不生效的开关。
                            val blocked = group == "service" && snapshot.widgetBound
                            item(key = group) {
                                SwitchPreference(
                                    title = stringResource(title),
                                    summary = stringResource(if (blocked) R.string.cs_notify_service_blocked else couiNotifyHints.getValue(group)),
                                    checked = snapshot.notifications[group] == true,
                                    enabled = snapshot.loaded && !busy && !blocked,
                                    onCheckedChange = { on ->
                                        save {
                                            NativeStore.setNotifyOn(context, group, on)
                                            // 关组时必须真的撤掉已弹出的那几张卡：光写偏好只是「以后不再发」，
                                            // 已经挂在通知栏里的（尤其 startForeground 的常驻通知）不会自己消失。
                                            if (!on) Notify.cancelGroup(context, group)
                                            StatusFeed.reconcileBackground(context)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        } else if (id == "widgets") {
            // 首次读取时也锚定「全局默认」。若首帧只有底部添加卡，补入快照后列表会把添加卡留在原位。
            if (snapshot.widgets.isEmpty()) item(key = "widget_0") {
                PreferenceCategory(title = stringResource(R.string.cs_widget_default))
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    BasicComponent(summary = stringResource(R.string.cbg_loading))
                }
            }
            snapshot.widgets.forEach { widget -> item(key = "widget_${widget.id}") {
                // 分类标题就是原版实例卡的第一行：尺寸 · 当前绑定的车辆名。
                val category = if (widget.id == 0) stringResource(R.string.cs_widget_default) else {
                    val sizeLabel = if (widget.size.isEmpty()) stringResource(R.string.cs_widget_size_unknown)
                        else widget.size.replace("x", " \u00d7 ")
                    val vehicle = if (widget.vehicle.isBlank()) stringResource(R.string.cs_widget_vehicle_none) else widget.vehicle
                    stringResource(R.string.cs_widget_category, sizeLabel, vehicle)
                }
                // 实例卡元信息：ID 与绑定方式。固定车辆时补 VIN 尾号，方便区分同名车。
                // 取值必须在 CardListGroup 之外：那个作用域是普通 builder，不能调 composable。
                val binding = if (widget.id == 0) "" else if (widget.vin.isEmpty()) stringResource(R.string.cs_widget_follow_current)
                    else stringResource(R.string.cs_widget_fixed_vin, widget.vin.takeLast(4))
                val size = if (widget.id == 0) defaultSize else widget.size
                val slots = NativeStore.statSlots(size)
                val current = if (slots > 0) widget.stats(size) else emptyList()
                // CardListGroup 的内容是普通 builder（非 composable）：位置名与指标标题先在这里算好。
                val positions = positionsOf(slots)
                val unset = stringResource(R.string.cs_stat_unset)
                val metrics = (0 until slots).map { slot -> current.getOrNull(slot)?.let { statTitle(it) } ?: unset }
                PreferenceCategory(title = category)
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        if (widget.id == 0) {
                            item(key = "default_summary") { BasicComponent(summary = stringResource(R.string.cs_widget_default_summary)) }
                            // 两套默认值分开存：这里只管当前选中的那一套（写入时带尺寸键）。
                            item(key = "size_4x4") { RadioButtonPreference(title = stringResource(R.string.cs_widget_default_size_4x4), selected = defaultSize == "4x4", enabled = !busy, onClick = { defaultSize = "4x4" }) }
                            item(key = "size_4x2") { RadioButtonPreference(title = stringResource(R.string.cs_widget_default_size_4x2), selected = defaultSize == "4x2", enabled = !busy, onClick = { defaultSize = "4x2" }) }
                        } else {
                            item(key = "meta") { BasicComponent(title = stringResource(R.string.cs_widget_instance_id, widget.id), summary = binding) }
                        }
                        item { SwitchPreference(title = stringResource(R.string.cs_widget_name), checked = widget.showName, enabled = !busy, onCheckedChange = { on -> save { NativeStore.setWidgetFor(context, widget.id, "showName", if (on) "1" else "0"); WidgetProviders.updateAll(context) } }) }
                        item { SwitchPreference(title = stringResource(R.string.cs_widget_time), checked = widget.showTime, enabled = !busy, onCheckedChange = { on -> save { NativeStore.setWidgetFor(context, widget.id, "showTime", if (on) "1" else "0"); WidgetProviders.updateAll(context) } }) }
                        // 原版背景样式是三档下拉（跟随系统 / 浅色 / 深色），不是布尔开关：
                        // 值 -1/0/1 分别对应 NativeStore 的 dark 字段，跟 WidgetTheme 的取色一致。
                        item(key = "dark") {
                            OverlayDropdownPreference(
                                items = listOf(
                                    stringResource(R.string.cs_widget_dark_system),
                                    stringResource(R.string.cs_widget_dark_light),
                                    stringResource(R.string.cs_widget_dark_dark),
                                ),
                                selectedIndex = when (widget.dark) { 0 -> 1; 1 -> 2; else -> 0 },
                                title = stringResource(R.string.cs_widget_dark),
                                enabled = !busy,
                                onSelectedIndexChange = { index ->
                                    save {
                                        NativeStore.setWidgetFor(context, widget.id, "dark", listOf("-1", "0", "1")[index])
                                        WidgetProviders.updateAll(context)
                                    }
                                },
                                modifier = Modifier.padding(horizontal = 0.dp),
                            )
                        }
                        // 显示车辆：跟随当前 / 指定 VIN（原版 choiceSheet 同样是逐实例设置）。
                        item(key = "vin") {
                            val vinOptions = buildList {
                                add(stringResource(R.string.cs_widget_follow_current) to "")
                                state.vehicles.forEach { add(it.name.ifBlank { it.vin } to it.vin) }
                            }
                            OverlayDropdownPreference(
                                items = vinOptions.map { it.first },
                                selectedIndex = vinOptions.indexOfFirst { it.second == widget.vin }.coerceAtLeast(0),
                                title = stringResource(R.string.cs_widget_vehicle),
                                enabled = !busy && state.vehicles.isNotEmpty(),
                                onSelectedIndexChange = { index ->
                                    save {
                                        NativeStore.setWidgetVin(context, widget.id, vinOptions[index].second)
                                        WidgetProviders.updateAll(context)
                                    }
                                },
                                modifier = Modifier.padding(horizontal = 0.dp),
                            )
                        }
                        if (slots > 0) {
                            item(key = "stats_head") { BasicComponent(title = stringResource(if (slots == WidgetStats.SLOTS_4X2) R.string.cs_stat_middle_two else R.string.cs_stat_bottom_six), summary = stringResource(R.string.cs_widget_stats_hint)) }
                            for (slot in 0 until slots) {
                                val position = positions.getOrElse(slot) { "" }
                                val metric = metrics.getOrElse(slot) { unset }
                                item(key = "slot_$slot") {
                                    ArrowPreference(
                                        title = position,
                                        summary = metric,
                                        enabled = !busy,
                                        onClick = { statTarget = StatTarget(widget.id, size, slot) },
                                    )
                                }
                            }
                        } else {
                            item(key = "no_slots") { BasicComponent(summary = stringResource(R.string.cs_widget_no_slots)) }
                        }
                        item(key = "reset") { ArrowPreference(title = stringResource(R.string.cs_widget_reset), summary = stringResource(R.string.cs_widget_reset_hint), enabled = !busy, onClick = { confirmReset = widget.id }) }
                    }
                }
            } }
            item("pin") {
                val pins = listOf("1 × 1" to Widget1x1::class.java, "2 × 2" to Widget2x2::class.java, "4 × 2" to Widget4x2::class.java, "4 × 4" to Widget4x4::class.java)
                Card(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        pins.forEach { (size, provider) -> item(key = size) {
                            val text = stringResource(R.string.cs_add_widget, size)
                            val accepted = stringResource(R.string.cs_widget_pin_notice)
                            val unsupported = stringResource(R.string.cs_widget_pin_failed)
                            BasicComponent(title = text, enabled = !busy && state.vehicle != null, onClick = {
                                val manager = AppWidgetManager.getInstance(context)
                                val result = manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(ComponentName(context, provider), null, null)
                                scope.launch { snackbar.showSnackbar(if (result) accepted else unsupported) }
                            })
                        } }
                    }
                }
            }
        }
    }
}
