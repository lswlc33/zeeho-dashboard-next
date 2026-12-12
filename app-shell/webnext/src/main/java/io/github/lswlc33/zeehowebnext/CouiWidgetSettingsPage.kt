package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private data class CouiWidgetFrame(val session: NativeStore.Session, val widgets: List<CouiWidgetSettings>)
private data class CouiWidgetStatTarget(val widgetId: Int, val size: String, val slot: Int, val generation: Long)
private data class CouiWidgetImage(val bitmap: Bitmap, val sample: Boolean, val updatedAt: Long)

private fun readCouiWidget(context: Context, id: Int): CouiWidgetSettings {
    check(id == 0 || NativeStore.widgetBound(context, id))
    val provider = if (id == 0) null else AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider
    return CouiWidgetSettings(
        id = id, size = if (id == 0) "" else WidgetProviders.sizeForProvider(context, provider),
        vin = NativeStore.widgetVin(context, id),
        vehicle = NativeStore.vehicleName(context, NativeStore.widgetEffectiveVin(context, id)),
        showName = NativeStore.widgetShowName(context, id), showTime = NativeStore.widgetShowTime(context, id),
        dark = NativeStore.widgetDark(context, id), timeMode = NativeStore.widgetTimeMode(context, id),
        tap = NativeStore.widgetTap(context, id),
        stats4x4 = NativeStore.widgetStats(context, id, "4x4").toList(),
        stats4x2 = NativeStore.widgetStats(context, id, "4x2").toList(),
    )
}

private fun readCouiWidgets(context: Context): CouiWidgetFrame = synchronized(NativeStore.LOCK) {
    CouiWidgetFrame(NativeStore.snapshot(context), (listOf(0) + NativeStore.widgetIds(context).toList()).map { readCouiWidget(context, it) })
}

@Composable
private fun CouiWidgetCategory(title: String, content: @Composable () -> Unit) {
    Column { PreferenceCategory(title = title); content() }
}

