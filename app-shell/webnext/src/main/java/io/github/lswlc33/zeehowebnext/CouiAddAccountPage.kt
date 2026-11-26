package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    val failed = stringResource(R.string.coui_request_failed)

    CouiPage(
        title = stringResource(R.string.coui_add_account),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        topBarBottomContent = {
            // 两种登录方式：token / 手机号（原版 setCredentialMethod 的两个值）。
            TabRowWithContour(
                tabs = listOf(stringResource(R.string.coui_login_token), stringResource(R.string.coui_login_phone)),
                selectedTabIndex = tab,
                onTabSelected = { tab = it },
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
                    onValueChange = { token = it },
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
                        val text = token
                        scope.launch {
                            busy = true
                            try {
                                repository.addToken(text)
                                token = ""
                                snackbar.showSnackbar(context.getString(R.string.cat_login_success))
                                onBack()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                snackbar.showSnackbar(error.message?.takeIf { it.isNotBlank() } ?: failed)
                            } finally {
                                busy = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    isLoading = busy,
                    loadingText = stringResource(R.string.coui_verifying),
                    // 加载态由 isLoading 负责吞掉点击（LoadingButton 内部就是这样），
                    // enabled 不跟着 busy 走，否则加载时颜色会掉成禁用灰、看不到主按钮质感。
                    enabled = busy || token.isNotBlank(),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                )
            }
            // 抓包获取 token：原版与「粘贴 token」并列的入口，不是第三种登录方式。
            item(key = "capture_entry") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                    CardListGroup {
                        item {
                            BasicComponent(
                                title = stringResource(R.string.ccap_title),
                                summary = stringResource(R.string.ccap_summary),
                                onClick = onCapture,
                            )
                        }
                    }
                }
            }
        } else {
            // 手机号登录的表单/验证码/提交都在这个 section 里（与旧页同一套请求与校验）。
            item(key = "phone_section") {
                PhoneLoginSection(
                    repository = repository,
                    snackbar = snackbar,
                    onLoggedIn = onBack,
                )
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
