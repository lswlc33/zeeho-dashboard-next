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
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardActions
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardModel
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardPlatformSlots
import io.github.lswlc33.zeehocoui.ui.home.HomeDashboardSections
import io.github.lswlc33.zeehocoui.ui.home.HomePageIdentity
import io.github.lswlc33.zeehocoui.ui.home.HomePageModel
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
class HomeHeroEntryLifetimeTest {
    @Test
    fun lazyDisposalDoesNotReplayArtworkButChangingVehicleDoes() {
        val list = LazyListState()
        val theme = ThemeController(ColorSchemeMode.Light)
        var vehicle by mutableStateOf(HomePageModel(HomePageIdentity("synthetic", "owner", "first")))
        var disposed = false
        val scene = ImageComposeScene(width = 400, height = 320) {
            COUITheme(controller = theme) {
                LazyColumn(state = list) {
                    HomeDashboardSections(
                        HomeDashboardModel(vehicle), HomeDashboardActions(), order = listOf("vehicle_hero"),
                        platform = HomeDashboardPlatformSlots(cardSurface = { modifier, content -> Box(modifier) { content() } }),
                        heroArt = {
                            DisposableEffect(Unit) { onDispose { disposed = true } }
                            Box(Modifier.fillMaxSize().background(Color.Magenta))
                        },
                    )
                    items(10) { Spacer(Modifier.height(320.dp)) }
                }
            }
        }
        var frame = 0L
        fun advance(count: Int) = repeat(count) { scene.render(nanoTime = frame++ * 16_000_000L).close() }
        fun fullyVisible(): Boolean {
            val image = scene.render(nanoTime = frame++ * 16_000_000L)
            val bitmap = Bitmap().apply { allocN32Pixels(400, 320) }
            return try {
                assertTrue(image.readPixels(bitmap))
                (0 until bitmap.height).any { bitmap.getColor(200, it) == Color.Magenta.toArgb() }
            } finally { bitmap.close(); image.close() }
        }
        try {
            advance(3)
            assertFalse(fullyVisible(), "First entry must still animate")
            advance(35)
            assertTrue(fullyVisible())
            list.requestScrollToItem(7)
            advance(3)
            assertTrue(disposed, "Scrolling must actually release the artwork")
            list.requestScrollToItem(0)
            advance(2)
            assertTrue(fullyVisible(), "Same vehicle must be opaque immediately on return")
            list.requestScrollToItem(7)
            advance(3)
            vehicle = vehicle.copy(identity = HomePageIdentity("synthetic", "owner", "second"), vehicleEpoch = 1)
            list.requestScrollToItem(0)
            advance(3)
            assertFalse(fullyVisible(), "New vehicle must have its own entry")
            advance(35)
            assertTrue(fullyVisible())
        } finally { scene.close() }
    }
}
