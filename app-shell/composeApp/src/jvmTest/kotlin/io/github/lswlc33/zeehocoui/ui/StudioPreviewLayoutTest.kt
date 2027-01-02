package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfaceDesign
import io.github.lswlc33.zeehocoui.surfaces.SystemSurfacesState
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** V01–V48: render the production preview. PNGs are review inputs, not approved visual baselines. */
@OptIn(ExperimentalComposeUiApi::class)
class StudioPreviewLayoutTest {
    @Test fun renderWidgetMatrix() {
        val output = File("build/reports/widget-switch-previews").apply { mkdirs() }
        var case = 0
        val flags = listOf(false, true)
        for (size in WidgetStatSize.entries) for (art in flags) for (controls in flags) {
            if (size == WidgetStatSize.Small && art) continue
            for (theme in 0..1) for (charging in listOf(false, true)) {
                val id = "V" + (++case).toString().padStart(2, '0')
                val state = SystemSurfacesState(
                    iosMajor = 17, darkMode = theme,
                    design = SystemSurfaceDesign(mediumArt = art, largeArt = art, smallControls = controls,
                        mediumControls = controls, largeControls = controls,
                        smallAction = "horn", smallChargingStat = "voltage", tripKm = 35, reserveKm = 5),
                    stats = listOf("total", "tireFront", "tireRear", "voltage", "today", "last"),
                    mediumStats = listOf("total", "tireFront"),
                    chargingStats = listOf("voltage", "current", "power", "total", "tireFront", "tireRear"),
                    mediumChargingStats = listOf("voltage", "current"),
                )
                val preview = StudioPreviewData(buildJsonObject {
                    put("name", "示例车辆"); put("charging", charging)
                    put("socPercent", if (charging) 63 else 72); put("rangeKm", if (charging) 39 else 48)
                    put("lockState", 1); put("seatState", 1); put("online", 1)
                    put("totalMileKm", 1234); put("todayMileKm", 8); put("lastMileKm", 3)
                    put("tireFrontBar", 2.1); put("tireRearBar", 2.3); put("voltage", 72)
                    if (charging) { put("current", 2); put("power", 144) }
                }, "09:12", listOf("horn", "seat", "loud"), sampleArt = true)
                val scene = ImageComposeScene(width = if (size == WidgetStatSize.Small) 214 else 390, height = 440) {
                    StudioPreviewCard(state, size, charging, preview)
                }
                try {
                    scene.render(nanoTime = 0L).close()
                    val frame = scene.render(nanoTime = 32_000_000L)
                    try {
                        val encoded = checkNotNull(frame.encodeToData())
                        val image = try { ImageIO.read(encoded.bytes.inputStream()) } finally { encoded.close() }
                        val height = (image.height - 1 downTo 0).first { image.getRGB(image.width / 2, it) ushr 24 != 0 } + 1
                        assertTrue(height < image.height, "$id: preview exceeds the capture canvas")
                        ImageIO.write(image.getSubimage(0, 0, image.width, height), "png", File(output, "$id.png"))
                    } finally { frame.close() }
                    val nodes = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().toList()
                    assertFalse(nodes.any { it.config.getOrNull(SemanticsActions.OnClick) != null }, "$id: read-only preview")
                    val text = nodes.flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                        .map { it.text to node.boundsInRoot } }.toMap()
                    for (key in listOf("示例车辆", "09:12", if (charging) "63%" else "72%", if (charging) "39 km" else "48 km")) {
                        assertTrue(key in text, "$id: missing $key")
                    }
                    assertTrue((if (charging) "−1 km" else "+8 km") in text, "$id: goal visibility")
                    assertEquals(controls, "鸣笛" in text || "Horn" in text, "$id: controls visibility")
                    val expected = if (charging) listOf("72.0 V", "2.0 A", "144 W", "1234.0 km", "2.1 bar", "2.3 bar")
                        else listOf("1234.0 km", "2.1 bar", "2.3 bar", "72.0 V", "8.0 km", "3.0 km")
                    val count = when (size) {
                        WidgetStatSize.Small -> 1
                        WidgetStatSize.Medium -> 2
                        WidgetStatSize.Large -> 6
                    }
                    assertEquals(expected.take(count).toSet(), expected.filter { it in text }.toSet(), id)
                    val bounds = expected.take(count).map { text.getValue(it) }
                    assertTrue(bounds.all { it.width > 0f && it.height > 0f }, "$id: clipped slot")
                    for ((index, pair) in bounds.zipWithNext().withIndex()) {
                        val (a, b) = pair
                        assertTrue(if (index == 2) a.bottom <= b.top else a.right <= b.left, "$id: slot order/overlap")
                    }
                    if (size == WidgetStatSize.Small) {
                        assertTrue(text.getValue("09:12").top >= text.getValue("示例车辆").bottom, "$id: header time")
                    }
                } finally { scene.close() }
            }
        }
        assertEquals(40, case)
    }

    @Test fun editableSlotsFollowPreviewOrderAndDispatchTheSelectedGroup() {
        val preview = StudioPreviewData(buildJsonObject { put("socPercent", 73); put("rangeKm", 50) }, "10:20", emptyList())
        for (android in listOf(false, true)) for (size in WidgetStatSize.entries) for (charging in listOf(false, true)) {
            val state = SystemSurfacesState(iosMajor = 17, androidWidget = android)
            val id = "android=$android $size charging=$charging"
            val clicks = mutableListOf<WidgetStatSlot>()
            val scene = ImageComposeScene(width = 320, height = 480) {
                if (android) {
                    COUITheme(controller = ThemeController(ColorSchemeMode.Light)) {
                        val layout = size.layout(state.design, false)
                        StudioStatGrid(size, charging, layout, state.widgetStats(size, charging),
                            COUITheme.colorScheme.primary, onSlotClick = { clicks += it }, metricLabel = { it })
                    }
                } else {
                    StudioPreviewCard(state, size, charging, preview, onSlotClick = { clicks += it })
                }
            }
            try {
                scene.render(nanoTime = 0L).close()
                scene.render(nanoTime = 32_000_000L).close()
                val nodes = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().filter {
                    it.config.getOrNull(SemanticsActions.OnClick) != null
                }.toList()
                val count = when (size) {
                    WidgetStatSize.Small -> 1
                    WidgetStatSize.Medium -> 2
                    WidgetStatSize.Large -> 6
                }
                assertEquals(count, nodes.size, id)
                for ((index, node) in nodes.withIndex()) {
                    val bounds = node.boundsInRoot
                    assertTrue(bounds.width > 0f && bounds.height >= 44f, "$id: clipped field $index")
                    if (index > 0) {
                        val previous = nodes[index - 1].boundsInRoot
                        assertTrue(if (index == 3) previous.bottom <= bounds.top else previous.right <= bounds.left, id)
                    }
                    val action = node.config.getOrNull(SemanticsActions.OnClick)
                    assertTrue(action?.action?.invoke() == true, "$id: inactive field $index")
                }
                assertEquals(List(count) { WidgetStatSlot(size, charging, it) }, clicks, id)
            } finally { scene.close() }
        }
    }

    @Test fun smallSeparatesLongNameTimeAndTarget() {
        val name = "Long vehicle name · 换电通勤车辆 / daily ride"
        val preview = StudioPreviewData(buildJsonObject {
            put("name", name); put("charging", false); put("socPercent", 100)
            put("rangeKm", 39.9); put("totalMileKm", 1234)
        }, "11:59 PM", emptyList())
        val design = SystemSurfaceDesign(tripKm = 35, reserveKm = 5)
        for (visible in listOf(true, false)) {
            val state = SystemSurfacesState(iosMajor = 17, showTime = visible, showName = visible, statsHidden = !visible,
                design = if (visible) design else design.copy(tripKm = 0))
            val scene = ImageComposeScene(width = 184, height = 330) {
                StudioPreviewCard(state, WidgetStatSize.Small, false, preview)
            }
            try {
                scene.render(nanoTime = 0L).close()
                scene.render(nanoTime = 32_000_000L).close()
                val text = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().flatMap { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text to node.boundsInRoot }
                }.toMap()
                assertTrue("100%" in text && "40 km" in text)
                for (key in listOf(name, "11:59 PM", "1234.0 km", "−1 km")) assertEquals(visible, key in text, key)
                if (visible) {
                    assertTrue(text.getValue(name).bottom <= text.getValue("100%").top)
                    assertTrue(text.getValue("100%").right <= text.getValue("40 km").left)
                    assertTrue(text.getValue("−1 km").bottom <= text.getValue("1234.0 km").top)
                    assertTrue(text.getValue("1234.0 km").bottom <= text.getValue("11:59 PM").top)
                }
            } finally { scene.close() }
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
