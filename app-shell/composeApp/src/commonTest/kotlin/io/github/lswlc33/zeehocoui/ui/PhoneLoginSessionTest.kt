package io.github.lswlc33.zeehocoui.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneLoginSessionTest {
    private class SyntheticImage(override val width: Int, override val height: Int) : ImageBitmap {
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override fun prepareToDraw() = Unit
        override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
    }
    private class FakePhonePort : PhoneLoginHostPort {
        override val supported = true
        var now = 1_000L
        var captchaCalls = 0
        var smsCalls = 0
        var loginCalls = 0
        var lastGuard: (() -> Boolean)? = null
        var onCaptcha: suspend () -> Unit = {}
        var onSms: suspend () -> Unit = {}
        var onLogin: suspend () -> Unit = {}
        val picture = PhoneLoginCaptcha("synthetic-challenge",SyntheticImage(720,360),SyntheticImage(110,360),110,360,42)
        override fun nowMillis(): Long = now
        override fun uptimeMillis(): Long = now
        override suspend fun fetchCaptcha(phone: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): PhoneLoginCaptcha {
            captchaCalls++;lastGuard=isCurrent;onCaptcha();return picture
        }
        override suspend fun sendSms(phone: String, captcha: PhoneLoginCaptcha, track: PhoneLoginTrack, owner: AppFeatureIdentity, isCurrent: () -> Boolean) {
            smsCalls++;lastGuard=isCurrent;onSms()
        }
        override suspend fun login(phone: String, code: String, owner: AppFeatureIdentity, isCurrent: () -> Boolean): String {
            loginCalls++;lastGuard=isCurrent;onLogin();return "SYNTHETIC_ONLY_PHONE_TOKEN"
        }
    }
    private class Fixture(scope: CoroutineScope) {
        val port = FakePhonePort()
        var identity = AppFeatureIdentity("synthetic-account", "synthetic-owner", "synthetic-vin", 1, 1)
        var saved = 0
        var completed = 0
        var beforeSave: suspend () -> Unit = {}
        val session = PhoneLoginSession(scope,port,{identity},{it==identity},{
            beforeSave();currentCoroutineContext().ensureActive();saved++
        },{completed++})
        fun enter() {session.setActive(true);session.updatePhone("19900000000")}
        fun track()=PhoneLoginTrack(1_000,1_300,listOf(PhoneLoginSample("down",0,0),PhoneLoginSample("move",120,100),PhoneLoginSample("up",120,300)))
    }
    private fun TestScope.smsReady(f: Fixture) {
        f.enter();f.session.fetchCaptcha();runCurrent()
        f.session.sendSms(f.track());runCurrent()
        assertTrue(f.session.smsReady)
        f.session.updateCode("123456")
    }
    @Test fun enteringTypingAndCooldownNeverSendAutomatically() = runTest {
        val f=Fixture(this);f.enter();runCurrent()
        assertEquals(0,f.port.captchaCalls);assertEquals(0,f.port.smsCalls);assertEquals(0,f.port.loginCalls)
        f.session.fetchCaptcha();runCurrent()
        assertNotNull(f.session.captcha);assertEquals(0,f.port.smsCalls)
        f.session.sendSms(f.track());runCurrent()
        assertEquals(1,f.port.smsCalls);assertNull(f.session.captcha);assertEquals(60,f.session.secondsUntilResend())
        f.session.fetchCaptcha();runCurrent();assertEquals(1,f.port.captchaCalls)
        f.port.now+=60_000;runCurrent();assertEquals(1,f.port.smsCalls)
    }
    @Test fun invalidPhoneAndCodeDoNotDispatch() = runTest {
        val f=Fixture(this);f.session.setActive(true);f.session.updatePhone("123");f.session.fetchCaptcha();runCurrent()
        assertEquals("PHONE_LOGIN_PHONE_INVALID",f.session.feedback);assertEquals(0,f.port.captchaCalls)
        smsReady(f);f.session.updateCode("12");f.session.login();runCurrent()
        assertEquals(0,f.port.loginCalls);assertEquals(0,f.saved)
    }
    @Test fun repeatedValidationFailurePublishesANewFeedbackEvent() = runTest {
        val f = Fixture(this)
        f.session.setActive(true)
        f.session.updatePhone("123")
        f.session.fetchCaptcha()
        val firstRevision = f.session.feedbackRevision
        assertEquals("PHONE_LOGIN_PHONE_INVALID", f.session.feedback)
        assertTrue(firstRevision > 0)
        f.session.fetchCaptcha()
        assertEquals("PHONE_LOGIN_PHONE_INVALID", f.session.feedback)
        assertTrue(f.session.feedbackRevision > firstRevision)
        assertEquals(0, f.port.captchaCalls)
    }
    @Test fun cancellingCaptchaInvalidatesGuardAndNeverPublishesLateImage() = runTest {
        val f=Fixture(this);val release=CompletableDeferred<Unit>()
        f.port.onCaptcha={withContext(NonCancellable){release.await()}}
        f.enter();f.session.fetchCaptcha();runCurrent();f.session.cancel()
        assertFalse(f.port.lastGuard!!.invoke());release.complete(Unit);runCurrent()
        assertNull(f.session.captcha);assertFalse(f.session.busy);assertEquals(0,f.port.smsCalls)
    }
    @Test fun ownerChangeBeforeSmsClickCannotRebindAnOldChallenge() = runTest {
        val f=Fixture(this);f.enter();f.session.fetchCaptcha();runCurrent()
        f.identity=f.identity.copy(vehicleEpoch=2)
        f.session.sendSms(f.track());runCurrent()
        assertEquals(0,f.port.smsCalls);assertNull(f.session.captcha);assertEquals("STALE_RESULT",f.session.feedback)
    }
    @Test fun cancellingSentSmsKeepsCooldownAndDropsLateSuccess() = runTest {
        val f=Fixture(this);val release=CompletableDeferred<Unit>()
        f.enter();f.session.fetchCaptcha();runCurrent()
        f.port.onSms={withContext(NonCancellable){release.await()}}
        f.session.sendSms(f.track());runCurrent();f.session.cancel()
        val cancelledRevision = f.session.feedbackRevision
        assertEquals("PHONE_LOGIN_CANCELLED", f.session.feedback)
        release.complete(Unit);runCurrent()
        assertEquals(cancelledRevision, f.session.feedbackRevision)
        assertEquals("PHONE_LOGIN_CANCELLED", f.session.feedback)
        assertFalse(f.session.smsReady);assertEquals(60,f.session.secondsUntilResend());assertEquals(1,f.port.smsCalls)
    }
    @Test fun accountChangeWhileLoginReturnsCannotSaveToken() = runTest {
        val f=Fixture(this);smsReady(f);val release=CompletableDeferred<Unit>()
        f.port.onLogin={withContext(NonCancellable){release.await()}}
        f.session.login();runCurrent();f.identity=f.identity.copy(accountEpoch=2);f.session.ownerChanged()
        val staleRevision = f.session.feedbackRevision
        assertEquals("STALE_RESULT", f.session.feedback)
        release.complete(Unit);runCurrent()
        assertEquals(staleRevision, f.session.feedbackRevision)
        assertEquals("STALE_RESULT", f.session.feedback)
        assertEquals(0,f.saved);assertEquals(0,f.completed);assertFalse(f.session.smsReady)
    }
    @Test fun leavingTabCancelsPendingWorkAndClearsInputs() = runTest {
        val f=Fixture(this);smsReady(f);f.port.onLogin={awaitCancellation()}
        f.session.login();runCurrent();f.session.setActive(false);runCurrent()
        assertEquals("",f.session.phone);assertEquals("",f.session.code);assertFalse(f.session.smsReady)
        assertFalse(f.port.lastGuard!!.invoke());assertEquals(0,f.saved)
    }
    @Test fun finalVerificationMustCompleteBeforeSuccessAndCancellationStopsIt() = runTest {
        val f=Fixture(this);smsReady(f);f.beforeSave={awaitCancellation()}
        f.session.login();runCurrent();assertEquals(PhoneLoginProgress.Verify,f.session.progress)
        assertEquals(0,f.completed);f.session.cancel();runCurrent();assertEquals(0,f.saved);assertEquals(0,f.completed)
    }
    @Test fun verificationFailureNeverNavigatesOrClaimsSuccess() = runTest {
        val f=Fixture(this);smsReady(f);f.beforeSave={throw AppFailure("AUTH_IDENTITY_MISMATCH")}
        f.session.login();runCurrent();assertEquals(0,f.saved);assertEquals(0,f.completed)
        assertEquals("AUTH_IDENTITY_MISMATCH",f.session.feedback)
    }
    @Test fun successfulRepositoryCommitMayAdvanceEpochsBeforeReturning() = runTest {
        val f=Fixture(this);smsReady(f)
        f.beforeSave={f.identity=f.identity.copy(accountEpoch=2,vehicleEpoch=2);f.session.ownerChanged()}
        f.session.login();runCurrent();assertEquals(1,f.saved);assertEquals(1,f.completed)
        assertEquals("",f.session.phone);assertEquals("",f.session.code)
    }
}
