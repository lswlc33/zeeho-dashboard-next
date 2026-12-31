package io.github.lswlc33.zeehocoui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.CouiPage
import io.github.lswlc33.zeehocoui.ui.MediaHomeSurfaceCard
import io.github.lswlc33.zeehocoui.ui.RollingMetric
import io.github.lswlc33.zeehocoui.ui.rememberCouiPullRefresh
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.All
import io.github.suqi8.coui.kmp.icon.extended.ChevronForward
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.icon.extended.Lock
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import org.jetbrains.compose.resources.stringResource

/**
 * The complete Android profile card hierarchy shared by both hosts. Platform slots inject only
 * native readings and actions; absent platform data never removes the original entries.
 * pageHost lets Android keep its wallpaper/blur scaffold and overlay lifetime unchanged.
 */
@Composable
public fun SharedProfilePage(
    model: ProfileModel,
    onOpen: (String) -> Unit,
    onStatClick: (String) -> Unit,
    onGrowthClick: () -> Unit = {},
    onBadgeClick: () -> Unit = {},
    onAppSettings: () -> Unit,
    androidFeaturesAvailable: Boolean = true,
    tasksAvailable: Boolean = androidFeaturesAvailable,
    iosDiagnosticsEnabled: Boolean = false,
    onOpenDiagnostics: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    bottomBar: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    overlays: @Composable () -> Unit = {},
    avatar: @Composable (Modifier) -> Unit = { ProfileAvatarPlaceholder(it) },
    onAvatarClick: () -> Unit = {},
    notices: @Composable () -> Unit = {},
    batteryContent: (@Composable () -> Unit)? = null,
    vehicleContent: (@Composable () -> Unit)? = null,
    backgroundContent: (@Composable () -> Unit)? = null,
    updateContent: (@Composable () -> Unit)? = null,
    batteryValues: @Composable () -> Unit = { ProfileUnknownBatteryPair() },
    updateModel: ProfileUpdateModel = ProfileUpdateModel(),
    updateActions: ProfileUpdateActions = ProfileUpdateActions(),
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit = { cardModifier, cardContent ->
        MediaHomeSurfaceCard(modifier = cardModifier) { cardContent() }
    },
    pageHost: (@Composable (content: LazyListScope.() -> Unit) -> Unit)? = null,
) {
    val updateOverlays = remember(model.readOnly, updateContent != null) { ProfileUpdateOverlayState() }
    val refreshAction = onRefresh.takeUnless { model.readOnly }
    val (pulling, pullRefresh) = rememberCouiPullRefresh(refreshing) {
        refreshAction?.invoke()
    }
    val content: LazyListScope.() -> Unit = {
        item("profile_notices") { notices() }
        item("user_card") {
            ProfileUserCard(model.user ?: ProfileUserModel(nickname = stringResource(Res.string.profile_shared_signed_out)),
                onOpen, onStatClick, model.growth, model.badges, onGrowthClick, onBadgeClick, model.readOnly, androidFeaturesAvailable = tasksAvailable, avatar = avatar, onAvatarClick = onAvatarClick, cardSurface = cardSurface)
        }
        item("ride_analyse") { ProfileRideCard(model.ride, onOpen, model.readOnly, cardSurface = cardSurface) }
        item("battery_card") {
            batteryContent?.invoke() ?: ProfileBatteryCard(onOpen, model.readOnly, batteryValues, cardSurface)
        }
        item("vehicle_props") { vehicleContent?.invoke() ?: ProfileVehicleCard(model.vehicle, cardSurface) }
        if (androidFeaturesAvailable) item("background_card") {
            backgroundContent?.invoke() ?: ProfileBackgroundCard(model.background, onOpen, model.readOnly, cardSurface)
        }
        item("login_card") {
            ProfileAccountsCard(model.accounts, onOpen, onAppSettings, model.readOnly, androidFeaturesAvailable,
                iosDiagnosticsEnabled, onOpenDiagnostics, cardSurface = cardSurface)
        }
        item("app_update") {
            updateContent?.invoke() ?: ProfileUpdateCard(updateModel, updateActions, model.readOnly, updateOverlays, cardSurface)
        }
    }
    // Resolve the host first and invoke the content slot once.
    val host: @Composable (LazyListScope.() -> Unit) -> Unit = pageHost ?: { list ->
        CouiPage(
            title = stringResource(Res.string.profile_shared_title),
            modifier = modifier,
            refreshing = pulling,
            onRefresh = if (refreshAction == null) null else pullRefresh,
            bottomBar = bottomBar,
            actions = actions,
            overlays = {
                overlays()
                if (updateContent == null) ProfileUpdateOverlays(updateModel, updateActions, model.readOnly, updateOverlays)
            },
            content = list,
        )
    }
    host(content)
}

