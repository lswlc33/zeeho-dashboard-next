package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.home_shared_soc
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardActions
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardHero
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardModel
import io.github.lswlc33.zeehocoui.ui.home.HomePageModel
import io.github.lswlc33.zeehocoui.ui.home.HomeTireReading
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalComposeUiApi::class)
class HomeHeroTireMotionTest {
    @Test
    fun delayedTiresMoveReadoutsGraduallyWithoutResizingHero() {
        val vehicle = HomePageModel(soc = 64.0, primaryMetricTitle = "Voltage",
            primaryMetricValue = "72.4", primaryMetricUnit = "V", primaryMetricKnown = true)
        var front by mutableStateOf<HomeTireReading?>(null)
        var rear by mutableStateOf<HomeTireReading?>(null)
        val heroHeights = mutableSetOf<Int>()
        val artBounds = mutableListOf<Rect>()
        var socLabel = ""
        val theme = ThemeController(ColorSchemeMode.Light)
        val scene = ImageComposeScene(width = 400, height = 260) {
            COUITheme(controller = theme) {
                socLabel = stringResource(Res.string.home_shared_soc)
                HomeDashboardHero(
                    HomeDashboardModel(vehicle, frontTire = front, rearTire = rear), HomeDashboardActions(),
                    surface = { modifier, content -> Box(modifier.onGloballyPositioned { heroHeights += it.size.height }) { content() } },
                    heroArt = { Box(Modifier.matchParentSize().onGloballyPositioned { artBounds += it.boundsInRoot() }) },
                )
            }
        }
        var frame = 0L
        fun advance(count: Int) = repeat(count) { scene.render(nanoTime = frame++ * 16_000_000L).close() }
        fun nodes() = scene.semanticsOwners.single().unmergedRootSemanticsNode.descendants().toList()
        fun positions() = nodes().let { nodes ->
            listOf(socLabel, vehicle.primaryMetricTitle).map { label ->
                nodes.single { it.hasText(label) }.boundsInRoot.top
            }
        }
        try {
            // Let the independent vehicle artwork entrance finish before changing tire data.
            advance(44)
            val before = positions()
            val artBefore = artBounds.lastIndex
            front = HomeTireReading(2.3, 25.0)
            advance(1)
            assertEquals(before, positions(), "Readouts must not jump on the tire data frame")
            advance(7)
            val middle = positions()
            advance(24)
            val after = positions()
            before.indices.forEach { i ->
                assertTrue(after[i] < middle[i] && middle[i] < before[i],
                    "Readout $i must move through an intermediate position: ${before[i]} -> ${middle[i]} -> ${after[i]}")
            }

            rear = HomeTireReading(2.5, 26.0)
            repeat(17) {
                advance(1)
                assertEquals(after, positions(), "Adding a second chip of the same height must not move the readouts")
            }
            assertEquals(2, nodes().count { it.hasText("bar") })

            front = null
            rear = null
            advance(1)
            assertEquals(after, positions(), "Readouts must not jump when the tire strip starts shrinking")
            assertTrue(nodes().none { it.hasText("bar") }, "Unavailable readings must be removed immediately")
            advance(24)
            assertEquals(before, positions())
            assertEquals(1, heroHeights.size, "The Hero must keep its original height")
            assertTrue(artBounds.subList(artBefore, artBounds.size).all { it == artBounds[artBefore] },
                "The vehicle artwork must not move or resize when tires change")
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = sequence {
        yield(this@descendants)
        for (child in children) yieldAll(child.descendants())
    }

    private fun SemanticsNode.hasText(text: String) = config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
}