/** A separate local editor: visiting widgets does not query root or background protection. */
@Composable
// 已废弃：主入口已迁移至 AndroidSystemWidgetsPage (composeApp/src/commonMain/.../ui/AndroidSystemWidgetPage.kt)，请勿再修改此旧页面。
@Deprecated("已废弃：已迁移至 AndroidSystemWidgetsPage (composeApp/src/commonMain/.../ui/AndroidSystemWidgetPage.kt)，请勿再修改此旧页面")
internal fun CouiWidgetSettingsPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
    val state by repository.state.collectAsState()
    val identity = CouiWidgetSettingsOwner(state.currentAccountId, state.selectedVin, state.accountEpoch, state.vehicleEpoch)
    val alive = remember(identity) { AtomicBoolean(true) }
    val generation = remember(identity) { AtomicLong(0) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val renderer = remember(activity) { activity?.let { WidgetPreview(it) } }
    var frame by remember(identity) { mutableStateOf<CouiWidgetFrame?>(null) }
    var selectedId by remember(identity) { mutableIntStateOf(0) }
    var defaultSize by remember(identity) { mutableStateOf("4x4") }
    // Keep the primary target and preview visible while editing one focused step at a time.
    var selectedSection by remember(identity) { mutableIntStateOf(0) }
    var revision by remember(identity) { mutableIntStateOf(0) }
    var busy by remember(identity) { mutableStateOf(false) }
    var loadFailed by remember(identity) { mutableStateOf(false) }
    var confirmReset by remember(identity) { mutableStateOf<CouiWidgetSettings?>(null) }
    var statTarget by remember(identity) { mutableStateOf<CouiWidgetStatTarget?>(null) }
    // Keep the last successful image while a refresh/resume request is in flight.
    // The identity/target keys still discard it on account, widget, or size changes.
    var image by remember(identity, selectedId, defaultSize) { mutableStateOf<CouiWidgetImage?>(null) }
    var previewFailed by remember(identity, selectedId, defaultSize) { mutableStateOf(false) }
    val widget = frame?.widgets?.firstOrNull { it.id == selectedId }
    val size = widget?.let { couiWidgetEditingSize(it, defaultSize) }
    val failed = stringResource(R.string.cws_save_failed)
    val resetDone = stringResource(R.string.cws_reset_done)
    val systemFailed = stringResource(R.string.cs_settings_failed)
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }

    fun sameIdentity(): Boolean {
        val now = repository.state.value
        return alive.get() && identity == CouiWidgetSettingsOwner(now.currentAccountId, now.selectedVin, now.accountEpoch, now.vehicleEpoch)
    }
    val batteryScale = rememberCouiBatteryScale(state)
    val batteryConfigRevision = rememberCouiBatteryConfigRevision(state)
    LaunchedEffect(renderer, batteryScale, batteryConfigRevision) {
        renderer?.configurationChanged()
        revision++
    }

    fun invalidateTarget() {
        generation.incrementAndGet()
        statTarget = null
        confirmReset = null
        renderer?.configurationChanged()
    }

    DisposableEffect(identity) { onDispose { alive.set(false); generation.incrementAndGet(); renderer?.configurationChanged() } }
    DisposableEffect(renderer) { onDispose { renderer?.close() } }
    DisposableEffect(lifecycleOwner, identity) {
        val observer = LifecycleEventObserver { _, event ->
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (event == Lifecycle.Event.ON_RESUME) {
                WidgetWallpaper.invalidate()
                renderer?.configurationChanged()
                revision++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(identity, revision) {
        loadFailed = false
        try {
            val next = withContext(Dispatchers.IO) { readCouiWidgets(context) }
            if (sameIdentity() && NativeStore.sameVehicle(context, next.session)) {
                frame = next
                if (next.widgets.none { it.id == selectedId }) { invalidateTarget(); selectedId = 0 }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (sameIdentity()) loadFailed = true }
    }

    // Host resize and widgets added/removed on the launcher are local read-only observations.
    LaunchedEffect(identity, resumed, renderer) {
        if (!resumed) return@LaunchedEffect
        var observed = renderer?.currentRevision()
        while (true) {
            delay(1500)
            val bound = withContext(Dispatchers.IO) { NativeStore.widgetIds(context).toSet() }
            val expected = frame?.widgets?.filter { it.id > 0 }?.map { it.id }?.toSet()
            val next = renderer?.currentRevision()
            if ((expected != null && expected != bound) || next != observed) { revision++; observed = next }
        }
    }

    LaunchedEffect(identity, widget, size, revision, state.updatedAt, resumed) {
        // Do not blank a valid preview while resuming or waiting for a replacement.
        // A successful response below atomically replaces the retained image.
        previewFailed = false
        if (!resumed || widget == null || size == null || renderer == null) return@LaunchedEffect
        val captured = generation.get()
        try {
            val ticket = renderer.begin(widget.id, size)
            repeat(160) {
                delay(25)
                val reply = JSONObject(renderer.poll(ticket))
                if (!reply.optBoolean("done")) return@repeat
                check(reply.optBoolean("ok") && reply.optString("ticket") == ticket)
                check(reply.optInt("widgetId", -1) == widget.id && reply.optString("size") == size)
                val decoded = withContext(Dispatchers.Default) {
                    val bytes = Base64.decode(reply.getString("base64"), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("Invalid widget image")
                }
                if (sameIdentity() && captured == generation.get() && NativeStore.sameVehicle(context, frame?.session)) {
                    image = CouiWidgetImage(decoded, reply.optString("source") == "sample", reply.optLong("updatedAt"))
                }
                return@LaunchedEffect
            }
            previewFailed = true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (sameIdentity() && captured == generation.get()) previewFailed = true }
    }

    fun save(expected: CouiWidgetSettings, reset: Boolean = false, write: () -> Unit, verify: (CouiWidgetSettings) -> Boolean) {
        if (busy || expected.id != selectedId || frame == null || !sameIdentity()) return
        val session = frame!!.session
        val captured = generation.get()
        // Set synchronously: a rapid second tap cannot enqueue another write from the old snapshot.
        busy = true
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    synchronized(NativeStore.LOCK) {
                        check(sameIdentity() && captured == generation.get() && NativeStore.sameVehicle(context, session))
                        val before = readCouiWidget(context, expected.id)
                        check(before.size == expected.size && before.sameOptions(expected))
                        write()
                        check(verify(readCouiWidget(context, expected.id)))
                    }
                    WidgetProviders.updateAll(context)
                    readCouiWidgets(context)
                }
                if (sameIdentity() && captured == generation.get() && NativeStore.sameVehicle(context, next.session)) {
                    renderer?.configurationChanged()
                    frame = next
                    revision++
                    if (reset) snackbar.showSnackbar(resetDone)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (sameIdentity() && captured == generation.get()) { revision++; snackbar.showSnackbar(failed) }
            } finally { busy = false }
        }
    }
    fun scalar(expected: CouiWidgetSettings, field: String, value: String, verify: (CouiWidgetSettings) -> Boolean) {
        if (verify(expected)) return // Selecting the effective value must not silently create an override.
        save(expected, write = { NativeStore.setWidgetFor(context, expected.id, field, value) }, verify = verify)
    }
    fun restoreDefaults(expected: CouiWidgetSettings) {
        save(expected, reset = true, write = { NativeStore.clearWidgetConfig(context, expected.id) }) { actual ->
            val target = if (expected.id > 0) readCouiWidget(context, 0) else expected.copy(
                vin = "", showName = true, showTime = true, dark = -1, timeMode = 0, tap = 0,
                stats4x4 = WidgetStats.defaults(WidgetStats.SLOTS), stats4x2 = WidgetStats.defaults(WidgetStats.SLOTS_4X2),
            )
            actual.sameOptions(target)
        }
    }
    fun selectStat(target: CouiWidgetStatTarget, field: String) {
        val expected = widget ?: return
        if (target.widgetId != expected.id || target.size != size || target.generation != generation.get()) return
        val next = couiWidgetChooseStat(expected.stats(target.size), target.size, target.slot, field) ?: return
        statTarget = null
        if (next == expected.stats(target.size)) return
        save(expected, write = { check(NativeStore.setWidgetStats(context, expected.id, target.size, next)) }) { it.stats(target.size) == next }
    }
    fun openSystemWallpaper() {
        try { context.startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }
        catch (_: Exception) { scope.launch { snackbar.showSnackbar(systemFailed) } }
    }

    CouiPage(title = stringResource(R.string.coui_widgets), onBack = onBack, modifier = modifier,
        snackbarHostState = snackbar, overlays = {
            val reset = confirmReset
            CouiOverlayDialog(show = reset != null, title = stringResource(if (reset?.id == 0) R.string.cws_reset_global else R.string.cws_reset_instance),
                summary = stringResource(if (reset?.id == 0) R.string.cws_reset_global_body else R.string.cws_reset_instance_body),
                onDismissRequest = { confirmReset = null }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = { confirmReset = null }),
                    positive = DialogButtonBarAction(stringResource(R.string.cs_confirm), recommended = true, onClick = {
                        confirmReset = null
                        if (reset != null && reset.id == selectedId) restoreDefaults(reset)
                    }),
                )
            }
            val target = statTarget
            CouiBottomSheet(show = target != null && target.widgetId == widget?.id && target.size == size,
                title = stringResource(R.string.cws_stat_pick), subtitle = stringResource(R.string.cws_stat_swap),
                onDismiss = { statTarget = null }) {
                if (target != null && widget != null) Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    CardListGroup {
                        WidgetStats.ALL.filterNot { it.retired }.forEach { field -> item(key = field.id) {
                            val used = widget.stats(target.size).indexOf(field.id)
                            RadioButtonPreference(title = field.title(context), selected = used == target.slot, enabled = !busy,
                                summary = if (used >= 0 && used != target.slot) stringResource(R.string.cws_swap_slot, used + 1) else "",
                                onClick = { selectStat(target, field.id) })
                        } }
                    }
                }
            }
        }) {
        item("widget_target") {
            CouiWidgetCategory(title = stringResource(R.string.cws_target)) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    CardListGroup {
                        item {
                            val widgets = frame?.widgets.orEmpty()
                            val labels = widgets.map { if (it.id == 0) context.getString(R.string.cws_global) else context.getString(R.string.cws_instance, it.id, it.size.replace('x', '×')) }
                            OverlayDropdownPreference(title = stringResource(R.string.cws_target), items = labels,
                                selectedIndex = widgets.indexOfFirst { it.id == selectedId }.coerceAtLeast(0),
                                enabled = widgets.isNotEmpty() && !busy,
                                onSelectedIndexChange = { index -> widgets.getOrNull(index)?.let { invalidateTarget(); selectedSection = 0; selectedId = it.id } })
                        }
                        item { BasicComponent(title = stringResource(if (selectedId == 0) R.string.cws_global_hint else R.string.cws_instance_hint)) }
                        if (selectedId == 0) item {
                            OverlayDropdownPreference(title = stringResource(R.string.cws_preview_size), items = couiWidgetSizes.map { it.replace('x', '×') },
                                selectedIndex = couiWidgetSizes.indexOf(defaultSize), enabled = !busy,
                                onSelectedIndexChange = { index -> couiWidgetSizes.getOrNull(index)?.let { invalidateTarget(); defaultSize = it } })
                        } else item { BasicComponent(title = stringResource(R.string.cws_bound_size), summary = widget?.size?.replace('x', '×').orEmpty()) }
                    }
                }
            }
        }
        item("widget_preview") {
            CouiWidgetCategory(title = stringResource(R.string.cws_preview)) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val preview = image
                        if (preview != null) {
                            val width = when (size) { "1x1" -> 68; "2x2" -> 140; else -> 280 }
                            Image(preview.bitmap.asImageBitmap(), contentDescription = stringResource(R.string.cws_preview),
                                modifier = Modifier.widthIn(max = width.dp).fillMaxWidth().aspectRatio(preview.bitmap.width.toFloat() / preview.bitmap.height))
                            Text(stringResource(if (preview.sample) R.string.cws_preview_sample else R.string.cws_preview_snapshot), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                            if (!preview.sample && preview.updatedAt > 0) Text(stringResource(R.string.cws_snapshot_time,
                                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(preview.updatedAt))), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        } else Text(stringResource(when { size == null && widget != null -> R.string.cws_unknown_size; previewFailed -> R.string.cws_preview_failed; else -> R.string.cbg_loading }), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        Text(stringResource(R.string.cws_preview_hint), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                        BasicComponent(title = stringResource(R.string.cws_reload), enabled = !busy, onClick = { renderer?.configurationChanged(); revision++ })
                    }
                }
            }
        }
        if (widget != null && size != null) {
            item("widget_step") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            OverlayDropdownPreference(
                                title = stringResource(R.string.cws_target),
                                items = listOf(
                                    R.string.cws_appearance,
                                    R.string.cws_stats,
                                    R.string.cws_wallpaper,
                                    R.string.cws_add,
                                ).map { context.getString(it) },
                                selectedIndex = selectedSection.coerceIn(0, 3),
                                enabled = !busy,
                                onSelectedIndexChange = { selectedSection = it },
                            )
                        }
                    }
                }
            }
            if (selectedSection == 0) item("widget_appearance") {
                CouiWidgetCategory(title = stringResource(R.string.cws_appearance)) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        CardListGroup {
                            item {
                                val dark = listOf(-1, 0, 1, 2, 3)
                                OverlayDropdownPreference(title = stringResource(R.string.cs_widget_theme),
                                    items = listOf(R.string.cs_widget_dark_system, R.string.cs_widget_dark_light, R.string.cs_widget_dark_dark, R.string.cws_theme_white, R.string.cws_theme_black).map { context.getString(it) },
                                    selectedIndex = dark.indexOf(widget.dark).coerceAtLeast(0), enabled = !busy,
                                    onSelectedIndexChange = { index -> dark.getOrNull(index)?.let { value -> scalar(widget, "dark", value.toString()) { it.dark == value } } })
                            }
                            item { SwitchPreference(title = stringResource(R.string.cs_widget_name), checked = widget.showName, enabled = !busy,
                                onCheckedChange = { value -> scalar(widget, "showName", if (value) "1" else "0") { it.showName == value } }) }
                            item { SwitchPreference(title = stringResource(R.string.cs_widget_time), checked = widget.showTime && widget.timeMode != 2, enabled = !busy,
                                onCheckedChange = { value -> save(widget, write = {
                                    NativeStore.setWidgetFor(context, widget.id, "showTime", if (value) "1" else "0")
                                    if (value && widget.timeMode == 2) NativeStore.setWidgetFor(context, widget.id, "timeMode", "0")
                                }) { it.showTime == value && (!value || it.timeMode != 2) } }) }
                            item { OverlayDropdownPreference(title = stringResource(R.string.cws_time_mode),
                                items = listOf(R.string.cws_time_relative, R.string.cws_time_absolute).map { context.getString(it) },
                                selectedIndex = widget.timeMode.coerceIn(0, 1), enabled = !busy && widget.showTime && widget.timeMode != 2,
                                onSelectedIndexChange = { value -> if (value in 0..1) scalar(widget, "timeMode", value.toString()) { it.timeMode == value } }) }
                            item { OverlayDropdownPreference(title = stringResource(R.string.cws_tap), items = listOf(R.string.cws_tap_open, R.string.cws_tap_refresh).map { context.getString(it) },
                                selectedIndex = widget.tap.coerceIn(0, 1), enabled = !busy,
                                onSelectedIndexChange = { value -> if (value in 0..1) scalar(widget, "tap", value.toString()) { it.tap == value } }) }
                        }
                    }
                }
            }
            if (selectedSection == 1) item("widget_vehicle") {
                CouiWidgetCategory(title = stringResource(R.string.cs_widget_vehicle)) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        CardListGroup {
                            item {
                                val known = state.vehicles.distinctBy { it.vin }
                                val missing = widget.vin.isNotBlank() && known.none { it.vin == widget.vin }
                                val vins = listOf("") + known.map { it.vin } + if (missing) listOf(widget.vin) else emptyList()
                                val labels = listOf(context.getString(R.string.cs_widget_follow)) + known.map { it.name.ifBlank { context.getString(R.string.cws_unnamed_vehicle) } } + if (missing) listOf(context.getString(R.string.cws_unavailable_vehicle)) else emptyList()
                                OverlayDropdownPreference(title = stringResource(R.string.cs_widget_vehicle), items = labels,
                                    selectedIndex = vins.indexOf(widget.vin).coerceAtLeast(0), enabled = !busy,
                                    onSelectedIndexChange = { index -> vins.getOrNull(index)?.let { value -> scalar(widget, "vin", value) { it.vin == value } } })
                            }
                            item { BasicComponent(title = stringResource(R.string.cws_effective_vehicle), summary = widget.vehicle.ifBlank { stringResource(R.string.cws_no_vehicle) }) }
                        }
                    }
                }
            }
            if (selectedSection == 1) item("widget_stats") {
                CouiWidgetCategory(title = stringResource(R.string.cws_stats)) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        CardListGroup {
                            if (widget.stats(size).isEmpty()) item { BasicComponent(title = stringResource(R.string.cws_no_stats)) }
                            else {
                                item { BasicComponent(title = stringResource(if (size == "4x2") R.string.cws_stats_order_two else R.string.cws_stats_order_six)) }
                                widget.stats(size).forEachIndexed { index, field -> item(key = index) {
                                    ArrowPreference(title = stringResource(R.string.cws_slot, index + 1), summary = WidgetStats.byId(field)?.title(context).orEmpty(), enabled = !busy,
                                        onClick = { statTarget = CouiWidgetStatTarget(widget.id, size, index, generation.get()) })
                                } }
                            }
                        }
                    }
                }
            }
            if (selectedSection == 2) item("widget_wallpaper") {
                CouiWidgetCategory(title = stringResource(R.string.cws_wallpaper)) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { CardListGroup {
                        item { BasicComponent(title = stringResource(R.string.cws_wallpaper_hint)) }
                        item { ArrowPreference(title = stringResource(R.string.cws_system_wallpaper), enabled = !busy, onClick = ::openSystemWallpaper) }
                    } }
                }
            }
            if (selectedSection == 3) item("widget_reset") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp)) { CardListGroup {
                    item { ArrowPreference(title = stringResource(if (widget.id == 0) R.string.cws_reset_global else R.string.cws_reset_instance), enabled = !busy, onClick = { confirmReset = widget }) }
                } }
            }
        }
        if (loadFailed) item("widget_reload") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 16.dp)) { BasicComponent(title = stringResource(R.string.cws_load_failed), summary = stringResource(R.string.cs_refresh), enabled = !busy, onClick = { revision++ }) }
        }
        if (selectedSection == 3) item("widget_pin") {
            CouiWidgetCategory(title = stringResource(R.string.cws_add)) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
                    val manager = AppWidgetManager.getInstance(context)
                    couiWidgetSizes.forEach { pinSize -> item(key = pinSize) {
                        BasicComponent(title = stringResource(R.string.cws_add_size, pinSize.replace('x', '×')),
                            summary = stringResource(if (manager.isRequestPinAppWidgetSupported) R.string.cws_pin_hint else R.string.cws_pin_manual), enabled = !busy,
                            onClick = {
                                val accepted = runCatching { manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(ComponentName(context, requireNotNull(WidgetProviders.classForSize(pinSize))), null, null) }.getOrDefault(false)
                                scope.launch { snackbar.showSnackbar(context.getString(if (accepted) R.string.cs_widget_pin_notice else R.string.cws_pin_manual)) }
                            })
                    } }
                } }
            }
        }
    }
}
