package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.platform.MediaAsset
import io.github.lswlc33.zeehocoui.platform.MediaHostPort
import io.github.lswlc33.zeehocoui.platform.MediaRasterSpec
import io.github.lswlc33.zeehocoui.platform.NoMediaHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaParityPolicyTest {
    @Test
    fun everyDraftInputInvalidatesThePreparedPackageImmediately() {
        val preparation = AndroidMediaWallpaperPreparation()
        val draft = AndroidMediaLayerDraft { preparation.invalidate() }
        val edits: List<() -> Unit> = listOf(
            { draft.source = MediaAsset("first.png", "image/png", byteArrayOf(1)) },
            { draft.zoom = 1.8f }, { draft.panX = 0.3f }, { draft.panY = -0.6f },
            { draft.source = MediaAsset("replacement.png", "image/png", byteArrayOf(2)) },
        )
        edits.forEach { edit ->
            assertTrue(preparation.complete(preparation.revision, mediaJson("fileName" to "local-wallpaper.zip")))
            val held = assertNotNull(preparation.prepared)
            edit()
            assertNull(preparation.prepared)
            assertFalse(preparation.current(held))
        }
    }

    @Test
    fun editThenRevertCannotReviveACompletedOrInFlightPackage() {
        val preparation = AndroidMediaWallpaperPreparation()
        val draft = AndroidMediaLayerDraft { preparation.invalidate() }
        val started = preparation.revision
        assertTrue(preparation.complete(started, mediaJson()))
        val held = assertNotNull(preparation.prepared)
        draft.zoom = 2f
        draft.zoom = 1f
        assertFalse(preparation.current(held))
        assertFalse(preparation.complete(started, mediaJson()))
        assertNull(preparation.prepared)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun slowRenderCannotRestorePreviewAfterItsDraftChanges() = runTest {
        val released = CompletableDeferred<MediaAsset?>()
        val host = object : MediaHostPort by NoMediaHostPort {
            override fun createResourceClient(): io.ktor.client.HttpClient? = null
            override suspend fun renderWallpaper(asset: MediaAsset, spec: MediaRasterSpec): MediaAsset? = released.await()
        }
        val session = AndroidMediaSession(null, host, backgroundScope)
        val draft = AndroidMediaLayerDraft()
        draft.source = MediaAsset("source.png", "image/png", byteArrayOf(1))
        val result = async { draft.render(session, 1024, 480, true) }
        runCurrent()
        draft.panX = 0.5f
        released.complete(MediaAsset("old-render.png", "image/png", byteArrayOf(2)))
        var cancelled = false
        try { result.await() } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertNull(draft.output)
        session.close()
    }

    @Test
    fun restoredCarLifeMarginsRemainPixelsAndRespectMinimumArea() {
        val area = MediaCarLifeArea.from(mediaJson("left" to 128, "right" to 64, "top" to 40, "bottom" to 24))
        assertEquals(MediaCarLifeArea(128, 64, 40, 24), area)
        assertEquals(128, area.json().getValue("left").jsonPrimitive.int)
        assertEquals(24, area.json().getValue("bottom").jsonPrimitive.int)
        assertTrue(area.validFor(1024, 480))
        assertTrue(MediaCarLifeArea(704, 0, 160, 0).validFor(1024, 480))
        assertFalse(MediaCarLifeArea(705, 0, 0, 0).validFor(1024, 480))
        assertFalse(MediaCarLifeArea(0, 0, 161, 0).validFor(1024, 480))
        assertFalse(MediaCarLifeArea(-1, 0, 0, 0).validFor(1024, 480))
        assertFalse(MediaCarLifeArea(Int.MAX_VALUE, Int.MAX_VALUE).validFor(1024, 480))
    }

    @Test
    fun liveSourcePreviewMatchesNativePixelFitAndRotation() {
        val area = MediaCarLifeArea(100, 100, 40, 40)
        assertEquals(MediaCarLifeRect(112f, 40f, 800f, 400f), mediaCarLifePreviewRect(1024, 480, 800, 400, area))
        assertEquals(MediaCarLifeRect(412f, 40f, 200f, 400f), mediaCarLifePreviewRect(1024, 480, 800, 400, area, 90))
        assertEquals(MediaCarLifeRect(100f, 40f, 824f, 400f), mediaCarLifePreviewRect(1024, 480, 800, 400, area, scale = "STRETCH"))
    }
}
