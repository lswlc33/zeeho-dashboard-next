package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Only explicit source selection/save writes preferences; reading never changes monitoring or vehicle settings. */
@Composable
internal fun BatteryChargeRangeSettings(show: Boolean, identity: AppFeatureIdentity?, repository: AppRepository, host: HistoryHostPort?, onSaved: () -> Unit) {
    var data by remember(identity, show) { mutableStateOf<BatteryRangeReadout?>(null) }
    var mode by remember(identity, show) { mutableStateOf("default") }
    var fullKm by remember(identity, show) { mutableStateOf("") }
    var draftInitialized by remember(identity, show) { mutableStateOf(false) }
    var loading by remember(identity, show) { mutableStateOf(false) }
    var saving by remember(identity, show) { mutableStateOf(false) }
    var failed by remember(identity, show) { mutableStateOf(false) }
    var revision by remember(identity, show) { mutableIntStateOf(0) }
    val focused = LocalWindowInfo.current.isWindowFocused
    val active = rememberUpdatedState(show)
    val scope = rememberCoroutineScope()
    LaunchedEffect(show, identity, host, revision, focused) {
        val capture = identity
        if (!show || !focused || capture == null || host == null || !repository.featureIdentityCurrent(capture)) return@LaunchedEffect
        loading = true
        try {
            val value = host.batteryRange(capture)
            if (active.value && repository.featureIdentityCurrent(capture)) {
                if (value?.identity == capture) {
                    data = value
                    if (!draftInitialized) {
                        mode = value.preferences.mode
                        fullKm = value.preferences.fullKm?.toString().orEmpty()
                        draftInitialized = true
                    }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (active.value && repository.featureIdentityCurrent(capture)) failed = true }
        finally { if (active.value && repository.featureIdentityCurrent(capture)) loading = false }
    }
    fun save(nextMode: String) {
        val capture = identity ?: return
        val port = host ?: return
        val preferences = BatteryRangePreferences(nextMode, fullKm.trim().toDoubleOrNull())
        if (!preferences.valid || saving || data == null || !active.value || !repository.featureIdentityCurrent(capture)) return
        saving = true; failed = false
        scope.launch {
            try {
                val ok = port.saveBatteryRange(capture, preferences)
                if (active.value && repository.featureIdentityCurrent(capture)) {
                    failed = !ok
                    if (ok) { onSaved(); revision++ }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (active.value && repository.featureIdentityCurrent(capture)) failed = true }
            finally { if (active.value && repository.featureIdentityCurrent(capture)) saving = false }
        }
    }
    if (loading && data == null) LoadingPlaceholder(height = 96.dp)
    else Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup {
        if (data == null && !loading) item { BasicComponent(title = stringResource(Res.string.battery_parity_range_source),
            summary = stringResource(Res.string.battery_parity_range_unavailable)) }
        else item { CouiOverlayLifetime {
            val sourceTitle = stringResource(Res.string.battery_parity_range_source)
            val sourceHelp = stringResource(Res.string.explanations_range_source)
            var menuOpen by remember { mutableStateOf(false) }
            val labels = listOf(
                stringResource(Res.string.battery_parity_range_default),
                stringResource(Res.string.battery_parity_range_custom),
                stringResource(Res.string.battery_parity_range_estimated),
            )
            val selectedIndex = listOf("default", "custom", "estimated").indexOf(mode).coerceAtLeast(0)
            BasicComponent(
                content = {
                    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(sourceTitle, style = COUITheme.textStyles.bodyL, maxLines = 1)
                            Spacer(Modifier.width(6.dp))
                            CouiInfoTooltip(sourceTitle, sourceHelp)
                        }
                    }
                },
                endActions = {
                    Box {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(labels[selectedIndex], style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
                            Icon(io.github.suqi8.coui.kmp.icon.COUIIcons.ExpandMore, null, Modifier.size(16.dp), tint = COUITheme.colorScheme.labelTertiary)
                        }
                        CouiBottomSheet(show = menuOpen, title = sourceTitle, onDismiss = { menuOpen = false }) {
                            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                                CardListGroup {
                                    labels.forEachIndexed { index, label ->
                                        item(key = index) {
                                            val choose = {
                                                menuOpen = false
                                                if (!loading && !saving && data != null) {
                                                    mode = listOf("default", "custom", "estimated")[index]
                                                    if (mode != "custom" || data?.preferences?.fullKm != null) save(mode)
                                                }
                                            }
                                            BasicComponent(
                                                title = label,
                                                endActions = { RadioButton(selected = index == selectedIndex, onClick = choose) },
                                                onClick = choose,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                enabled = !loading && !saving,
                onClick = { if (!loading && !saving) menuOpen = true },
            )
        } }
        if (data != null && mode != "default") item {
            val reserveTitle = stringResource(Res.string.explanations_range_reserve)
            val reserveHelp = stringResource(Res.string.battery_parity_range_reserve)
            val reserveSummary = if (mode != "estimated") null else stringResource(when {
                data?.reason?.isNotBlank() == true -> Res.string.battery_parity_range_no_history
                data?.basis == "previous" -> Res.string.battery_parity_range_previous
                data?.basis == "current" -> Res.string.battery_parity_range_current
                else -> Res.string.battery_parity_range_dynamic
            })
            BasicComponent(
                content = {
                    Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(reserveTitle, style = COUITheme.textStyles.bodyL, maxLines = 1)
                            Spacer(Modifier.width(6.dp))
                            CouiInfoTooltip(reserveTitle, reserveHelp)
                        }
                        if (!reserveSummary.isNullOrBlank()) {
                            Text(reserveSummary, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
                        }
                    }
                },
            )
        }

    } }
    if (data != null && mode == "custom") {
        InputView(value = fullKm, onValueChange = { fullKm = it.take(32) }, enabled = !saving && !loading,
            title = stringResource(Res.string.battery_parity_range_full), label = stringResource(Res.string.battery_parity_range_full_hint),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
        Button(onClick = { save("custom") }, enabled = !saving && !loading && BatteryRangePreferences(mode, fullKm.toDoubleOrNull()).valid,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) { Text(stringResource(Res.string.battery_parity_range_save)) }
    }
    if (failed) Text(stringResource(Res.string.battery_parity_range_failed), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
}
