package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardActions
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardModel
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPlatformSlots
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardSections
import io.github.lswlc33.zeehocoui.ui.home.HomePageModel
import io.github.lswlc33.zeehocoui.ui.home.HomeRideDay
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
class HomeDuoMotionTest {
    @Test
    fun duoSurvivesScrollAndKeepsParkingRendererSizeWhileBarsGrow() {
        val list = LazyListState()
        var visible by mutableStateOf(false)
        var mileage by mutableStateOf<Double?>(null)
        var parkingEnabled by mutableStateOf(true)
        val openParking = {}
        val viewports = mutableListOf<IntSize>()
        val rendererSizes = mutableSetOf<IntSize>()
        var mounts = 0
        var unmounts = 0
        val theme = ThemeController(ColorSchemeMode.Light)
        var primary = 0
        val scene = ImageComposeScene(width = 400, height = 300) {
            COUITheme(controller = theme) {
                primary = COUITheme.colorScheme.primary.toArgb()
                LazyColumn(state = list) {
                    HomeDashboardSections(
                        HomeDashboardModel(HomePageModel(locationVisible = visible,
                            rideDays = listOf(HomeRideDay("2026-12-01", mileage))),
                            locationText = "Synthetic address", locationMeta = "Synthetic metadata"),
                        HomeDashboardActions(onLocation = openParking.takeIf { parkingEnabled },
                            onParkingDetail = openParking.takeIf { parkingEnabled }), order = listOf("duo"),
                        platform = HomeDashboardPlatformSlots(includeBottomInset = false,
                            compactSurface = { modifier, _, content -> Box(modifier) { content() } },
                            previewBackground = { it.onSizeChanged { size -> viewports.add(size) } }),
                        mapPreview = {
                            DisposableEffect(Unit) {
                                mounts++
                                onDispose { unmounts++ }
                            }
                            Box(Modifier.fillMaxSize().background(Color.Red).onSizeChanged { rendererSizes.add(it) })
                        },
                    )
                    items(8) { Spacer(Modifier.height(300.dp)) }
                }
            }
        }
        var frame = 0L
        fun barBounds(): IntRange {
            val image = scene.render(nanoTime = frame++ * 16_000_000L)
            val bitmap = Bitmap().apply { allocN32Pixels(400, 300) }
            return try {
                assertTrue(image.readPixels(bitmap))
                val rows = (0 until bitmap.height).filter { bitmap.getColor(290, it) == primary }
                if (rows.isEmpty()) IntRange.EMPTY else rows.first()..rows.last()
            } finally { bitmap.close(); image.close() }
        }
        fun advance(count: Int) = repeat(count) { scene.render(nanoTime = frame++ * 16_000_000L).close() }
        fun texts(): List<String> = scene.semanticsOwners.single().unmergedRootSemanticsNode.texts().toList()
        try {
            advance(3)
            val hiddenHeight = viewports.last().height
            visible = true
            mileage = 10.0
            assertTrue(barBounds().isEmpty(), "The first data frame must start at the baseline")
            advance(7)
            val middleBar = barBounds()
            val middleViewport = viewports.last().height
            advance(22)
            val finalBar = barBounds()
            val shownHeight = viewports.last().height
            assertTrue(!middleBar.isEmpty() && finalBar.first < middleBar.first && finalBar.last == middleBar.last,
                "The top must rise while the baseline stays still: $middleBar -> $finalBar")
            assertTrue(shownHeight < middleViewport && middleViewport < hiddenHeight,
                "The map window must shrink through intermediate sizes: $hiddenHeight -> $middleViewport -> $shownHeight")
            assertEquals(1, rendererSizes.size, "The map renderer must not be resized during the transition")
            assertTrue(texts().containsAll(listOf("Synthetic address", "Synthetic metadata")))

            // The parent pager temporarily blocks parking shortcuts while a gesture settles.
            parkingEnabled = false
            advance(1)
            assertEquals(0, unmounts, "Disabling the shortcut must leave the map mounted")
            parkingEnabled = true
            advance(1)
            assertEquals(1, mounts, "Restoring the shortcut must not recreate the map")

            list.requestScrollToItem(6)
            advance(3)
            assertEquals(6, list.firstVisibleItemIndex)
            assertEquals(0, unmounts)
            list.requestScrollToItem(0)
            advance(3)
            val returnedBar = barBounds()
            advance(5)
            assertEquals(returnedBar, barBounds(), "Returning to the Duo must not replay the bars")
            assertEquals(1, mounts, "Returning to the Duo must not recreate the map")

            visible = false
            advance(1)
            assertEquals(1, unmounts, "Hiding location must immediately dispose the map")
            assertTrue(texts().none { it.startsWith("Synthetic") }, "Private text must not survive into the exit animation")
            advance(7)
            assertTrue(viewports.last().height in (shownHeight + 1) until hiddenHeight)
            advance(22)
            assertEquals(hiddenHeight, viewports.last().height)
        } finally { scene.close() }
    }

    private fun SemanticsNode.texts(): Sequence<String> = sequence {
        config.getOrNull(SemanticsProperties.Text)?.forEach { yield(it.text) }
        for (child in children) yieldAll(child.texts())
    }
}
