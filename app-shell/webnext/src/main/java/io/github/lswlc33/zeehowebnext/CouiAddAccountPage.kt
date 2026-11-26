package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.InputView
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.TabRowWithContour
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.launch

/**
 * 「添加账号」页（原版 credentialFlow 的 add 流程）。
 *
 * 两种登录方式用 TabRowWithContour 切换：
 *  · token 登录：粘贴 token / 登录信息 → 验证并保存；
 *  · 手机号登录：手机号 → 拼图验证 → 短信验证码 → 登录并验证。
 * 原来的「登录与账号」整页已移除：账号的选中/删除在 APP 设置面板里，本页只负责「加一个账号」。
 */
@Composable
fun CouiAddAccountPage(
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onCapture: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(CouiAuthProgress.VERIFYING) }
    var request by remember { mutableStateOf<Job?>(null) }
    var generation by remember { mutableStateOf(0L) }
    fun cancelValidation() {
        generation += 1
        request?.cancel()
        request = null
        busy = false
        feedback = null
    }
    fun leave() { cancelValidation(); onBack() }
    DisposableEffect(Unit) { onDispose { generation += 1; request?.cancel() } }
    // 工具栏返回、系统返回、切页签和抓包入口都先使当前验证失效。
    BackHandler(enabled = busy) { leave() }
    val failed = stringResource(R.string.coui_request_failed)

    CouiPage(
        title = stringResource(R.string.coui_add_account),
        onBack = ::leave,
        modifier = modifier,
        snackbarHostState = snackbar,
        topBarBottomContent = {
            // 两种登录方式：token / 手机号（原版 setCredentialMethod 的两个值）。
            TabRowWithContour(
                tabs = listOf(stringResource(R.string.coui_login_token), stringResource(R.string.coui_login_phone)),
                selectedTabIndex = tab,
                onTabSelected = { if (tab != it) { cancelValidation(); tab = it } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 10.dp),
            )
        },
    ) {
        if (tab == 0) {
            // token 输入：直接用 COUI InputView（本身就是卡片样式），外面不再套 Card，
            // 避免双层卡片。title 是卡片内上方标题，label 是输入框内的占位提示。
            item(key = "token_input") {
                InputView(
                    value = token,
                    onValueChange = { token = it; feedback = null },
                    title = stringResource(R.string.coui_token_title),
                    label = stringResource(R.string.coui_token_placeholder),
                    enabled = !busy,
                    showPasswordToggle = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                )
            }
            item(key = "token_hint") {
                Text(
                    stringResource(R.string.coui_token_hint),
                    style = COUITheme.textStyles.bodyS,
                    color = COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 16.dp),
                )
            }
            // 主操作：整宽 LoadingButton（primary 配色），加载时换成「正在验证…」。
            item(key = "token_save") {
                LoadingButton(
                    text = stringResource(R.string.coui_verify_save),
                    onClick = {
                        if (busy) return@LoadingButton
                        val text = token
                        val run = ++generation
                        // 同步占用提交入口，下一次点击不会趁协程尚未调度再次提交。
                        busy = true
                        feedback = null
                        progress = CouiAuthProgress.VERIFYING
                        request = scope.launch {
                            try {
                                withTimeout(20_000) {
                                    repository.addToken(text, isCurrent = { run == generation }, onProgress = {
                                        if (run == generation) progress = it
                                    })
                                }
                                if (run == generation) { token = ""; onBack() }
                            } catch (timeout: TimeoutCancellationException) {
                                if (run == generation) {
                                    busy = false
                                    if (progress == CouiAuthProgress.SAVED) { token = ""; onBack() }
                                    else feedback = context.getString(
                                        if (progress == CouiAuthProgress.SAVING) R.string.cauth_save_timeout else R.string.cauth_timeout,
                                    )
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                if (run == generation) {
                                    busy = false
                                    feedback = context.authFeedback(error, failed)
                                }
                            } finally {
                                if (run == generation) { busy = false; request = null }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    isLoading = busy,
                    loadingText = stringResource(progress.authMessage()),
                    // 加载态由 isLoading 负责吞掉点击（LoadingButton 内部就是这样），
                    // enabled 不跟着 busy 走，否则加载时颜色会掉成禁用灰、看不到主按钮质感。
                    enabled = busy || token.isNotBlank(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            item(key = "token_progress") {
                AuthValidationNotice(busy, progress, onCancel = ::cancelValidation, feedback = feedback)
            }
            // 抓包获取 token：原版与「粘贴 token」并列的入口，不是第三种登录方式。
            item(key = "capture_entry") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            BasicComponent(
                                title = stringResource(R.string.ccap_title),
                                summary = stringResource(R.string.ccap_summary),
                                onClick = { cancelValidation(); onCapture() },
                            )
                        }
                    }
                }
            }
        } else {
            // 手机号登录的表单/验证码/提交都在这个 section 里（与旧页同一套请求与校验）。
            item(key = "phone_section") {
                key(generation) {
                    val pageGeneration = generation
                    PhoneLoginSection(
                        repository = repository,
                        snackbar = snackbar,
                        onLoggedIn = ::leave,
                        isPageCurrent = { generation == pageGeneration },
                    )
                }
            }
        }
        item(key = "add_account_tail") { Column(Modifier.fillMaxWidth()) {} }
    }
}

/** 页内小节标题（两页共用）。 */
@Composable
internal fun AddAccountSectionTitle(text: String) {
    Text(
        text,
        style = COUITheme.textStyles.bodyS,
        color = COUITheme.colorScheme.labelSecondary,
        modifier = Modifier.padding(horizontal = 32.dp).padding(bottom = 12.dp),
    )
}

@Suppress("unused")
private val unusedSpacing = Arrangement.Top

/** 使用资源 ID 表示阶段，语言切换时不会保留旧语言文案。 */
internal fun CouiAuthProgress.authMessage(): Int = when (this) {
    CouiAuthProgress.CAPTCHA -> R.string.cauth_captcha
    CouiAuthProgress.SMS -> R.string.cauth_sms
    CouiAuthProgress.LOGIN -> R.string.cauth_login
    CouiAuthProgress.VERIFYING -> R.string.cauth_verifying
    CouiAuthProgress.IDENTITY -> R.string.cauth_identity
    CouiAuthProgress.VEHICLES -> R.string.cauth_vehicles
    CouiAuthProgress.NAME -> R.string.cauth_name
    CouiAuthProgress.SAVING -> R.string.cauth_saving
    CouiAuthProgress.SAVED -> R.string.cauth_saved
}

internal fun Context.authFeedback(error: Exception, fallback: String): String =
    if (error is CouiAuthRequestException) getString(error.messageId)
    else error.message?.takeIf(String::isNotBlank) ?: fallback

@Composable
internal fun AuthValidationNotice(busy: Boolean, progress: CouiAuthProgress, onCancel: () -> Unit,
    phoneLogin: Boolean = false, feedback: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        Text(
            if (!busy && feedback != null) feedback else stringResource(if (busy) progress.authMessage()
                else if (phoneLogin) R.string.cauth_phone_idle_hint else R.string.cauth_idle_hint),
            style = COUITheme.textStyles.bodyS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
        )
        if (busy) {
            Text(stringResource(if (phoneLogin) R.string.cauth_phone_cancel_hint else R.string.cauth_cancel_hint), style = COUITheme.textStyles.bodyS,
                color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
            Button(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.cauth_cancel))
            }
        }
    }
}
