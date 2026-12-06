package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.stringResource

/** Visual tree from Android CouiAddAccountPage; unavailable host actions remain visible. */
@Composable
internal fun AndroidSecondaryAddAccountPage(
    repository: AppRepository,
    onBack: () -> Unit,
    onCapture: (() -> Unit)? = null,
    onUnsupported: ((String) -> Unit)? = null,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var token by remember { mutableStateOf("") }
    val task = rememberUiTask()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(Res.string.secondary_unavailable)
    fun unsupported(action: String) {
        if (onUnsupported != null) onUnsupported(action)
        else scope.launch { snackbar.showSnackbar(unavailable) }
    }
    fun leave() { task.cancel(); token = ""; onBack() }
    CouiPage(
        title = stringResource(Res.string.secondary_coui_add_account),
        onBack = ::leave,
        snackbarHostState = snackbar,
        topBarBottomContent = {
            TabRowWithContour(
                tabs = listOf(stringResource(Res.string.secondary_coui_login_token), stringResource(Res.string.secondary_coui_login_phone)),
                selectedTabIndex = tab,
                onTabSelected = { if (tab != it) { task.cancel(); tab = it } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp),
            )
        },
    ) {
        if (tab == 0) {
            item(key = "token_input") {
                InputView(
                    value = token,
                    onValueChange = { token = it },
                    title = stringResource(Res.string.secondary_coui_token_title),
                    label = stringResource(Res.string.secondary_coui_token_placeholder),
                    enabled = !task.busy,
                    maxCount = 16_384,
                    showPasswordToggle = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                )
            }
            item(key = "token_hint") {
                Text(
                    stringResource(Res.string.secondary_coui_token_hint),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp),
                )
            }
            item(key = "token_save") {
                LoadingButton(
                    text = stringResource(Res.string.secondary_coui_verify_save),
                    onClick = {
                        val submitted = token
                        task.run {
                            withTimeout(20_000) { repository.addToken(submitted) }
                            token = ""
                            onBack()
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    isLoading = task.busy,
                    loadingText = stringResource(Res.string.secondary_cauth_verifying),
                    enabled = task.busy || token.isNotBlank(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            item(key = "token_progress") {
                AndroidSecondaryAuthNotice(task.busy, task.error, onCancel = task::cancel)
            }
            item(key = "capture_entry") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup { item {
                        BasicComponent(
                            title = stringResource(Res.string.secondary_ccap_title),
                            summary = stringResource(Res.string.secondary_ccap_summary),
                            onClick = { task.cancel(); if (onCapture != null) onCapture() else unsupported("capture") },
                        )
                    } }
                }
            }
        } else {
            item(key = "phone_section") {
                AndroidSecondaryPhoneLoginSection(onGetCaptcha = { unsupported("phone_login") })
            }
        }
        item(key = "add_account_tail") { Column(Modifier.fillMaxWidth()) {} }
    }
}

/** The Android initial phone-login state. No synthetic captcha or SMS success is manufactured. */
@Composable
private fun AndroidSecondaryPhoneLoginSection(onGetCaptcha: (String) -> Unit) {
    var phone by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(Res.string.secondary_cat_login_notice),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp),
        )
        InputView(
            value = phone,
            onValueChange = { phone = it.filter(Char::isDigit).take(11) },
            title = stringResource(Res.string.secondary_cat_phone_title),
            label = stringResource(Res.string.secondary_cat_phone_placeholder),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        )
        LoadingButton(
            text = stringResource(Res.string.secondary_cat_captcha_get),
            onClick = { onGetCaptcha(phone) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            isLoading = false,
            loadingText = stringResource(Res.string.secondary_cat_sending),
            enabled = true,
            colors = ButtonDefaults.textButtonColorsPrimary(),
        )
        AndroidSecondaryAuthNotice(false, "", onCancel = {}, phoneLogin = true)
    }
}

@Composable
private fun AndroidSecondaryAuthNotice(busy: Boolean, error: String, onCancel: () -> Unit, phoneLogin: Boolean = false) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Text(
            stringResource(if (error.isNotBlank()) errorResource(error) else if (busy) Res.string.secondary_cauth_verifying
                else if (phoneLogin) Res.string.secondary_cauth_phone_idle_hint else Res.string.secondary_cauth_idle_hint),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
        )
        if (busy) {
            Text(
                stringResource(Res.string.secondary_cauth_cancel_hint),
                style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
            Button(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(Res.string.secondary_cauth_cancel))
            }
        }
    }
}
