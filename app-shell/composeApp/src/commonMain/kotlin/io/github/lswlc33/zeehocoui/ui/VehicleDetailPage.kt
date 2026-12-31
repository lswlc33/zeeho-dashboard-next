package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.json.JsonObject
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** Everything the official app shows for one membership plus its two official write actions.
 *
 * 数据只来自本仓库已登记的只读接口：车辆列表行与选中车辆的 `vehicleHomePageV2`。没有读到的
 * 字段显示占位符，不用猜测值填充；非当前车辆读不到车况，因此这里只显示列表行字段并提示先设为
 * 当前车辆。解绑沿用官方唯一的一步 DELETE（carSet/{vin}），确认后清理本地该车状态。 */
@Composable
internal fun VehicleDetailPage(
    repository: AppRepository, state: AppState, ownerAccountId: String, vin: String, onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val task = rememberUiTask(snackbar, state.responses)
    val refreshTask = rememberUiTask(snackbar, state.responses)
    val busy = task.busy || refreshTask.busy || state.busy
    val (pulling, pull) = rememberCouiPullRefresh(busy) { refreshTask.run { repository.refreshForUi() } }
    val vehicle = state.vehicles.firstOrNull { it.ownerAccountId == ownerAccountId && it.vin == vin }
    val current = state.vehicle?.let { it.ownerAccountId == ownerAccountId && it.vin == vin } == true
    var confirmUnbind by remember(ownerAccountId, vin) { mutableStateOf(false) }
    var aliasDraft by remember(ownerAccountId, vin) { mutableStateOf<String?>(null) }
    // The cloud detail belongs to the selected vehicle; read it here so the page is not the list row.
    LaunchedEffect(ownerAccountId, vin, state.accountEpoch, state.vehicleEpoch, current) {
        if (!current) return@LaunchedEffect
        val identity = repository.captureFeatureIdentity()
        if (identity.vin != vin || identity.ownerAccountId != ownerAccountId) return@LaunchedEffect
        try { repository.callFeature(identity, "vehicle_home") }
        catch (_: AppFailure) { }
    }
    val home: JsonObject = state.responses["vehicle_home"]?.takeIf { current && it.ok && !it.stale && !it.retained }?.obj()
        ?: JsonObject(emptyMap())
    val row: JsonObject = vehicle?.raw ?: JsonObject(emptyMap())
    fun pick(vararg keys: String): String = home.text(*keys).trim().ifEmpty { row.text(*keys).trim() }

    CouiPage(title = stringResource(Res.string.vman_detail), onBack = onBack,
        snackbarHostState = snackbar, refreshing = pulling, onRefresh = pull,
        overlays = {
            // Kept composed while the overlay animates out; the draft itself is the show flag.
            CouiOverlayDialog(show = aliasDraft != null, title = stringResource(Res.string.vman_alias_edit),
                summary = stringResource(Res.string.vman_alias_hint),
                onDismissRequest = { aliasDraft = null },
                customContent = {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                        InputPreference(value = aliasDraft ?: "", onValueChange = { aliasDraft = it.take(20) },
                            title = stringResource(Res.string.vman_alias), maxCount = 20)
                    }
                }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { aliasDraft = null },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm),
                        enabled = current && !busy && !aliasDraft.isNullOrBlank(), recommended = true) {
                        val name = aliasDraft?.trim().orEmpty()
                        aliasDraft = null
                        if (name.isNotEmpty()) task.run {
                            val reply = repository.updateVehicleAlias(ownerAccountId, vin, name)
                            if (!reply.ok) throw AppFailure(reply.code.ifBlank { "VEHICLE_ALIAS_FAILED" })
                            snackbar.showSnackbar(getString(Res.string.vman_alias_saved))
                        }
                    },
                )
            }
            CouiOverlayDialog(show = confirmUnbind, title = stringResource(Res.string.vman_unbind_title),
                summary = stringResource(Res.string.vman_unbind_body, vin),
                onDismissRequest = { confirmUnbind = false }) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(Res.string.ios_cancel)) { confirmUnbind = false },
                    positive = DialogButtonBarAction(stringResource(Res.string.ios_confirm)) { confirmUnbind = false },
                    neutral = DialogButtonBarAction(stringResource(Res.string.vman_unbind_confirm), enabled = !busy && current && vehicle?.shared == false) {
                        confirmUnbind = false
                        task.run {
                            val reply = repository.unbindVehicle(ownerAccountId, vin)
                            if (!reply.ok) throw AppFailure(reply.code.ifBlank { "UNBIND_FAILED" })
                            snackbar.showSnackbar(getString(Res.string.vman_unbind_done))
                            onBack()
                        }
                    },
                )
            }
        }) {
        if (vehicle == null && state.vehicleListRefreshing) {
            item { LoadingPlaceholder(height = 240.dp) }
            return@CouiPage
        }
        if (vehicle == null) {
            item("detached") {
                EmptyState(title = stringResource(Res.string.vman_detached),
                    actionText = stringResource(Res.string.ios_refresh),
                    onActionClick = { refreshTask.run { repository.refreshForUi() } },
                    modifier = Modifier.fillMaxWidth().height(240.dp).padding(horizontal = 16.dp))
            }
            return@CouiPage
        }
        item("info") {
            PreferenceCategory(title = stringResource(Res.string.vman_info_card))
            RowsCard {
                item { BasicComponent(title = stringResource(Res.string.vman_alias),
                    summary = vehicle.name.ifBlank { stringResource(Res.string.ios_vehicle_fallback) }) }
                item { BasicComponent(title = stringResource(Res.string.vman_vin), summary = vin) }
                item { BasicComponent(title = stringResource(Res.string.vman_plate), summary = pick("licensePlate")) }
                item { BasicComponent(title = stringResource(Res.string.vman_type),
                    summary = pick("vehicleTypeName", "vehicleType")) }
                item { BasicComponent(title = stringResource(Res.string.vman_binding_state),
                    summary = stringResource(if (vehicle.shared) Res.string.vman_state_shared else Res.string.vman_state_own)) }
                if (vehicle.shared) item { BasicComponent(title = stringResource(Res.string.vman_shared_from),
                    summary = pick("shareNickName", "shareName")) }
                if (vehicle.shared) item { BasicComponent(title = stringResource(Res.string.vman_share_end),
                    summary = pick("shareEndTime")) }
                item { BasicComponent(title = stringResource(Res.string.ios_accounts), summary = accountLabel(state, ownerAccountId)) }
                item { BasicComponent(title = stringResource(Res.string.vman_bind_date), summary = pick("bindDate", "bindStartTime")) }
                item { BasicComponent(title = stringResource(Res.string.vman_first_bind_date), summary = pick("firstBindDate")) }
                item { BasicComponent(title = stringResource(Res.string.vman_activation_date), summary = pick("activationDate")) }
                item { BasicComponent(title = stringResource(Res.string.parity_total_mileage),
                    summary = if (current) reading(state.status?.mileageKm, " km") else "—") }
            }
        }
        item("manage") {
            PreferenceCategory(title = stringResource(Res.string.vman_manage_card))
            RowsCard {
                item {
                    BasicComponent(title = stringResource(Res.string.vman_set_current),
                        summary = if (current) stringResource(Res.string.vman_current) else "",
                        enabled = !task.busy && !current && !vehicle.retained && !vehicle.stale,
                        onClick = { task.run { repository.selectVehicle(ownerAccountId, vin) } })
                }
                item {
                    BasicComponent(title = stringResource(Res.string.vman_alias_edit),
                        summary = if (current) null else stringResource(Res.string.vman_unbind_select_first),
                        enabled = !task.busy && current,
                        onClick = { aliasDraft = vehicle.name })
                }
                item {
                    BasicComponent(title = stringResource(Res.string.vman_unbind),
                        summary = when {
                            vehicle.shared -> stringResource(Res.string.vman_unbind_shared)
                            !current -> stringResource(Res.string.vman_unbind_select_first)
                            else -> stringResource(Res.string.ios_vehicle_id, vin)
                        },
                        titleColor = BasicComponentDefaults.titleColor(color = COUITheme.colorScheme.error),
                        enabled = !task.busy && current && !vehicle.shared,
                        onClick = { confirmUnbind = true })
                }
            }
        }
        if (!current) item("hint") {
            BasicComponent(summary = stringResource(Res.string.vman_unbind_select_first))
        }
    }
}
