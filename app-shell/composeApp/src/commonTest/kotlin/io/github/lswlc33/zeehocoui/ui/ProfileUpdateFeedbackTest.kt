package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.ProfileHostPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProfileUpdateFeedbackTest {
    private class UpdatePort : ProfileHostPort {
        override val updatesAvailable = true
        var status: suspend () -> ProfileUpdateModel = { ProfileUpdateModel() }
        var check: suspend () -> ProfileUpdateModel = { ProfileUpdateModel(phase = ProfileUpdatePhase.LATEST) }
        var select: suspend (ProfileUpdateSource) -> ProfileUpdateModel = { ProfileUpdateModel(source = it) }
        var open: suspend () -> Boolean = { true }
        override var inAppDownloadSupported = false
        var startDownload: suspend () -> Boolean = { false }
        var progress = -2f
        var downloadError = ""
        var cancelled = 0
        var checks = 0
        override suspend fun updateStatus() = status()
        override suspend fun checkUpdate(): ProfileUpdateModel { checks++; return check() }
        override suspend fun selectUpdateSource(source: ProfileUpdateSource) = select(source)
        override suspend fun openUpdateRelease() = open()
        override suspend fun startUpdateDownload() = startDownload()
        override fun cancelUpdateDownload() { cancelled++; progress = -2f }
        override fun updateDownloadProgress() = progress
        override fun consumeUpdateDownloadError(): String = downloadError.also { downloadError = "" }
    }

    private val available = ProfileUpdateModel(
        currentVersion = "1.0", phase = ProfileUpdatePhase.AVAILABLE, availableVersion = "1.1",
        releaseNotes = "Release notes", ciChannel = true, releasePage = "https://example.invalid/release",
    )

    @Test fun repeatedChecksUpdateTheCardWithoutBlockingAnotherCheck() = runTest {
        val port = UpdatePort()
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        repeat(2) {
            runner.check()
            runCurrent()
            assertEquals(ProfileUpdatePhase.LATEST, runner.model.phase)
            assertFalse(runner.model.busy)
            assertFalse(runner.busy)
        }
        assertEquals(2, port.checks)
    }

    @Test fun availableCheckKeepsVersionNotesAndReleaseAction() = runTest {
        val port = UpdatePort().apply { check = { available } }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.check()
        runCurrent()
        assertEquals(available, runner.model)
        assertNull(runner.actionFailure)
        runner.openRelease()
        runCurrent()
        assertEquals(available, runner.model)
        assertNull(runner.actionFailure)
    }

    @Test fun returnedAndThrownCheckFailuresBothSetInlineStatus() = runTest {
        val port = UpdatePort()
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        port.check = { ProfileUpdateModel(phase = ProfileUpdatePhase.FAILED, error = "CI_RELEASE_CHECK_FAILED") }
        runner.check()
        runCurrent()
        assertEquals(ProfileUpdatePhase.FAILED, runner.model.phase)
        port.check = { error("private transport detail") }
        repeat(2) {
            runner.check()
            runCurrent()
            assertEquals(ProfileUpdatePhase.FAILED, runner.model.phase)
            assertNull(runner.actionFailure)
        }
        assertEquals(3, port.checks)
        assertEquals("", runner.model.error)
        assertFalse(runner.busy)
    }

    @Test fun initialStatusSourceSelectionAndCancellationDoNotAnnounceChecks() = runTest {
        val port = UpdatePort().apply {
            status = { ProfileUpdateModel(phase = ProfileUpdatePhase.LATEST) }
            select = { available.copy(source = it) }
        }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.loadStatus()
        assertEquals(ProfileUpdatePhase.LATEST, runner.model.phase)
        runner.selectSource(ProfileUpdateSource.GITHUB_FILE)
        runCurrent()
        assertEquals(ProfileUpdateSource.GITHUB_FILE, runner.model.source)
        assertEquals(available.releaseNotes, runner.model.releaseNotes)
        runner.cancel()
        assertNull(runner.actionFailure)
        assertEquals(0, port.checks)
    }

    @Test fun cancellationDoesNotBecomeFailureFeedback() = runTest {
        val port = UpdatePort().apply { check = { throw CancellationException("cancelled") } }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.check()
        runCurrent()
        assertNull(runner.actionFailure)
        assertFalse(runner.busy)
        assertFalse(runner.model.busy)
    }

    @Test fun cancelledLateSuccessAndFailureCannotOverwriteANewerCheck() = runTest {
        for (failLate in listOf(false, true)) {
            val release = CompletableDeferred<Unit>()
            val port = UpdatePort().apply {
                check = {
                    withContext(NonCancellable) { release.await() }
                    if (failLate) error("late transport failure")
                    ProfileUpdateModel(phase = ProfileUpdatePhase.LATEST)
                }
            }
            val runner = ProfileUpdateRunner(backgroundScope, port) { true }
            runner.check()
            runCurrent()
            runner.cancel()
            port.check = { available }
            runner.check()
            runCurrent()
            release.complete(Unit)
            runCurrent()
            assertEquals(available, runner.model)
            assertNull(runner.actionFailure)
            assertFalse(runner.busy)
        }
    }

    @Test fun focusAndEachAccountVehicleIdentityFieldGateLateResults() = runTest {
        val captured = AppFeatureIdentity("account", "owner", "vehicle", 1, 2)
        val replacements = listOf(
            captured.copy(accountId = "other-account"), captured.copy(ownerAccountId = "other-owner"),
            captured.copy(vin = "other-vehicle"), captured.copy(accountEpoch = 3), captured.copy(vehicleEpoch = 4),
        )
        for (replacement in replacements + captured) {
            var identity = captured
            var focused = true
            val release = CompletableDeferred<Unit>()
            val port = UpdatePort().apply { check = { release.await(); available } }
            val runner = ProfileUpdateRunner(backgroundScope, port) { focused && identity == captured }
            runner.check()
            runCurrent()
            if (replacement == captured) focused = false else identity = replacement
            release.complete(Unit)
            runCurrent()
            assertNull(runner.actionFailure)
            assertEquals("", runner.model.availableVersion)
            runner.cancel()
        }
    }

    @Test fun focusLossClearsInlineActionErrors() = runTest {
        val port = UpdatePort().apply { select = { error("offline") } }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.selectSource(ProfileUpdateSource.GITHUB_FILE)
        runCurrent()
        assertEquals(ProfileUpdateFeedback.SourceSelectionFailed, runner.actionFailure)
        runner.cancel()
        assertNull(runner.actionFailure)
    }

    @Test fun initialStatusCannotOverwriteACompletedExplicitCheck() = runTest {
        val release = CompletableDeferred<Unit>()
        val port = UpdatePort().apply {
            status = { release.await(); ProfileUpdateModel(currentVersion = "old status") }
            check = { available }
        }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        val status = launch { runner.loadStatus() }
        runCurrent()
        runner.check()
        runCurrent()
        release.complete(Unit)
        status.join()
        assertEquals(available, runner.model)
        assertNull(runner.actionFailure)
    }

    @Test fun releaseOpenFailuresRetainTheAvailableUpdateAndSetInlineError() = runTest {
        val port = UpdatePort().apply { check = { available } }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.check()
        runCurrent()
        port.open = { false }
        runner.openRelease()
        runCurrent()
        assertEquals(ProfileUpdateFeedback.OpenReleaseFailed, runner.actionFailure)
        port.open = { error("private platform detail") }
        runner.openRelease()
        runCurrent()
        assertEquals(ProfileUpdateFeedback.OpenReleaseFailed, runner.actionFailure)
        assertEquals(available.phase, runner.model.phase)
        assertEquals(available.availableVersion, runner.model.availableVersion)
        assertEquals(available.releaseNotes, runner.model.releaseNotes)
        assertEquals(available.releasePage, runner.model.releasePage)
        assertFalse(runner.busy)
    }

    @Test fun absentHostStillKeepsTheResultForInlineFallback() = runTest {
        val port = UpdatePort()
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.check()
        runCurrent()
        assertEquals(ProfileUpdatePhase.LATEST, runner.model.phase)
        port.check = { error("transport detail") }
        runner.check()
        runCurrent()
        assertEquals(ProfileUpdatePhase.FAILED, runner.model.phase)
        assertFalse(runner.busy)
    }

    @Test fun cancelCanInterruptDownloadStartAfterProgressAppearsImmediately() = runTest {
        val pendingStart = CompletableDeferred<Boolean>()
        val releaseAvailable = ProfileUpdateModel(
            currentVersion = "0.17.0 (57)", phase = ProfileUpdatePhase.AVAILABLE, availableVersion = "0.18.0",
            releaseNotes = "Notes", canDownload = true,
        )
        val port = UpdatePort().apply {
            inAppDownloadSupported = true
            check = { releaseAvailable }
            startDownload = { pendingStart.await() }
        }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.check()
        runCurrent()
        runner.download()
        assertEquals(ProfileUpdatePhase.DOWNLOADING, runner.model.phase)
        runCurrent()
        assertTrue(runner.busy)

        runner.cancelDownload()
        assertEquals(1, port.cancelled)
        assertEquals(ProfileUpdatePhase.AVAILABLE, runner.model.phase)
        pendingStart.complete(true)
        runCurrent()
        assertEquals(ProfileUpdatePhase.AVAILABLE, runner.model.phase)
        assertFalse(runner.busy)
        runner.cancel()
    }

    @Test fun releaseBuildSupportsInAppDownloadAndCancel() = runTest {
        val releaseAvailable = ProfileUpdateModel(
            currentVersion = "0.17.0 (57)",
            phase = ProfileUpdatePhase.AVAILABLE,
            availableVersion = "0.18.0",
            releaseNotes = "Notes",
            ciChannel = false,
            canDownload = true,
        )
        val port = UpdatePort().apply {
            inAppDownloadSupported = true
            check = { releaseAvailable }
            startDownload = { progress = 0.25f; true }
        }
        val runner = ProfileUpdateRunner(backgroundScope, port) { true }
        runner.check()
        runCurrent()
        assertEquals(ProfileUpdatePhase.AVAILABLE, runner.model.phase)
        assertTrue(runner.model.canDownload)

        runner.download()
        runCurrent()
        assertEquals(ProfileUpdatePhase.DOWNLOADING, runner.model.phase)
        assertEquals(0.25f, runner.model.downloadProgress)

        runner.cancelDownload()
        assertEquals(1, port.cancelled)
        assertEquals(ProfileUpdatePhase.AVAILABLE, runner.model.phase)
        assertNull(runner.model.downloadProgress)
        runner.cancel()
    }
}
