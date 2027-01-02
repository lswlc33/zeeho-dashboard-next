package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerEventType
import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.suqi8.coui.kmp.basic.Scaffold
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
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

/** V01–V40: render the production preview. PNGs are review inputs, not approved visual baselines. */
@OptIn(ExperimentalComposeUiApi::class)
class StudioPreviewLayoutTest {
    @Test fun pickerGroupsDefaultsAndInstalledWidgetsAndReturnsTheRealTarget() {
        for (android in listOf(true, false)) {
            val installed = if (android) WidgetEditTarget("4x2", instanceId = 42) else WidgetEditTarget("4x2", added = true)
            val chosen = mutableListOf<WidgetEditTarget>()
            val scene = ImageComposeScene(width = 400, height = 800) {
                CompositionLocalProvider(LocalAppHostCapabilities provides AppHostCapabilities(androidSystem = android, widgets = true)) {
                    COUITheme(controller = ThemeController(ColorSchemeMode.Light)) {
                        Scaffold { WidgetTargetPicker(WidgetEditTarget("4x2"), listOf(installed), true) { chosen += it } }
                    }
                }
            }
            try {
                fun nodes() = scene.semanticsOwners.flatMap { it.unmergedRootSemanticsNode.descendants().toList() }
                fun tap(point: androidx.compose.ui.geometry.Offset, time: Long) {
                    scene.sendPointerEvent(PointerEventType.Press, point, timeMillis = time)
                    scene.sendPointerEvent(PointerEventType.Release, point, timeMillis = time + 1)
                }
                for (frame in 0..3) scene.render(nanoTime = frame * 16_000_000L).close()
                val row = nodes().first { it.config.getOrNull(SemanticsActions.OnClick) != null }
                tap(row.boundsInRoot.center, 60)
                for (frame in 4..35) scene.render(nanoTime = frame * 16_000_000L).close()
                val labels = nodes().flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                    .map { it.text to node.boundsInRoot } }.toMap()
                assertTrue("全局默认" in labels || "Global defaults" in labels, labels.keys.toString())
                assertTrue("已添加" in labels || "Added" in labels, labels.keys.toString())
                assertEquals(android, "1×1" in labels)
                val installedRow = labels.entries.single { (text, _) ->
                    if (android) "#42" in text else "同尺寸共用" in text || "Shared by size" in text
                }
                tap(installedRow.value.center, 600)
                for (frame in 38..58) scene.render(nanoTime = frame * 16_000_000L).close()
                assertEquals(listOf(installed), chosen)
            } finally { scene.close() }
        }
    }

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
                        smallAction = "horn", smallChargingStat = "voltage"),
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
                    for (key in listOf("示例车辆", "09:12", if (charging) "63%" else "72%")) {
                        assertTrue(key in text, "$id: missing $key")
                    }
                    val fixedRange = if (charging) "39 km" else "48 km"
                    assertEquals(size == WidgetStatSize.Small, fixedRange in text, "$id: fixed range")
                    if (size == WidgetStatSize.Medium) {
                        val soc = text.getValue(if (charging) "63%" else "72%")
                        val detail = text.entries.single { it.key.endsWith(" · 72.0 V") }.value
                        assertTrue(soc.bottom <= detail.top && soc.left == detail.left, "$id: grouped battery")
                    }
                    if (!art && size == WidgetStatSize.Large) {
                        val soc = text.getValue(if (charging) "63%" else "72%")
                        val status = text.entries.single { it.key in setOf("充电中", "未充电", "Charging", "Not charging") }.value
                        assertTrue(soc.right < status.left && status.center.y in soc.top..soc.bottom, "$id: horizontal energy")
                    }
                    assertFalse("−1 km" in text || "+8 km" in text, "$id: unexpected trip delta")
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
                        assertTrue(text.getValue("09:12").left >= text.getValue("示例车辆").right, "$id: header time")
                    }
                } finally { scene.close() }
            }
        }
        assertEquals(40, case)
    }

    @Test fun mediumGroupsBatteryAndKeepsTwoStatisticsWithOrWithoutArtworkAndControls() {
        val output = File("build/reports/widget-switch-previews").apply { mkdirs() }
        val preview = StudioPreviewData(buildJsonObject {
            put("name", "示例车辆 · 城市通勤"); put("charging", false); put("socPercent", 58); put("voltage", 73.2)
            put("lockState", 1); put("seatState", 1); put("lastMileKm", 28.6); put("lastRideMinutes", 349)
        }, "09:12", listOf("horn", "seat", "loud"), sampleArt = true)
        for (art in listOf(false, true)) for (controls in listOf(false, true)) {
            val id = "medium-${if (art) "art" else "plain"}-${if (controls) "controls" else "read"}"
            val state = SystemSurfacesState(iosMajor = 17, darkMode = 1, mediumStats = listOf("last", "duration"),
                design = SystemSurfaceDesign(mediumArt = art, mediumControls = controls, accent = "blue"))
            val scene = ImageComposeScene(width = 960, height = 600, density = Density(3f)) {
                StudioPreviewCard(state, WidgetStatSize.Medium, false, preview)
            }
            try {
                scene.render(nanoTime = 0L).close()
                val frame = scene.render(nanoTime = 32_000_000L)
                try {
                    val encoded = checkNotNull(frame.encodeToData())
                    try { File(output, "$id.png").writeBytes(encoded.bytes) } finally { encoded.close() }
                } finally { frame.close() }
                val text = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().flatMap { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text to node.boundsInRoot }
                }.toMap()
                val name = text.getValue("示例车辆 · 城市通勤")
                val locks = text.entries.single { " · " in it.key && "73.2" !in it.key && it.value != name }.value
                val battery = text.getValue("58%")
                val details = text.entries.single { it.key.endsWith(" · 73.2 V") }.value
                val distance = text.getValue("28.6 km")
                val duration = text.entries.single { it.key == "5时49分" || it.key == "5h 49min" }.value
                assertTrue(name.bottom <= locks.top && locks.bottom <= battery.top, "$id: two-line header")
                assertTrue(battery.bottom <= details.top && battery.left == details.left, "$id: grouped readings")
                assertTrue(details.right <= distance.left && distance.right <= duration.left, "$id: columns")
                assertTrue(duration.center.y in battery.top..details.bottom, "$id: duration alignment")
                if (controls) assertTrue((text["鸣笛"] ?: text.getValue("Horn")).top > details.bottom + 18, id)
                if (!controls) assertTrue(battery.top - locks.bottom < 120, "$id: empty band above energy")
            } finally { scene.close() }
        }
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
                        val layout = size.layout(state.design)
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

    @Test fun noArtworkShowsRangeOnlyWhenChosenInAVisibleSlot() {
        val preview = StudioPreviewData(buildJsonObject { put("socPercent", 57); put("rangeKm", 23) }, "10:20", emptyList())
        for (size in listOf(WidgetStatSize.Medium, WidgetStatSize.Large)) for (chosen in listOf(true, false)) {
            val fields = listOf(if (chosen) "range" else "today", "total", "last", "voltage", "tireFront", "tireRear")
            val state = SystemSurfacesState(iosMajor = 17,
                design = SystemSurfaceDesign(mediumArt = false, largeArt = false),
                stats = fields, mediumStats = fields.take(2))
            val scene = ImageComposeScene(width = 320, height = 400) { StudioPreviewCard(state, size, false, preview) }
            try {
                scene.render(nanoTime = 0L).close()
                scene.render(nanoTime = 32_000_000L).close()
                val text = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().flatMap { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                }.toList()
                assertTrue("57%" in text)
                assertFalse("23 km" in text)
                assertEquals(if (chosen) 1 else 0, text.count { it == "23.0 km" }, "$size chosen=$chosen")
            } finally { scene.close() }
        }
    }

    @Test fun smallSeparatesLongNameTimeAndRange() {
        val name = "Long vehicle name · 换电通勤车辆 / daily ride"
        val preview = StudioPreviewData(buildJsonObject {
            put("name", name); put("charging", false); put("socPercent", 100)
            put("rangeKm", 39.9); put("totalMileKm", 1234)
        }, "11:59 PM", emptyList())
        val state = SystemSurfacesState(iosMajor = 17)
        val scene = ImageComposeScene(width = 184, height = 330) {
            StudioPreviewCard(state, WidgetStatSize.Small, false, preview)
        }
        try {
            scene.render(nanoTime = 0L).close()
            scene.render(nanoTime = 32_000_000L).close()
            val text = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text to node.boundsInRoot }
            }.toMap()
            assertTrue(text.getValue(name).right <= text.getValue("11:59 PM").left)
            assertTrue(text.getValue(name).bottom <= text.getValue("100%").top)
            assertTrue(text.getValue("100%").bottom <= text.getValue("40 km").top)
            assertTrue(text.getValue("40 km").bottom <= text.getValue("1234.0 km").top)
        } finally { scene.close() }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }
}
