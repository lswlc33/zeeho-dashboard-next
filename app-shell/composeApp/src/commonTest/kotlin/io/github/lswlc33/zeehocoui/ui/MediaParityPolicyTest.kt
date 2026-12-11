package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.MediaAsset
import io.github.lswlc33.zeehocoui.platform.MediaHostPort
import io.github.lswlc33.zeehocoui.platform.MediaRasterSpec
import io.github.lswlc33.zeehocoui.platform.NoMediaHostPort
import io.github.lswlc33.zeehocoui.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MediaParityPolicyTest {
    private fun mediaSession(scope: CoroutineScope, repository: AppRepository? = null) = AndroidMediaSession(
        repository,
        object : MediaHostPort by NoMediaHostPort {
            override fun createResourceClient(): io.ktor.client.HttpClient? = null
        },
        scope,
    )

    @Test
    fun operationFailureDoesNotKeepBusyWhileSnackbarWaitsForDismissal() = runTest {
        val failed = getString(Res.string.media_host_failed)
        val session = mediaSession(backgroundScope)
        try {
            session.launch { error("SYNTHETIC_PRIVATE_ERROR_MUST_NOT_BE_DISPLAYED") }
            runCurrent()
            assertFalse(session.busy)
            val shown = assertNotNull(session.snackbar.newestSnackbarData())
            assertEquals(failed, shown.visuals.message)

            var nextOperationRan = false
            session.launch { nextOperationRan = true }
            runCurrent()
            assertTrue(nextOperationRan)
            assertFalse(session.busy)
            assertSame(shown, session.snackbar.newestSnackbarData())
        } finally { session.close() }
    }

    @Test
    fun everyExplicitAttemptCanShowTheSameFailureAgain() = runTest {
        val failed = getString(Res.string.media_host_failed)
        val session = mediaSession(backgroundScope)
        try {
            session.launch { error("synthetic failure") }
            runCurrent()
            val first = assertNotNull(session.snackbar.newestSnackbarData())
            session.launch { error("synthetic failure") }
            runCurrent()
            first.dismiss()
            runCurrent()
            val second = assertNotNull(session.snackbar.newestSnackbarData())
            assertNotSame(first, second)
            assertEquals(failed, second.visuals.message)
            second.dismiss()
            runCurrent()
            assertNull(session.snackbar.newestSnackbarData())
        } finally { session.close() }
    }

    @Test
    fun closeDropsVisibleQueuedAndLateFeedback() = runTest {
        getString(Res.string.media_host_native_unsupported)
        val session = mediaSession(backgroundScope)
        val release = CompletableDeferred<Unit>()
        try {
            session.launch { preview(mediaJson()) }
            runCurrent()
            assertNotNull(session.snackbar.newestSnackbarData())
            session.launch { preview(mediaJson()) }
            runCurrent()
            session.launch { withContext(NonCancellable) { release.await(); preview(mediaJson()) } }
            runCurrent()
            session.close()
            runCurrent()
            assertNull(session.snackbar.newestSnackbarData())
            release.complete(Unit)
            runCurrent()
            assertFalse(session.busy)
            assertNull(session.snackbar.newestSnackbarData())
            session.launch { error("a closed page must not run") }
            runCurrent()
            assertNull(session.snackbar.newestSnackbarData())
        } finally { release.complete(Unit); session.close() }
    }

    @Test
    fun accountAndVehicleChangesDropVisibleQueuedAndLateFeedback() = runTest {
        getString(Res.string.media_host_failed)
        getString(Res.string.media_host_native_unsupported)
        for (changeAccount in listOf(true, false)) {
            val platform = SyntheticPlatform()
            val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), platform, SyntheticTransport(platform))
            repository.load()
            val session = mediaSession(backgroundScope, repository)
            val release = CompletableDeferred<Unit>()
            try {
                session.launch { error("synthetic failure") }
                runCurrent()
                assertNotNull(session.snackbar.newestSnackbarData())
                session.launch { error("synthetic failure") }
                runCurrent()
                session.launch { withContext(NonCancellable) { release.await(); preview(mediaJson()) } }
                runCurrent()
                if (changeAccount) repository.selectAccount(syntheticB.id)
                else repository.selectVehicle(syntheticB.id, SYNTHETIC_VEHICLE)
                runCurrent()
                assertFalse(session.current())
                assertNull(session.snackbar.newestSnackbarData())
                release.complete(Unit)
                runCurrent()
                assertFalse(session.busy)
                assertNull(session.snackbar.newestSnackbarData())
            } finally { release.complete(Unit); session.close() }
        }
    }

    @Test
    fun confirmedReviewReportsVerifiedOnlyForATrueResult() = runTest {
        val verified = getString(Res.string.media_host_verified)
        val unconfirmed = getString(Res.string.media_host_unconfirmed)
        for (result in listOf(true, false)) {
            val session = mediaSession(backgroundScope)
            var calls = 0
            try {
                session.offer("Synthetic review", "Synthetic payload") { calls++; result }
                runCurrent()
                assertEquals(0, calls)
                assertNull(session.snackbar.newestSnackbarData())
                session.confirmReview()
                runCurrent()
                assertEquals(1, calls)
                assertFalse(session.busy)
                val shown = assertNotNull(session.snackbar.newestSnackbarData())
                assertEquals(if (result) verified else unconfirmed, shown.visuals.message)
                session.confirmReview()
                runCurrent()
                assertEquals(1, calls)
            } finally { session.close() }
        }
    }

    @Test
    fun falseMutationReceiptKeepsTheReviewUnconfirmed() = runTest {
        val unconfirmed = getString(Res.string.media_host_unconfirmed)
        val session = mediaSession(backgroundScope)
        try {
            session.offer("Synthetic review", "Synthetic payload") {
                mediaMutationAccepted(AppReply(true, "10000", data = JsonPrimitive(false), http = 200))
            }
            session.confirmReview()
            runCurrent()
            assertEquals(unconfirmed, assertNotNull(session.snackbar.newestSnackbarData()).visuals.message)
        } finally { session.close() }
    }

    @Test
    fun failedReadbackReportsUnconfirmedInsteadOfTheGenericReadFailure() = runTest {
        val unconfirmed = getString(Res.string.media_host_unconfirmed)
        val failed = getString(Res.string.media_host_failed)
        val platform = SyntheticPlatform()
        val wire = SyntheticTransport(platform)
        val repository = AppRepository(SyntheticStore(AppSnapshotCodec.encode(syntheticState())), platform, wire)
        repository.load()
        wire.handler = { request ->
            if (request.endpointId == "custom_audio_list") AppReply(false, "SYNTHETIC_READ_FAILED", http = 500)
            else wire.reply(request)
        }
        val session = mediaSession(backgroundScope, repository)
        try {
            session.offer("Synthetic audio delete", "Synthetic payload") {
                val readback = session.read("custom_audio_list", mapOf("settingFlag" to "1"))
                readback.ok
            }
            session.confirmReview()
            runCurrent()
            assertFalse(session.busy)
            val shown = assertNotNull(session.snackbar.newestSnackbarData())
            assertEquals(unconfirmed, shown.visuals.message)
            assertTrue(session.unconfirmed)
            shown.dismiss()
            runCurrent()
            assertNull(session.snackbar.newestSnackbarData())
            assertTrue(session.unconfirmed)
            session.launch { read("custom_audio_list", mapOf("settingFlag" to "1")) }
            runCurrent()
            val refreshFailure = assertNotNull(session.snackbar.newestSnackbarData())
            assertEquals(failed, refreshFailure.visuals.message)
            refreshFailure.dismiss()
            runCurrent()
            session.offer("Synthetic unrelated review", "Synthetic payload") { true }
            session.confirmReview()
            runCurrent()
            assertFalse(session.busy)
            assertTrue(session.unconfirmed)
        } finally { session.close() }
        assertFalse(session.unconfirmed)
    }

    @Test
    fun pendingAuditIsNotFollowedByGenericVerifiedFeedback() = runTest {
        val pending = getString(Res.string.media_host_pending_audit)
        val session = mediaSession(backgroundScope)
        try {
            session.offer("Synthetic review", "Synthetic payload") {
                session.feedback(Res.string.media_host_pending_audit)
                true
            }
            session.confirmReview()
            runCurrent()
            val shown = assertNotNull(session.snackbar.newestSnackbarData())
            assertEquals(pending, shown.visuals.message)
            assertFalse(session.unconfirmed)
            shown.dismiss()
            runCurrent()
            assertNull(session.snackbar.newestSnackbarData())
        } finally { session.close() }
    }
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
