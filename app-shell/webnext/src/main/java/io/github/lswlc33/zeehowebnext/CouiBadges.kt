package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Favorites
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.json.JSONArray
import org.json.JSONObject

internal data class CouiBadge(
    val name: String,
    val imageUrl: String,
    val type: String,
    val level: String,
    val totalTimes: String,
    val condition: String,
    val acquireTime: String,
    val isNew: Boolean,
    val isWearing: Boolean,
    val number: String,
)

internal data class CouiBadgeSnapshot(
    val visible: List<CouiBadge> = emptyList(),
    val total: Int = 0,
)

private fun Any?.couiBadgeText(): String = when (this) {
    null, JSONObject.NULL -> ""
    else -> toString().trim().takeUnless { it == "null" }.orEmpty()
}

private fun Any?.couiBadgeFlag(default: Boolean = false): Boolean = when (this) {
    is Boolean -> this
    is Number -> toInt() != 0
    else -> when (toString().trim().lowercase()) {
        "1", "true", "yes", "y" -> true
        "0", "false", "no", "n", "" -> false
        else -> default
    }
}

private fun JSONObject.couiBadgeArray(): JSONArray? {
    val userBadge = optJSONObject("userBadge") ?: return null
    return userBadge.optJSONArray("myBadgeList")
        ?: userBadge.optJSONObject("myBadgeList")?.optJSONArray("list")
        ?: userBadge.optJSONObject("myBadgeList")?.optJSONArray("records")
}

internal fun CouiState.badgeSnapshot(): CouiBadgeSnapshot {
    val responseData = responses["user_info"]?.data as? JSONObject ?: return CouiBadgeSnapshot()
    val profile = responseData.optJSONObject("data") ?: responseData
    val list = profile.couiBadgeArray() ?: return CouiBadgeSnapshot()
    val visible = (0 until list.length()).mapNotNull { index ->
        val item = list.optJSONObject(index) ?: return@mapNotNull null
        if (item.has("ifShow") && !item.opt("ifShow").couiBadgeFlag(default = true)) return@mapNotNull null
        CouiBadge(
            name = item.opt("badgeName").couiBadgeText(),
            imageUrl = item.opt("badgeImageUrl").couiBadgeText(),
            type = item.opt("badgeType").couiBadgeText(),
            level = item.opt("badgeLevel").couiBadgeText(),
            totalTimes = item.opt("totalTimes").couiBadgeText(),
            condition = item.opt("acquireConditionDesc").couiBadgeText(),
            acquireTime = item.opt("acquireTime").couiBadgeText(),
            isNew = item.opt("newTag").couiBadgeFlag(),
            isWearing = item.opt("wearBadge").couiBadgeFlag(),
            number = item.opt("myBadgeNumber").couiBadgeText(),
        )
    }
    return CouiBadgeSnapshot(visible = visible, total = list.length())
}

@Composable
internal fun CouiBadgeSheet(
    show: Boolean,
    state: CouiState,
    onDismiss: () -> Unit,
) {
    val snapshot = state.badgeSnapshot()
    CouiBottomSheet(
        show = show,
        title = stringResource(R.string.coui_badges_title),
        subtitle = stringResource(R.string.coui_badges_summary, snapshot.visible.size, snapshot.total),
        onDismiss = onDismiss,
    ) {
        if (snapshot.visible.isEmpty()) {
            Text(
                text = stringResource(R.string.coui_badges_empty),
                style = COUITheme.textStyles.bodyM,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            )
        } else {
            PreferenceCategory(title = stringResource(R.string.coui_badges_section))
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                CardListGroup {
                    snapshot.visible.forEachIndexed { index, badge ->
                        item(key = "badge:${index}:${badge.name}:${badge.number}") {
                            val details = buildList {
                                if (badge.level.isNotBlank()) add(stringResource(R.string.coui_badge_level, badge.level))
                                if (badge.type.isNotBlank()) add(stringResource(R.string.coui_badge_type, badge.type))
                                if (badge.condition.isNotBlank()) add(badge.condition)
                                if (badge.acquireTime.isNotBlank()) add(stringResource(R.string.coui_badge_acquired_at, badge.acquireTime))
                                if (badge.totalTimes.isNotBlank()) add(stringResource(R.string.coui_badge_total_times, badge.totalTimes))
                                if (badge.isWearing) add(stringResource(R.string.coui_badge_wearing))
                                if (badge.isNew) add(stringResource(R.string.coui_badge_new))
                            }
                            BasicComponent(
                                title = badge.name.ifBlank { stringResource(R.string.coui_badge_unnamed) },
                                summary = details.joinToString(" · ").takeIf { it.isNotBlank() },
                                startAction = {
                                    Icon(
                                        imageVector = COUIIcons.Favorites,
                                        contentDescription = stringResource(R.string.coui_badge_icon_description),
                                        modifier = Modifier.padding(start = 4.dp),
                                        tint = if (badge.isWearing) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
