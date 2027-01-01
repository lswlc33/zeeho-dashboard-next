package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.platform.LocalProfileHostPort
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.CouiBottomSheet
import io.github.lswlc33.zeehocoui.ui.RollingMetric
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

private fun profilePanelReply(state: AppState, id: String): AppReply? = state.responses["profile:" + id] ?: state.responses[id]

private fun profileJsonRows(value: JsonElement?): List<JsonObject> =
    (value as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun profileProgressFraction(current: String, total: String): Float? {
    val done = current.toDoubleOrNull() ?: return null
    val all = total.toDoubleOrNull() ?: return null
    if (!done.isFinite() || !all.isFinite() || all <= 0.0) return null
    return (done / all).coerceIn(0.0, 1.0).toFloat()
}

private fun profileGrowthFraction(value: String, remaining: String): Float? {
    val current = value.toDoubleOrNull() ?: return null
    val next = remaining.toDoubleOrNull() ?: return null
    if (!current.isFinite() || !next.isFinite() || current < 0.0 || next <= 0.0) return null
    return (current / (current + next)).coerceIn(0.0, 1.0).toFloat()
}

private fun profileBadgeDate(value: String): String = value.take(10).replace('-', '.')

private fun profileBadgeKey(badge: ProfileBadgeModel): String =
    if (badge.badgeId.isNotBlank()) "id:" + badge.badgeId else "level:" + badge.level

@Composable
internal fun SharedProfileBadgeSheet(
    state: AppState,
    badges: List<ProfileBadgeModel>,
    shown: Boolean,
    onDismiss: () -> Unit,
    onBadgeClick: (String) -> Unit,
) {
    var filter by remember(state.currentAccountId, state.accountEpoch) { mutableIntStateOf(0) }
    CouiBottomSheet(show = shown, onDismiss = onDismiss, title = stringResource(Res.string.profile_shared_badge_title), heightFraction = 0.86f) {
        val earned = badges.filter { it.acquired }
        val activeType = filter.takeIf { it > 0 }?.let { (it - 1).toString() }
        val visible = badges.filter { activeType == null || it.badgeType == activeType }
        val visibleEarned = visible.filter { it.acquired }
        val visibleLocked = visible.filterNot { it.acquired }
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (badges.isEmpty()) {
                ProfilePanelNoData(stringResource(Res.string.profile_shared_growth_no_data), Modifier.padding(horizontal = 16.dp))
            } else {
                ProfileBadgeSummary(earned.size, badges.size)
                TabRowWithContour(
                    tabs = listOf(
                        stringResource(Res.string.profile_shared_badge_filter_all),
                        stringResource(Res.string.profile_shared_badge_filter_achievement),
                        stringResource(Res.string.profile_shared_badge_filter_social),
                        stringResource(Res.string.profile_shared_badge_filter_riding),
                        stringResource(Res.string.profile_shared_badge_filter_limited),
                    ),
                    selectedTabIndex = filter,
                    onTabSelected = { filter = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    minWidth = 80.dp,
                )
                if (visibleEarned.isNotEmpty()) {
                    ProfileBadgeGrid(
                        state, visibleEarned, shown,
                        stringResource(Res.string.profile_shared_badge_section_earned),
                        onBadgeClick,
                    )
                }
                if (visibleLocked.isNotEmpty()) {
                    ProfileBadgeGrid(
                        state, visibleLocked, shown,
                        stringResource(Res.string.profile_shared_badge_section_locked),
                        onBadgeClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileBadgeSummary(earned: Int, total: Int) {
    Card(Modifier.padding(horizontal = 16.dp), insideMargin = PaddingValues(0.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).background(COUITheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(COUIIcons.Favorites, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    stringResource(Res.string.profile_shared_badge_earned_count, earned, total),
                    style = COUITheme.textStyles.headlineS,
                )
                Text(
                    stringResource(Res.string.profile_shared_badge_summary_hint),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
        }
    }
}

@Composable
private fun ProfileBadgeGrid(
    state: AppState,
    badges: List<ProfileBadgeModel>,
    active: Boolean,
    title: String,
    onBadgeClick: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = COUITheme.textStyles.headlineXS, modifier = Modifier.weight(1f))
            RollingMetric(badges.size.toString(), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary, overflow = TextOverflow.Clip)
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            badges.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { badge ->
                        Card(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            insideMargin = PaddingValues(0.dp),
                            onClick = { onBadgeClick(badge.badgeId) },
                        ) {
                            val status = when {
                                badge.ifWear -> stringResource(Res.string.profile_shared_badge_wearing)
                                badge.acquired -> stringResource(Res.string.profile_shared_badge_earned)
                                else -> stringResource(Res.string.profile_shared_badge_locked)
                            }
                            val statusColor = when {
                                badge.ifWear -> COUITheme.colorScheme.primary
                                badge.acquired -> COUITheme.colorScheme.labelSecondary
                                else -> COUITheme.colorScheme.labelTertiary
                            }
                            val date = profileBadgeDate(badge.acquireTime)
                            val level = if (badge.level.isNotBlank() && badge.level != "0")
                                stringResource(Res.string.profile_shared_badge_level, badge.level)
                            else
                                stringResource(Res.string.profile_shared_badge_no_level)
                            val hint = if (badge.acquired)
                                date.takeIf(String::isNotBlank)?.let { stringResource(Res.string.profile_shared_badge_acquired_at, it) } ?: "—"
                            else
                                badge.condition.ifBlank { stringResource(Res.string.profile_shared_badge_locked) }
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                ProfileBadgeImage(state, badge.imageUrl, active, Modifier.size(64.dp), grayscale = !badge.acquired)
                                Text(
                                    badge.name,
                                    style = COUITheme.textStyles.bodyS,
                                    color = if (badge.acquired) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    level + " · " + status,
                                    style = COUITheme.textStyles.bodyXS,
                                    color = statusColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    hint,
                                    style = COUITheme.textStyles.bodyXS,
                                    color = COUITheme.colorScheme.labelTertiary,
                                    maxLines = 1,
                                    textAlign = TextAlign.Center,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
internal fun SharedProfileBadgeDetailSheet(
    state: AppState,
    badge: ProfileBadgeModel?,
    shown: Boolean,
    onDismiss: () -> Unit,
) {
    if (badge == null) return
    val tiers = profileBadgeDetailFamily(state, badge)
    val initial = tiers.firstOrNull { it.badgeId == badge.badgeId }
        ?: tiers.firstOrNull { it.name == badge.name } ?: badge
    var selectedKey by remember(badge.badgeId, shown) { mutableStateOf<String?>(null) }
    val activeKey = selectedKey ?: profileBadgeKey(initial)
    val active = tiers.firstOrNull { profileBadgeKey(it) == activeKey } ?: initial
    val selectedIndex = tiers.indexOf(active).coerceAtLeast(0)
    CouiBottomSheet(
        show = shown,
        onDismiss = onDismiss,
        title = stringResource(Res.string.profile_shared_badge_detail_title),
        heightFraction = 0.7f,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tiers.size > 1) {
                SegmentButton(
                    items = tiers.map { stringResource(Res.string.profile_shared_badge_level, it.level.ifBlank { "—" }) },
                    selectedIndex = selectedIndex,
                    onSelectedIndexChange = { index -> selectedKey = tiers.getOrNull(index)?.let(::profileBadgeKey) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            ProfileBadgeDetailCard(state, active, shown, Modifier.padding(horizontal = 16.dp))
            ProfileBadgeRequirementCard(active, Modifier.padding(horizontal = 16.dp))
        }
    }
}

@Composable
private fun ProfileBadgeDetailCard(
    state: AppState,
    badge: ProfileBadgeModel,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val fraction = profileProgressFraction(badge.currentTimes, badge.totalTimes)
    Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ProfileBadgeImage(state, badge.imageUrl, active, Modifier.size(88.dp), grayscale = !badge.acquired)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        badge.name,
                        style = COUITheme.textStyles.headlineS,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (badge.level.isNotBlank() && badge.level != "0") ProfileBadgeLevelTag(badge.level)
                        ProfileBadgeStatusTag(badge)
                    }
                }
            }
            if (badge.acquired && badge.acquireTime.isNotBlank()) {
                Text(
                    stringResource(Res.string.profile_shared_badge_acquired_at, profileBadgeDate(badge.acquireTime)),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
            if (badge.currentTimes.isNotBlank() || badge.totalTimes.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(Res.string.profile_shared_badge_progress_title),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            stringResource(
                                Res.string.profile_shared_badge_progress,
                                badge.currentTimes.ifBlank { "—" },
                                badge.totalTimes.ifBlank { "—" },
                            ),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = fraction,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                            height = 8.dp,
                            colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = COUITheme.colorScheme.primary),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileBadgeRequirementCard(badge: ProfileBadgeModel, modifier: Modifier = Modifier) {
    val condition = badge.condition.ifBlank { stringResource(Res.string.profile_shared_growth_no_data) }
    Card(modifier = modifier, insideMargin = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.profile_shared_badge_condition), style = COUITheme.textStyles.headlineXS)
            Text(
                condition,
                style = COUITheme.textStyles.bodyM,
                color = if (badge.condition.isBlank()) COUITheme.colorScheme.labelSecondary else COUITheme.colorScheme.labelPrimary,
            )
        }
    }
}

@Composable
private fun ProfileBadgeLevelTag(level: String) {
    TagView(
        text = stringResource(Res.string.profile_shared_badge_level, level.ifBlank { "—" }),
        shape = CircleShape,
        colors = TagViewDefaults.tagViewColors(
            containerColor = COUITheme.colorScheme.primary.copy(alpha = 0.12f),
            contentColor = COUITheme.colorScheme.primary,
        ),
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun ProfileBadgeStatusTag(badge: ProfileBadgeModel) {
    val status = when {
        badge.ifWear -> stringResource(Res.string.profile_shared_badge_wearing)
        badge.acquired -> stringResource(Res.string.profile_shared_badge_earned)
        else -> stringResource(Res.string.profile_shared_badge_locked)
    }
    val content = if (badge.acquired) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary
    TagView(
        text = status,
        shape = CircleShape,
        colors = TagViewDefaults.tagViewColors(
            containerColor = content.copy(alpha = if (badge.acquired) 0.12f else 0.10f),
            contentColor = content,
        ),
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
internal fun SharedProfileGrowthSheet(
    state: AppState,
    growth: ProfileGrowthModel,
    shown: Boolean,
    onDismiss: () -> Unit,
) {
    var tab by remember(shown) { mutableIntStateOf(0) }
    CouiBottomSheet(show = shown, onDismiss = onDismiss, title = stringResource(Res.string.profile_shared_growth_title), heightFraction = 0.86f) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ProfileGrowthHero(state, growth)
            SegmentButton(
                items = listOf(
                    stringResource(Res.string.profile_shared_growth_equity),
                    stringResource(Res.string.profile_shared_growth_tasks),
                    stringResource(Res.string.profile_shared_growth_detail),
                ),
                selectedIndex = tab,
                onSelectedIndexChange = { tab = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            when (tab) {
                0 -> ProfileGrowthEquities(state)
                1 -> ProfileGrowthList(profileGrowthTasks(profilePanelReply(state, "user_growth_task_catalog"))) { row ->
                    ProfileGrowthTaskRow(row)
                }
                else -> ProfileGrowthList(profileGrowthHistory(profilePanelReply(state, "user_growth_tasks"))) { row ->
                    ProfileGrowthLedgerRow(row.text("taskName"), row.text("createDate"), profileSignedGrowth(row.text("singleGrowthValue")))
                }
            }
        }
    }
}

@Composable
private fun ProfileGrowthHero(state: AppState, growth: ProfileGrowthModel) {
    val detail = profilePayload(profilePanelReply(state, "user_growth_detail"))
    val detailGrowth = detail["userGrowth"] as? JsonObject ?: JsonObject(emptyMap())
    val level = profilePayload(profilePanelReply(state, "user_growth_level"))
    val statistic = profilePayload(profilePanelReply(state, "user_growth_statistic"))
    fun pick(key: String): String = listOf(detailGrowth, statistic, level)
        .firstNotNullOfOrNull { obj -> obj.text(key).takeIf(String::isNotBlank) }.orEmpty()
    val value = pick("userGrowthValue").ifBlank { growth.value }
    val currentLevel = pick("userGrowthLevel").ifBlank { growth.level }
    val remaining = pick("nextLevelGrowthValue").ifBlank { growth.nextLevelValue }
    val month = pick("monthGrowthValue").ifBlank { growth.monthValue }
    val day = pick("dayGrowthValue").ifBlank { growth.dayValue }
    val total = statistic.text("totalGrowthValue", fallback = "—")
    val fraction = profileGrowthFraction(value, remaining)
    val primary = COUITheme.colorScheme.primary
    Card(Modifier.padding(horizontal = 16.dp), insideMargin = PaddingValues(0.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(Res.string.profile_shared_growth_value_title),
                        style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                    )
                    RollingMetric(value.ifBlank { "—" }, style = COUITheme.textStyles.displayM,
                        color = LocalContentColor.current, overflow = TextOverflow.Clip)
                    Text(
                        stringResource(Res.string.profile_shared_growth_level, currentLevel.ifBlank { "—" }),
                        style = COUITheme.textStyles.bodyM,
                        color = primary,
                    )
                }
                Box(
                    Modifier.size(76.dp).clip(CircleShape).background(primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(Res.string.profile_shared_badge_level, currentLevel.ifBlank { "—" }),
                        style = COUITheme.textStyles.headlineM,
                        color = primary,
                    )
                }
            }
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = fraction,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                    height = 8.dp,
                    colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = primary),
                )
            }
            Text(
                stringResource(Res.string.profile_shared_growth_next, remaining.ifBlank { "—" }),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ProfileGrowthMetric(
                    stringResource(Res.string.profile_shared_growth_today_title),
                    profileSignedGrowth(day),
                    Modifier.weight(1f),
                )
                ProfileGrowthMetric(
                    stringResource(Res.string.profile_shared_growth_month_title),
                    profileSignedGrowth(month),
                    Modifier.weight(1f),
                )
                ProfileGrowthMetric(
                    stringResource(Res.string.profile_shared_growth_total_title),
                    total.ifBlank { "—" },
                    Modifier.weight(1f),
                )
            }
            val totalEquity = growth.totalEquityNumber
            val unlockedEquity = growth.unlockedEquityNumber
            if (totalEquity != null && totalEquity > 0 && unlockedEquity != null) {
                Text(
                    stringResource(Res.string.profile_shared_growth_equity_count, unlockedEquity, totalEquity),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                )
            }
        }
    }
}

@Composable
private fun ProfileGrowthMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            label,
            style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        RollingMetric(value, style = COUITheme.textStyles.headlineS, color = LocalContentColor.current,
            overflow = TextOverflow.Clip)
    }
}

@Composable
private fun ProfileGrowthList(rows: List<JsonObject>?, itemContent: @Composable (JsonObject) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (rows.isNullOrEmpty()) {
            val message = if (rows == null) Res.string.profile_shared_growth_unavailable else Res.string.profile_shared_growth_no_data
            ProfilePanelNoData(stringResource(message))
            return@Column
        }
        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
            CardListGroup {
                rows.forEach { row -> item { itemContent(row) } }
            }
        }
    }
}

@Composable
private fun ProfileGrowthLedgerRow(name: String, date: String, amount: String) {
    val primary = COUITheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(primary.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(COUIIcons.Tasks, null, Modifier.size(22.dp), tint = primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name.ifBlank { stringResource(Res.string.profile_shared_growth_detail) }, style = COUITheme.textStyles.bodyM,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(date.ifBlank { "—" }, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
        }
        Text(amount.ifBlank { "—" }, style = COUITheme.textStyles.bodyM, color = primary)
    }
}

@Composable
private fun ProfileGrowthTaskRow(row: JsonObject) {
    val name = row.text("taskName").ifBlank { stringResource(Res.string.profile_shared_growth_task_fallback) }
    val desc = row.growthTaskDescription().ifBlank { stringResource(Res.string.profile_shared_growth_task_complete) }
    val reward = row.text("singleGrowthValue")
    val primary = COUITheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(primary.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(COUIIcons.Tasks, null, Modifier.size(22.dp), tint = primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(name, style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(desc, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (reward.isNotBlank()) {
            TagView(
                text = stringResource(Res.string.profile_shared_growth_task_reward, reward),
                shape = CircleShape,
                colors = TagViewDefaults.tagViewColors(containerColor = primary.copy(alpha = 0.12f), contentColor = primary),
                insideMargin = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun ProfileGrowthEquities(state: AppState) {
    val equity = profilePayload(profilePanelReply(state, "user_growth_equity"))
    val detail = profilePayload(profilePanelReply(state, "user_growth_detail"))
    val rows = profileJsonRows(equity["userGrowthEquityConfigList"]).ifEmpty { profileJsonRows(detail["userGrowthEquityConfigList"]) }
    val unlocked = rows.filter { it.text("ifUnlocked") == "1" }
    val locked = rows.filterNot { it.text("ifUnlocked") == "1" }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (rows.isEmpty()) {
            ProfilePanelNoData(stringResource(Res.string.profile_shared_growth_no_data))
        } else {
            if (unlocked.isNotEmpty()) {
                ProfileGrowthEquitySectionTitle(
                    stringResource(Res.string.profile_shared_growth_equity_unlocked_title),
                    unlocked.size,
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    unlocked.chunked(2).forEach { pair ->
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            pair.forEach { row ->
                                Card(
                                    Modifier.weight(1f).fillMaxHeight(),
                                    insideMargin = PaddingValues(0.dp),
                                ) {
                                    ProfileGrowthEquityRow(row)
                                }
                            }
                            repeat(2 - pair.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            if (locked.isNotEmpty()) {
                ProfileGrowthEquitySectionTitle(
                    stringResource(Res.string.profile_shared_growth_equity_locked_title),
                    locked.size,
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    locked.forEach { row ->
                        Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
                            ProfileGrowthEquityRow(row)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileGrowthEquitySectionTitle(title: String, count: Int) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = COUITheme.textStyles.headlineXS, modifier = Modifier.weight(1f))
        RollingMetric(count.toString(), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary, overflow = TextOverflow.Clip)
    }
}

@Composable
private fun ProfileGrowthEquityRow(row: JsonObject) {
    val name = row.text("equityName").ifBlank { "—" }
    val desc = row.text("equityDesc", "equityDetail")
    val unlocked = row.text("ifUnlocked") == "1"
    val remaining = row.text("lessGrowthValue")
    val tint = if (unlocked) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(tint.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (unlocked) COUIIcons.Ok else COUIIcons.Lock,
                if (unlocked) null else stringResource(Res.string.profile_shared_growth_equity_locked),
                Modifier.size(22.dp),
                tint = tint,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                name,
                style = COUITheme.textStyles.bodyM,
                color = if (unlocked) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (desc.isNotBlank()) {
                Text(
                    desc,
                    style = COUITheme.textStyles.bodyS,
                    color = if (unlocked) COUITheme.colorScheme.labelSecondary else COUITheme.colorScheme.labelTertiary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!unlocked && remaining.isNotBlank()) {
                Text(
                    stringResource(Res.string.profile_shared_growth_equity_remaining, remaining),
                    style = COUITheme.textStyles.bodyXS,
                    color = COUITheme.colorScheme.labelTertiary,
                )
            }
        }
    }
}

@Composable
private fun ProfilePanelNoData(message: String, modifier: Modifier = Modifier) {
    Card(modifier, insideMargin = PaddingValues(0.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(COUIIcons.Info, null, Modifier.size(28.dp), tint = COUITheme.colorScheme.labelTertiary)
            Text(message, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun ProfileBadgeImage(
    state: AppState,
    url: String,
    active: Boolean,
    modifier: Modifier,
    grayscale: Boolean = false,
) {
    val port = LocalProfileHostPort.current
    val host = port as? ProfileSocialImageHost
    val repository = port.repository
    val identity = state.profileIdentity()
    val focused = LocalWindowInfo.current.isWindowFocused
    var bitmap by remember(identity, url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(identity, url, active, focused, host, repository) {
        if (!active || !focused || host == null || !profileSocialAvatarUrlAllowed(url) || repository?.featureIdentityCurrent(identity) != true) {
            bitmap = null
            return@LaunchedEffect
        }
        try {
            val loaded = host.loadProfileSocialImage(url)
            if (repository.featureIdentityCurrent(identity)) bitmap = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            bitmap = null
        }
    }
    val filter = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
    Box(
        modifier.alpha(if (grayscale) 0.58f else 1f),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap!!,
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                colorFilter = if (grayscale) filter else null,
            )
        } else {
            Icon(COUIIcons.Contacts, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelTertiary)
        }
    }
}
