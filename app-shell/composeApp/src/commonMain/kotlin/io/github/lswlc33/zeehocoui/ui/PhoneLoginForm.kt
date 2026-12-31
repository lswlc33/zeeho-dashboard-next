package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Visual tree and content from the native PhoneLoginSection; state lives above the lazy page item. */
@Composable
internal fun PhoneLoginForm(session: PhoneLoginSession, modifier: Modifier = Modifier) {
    var remaining by remember(session) { mutableIntStateOf(session.secondsUntilResend()) }
    LaunchedEffect(session, session.resendAt) {
        do {
            remaining = session.secondsUntilResend()
            if (remaining > 0) delay(1_000)
        } while (remaining > 0)
    }
    val sending = session.busy && session.progress in setOf(PhoneLoginProgress.Captcha, PhoneLoginProgress.Sms)
    val loggingIn = session.busy && session.progress in setOf(PhoneLoginProgress.Login, PhoneLoginProgress.Verify)
    Column(modifier.fillMaxWidth()) {
        Text(stringResource(Res.string.secondary_cat_login_notice), style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp))
        InputView(value = session.phone, onValueChange = session::updatePhone,
            title = stringResource(Res.string.secondary_cat_phone_title),
            label = stringResource(Res.string.secondary_cat_phone_placeholder),
            enabled = !session.busy, maxCount = 11,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp))
        LoadingButton(
            text = when {
                remaining > 0 -> stringResource(Res.string.phone_login_resend_countdown, remaining)
                session.captcha != null -> stringResource(Res.string.phone_login_captcha_refresh)
                session.smsReady -> stringResource(Res.string.phone_login_resend)
                else -> stringResource(Res.string.secondary_cat_captcha_get)
            },
            onClick = session::fetchCaptcha,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            isLoading = sending, loadingText = stringResource(phoneLoginProgressText(session.progress)),
            enabled = sending || (!session.busy && remaining == 0), colors = ButtonDefaults.textButtonColorsPrimary(),
        )
        session.captcha?.let { picture ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text(stringResource(Res.string.phone_login_captcha_hint), style = COUITheme.textStyles.bodyS)
                    Spacer(Modifier.height(12.dp))
                    PhoneLoginCaptchaWidget(picture, session.port, !session.busy, session::sendSms)
                }
            }
        }
        if (session.smsReady) {
            InputView(value = session.code, onValueChange = session::updateCode,
                title = stringResource(Res.string.phone_login_sms_code), label = stringResource(Res.string.phone_login_sms_placeholder),
                enabled = !session.busy, maxCount = 8, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp))
            LoadingButton(text = stringResource(Res.string.phone_login_submit), onClick = session::login,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                isLoading = loggingIn, loadingText = stringResource(phoneLoginProgressText(session.progress)),
                enabled = session.code.length >= 4, colors = ButtonDefaults.textButtonColorsPrimary())
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp).padding(bottom = 16.dp)) {
            Text(stringResource(if (session.feedback == "PHONE_LOGIN_SAVE_UNCERTAIN") Res.string.phone_login_save_uncertain
                else if (session.busy) phoneLoginProgressText(session.progress) else Res.string.secondary_cauth_phone_idle_hint),
                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            if (session.busy) {
                Spacer(Modifier.height(8.dp))
                Text(stringResource(Res.string.phone_login_cancel_hint), style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary)
                Spacer(Modifier.height(8.dp))
                Button(onClick = session::cancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.secondary_cauth_cancel))
                }
            }
        }
    }
}

private fun phoneLoginProgressText(progress: PhoneLoginProgress): StringResource = when (progress) {
    PhoneLoginProgress.Captcha -> Res.string.phone_login_loading_captcha
    PhoneLoginProgress.Sms -> Res.string.phone_login_sending_sms
    PhoneLoginProgress.Login -> Res.string.phone_login_logging_in
    PhoneLoginProgress.Verify -> Res.string.phone_login_verifying
    PhoneLoginProgress.Idle -> Res.string.secondary_cat_sending
}

internal fun phoneLoginFeedbackText(code: String): StringResource = when (code) {
    "PHONE_LOGIN_PHONE_INVALID" -> Res.string.phone_login_phone_invalid
    "PHONE_LOGIN_CODE_INVALID" -> Res.string.phone_login_code_invalid
    "PHONE_LOGIN_CAPTCHA_FAILED", "PHONE_LOGIN_RESPONSE_INVALID" -> Res.string.phone_login_captcha_failed
    "PHONE_LOGIN_TRACK_INVALID" -> Res.string.phone_login_track_invalid
    "PHONE_LOGIN_SMS_SENT" -> Res.string.phone_login_sms_sent
    "PHONE_LOGIN_SMS_FAILED" -> Res.string.phone_login_sms_failed
    "PHONE_LOGIN_LOGIN_FAILED" -> Res.string.phone_login_login_failed
    "PHONE_LOGIN_NO_TOKEN" -> Res.string.phone_login_no_token
    "PHONE_LOGIN_VERIFY_FAILED" -> Res.string.phone_login_verify_failed
    "PHONE_LOGIN_TIMEOUT" -> Res.string.phone_login_timeout
    "PHONE_LOGIN_SAVE_UNCERTAIN" -> Res.string.phone_login_save_uncertain
    "PHONE_LOGIN_CANCELLED" -> Res.string.phone_login_cancelled
    "PHONE_LOGIN_UNSUPPORTED" -> Res.string.phone_login_unavailable
    else -> errorResource(code)
}