public object ProfileDefaults {
    public val CardMargin = 16.dp
    public val CardGap = 12.dp
}

@Composable
private fun ProfileUserCard(
    user: ProfileUserModel,
    onOpen: (String) -> Unit,
    onStatClick: (String) -> Unit,
    growth: ProfileGrowthModel,
    badges: List<ProfileBadgeModel>,
    onGrowthClick: () -> Unit,
    onBadgeClick: () -> Unit,
    readOnly: Boolean,
    androidFeaturesAvailable: Boolean = true,
    modifier: Modifier = Modifier,
    avatar: @Composable (Modifier) -> Unit,
    onAvatarClick: () -> Unit,
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit,
) {
    cardSurface(modifier.fillMaxWidth().padding(horizontal = ProfileDefaults.CardMargin).padding(bottom = ProfileDefaults.CardGap)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(50)).background(COUITheme.colorScheme.containerThemeHalftone)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(COUIIcons.All, null, Modifier.size(14.dp), tint = COUITheme.colorScheme.labelPrimary)
                    Text(stringResource(Res.string.profile_shared_service), style = COUITheme.textStyles.bodyS)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    if (user.serviceEndDate.isBlank() || user.serviceDaysLeft == null)
                        stringResource(Res.string.profile_shared_service_unknown)
                    else stringResource(Res.string.profile_shared_service_expiry, user.serviceDaysLeft, user.serviceEndDate),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                avatar(Modifier.size(64.dp).clickable(enabled = !readOnly, onClick = onAvatarClick))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val nickname = user.nickname.ifBlank { stringResource(Res.string.profile_shared_current_account) }
                    Text(stringResource(Res.string.profile_shared_svip_name, nickname), style = COUITheme.textStyles.headlineS,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Level, growth value and signature all open the growth centre, so the target is the whole block.
                    Column(Modifier.fillMaxWidth().clickable(enabled = !readOnly, onClick = onGrowthClick),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TagView(stringResource(Res.string.profile_shared_level_tag, growth.level), shape = CircleShape,
                            colors = TagViewDefaults.tagViewColors(containerColor = COUITheme.colorScheme.secondaryContainer,
                                contentColor = COUITheme.colorScheme.labelPrimary),
                            textSize = 11.dp, insideMargin = PaddingValues(horizontal = 7.dp, vertical = 2.dp))
                        Text(
                            stringResource(Res.string.profile_shared_growth_points, growth.value),
                            style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (user.signature.isNotBlank()) Text(user.signature, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (androidFeaturesAvailable) Button(onClick = { onOpen("tasks") }, enabled = !readOnly, minWidth = 0.dp,
                    minHeight = 32.dp, cornerRadius = 16.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton,
                        contentColor = COUITheme.colorScheme.labelPrimary)) {
                    Text(stringResource(Res.string.profile_shared_tasks), style = COUITheme.textStyles.bodyS)
                }
            }
            val cells = listOf(
                ProfileCell(stringResource(Res.string.profile_shared_points), user.points, "", "integral"),
                ProfileCell(stringResource(Res.string.profile_shared_sign_days), user.signDays, stringResource(Res.string.profile_shared_day), "signin"),
                ProfileCell(stringResource(Res.string.profile_shared_badges), user.badges, "", "badges"),
                ProfileCell(stringResource(Res.string.profile_shared_posts), user.posts, "", "posts"),
                ProfileCell(stringResource(Res.string.profile_shared_follows), user.follows, "", "follows"),
                ProfileCell(stringResource(Res.string.profile_shared_fans), user.fans, "", "fans"),
            )
            cells.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { cell ->
                        ProfileReading(cell, Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !readOnly) {
                                when (cell.kind) {
                                    "integral" -> onOpen("mall")
                                    "badges" -> onBadgeClick()
                                    else -> onStatClick(cell.kind)
                                }
                            }.padding(vertical = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileRideCard(
    ride: ProfileRideModel,
    onOpen: (String) -> Unit,
    readOnly: Boolean,
    modifier: Modifier = Modifier,
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit,
) {
    cardSurface(modifier.fillMaxWidth().padding(horizontal = ProfileDefaults.CardMargin).padding(bottom = ProfileDefaults.CardGap)) {
        Column(Modifier.fillMaxWidth().clickable(enabled = !readOnly) { onOpen("ride") }.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(Res.string.profile_shared_ride), style = COUITheme.textStyles.headlineS)
                    if (ride.month.isNotBlank()) Text(ride.month, style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary)
                }
                Icon(COUIIcons.ChevronForward, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelTertiary)
            }
            val base = listOf(
                ProfileCell(stringResource(Res.string.profile_shared_month_mileage), ride.mileage, "km"),
                ProfileCell(stringResource(Res.string.profile_shared_duration), ride.duration),
                ProfileCell(stringResource(Res.string.profile_shared_max_speed), ride.maxSpeed, "km/h"),
                ProfileCell(stringResource(Res.string.profile_shared_acceleration), ride.acceleration, stringResource(Res.string.profile_shared_times)),
            )
            val extra = listOfNotNull(
                ride.brakes?.let { ProfileCell(stringResource(Res.string.profile_shared_brakes), it, stringResource(Res.string.profile_shared_times)) },
                ride.overspeed?.let { ProfileCell(stringResource(Res.string.profile_shared_overspeed), it, stringResource(Res.string.profile_shared_times)) },
            )
            val cells = base + extra
            val rows = when (cells.size) {
                5 -> listOf(cells.take(2), cells.drop(2))
                6 -> cells.chunked(3)
                else -> cells.chunked(2)
            }
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { ProfileReading(it, Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ProfileAccountsCard(
    accounts: ProfileAccountsModel,
    onOpen: (String) -> Unit,
    onAppSettings: () -> Unit,
    readOnly: Boolean,
    androidFeaturesAvailable: Boolean,
    iosDiagnosticsEnabled: Boolean,
    onOpenDiagnostics: (() -> Unit)?,
    modifier: Modifier = Modifier,
    cardSurface: @Composable (Modifier, @Composable () -> Unit) -> Unit,
) {
    cardSurface(modifier.fillMaxWidth().padding(horizontal = ProfileDefaults.CardMargin).padding(bottom = ProfileDefaults.CardGap)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.profile_shared_accounts), style = COUITheme.textStyles.headlineS)
                Text(stringResource(Res.string.profile_shared_accounts_summary, accounts.count,
                    accounts.currentLabel.ifBlank { stringResource(Res.string.profile_shared_no_account) }),
                    style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
            ProfileAccountEntry(COUIIcons.Lock, stringResource(Res.string.profile_shared_credential),
                accounts.credentialSummary.ifBlank { stringResource(Res.string.profile_shared_credential_missing) }, onAppSettings)
            ProfileAccountEntry(COUIIcons.Contacts, stringResource(Res.string.profile_shared_account_name),
                accounts.currentLabel.ifBlank { stringResource(Res.string.profile_shared_pending) }, onAppSettings)
            ProfileActionButton(stringResource(Res.string.profile_shared_settings), true, onAppSettings)
            if (androidFeaturesAvailable) {
                ProfileActionButton(stringResource(Res.string.profile_shared_cache), !readOnly, { onOpen("cache") })
            }
            if (LocalAppHostCapabilities.current.allowsRoute("logs")) {
                ProfileActionButton(stringResource(Res.string.profile_shared_logs), !readOnly, { onOpen("logs") })
            }
            if (iosDiagnosticsEnabled && onOpenDiagnostics != null) {
                ProfileActionButton(stringResource(Res.string.ios_diagnostics), true, { onOpenDiagnostics.invoke() })
            }
        }
    }
}

@Composable
private fun ProfileAccountEntry(icon: ImageVector, title: String, summary: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
        Column(Modifier.weight(1f)) {
            Text(title, style = COUITheme.textStyles.bodyM, maxLines = 1)
            if (summary.isNotBlank()) Text(summary, style = COUITheme.textStyles.bodyXS,
                color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
        }
    }
}

@Composable
private fun ProfileActionButton(label: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.fillMaxWidth(), minHeight = 44.dp,
        colors = ButtonDefaults.buttonColors(color = COUITheme.colorScheme.secondaryButton,
            contentColor = COUITheme.colorScheme.labelPrimary)) {
        Text(label, style = COUITheme.textStyles.bodyM)
    }
}

private data class ProfileCell(val label: String, val value: String, val unit: String = "", val kind: String = "")

@Composable
private fun ProfileReading(cell: ProfileCell, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(cell.label, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            RollingMetric(cell.value, style = COUITheme.textStyles.headlineM, color = LocalContentColor.current,
                modifier = Modifier.weight(1f, fill = false))
            if (cell.unit.isNotBlank()) Text(cell.unit, style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary, modifier = Modifier.padding(start = 1.dp, bottom = 3.dp))
        }
    }
}

@Composable
internal fun ProfileAvatarPlaceholder(modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape).background(COUITheme.colorScheme.container8), contentAlignment = Alignment.Center) {
        Icon(COUIIcons.Contacts, null, Modifier.size(32.dp), tint = COUITheme.colorScheme.labelSecondary)
    }
}
