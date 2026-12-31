package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun MeterAppCenterPage(repository: AppRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val session = LocalDeviceHostSession.current ?: return
    val host = deviceHostSnapshot()
    val meter = host.meter
    val revision = meter.text("revision")
    val address = meter.text("groupOwner", "wifiAddress")
    val wifiDirect = LocalAppHostCapabilities.current.androidSystem
    val feedback = rememberDevicePageFeedback()
    val scope = rememberCoroutineScope()
    var seed by remember(session) { mutableStateOf<ByteArray?>(null) }
    var selected by remember(session) { mutableStateOf<MeterAppChange?>(null) }
    var apps by remember(session, revision, host.foreground) { mutableStateOf<List<MeterApp>?>(null) }
    var review by remember(session, revision, host.foreground) { mutableStateOf<MeterAppChange?>(null) }
    var message by remember(session) { mutableStateOf<StringResource?>(null) }
    var working by remember(session) { mutableStateOf(false) }
    val ready = host.foreground && !working && meter["connecting"] != JsonPrimitive(true)
    val canRead = ready && seed != null && address.isNotBlank() && revision.isNotBlank()
    DisposableEffect(session) { onDispose { seed?.fill(0) } }

    fun run(failure: StringResource, task: suspend () -> Unit) {
        if (working || !ready) return
        working = true
        message = null
        scope.launch {
            try { task() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                message = when ((error as? AppFailure)?.code) {
                    "HK_AUTH" -> Res.string.hk_auth_failed
                    "HK_SPACE" -> Res.string.hk_space
                    "HK_REJECTED" -> Res.string.hk_rejected
                    "STALE_RESULT" -> Res.string.device_wiring_stale
                    "DEVICE_FILE_TOO_LARGE" -> Res.string.device_wiring_file_large
                    else -> failure
                }
            } finally { working = false }
        }
    }

    fun pick(key: Boolean) = run(if (key) Res.string.hk_key_invalid else Res.string.hk_package_invalid) {
        val bytes = session.pickMeterAppFile(key) ?: return@run
        if (key) {
            seed?.fill(0)
            seed = null
            apps = null
            try { seed = meterAppSeed(bytes) } finally { bytes.fill(0) }
        } else {
            selected = null
            selected = withContext(Dispatchers.Default) { MeterAppChange(meterAppPackage(bytes), bytes, repository.featureSha256(bytes)) }
        }
    }

    fun exchange(change: MeterAppChange? = null) {
        val key = seed ?: return
        val expected = apps
        if (!canRead || (change != null && (review !== change || expected == null))) return
        review = null
        run(if (change == null) Res.string.hk_read_failed else Res.string.hk_unknown) {
            apps = null
            val result = withContext(Dispatchers.IO) {
                session.openMeterApps(revision).use { HaruKaze(it).run(key, change, expected) }
            }
            currentCoroutineContext().ensureActive()
            if (!session.state.value.foreground || session.state.value.meter.text("revision") != revision)
                throw AppFailure("STALE_RESULT")
            apps = result
            if (change != null) {
                if (change.packageBytes != null) selected = null
                message = if (change.packageBytes == null) Res.string.hk_removed else Res.string.hk_installed
            }
        }
    }

    CouiPage(title = stringResource(Res.string.vs_cv_app_center), modifier = modifier, onBack = onBack,
        snackbarHostState = feedback.snackbar, overlays = {
            val pending = review
            val installing = pending?.packageBytes != null
            val title = stringResource(if (installing) Res.string.hk_install else Res.string.hk_remove)
            CouiOverlayDialog(show = pending != null, title = title, onDismissRequest = { review = null },
                summary = pending?.let {
                    val target = "${it.app.name} · ${it.app.version}\n${it.app.id} @ $address"
                    if (installing) stringResource(Res.string.hk_confirm_install, target, it.sha256)
                    else stringResource(Res.string.hk_confirm_remove, target)
                }) {
                DialogButtonBar(negative = DialogButtonBarAction(stringResource(Res.string.device_parity_cap_cancel)) { review = null },
                    positive = DialogButtonBarAction(title, enabled = canRead && apps != null) { pending?.let { exchange(it) } })
            }
        }) {
        item("connection") {
            PreferenceCategory(title = stringResource(Res.string.ota_connect))
            RowsCard {
                item { BasicComponent(title = address.ifBlank { stringResource(Res.string.hk_wifi) }, summary = stringResource(Res.string.hk_help)) }
                if (wifiDirect) {
                    val scanning = meter["scanning"] == JsonPrimitive(true)
                    val stop = meter.text("groupOwner").isNotEmpty() || meter["connecting"] == JsonPrimitive(true)
                    item { BasicComponent(title = stringResource(when {
                        stop -> Res.string.device_acceptance_disconnect
                        scanning -> Res.string.device_wiring_stop_scan
                        else -> Res.string.device_wiring_wifi_direct
                    }), enabled = !working, onClick = {
                        feedback.host(if (stop) DeviceHostAction.MeterStop else DeviceHostAction.MeterScan, emptyMap())
                    }) }
                    if (!stop) (meter["peers"] as? JsonArray)?.filterIsInstance<JsonObject>()?.forEach { peer ->
                        item { BasicComponent(title = peer.text("name", "id"), enabled = ready,
                            onClick = { feedback.host(DeviceHostAction.MeterConnect, mapOf("id" to peer.text("id"))) }) }
                    }
                }
                item { BasicComponent(title = stringResource(if (seed == null) Res.string.hk_key else Res.string.hk_change_key),
                    summary = stringResource(Res.string.hk_key_hint), enabled = ready, onClick = { pick(true) }) }
                item { BasicComponent(title = stringResource(Res.string.hk_refresh), enabled = canRead, onClick = { exchange() }) }
                if (working || message != null) item { BasicComponent(title = stringResource(
                    if (working) Res.string.hk_working else message ?: Res.string.hk_refresh)) }
            }
        }
        item("package") {
            val pkg = selected
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.hk_pick),
                    summary = pkg?.app?.let { "${it.name} · ${it.version} · ${it.id}" } ?: stringResource(Res.string.hk_package_hint),
                    enabled = ready, onClick = { pick(false) }) }
                item { DashboardCardVisibility(visible = pkg != null) {
                    if (pkg != null) BasicComponent(title = stringResource(Res.string.hk_install),
                        summary = if (apps == null) stringResource(Res.string.hk_refresh_first) else null,
                        enabled = canRead && apps != null, onClick = { review = pkg })
                } }
            }
        }
        item("apps") {
            PreferenceCategory(title = stringResource(Res.string.hk_apps))
            val current = apps
            RowsCard {
                if (current.isNullOrEmpty()) item { BasicComponent(title = stringResource(
                    if (current == null) Res.string.hk_unread else Res.string.hk_empty)) }
                current?.forEach { app -> item {
                    BasicComponent(title = app.name, summary = stringResource(Res.string.hk_app_detail, app.id, app.version),
                        enabled = canRead, onClick = { review = MeterAppChange(app) })
                } }
            }
        }
    }
}
