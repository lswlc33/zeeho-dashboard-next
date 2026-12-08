package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal data class AndroidSecondaryFeatureEntry(val id: String, val title: StringResource, val summary: StringResource, val group: StringResource)

/** Same feature order and grouped preference tree as Android CouiSettingsContent. */
internal val androidSecondaryFeatureEntries = listOf(
    AndroidSecondaryFeatureEntry("vehicle_share", Res.string.secondary_cap_share_title, Res.string.secondary_cap_share_title, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("vehicle_nfc", Res.string.secondary_cap_nfc_title, Res.string.secondary_cap_nfc_title, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("battery", Res.string.secondary_cf_battery, Res.string.secondary_cf_battery_hint, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("battery_history", Res.string.secondary_cf_history, Res.string.secondary_cf_history, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("charge", Res.string.secondary_cf_charge, Res.string.secondary_cf_charge_hint, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("tire", Res.string.secondary_cf_tire, Res.string.secondary_cf_tire_hint, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("ride", Res.string.secondary_cf_ride, Res.string.secondary_cf_ride_hint, Res.string.secondary_cf_group_vehicle),
    AndroidSecondaryFeatureEntry("messages", Res.string.secondary_cf_messages, Res.string.secondary_cf_messages_hint, Res.string.secondary_cf_group_account),
    AndroidSecondaryFeatureEntry("tasks", Res.string.secondary_cf_tasks, Res.string.secondary_cf_tasks_hint, Res.string.secondary_cf_group_account),
    AndroidSecondaryFeatureEntry("inductive", Res.string.secondary_cf_inductive, Res.string.secondary_csd_feature_inductive, Res.string.secondary_cf_group_device),
    AndroidSecondaryFeatureEntry("cast", Res.string.secondary_cf_cast, Res.string.secondary_csd_feature_cast, Res.string.secondary_cf_group_device),
    AndroidSecondaryFeatureEntry("wallpapers", Res.string.secondary_cf_wallpapers, Res.string.secondary_csd_feature_wallpapers, Res.string.secondary_cf_group_device),
    AndroidSecondaryFeatureEntry("audio", Res.string.secondary_cf_audio, Res.string.secondary_cf_audio_hint, Res.string.secondary_cf_group_device),
    AndroidSecondaryFeatureEntry("services", Res.string.secondary_cf_services, Res.string.secondary_cf_services_hint, Res.string.secondary_cf_group_device),
    AndroidSecondaryFeatureEntry("ota", Res.string.secondary_cf_ota, Res.string.secondary_csd_feature_ota, Res.string.secondary_cf_group_device),
    AndroidSecondaryFeatureEntry("settings", Res.string.secondary_cf_settings, Res.string.secondary_csd_feature_settings, Res.string.secondary_cf_group_app),
    AndroidSecondaryFeatureEntry("background", Res.string.secondary_cbs_background_title, Res.string.secondary_cbs_background_summary, Res.string.secondary_cf_group_app),
    AndroidSecondaryFeatureEntry("notifications", Res.string.secondary_cbs_notifications_title, Res.string.secondary_cbs_notifications_summary, Res.string.secondary_cf_group_app),
    AndroidSecondaryFeatureEntry("widgets", Res.string.secondary_cf_widgets, Res.string.secondary_cf_widgets_hint, Res.string.secondary_cf_group_app),
    AndroidSecondaryFeatureEntry("cache", Res.string.secondary_cf_cache, Res.string.secondary_cf_cache_hint, Res.string.secondary_cf_group_app),
    AndroidSecondaryFeatureEntry("logs", Res.string.secondary_cf_logs, Res.string.secondary_csd_feature_logs, Res.string.secondary_cf_group_app),
)

@Composable
internal fun AndroidSecondaryCatalogPage(state: AppState, onBack: () -> Unit, onOpen: (String) -> Unit) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val searchState = rememberTopAppBarSearchState(active = searching)
    val catalogScrollState = rememberScrollState()
    CouiPageScaffold(
        title = stringResource(Res.string.secondary_coui_settings),
        onBack = onBack,
        topBarSearchState = searchState,
        topBarBottomContent = {
            TopAppBarSearchBar(
                query = query,
                onQueryChange = { query = it },
                expanded = searching,
                onExpandedChange = { searching = it; if (!it) query = "" },
                cancelText = stringResource(Res.string.secondary_coui_cancel),
                label = stringResource(Res.string.secondary_cf_search_hint),
            )
        },
    ) { page ->
        Box(Modifier.fillMaxSize()) {
            if (searchState.isContentVisible) {
                AndroidSecondaryCatalogContent(state, onOpen,
                    Modifier.couiPageScroll(page).topAppBarSearchContent(searchState), page.contentPadding,
                    scrollState = catalogScrollState)
            }
            if (searchState.isResultsVisible) {
                AndroidSecondaryCatalogResults(query, onOpen,
                    Modifier.couiPageScroll(page).topAppBarSearchResults(searchState), page.contentPadding)
            }
        }
    }
}

/** Android CouiSettingsContent: account card followed by the original grouped feature cards. */
@Composable
private fun AndroidSecondaryCatalogContent(
    state: AppState,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    scrollState: ScrollState = rememberScrollState(),
) {
    Column(modifier = modifier.verticalScroll(scrollState).padding(contentPadding)) {
        PreferenceCategory(title = stringResource(Res.string.secondary_cf_group_account))
        Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { ArrowPreference(
                    title = state.account?.name?.takeIf(String::isNotBlank) ?: stringResource(Res.string.secondary_cf_profile),
                    summary = stringResource(if (state.account == null) Res.string.secondary_cf_need_account else Res.string.secondary_csd_account_ready),
                    onClick = { onOpen("accounts") },
                ) }
                item { BasicComponent(
                    title = state.vehicle?.name?.takeIf(String::isNotBlank) ?: stringResource(Res.string.secondary_cf_selected_vehicle),
                    summary = state.vehicle?.vin ?: stringResource(Res.string.secondary_cf_need_vehicle),
                ) }
            }
        }
        androidSecondaryFeatureEntries.filter { LocalAppHostCapabilities.current.allowsRoute(it.id) }.groupBy { it.group }.forEach { (group, entries) ->
            PreferenceCategory(title = stringResource(group))
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    entries.forEach { feature -> item(key = feature.id) {
                        ArrowPreference(
                            title = stringResource(feature.title),
                            summary = androidSecondaryFeatureSummary(feature),
                            onClick = { onOpen(feature.id) },
                        )
                    } }
                }
            }
        }
    }
}

/** Android CouiSettingsResults: filter the displayed title/summary and keep its flat card order. */
@Composable
private fun AndroidSecondaryCatalogResults(
    query: String,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val keyword = query.trim()
    val capabilities = LocalAppHostCapabilities.current
    val hits = androidSecondaryFeatureEntries.filter { feature ->
        capabilities.allowsRoute(feature.id) && (
        keyword.isEmpty() || stringResource(feature.title).contains(keyword, ignoreCase = true) ||
            androidSecondaryFeatureSummary(feature).orEmpty().contains(keyword, ignoreCase = true))
    }
    Column(modifier = modifier.verticalScroll(rememberScrollState()).padding(contentPadding)) {
        if (hits.isEmpty()) {
            EmptyState(title = stringResource(Res.string.secondary_coui_search_empty), modifier = Modifier.fillMaxWidth().padding(top = 32.dp))
        } else {
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    hits.forEach { feature -> item(key = feature.id) {
                        ArrowPreference(
                            title = stringResource(feature.title),
                            summary = androidSecondaryFeatureSummary(feature),
                            onClick = { onOpen(feature.id) },
                        )
                    } }
                }
            }
        }
    }
}

@Composable
private fun androidSecondaryFeatureSummary(feature: AndroidSecondaryFeatureEntry): String? {
    val title = stringResource(feature.title)
    return stringResource(feature.summary).takeUnless { it.trim() == title.trim() }
}
