package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.getString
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
    val registerBack = LocalRideBackHandler.current
    val phoneLogin = rememberPhoneLoginSession(repository) { registerBack(null); onBack() }
    SideEffect { phoneLogin.setActive(tab == 1) }
    val snackbar = remember { SnackbarHostState() }
    val phoneFeedback = phoneLogin.feedback
    LaunchedEffect(phoneLogin, tab, phoneLogin.feedbackRevision, phoneFeedback) {
        if (tab == 1 && phoneFeedback.isNotEmpty()) {
            snackbar.showSnackbar(getString(phoneLoginFeedbackText(phoneFeedback)))
        }
    }
    val scope = rememberCoroutineScope()
    val unavailable = stringResource(Res.string.secondary_unavailable)
    fun unsupported(action: String) {
        if (onUnsupported != null) onUnsupported(action)
        else scope.launch { snackbar.showSnackbar(unavailable) }
    }
    fun leave() {
        task.cancel(); phoneLogin.setActive(false); token = ""
        registerBack(null)
        onBack()
    }
    val latestLeave by rememberUpdatedState(::leave)
    DisposableEffect(registerBack) {
        registerBack { latestLeave() }
        onDispose { registerBack(null) }
    }
    CouiPage(
        title = stringResource(Res.string.secondary_coui_add_account),
        onBack = ::leave,
        snackbarHostState = snackbar,
        topBarBottomContent = {
            SegmentButton(
                items = listOf(stringResource(Res.string.secondary_coui_login_token), stringResource(Res.string.secondary_coui_login_phone)),
                selectedIndex = tab,
                onSelectedIndexChange = { if (tab != it) { task.cancel(); phoneLogin.setActive(it == 1); tab = it } },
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
                            registerBack(null)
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
                DashboardCardVisibility(task.busy) { active ->
                    AndroidSecondaryAuthNotice(active, onCancel = task::cancel)
                }
            }
            item(key = "capture_entry") {
                DashboardCardVisibility(onCapture != null) { active ->
                    if (active) Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                        CardListGroup { item {
                            BasicComponent(
                                title = stringResource(Res.string.secondary_ccap_title),
                                summary = stringResource(Res.string.secondary_ccap_summary),
                                onClick = { task.cancel(); if (onCapture != null) onCapture() else unsupported("capture") },
                            )
                        } }
                    }
                }
            }
        } else {
            item(key = "phone_section") {
                PhoneLoginForm(phoneLogin)
            }
        }
        item(key = "add_account_tail") { Column(Modifier.fillMaxWidth()) {} }
    }
}


@Composable
private fun AndroidSecondaryAuthNotice(busy: Boolean, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Text(
            stringResource(if (busy) Res.string.secondary_cauth_verifying else Res.string.secondary_cauth_idle_hint),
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
