package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap

@OptIn(ExperimentalComposeUiApi::class)
class HomeContentRevealTest {
    @Test
    fun cachedAndLaterReadingsRevealIndependentlyFromTransparent() {
        var identity by mutableStateOf("vehicle-a")
        var voltage by mutableStateOf(true)
        var distance by mutableStateOf(false)
        val scene = ImageComposeScene(width = 240, height = 64) {
            CompositionLocalProvider(LocalHomeProgressiveReveal provides true) {
                key(identity) {
                    Row {
                        if (voltage) Box(Modifier.width(120.dp).height(64.dp).homeResultReveal().background(Color.Red))
                        else Box(Modifier.width(120.dp).height(64.dp))
                        if (distance) Box(Modifier.width(120.dp).height(64.dp).homeResultReveal().background(Color.Blue))
                        else Box(Modifier.width(120.dp).height(64.dp))
                    }
                }
            }
        }
        var frame = 0L
        fun alphaByHalf(): Pair<Int, Int> {
            val image = scene.render(nanoTime = frame++ * 16_000_000L)
            val bitmap = Bitmap().apply { allocN32Pixels(240, 64) }
            return try {
                assertTrue(image.readPixels(bitmap))
                fun half(from: Int) = (0 until bitmap.height).sumOf { y ->
                    (from until from + 120).sumOf { x -> bitmap.getColor(x, y).ushr(24) and 0xff }
                }
                half(0) to half(120)
            } finally { bitmap.close(); image.close() }
        }
        try {
            val first = alphaByHalf()
            assertEquals(0, first.first, "Cached readings must start transparent")
            assertEquals(0, first.second, "Unavailable readings stay absent")
            repeat(9) { alphaByHalf() }
            val mid = alphaByHalf()
            repeat(18) { alphaByHalf() }
            val settled = alphaByHalf()
            assertTrue(mid.first in 1 until settled.first, "Available data fades in")
            assertEquals(0, settled.second)

            distance = true
            val lateFirst = alphaByHalf()
            assertEquals(0, lateFirst.second, "Late data starts transparent")
            assertEquals(settled.first, lateFirst.first, "Other readings do not replay")
            repeat(18) { alphaByHalf() }
            assertTrue(alphaByHalf().second > 0, "Late data fades in independently")

            identity = "vehicle-b"
            val switched = alphaByHalf()
            assertEquals(0, switched.first, "A new vehicle starts its own reveal")
            assertEquals(0, switched.second, "A new vehicle never inherits previous readings")
        } finally {
            scene.close()
        }
    }
}
