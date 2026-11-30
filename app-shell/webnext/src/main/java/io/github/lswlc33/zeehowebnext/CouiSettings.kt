package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory

/** 主界面提供 Scaffold；此处只发出内容，不创建第二套导航栏。 */
@Composable
fun CouiSettingsContent(
    state: CouiState,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    scrollState: ScrollState = rememberScrollState(),
) {
    Column(modifier = modifier.verticalScroll(scrollState).padding(contentPadding)) {
        PreferenceCategory(title = stringResource(R.string.cf_group_account))
        Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item {
                    ArrowPreference(
                        title = state.account?.name?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.cf_profile),
                        summary = if (state.account == null) stringResource(R.string.cf_need_account)
                            else stringResource(R.string.csd_account_ready),
                        onClick = { onOpen("accounts") },
                    )
                }
                item {
                    BasicComponent(
                        title = state.vehicle?.name?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.cf_selected_vehicle),
                        summary = state.vehicle?.vin ?: stringResource(R.string.cf_need_vehicle),
                    )
                }
            }
        }
        CouiSettingDisplayPolicy.featureEntries(CouiFeatureCatalog.entries, CouiFeatureEntry::id)
            .groupBy { it.group }.forEach { (group, entries) ->
            PreferenceCategory(title = stringResource(group))
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    entries.forEach { feature ->
                        item(key = feature.id) {
                            ArrowPreference(
                                title = stringResource(feature.title),
                                summary = settingFeatureSummary(feature),
                                onClick = { onOpen(feature.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 顶栏搜索命中后的平铺结果：按标题/摘要包含查询词过滤，不分组。 */
@Composable
fun CouiSettingsResults(
    state: CouiState,
    query: String,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val keyword = query.trim()
    val hits = CouiSettingDisplayPolicy.featureEntries(CouiFeatureCatalog.entries, CouiFeatureEntry::id).filter { feature ->
        keyword.isEmpty() || stringResource(feature.title).contains(keyword, ignoreCase = true) ||
            settingFeatureSummary(feature).orEmpty().contains(keyword, ignoreCase = true)
    }
    Column(modifier = modifier.verticalScroll(rememberScrollState()).padding(contentPadding)) {
        if (hits.isEmpty()) {
            EmptyState(title = stringResource(R.string.coui_search_empty), modifier = Modifier.fillMaxWidth().padding(top = 32.dp))
        } else {
            Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    hits.forEach { feature ->
                        item(key = feature.id) {
                            ArrowPreference(
                                title = stringResource(feature.title),
                                summary = settingFeatureSummary(feature),
                                onClick = { onOpen(feature.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 首页与搜索使用同一文案，避免搜索命中用户看不到的实现术语。 */
@Composable
private fun settingFeatureSummary(feature: CouiFeatureEntry): String? {
    val resource = when (feature.id) {
        "ota" -> R.string.csd_feature_ota
        "wallpapers" -> R.string.csd_feature_wallpapers
        "logs" -> R.string.csd_feature_logs
        "inductive" -> R.string.csd_feature_inductive
        "cast" -> R.string.csd_feature_cast
        "settings" -> R.string.csd_feature_settings
        else -> feature.summary
    }
    return CouiSettingDisplayPolicy.distinctSummary(stringResource(feature.title), stringResource(resource))
}
