package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.ui.home.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import org.jetbrains.compose.resources.stringResource

/** Same card rhythm and readout hierarchy as Android Home; input may be real or UI-only preview data. */
@Composable
internal fun HomeVehicleHero(display: HomeVehicleDisplay, modifier: Modifier = Modifier) {
    val model = HomePageModel(
        onlineStatus = display.onlineStatus, chargeState = display.chargeState,
        headLock = display.headLock, seatLock = display.seatLock, soc = display.soc,
        primaryMetricTitle = stringResource(Res.string.ios_voltage),
        primaryMetricValue = reading(display.voltage), primaryMetricUnit = "V",
        primaryMetricKnown = display.voltage != null, totalMileage = reading(display.mileageKm, " km"),
    )
    HomeVehicleHeroCard(model, modifier = modifier, platformMedia = {
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(Res.string.parity_image_unavailable), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelTertiary)
            HomeReading(stringResource(Res.string.ios_temperature), reading(display.temperatureC, " °C"))
        }
    })
}

@Composable
internal fun HomeReading(label: String, value: String, modifier: Modifier = Modifier, prominent: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
        RollingMetric(value, style = if (prominent) COUITheme.textStyles.displayS else COUITheme.textStyles.headlineXS,
            color = if (prominent) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelPrimary)
    }
}

/** Android's horn short/long gesture, backed by the existing review-ticket flow. */
@Composable
internal fun HomeVehicleControls(enabled: Boolean, onRequest: (String) -> Unit, modifier: Modifier = Modifier) {
    HomeControlEntryRow(listOf(
        HomeControlAction(stringResource(Res.string.ios_horn), COUIIcons.VolumeUp, enabled,
            onClick = { onRequest("horn") }, onLongClick = { onRequest("loud") }),
        HomeControlAction(stringResource(Res.string.ios_seat), COUIIcons.Layers, enabled,
            onClick = { onRequest("seat") }),
    ), modifier = modifier)
}

/** Reusable Android-style compact card container, also used for battery observation details. */
@Composable
private fun HomeCardBox(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = modifier, cornerRadius = CardDefaults.CornerRadius, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 11.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun HomeCardHead(icon: ImageVector, title: String, modifier: Modifier = Modifier, endAction: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().defaultMinSize(minHeight = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.labelSecondary)
        Text(title, Modifier.weight(1f), style = COUITheme.textStyles.bodyM, maxLines = 2, overflow = TextOverflow.Ellipsis)
        endAction?.invoke()
    }
}

@Composable
internal fun HomeObservationCards(state: AppState, onHistory: () -> Unit, modifier: Modifier = Modifier) {
    val colors = COUITheme.colorScheme
    val samples = state.history.count { it.accountId == state.currentAccountId && it.ownerAccountId == state.selectedVehicleAccountId && it.vin == state.selectedVin }
    HomeCardBox(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        HomeCardHead(COUIIcons.Timer, stringResource(Res.string.parity_discrete_history))
        Text(stringResource(Res.string.parity_samples_count, samples), style = COUITheme.textStyles.headlineXS)
        Text(stringResource(Res.string.parity_discrete_hint), style = COUITheme.textStyles.bodyXS, color = colors.labelSecondary)
        Button(onClick = onHistory) { Text(stringResource(Res.string.parity_battery_detail)) }
    }
}

@Composable
internal fun HomeVehicleSelector(name: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptic = rememberCouiHaptic()
    Row(modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button) { haptic(CouiHapticEffect.Switch); onClick() }
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f, fill = false), style = COUITheme.textStyles.headlineXS, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(COUIIcons.ExpandMore, stringResource(Res.string.ios_vehicles), Modifier.padding(start = 4.dp).size(20.dp))
    }
}
