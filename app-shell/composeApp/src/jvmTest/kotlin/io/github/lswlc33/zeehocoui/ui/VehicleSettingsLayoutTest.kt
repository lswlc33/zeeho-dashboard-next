package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.vehicle.settings.ResolvedVehicleEntry
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleEntryDefinition
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleEntryKind
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleEntrySlot
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleGroup
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPage
import io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPageModel
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
class VehicleSettingsLayoutTest {
    @Test
    fun expandedSettingsRowsArePlacedOneBelowAnother() {
        val group = VehicleGroup.Key
        val rows = (1..3).map { index ->
            ResolvedVehicleEntry(
                VehicleEntryDefinition("test-$index", group, index, kind = VehicleEntryKind.Navigation,
                    slot = VehicleEntrySlot.Append), enabled = true, canOpen = true, canEdit = false,
            )
        }
        val scene = ImageComposeScene(width = 400, height = 800) {
            COUITheme(controller = ThemeController(ColorSchemeMode.Light)) {
                VehicleSettingsPage(
                    model = VehicleSettingsPageModel(mapOf(group to rows), emptyList()),
                    text = { id, _ -> "Label $id" },
                    onOffer = { _, _ -> }, onEdit = {}, onOpen = {},
                    groupHeader = { _, _, _, _, toggle ->
                        Box(Modifier.fillMaxWidth().height(56.dp).clickable(onClick = toggle))
                    },
                    pageHost = { content, _, state -> LazyColumn(state = state, content = content) },
                )
            }
        }
        try {
            scene.render(nanoTime = 0L).close()
            scene.sendPointerEvent(PointerEventType.Press, Offset(200f, 28f), timeMillis = 1L)
            scene.sendPointerEvent(PointerEventType.Release, Offset(200f, 28f), timeMillis = 2L)
            for (frame in 1..60) scene.render(nanoTime = frame * 16_000_000L).close()

            val nodes = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().toList()
            val bounds = rows.map { row ->
                nodes.single { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Label ${row.definition.title}" } == true
                }.boundsInRoot
            }
            assertTrue(bounds.all { it.height > 0f }, "Every row must be visible: $bounds")
            for ((above, below) in bounds.zipWithNext()) {
                assertTrue(above.bottom <= below.top, "Settings rows overlap: $bounds")
            }
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
