package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.utils.CouiHapticEffect
import io.github.suqi8.coui.kmp.utils.rememberCouiHaptic
import org.jetbrains.compose.resources.stringResource

private val homeTiles = linkedMapOf(
    "vehicle_hero" to (Res.string.ios_vehicle_status to CouiMaterialSymbols.VehicleScooter),
    "vehicle_controls" to (Res.string.home_control_group to CouiMaterialSymbols.Key),
    "external_device" to (Res.string.device_parity_cgs_external_devices to COUIIcons.SearchDevice),
    "charging" to (Res.string.battery_recent_title to CouiMaterialSymbols.EvStation),
    "duo" to (Res.string.home_duo_group to COUIIcons.Location),
)

internal fun homeOrder(saved: String): List<String> =
    if (saved == "default") homeTiles.keys.toList() else saved.split(',').filter { it in homeTiles }.distinct()

internal fun List<String>.moveHomeTile(id: String, steps: Int): List<String> {
    val from = indexOf(id)
    if (from < 0) return this
    val to = (from + steps).coerceIn(indices)
    return toMutableList().apply { removeAt(from); add(to, id) }
}

@Composable
internal fun HomeEditor(show: Boolean, order: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var draft by remember(show, order) { mutableStateOf(order) }
    val heights = remember { mutableMapOf<String, Int>() }
    val colors = COUITheme.colorScheme
    val up = stringResource(Res.string.home_up)
    val down = stringResource(Res.string.home_down)
    val haptic = rememberCouiHaptic()
    CouiBottomSheet(show = show, onDismiss = close, title = stringResource(Res.string.home_edit_cards),
        subtitle = stringResource(Res.string.home_edit_hint),
        endAction = { TextButton(text = stringResource(Res.string.home_done_edit), onClick = close,
            colors = ButtonDefaults.textButtonColorsBorderless(), materialBackdrop = false,
            minWidth = ButtonDefaults.MinWidthSmall, minHeight = ButtonDefaults.MinHeightSmall,
            insideMargin = ButtonDefaults.InsideMarginSmall, textStyle = ButtonDefaults.textStyleSmall()) }) {
        @Composable
        fun CardGroup(cards: Collection<String>, visible: Boolean) {
            if (cards.isEmpty()) return
            val title = if (visible) Res.string.home_visible_cards else Res.string.home_add_cards
            val action = if (visible) Res.string.home_remove_card else Res.string.home_add_card
            PreferenceCategory(title = stringResource(title, cards.size))
            RowsCard {
                cards.forEach { id -> item(key = id) {
                    val (label, icon) = homeTiles.getValue(id)
                    val name = stringResource(label)
                    var dragging by remember { mutableStateOf(false) }
                    BasicComponent(title = name, modifier = Modifier.onSizeChanged { heights[id] = it.height }
                        .then(if (dragging) Modifier.background(colors.primary.copy(alpha = 0.08f)) else Modifier),
                        insideMargin = PaddingValues(horizontal = 16.dp),
                        startAction = {
                            Icon(icon, null, Modifier.size(20.dp), tint = colors.primary)
                        }, endActions = actions@{
                            IconButton(onClick = { save(if (visible) order - id else order + id) },
                                modifier = Modifier.size(48.dp), material = false, backgroundColor = Color.Transparent) {
                                Icon(if (visible) COUIIcons.Remove else COUIIcons.Add, stringResource(action, name),
                                    Modifier.size(18.dp), tint = colors.labelSecondary)
                            }
                            if (!visible) {
                                Spacer(Modifier.size(48.dp))
                                return@actions
                            }
                            val drag = stringResource(Res.string.home_move, name)
                            val grip = if (dragging) colors.primary else colors.labelTertiary
                            Canvas(Modifier.size(48.dp).semantics {
                                contentDescription = drag
                                customActions = buildList {
                                    if (id != order.first()) add(CustomAccessibilityAction(up) { save(order.moveHomeTile(id, -1)); true })
                                    if (id != order.last()) add(CustomAccessibilityAction(down) { save(order.moveHomeTile(id, 1)); true })
                                }
                            }.pointerInput(order) {
                                var offset = 0f
                                detectDragGestures(
                                    onDragStart = { dragging = true; offset = 0f },
                                    onDragCancel = { dragging = false; draft = order },
                                    onDragEnd = { dragging = false; if (draft != order) save(draft) },
                                ) { change, amount ->
                                    change.consume()
                                    val before = draft
                                    offset += amount.y
                                    val step = if (offset > 0f) 1 else -1
                                    while (offset * step > 0f) {
                                        val next = draft.getOrNull(draft.indexOf(id) + step)
                                        if (next == null) { offset = 0f; break }
                                        val height = heights.getValue(next)
                                        if (offset * step <= height / 2f) break
                                        draft = draft.moveHomeTile(id, step)
                                        offset -= step * height
                                    }
                                    if (draft != before) haptic(CouiHapticEffect.SteppingShort)
                                }
                            }) {
                                for (row in -1..1) for (column in 0..1) {
                                    drawCircle(grip, 1.5.dp.toPx(), center.copy(
                                        x = center.x + (column - 0.5f) * 6.dp.toPx(),
                                        y = center.y + row * 6.dp.toPx()))
                                }
                            }
                        })
                } }
            }
        }

        CardGroup(draft, visible = true)
        CardGroup(homeTiles.keys - order.toSet(), visible = false)
    }
}
