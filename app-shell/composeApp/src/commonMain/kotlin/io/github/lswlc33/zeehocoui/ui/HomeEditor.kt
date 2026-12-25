package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.lswlc33.zeehocoui.navigation.CouiRoute
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

internal val homeTiles = linkedMapOf(
    "vehicle_hero" to Res.string.ios_vehicle_status,
    "vehicle_controls" to Res.string.home_control_group,
    "external_device" to Res.string.device_parity_cgs_external_devices,
    "charging" to Res.string.home_charge_group,
    "duo" to Res.string.home_duo_group,
    "links" to Res.string.home_links,
    "battery" to Res.string.home_batt_button,
    "ride" to Res.string.home_ride_button,
    "tire" to Res.string.home_tire_button,
)

internal fun homeOrder(saved: String): List<String> =
    if (saved == "default") homeTiles.keys.take(6) else saved.split(',').filter { it in homeTiles }.distinct()

internal fun List<String>.moveHomeTile(id: String, steps: Int): List<String> {
    val from = indexOf(id)
    if (from < 0) return this
    val to = (from + steps).coerceIn(indices)
    return toMutableList().apply { removeAt(from); add(to, id) }
}

internal fun Modifier.homeLongPress(open: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
        press.consume()
        open()
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
internal fun HomeEditor(show: Boolean, order: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var draft by remember(order) { mutableStateOf(order) }
    val colors = COUITheme.colorScheme
    val up = stringResource(Res.string.home_up)
    val down = stringResource(Res.string.home_down)
    val drag = stringResource(Res.string.home_move)
    CouiBottomSheet(show = show, onDismiss = close, title = stringResource(Res.string.home_edit_cards),
        subtitle = stringResource(Res.string.home_edit_hint), scrollContent = false,
        endAction = { Button(onClick = close) { Text(stringResource(Res.string.home_done_edit)) } }) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 550.dp).padding(horizontal = 16.dp)) {
            items(draft, key = { it }) { id ->
                val name = stringResource(homeTiles.getValue(id))
                var delta by remember { mutableFloatStateOf(0f) }
                val scale by animateFloatAsState(if (delta == 0f) 1f else 1.04f)
                Box(Modifier.animateItem(placementSpec = if (delta == 0f) spring() else null).zIndex(if (delta == 0f) 0f else 1f)
                    .graphicsLayer { translationY = delta; scaleX = scale; scaleY = scale }
                    .height(56.dp).padding(vertical = 3.dp)) {
                    MediaHomeSurfaceCard(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                            val label = stringResource(Res.string.home_remove_card, name)
                            IconButton(onClick = { save(order - id) }, modifier = Modifier.clearAndSetSemantics {
                                contentDescription = label
                                onClick { save(order - id); true }
                            }) {
                                Text("−", color = colors.error, style = COUITheme.textStyles.headlineM)
                            }
                            Text(name, Modifier.weight(1f), maxLines = 1)
                            Text("☰", Modifier.semantics {
                                contentDescription = drag
                                customActions = listOf(CustomAccessibilityAction(up) { save(order.moveHomeTile(id, -1)); true },
                                    CustomAccessibilityAction(down) { save(order.moveHomeTile(id, 1)); true })
                            }.pointerInput(order) {
                                detectDragGestures(onDragEnd = {
                                    delta = 0f
                                    if (draft != order) save(draft)
                                }, onDragCancel = { delta = 0f; draft = order }) { change, amount ->
                                    change.consume()
                                    val height = 56.dp.toPx()
                                    val index = draft.indexOf(id)
                                    val offset = (delta + amount.y).coerceIn(-index * height, (draft.lastIndex - index) * height)
                                    val steps = (offset / height).roundToInt()
                                    if (steps != 0) draft = draft.moveHomeTile(id, steps)
                                    delta = offset - steps * height
                                }
                            }.padding(14.dp), color = colors.primary)
                        }
                    }
                }
            }
            val hidden = homeTiles.keys - order.toSet()
            if (hidden.isNotEmpty()) item { Text(stringResource(Res.string.home_add_cards), Modifier.padding(12.dp), color = colors.primary) }
            items(hidden.toList(), key = { "add_$it" }) { id ->
                val name = stringResource(homeTiles.getValue(id))
                BasicComponent(title = stringResource(Res.string.home_add_card, name), modifier = Modifier.animateItem(),
                    onClick = { save(order + id) })
            }
        }
    }
}

@Composable
internal fun HomeShortcut(id: String, open: (CouiRoute) -> Unit) {
    MediaHomeSurfaceCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        if (id == "links") {
            val host = LocalAppHostCapabilities.current
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = host.allowsRoute("projection_car_link"), onClick = { open(CouiRoute.ProjectionCarLink) }, modifier = Modifier.weight(1f)) {
                        Icon(CouiMaterialSymbols.VehicleScooter, null, Modifier.size(18.dp))
                        Text(stringResource(Res.string.media_cl_title))
                    }
                    Button(enabled = host.allowsRoute("projection_mirror"), onClick = { open(CouiRoute.ProjectionMirror) }, modifier = Modifier.weight(1f)) {
                        Icon(COUIIcons.ScreenMirroring, null, Modifier.size(18.dp))
                        Text(stringResource(Res.string.media_cm_cast_title))
                    }
                }
                Button(enabled = host.allowsRoute("projection_navigation"), onClick = { open(CouiRoute.ProjectionNavigation) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.projection_navigation_title))
                }
            }
        } else BasicComponent(title = stringResource(homeTiles.getValue(id)), onClick = {
            open(when (id) { "battery" -> CouiRoute.Battery; "ride" -> CouiRoute.Ride; else -> CouiRoute.Tire })
        })
    }
}
