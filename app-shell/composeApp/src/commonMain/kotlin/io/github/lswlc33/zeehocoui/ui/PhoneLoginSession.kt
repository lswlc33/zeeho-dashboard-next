package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.AppFailure
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.platform.*
import kotlinx.coroutines.*

internal enum class PhoneLoginProgress { Idle, Captcha, Sms, Login, Verify }

/** Page-owned state: never saved/restored and never shared between account/vehicle selections. */
@Stable
internal class PhoneLoginSession(
    private val scope: CoroutineScope,
    val port: PhoneLoginHostPort,
    private val captureIdentity: () -> AppFeatureIdentity,
    private val identityCurrent: (AppFeatureIdentity) -> Boolean,
    private val addToken: suspend (String) -> Unit,
    private val onLoggedIn: () -> Unit,
) {
    var phone by mutableStateOf("")
        private set
    var code by mutableStateOf("")
        private set
    var captcha by mutableStateOf<PhoneLoginCaptcha?>(null)
        private set
    var smsReady by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableStateOf(PhoneLoginProgress.Idle)
        private set
    var feedbackRevision by mutableLongStateOf(0L)
        private set
    private var feedbackCode by mutableStateOf("")
    var feedback: String
        get() = feedbackCode
        private set(value) {
            feedbackCode = value
            if (value.isNotEmpty()) feedbackRevision++
        }
    var resendAt by mutableLongStateOf(0L)
        private set
    private var request: Job? = null
    private var generation by mutableLongStateOf(0L)
    private var pageActive by mutableStateOf(false)
    private var disposed by mutableStateOf(false)
    private var owner: AppFeatureIdentity? = null

    fun setActive(value: Boolean) {
        if (disposed || pageActive == value) return
        pageActive = value
        if (!value) { clear(); phone = "" }
    }
    fun updatePhone(value: String) {
        if (busy) return
        val next = value.filter { it in '0'..'9' }.take(11)
        if (next == phone) return
        clear()
        phone = next
    }
    fun updateCode(value: String) {
        if (busy) return
        code = value.filter { it in '0'..'9' }.take(8)
        feedback = ""
    }
    fun secondsUntilResend(): Int = ((resendAt - port.uptimeMillis()).coerceAtLeast(0L) + 999L)
        .div(1000L).coerceAtMost(60L).toInt()

    fun ownerChanged() {
        val captured = owner ?: return
        // addToken performs its own captured Frame/UID/vehicle checks and advances both epochs on commit.
        // Its successful commit must be allowed to return before the page leaves.
        if (progress != PhoneLoginProgress.Verify && !identityCurrent(captured)) {
            clear()
            feedback = "STALE_RESULT"
        }
    }
    fun cancel() {
        val hadRequest = busy
        val verifying = progress == PhoneLoginProgress.Verify
        invalidate()
        captcha = null
        code = ""
        smsReady = false
        progress = PhoneLoginProgress.Idle
        feedback = when {
            verifying -> "PHONE_LOGIN_SAVE_UNCERTAIN"
            hadRequest -> "PHONE_LOGIN_CANCELLED"
            else -> ""
        }
        // A request may have reached the server. Keep the local send cooldown; never resend on cancel.
    }
    fun dispose() {
        disposed = true
        pageActive = false
        clear()
        phone = ""
    }
    private fun invalidate() {
        generation++
        request?.cancel()
        request = null
        busy = false
    }
    private fun clear() {
        invalidate()
        captcha = null; code = ""; smsReady = false; feedback = ""
        resendAt = 0L; owner = null; progress = PhoneLoginProgress.Idle
    }
    private fun available(): Boolean {
        if (!pageActive || disposed || busy) return false
        if (!port.supported) { feedback = "PHONE_LOGIN_UNSUPPORTED"; return false }
        if (owner?.let { !identityCurrent(it) } == true) {
            clear(); feedback = "STALE_RESULT"; return false
        }
        return true
    }
    private fun begin(stage: PhoneLoginProgress, work: suspend (identity: AppFeatureIdentity, current: () -> Boolean, localCurrent: () -> Boolean) -> Unit) {
        val capturedPhone = phone
        // Keep the same owner across captcha -> SMS -> login, including the interval before recomposition.
        val identity = owner ?: captureIdentity()
        owner = identity
        val run = ++generation
        progress = stage; busy = true; feedback = ""
        val localCurrent = { pageActive && !disposed && run == generation && phone == capturedPhone }
        val current = { localCurrent() && identityCurrent(identity) }
        request = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!current()) throw AppFailure("STALE_RESULT")
                work(identity, current, localCurrent)
            } catch (_: TimeoutCancellationException) {
                if (localCurrent()) feedback = if (progress == PhoneLoginProgress.Verify)
                    "PHONE_LOGIN_SAVE_UNCERTAIN" else "PHONE_LOGIN_TIMEOUT"
            } catch (cancelled: CancellationException) {
                if (localCurrent() && !identityCurrent(identity)) {
                    captcha = null; code = ""; smsReady = false; owner = null
                    feedback = "STALE_RESULT"
                }
                throw cancelled
            }
            catch (failure: AppFailure) {
                if (localCurrent()) feedback = failure.code
            } catch (_: Exception) {
                if (localCurrent()) feedback = when (stage) {
                    PhoneLoginProgress.Captcha -> "PHONE_LOGIN_CAPTCHA_FAILED"
                    PhoneLoginProgress.Sms -> "PHONE_LOGIN_SMS_FAILED"
                    else -> "PHONE_LOGIN_VERIFY_FAILED"
                }
            } finally {
                if (run == generation) { busy = false; request = null; progress = PhoneLoginProgress.Idle }
            }
        }
        request?.start()
    }
    fun fetchCaptcha() {
        if (!available() || secondsUntilResend() > 0) return
        if (!PhoneLoginProtocol.validPhone(phone)) { feedback = "PHONE_LOGIN_PHONE_INVALID"; return }
        captcha = null; smsReady = false; code = ""
        val submitted = phone
        begin(PhoneLoginProgress.Captcha) { identity, current, _ ->
            val picture = withTimeout(20_000) { port.fetchCaptcha(submitted, identity, current) }
            if (!current()) throw AppFailure("STALE_RESULT")
            captcha = picture
        }
    }
    fun sendSms(track: PhoneLoginTrack) {
        val picture = captcha ?: return
        if (!available() || secondsUntilResend() > 0) return
        try { PhoneLoginProtocol.smsBody(phone, picture, track) }
        catch (_: Exception) { feedback = "PHONE_LOGIN_TRACK_INVALID"; return }
        val submitted = phone
        captcha = null; smsReady = false; code = ""
        // A challenge is consumed before dispatch, including timeout and cancellation paths.
        resendAt = port.uptimeMillis() + 60_000L
        begin(PhoneLoginProgress.Sms) { identity, current, _ ->
            withTimeout(20_000) { port.sendSms(submitted, picture, track, identity, current) }
            if (!current()) throw AppFailure("STALE_RESULT")
            smsReady = true
            feedback = "PHONE_LOGIN_SMS_SENT"
        }
    }
    fun login() {
        if (!available() || !smsReady) return
        if (!PhoneLoginProtocol.validCode(code)) { feedback = "PHONE_LOGIN_CODE_INVALID"; return }
        val submittedPhone = phone
        val submittedCode = code
        begin(PhoneLoginProgress.Login) { identity, current, localCurrent ->
            val token = withTimeout(20_000) { port.login(submittedPhone, submittedCode, identity, current) }
            if (!current()) throw AppFailure("STALE_RESULT")
            currentCoroutineContext().ensureActive()
            progress = PhoneLoginProgress.Verify
            // Never save a raw login reply: the shared repository verifies UID and vehicle ownership,
            // rejects stale Frames, and commits transactionally. Cancellation remains the parent Job.
            withTimeout(20_000) { addToken(token) }
            currentCoroutineContext().ensureActive()
            if (localCurrent()) {
                phone = ""; code = ""; smsReady = false; captcha = null
                onLoggedIn()
            }
        }
    }
}

@Composable
internal fun rememberPhoneLoginSession(repository: AppRepository, onLoggedIn: () -> Unit): PhoneLoginSession {
    val port = LocalPhoneLoginHostPort.current
    val scope = rememberCoroutineScope()
    val latestDone by rememberUpdatedState(onLoggedIn)
    val session = remember(repository, port, scope) {
        PhoneLoginSession(scope, port, repository::captureFeatureIdentity, repository::featureIdentityCurrent,
            { token -> repository.addToken(token) }, { latestDone() })
    }
    val state by repository.state.collectAsState()
    LaunchedEffect(session, state.accountEpoch, state.vehicleEpoch) { session.ownerChanged() }
    DisposableEffect(session) { onDispose { session.dispose() } }
    return session
}
