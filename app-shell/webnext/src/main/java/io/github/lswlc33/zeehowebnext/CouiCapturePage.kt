package io.github.lswlc33.zeehowebnext

import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.InputView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 「抓取登录信息」的原生页。
 *
 * 底层能力沿用旧壳那条链路，这里**不重写抓包逻辑**，只把旧网页弹层换成 COUI 页面：
 *
 * - `AutoCaptureService`：前台 VpnService 载体，内部用 `TunCapture` + `CaptureProxy`
 *   （TLS 中间人/明文解析）去抓 h5.zeehoev.com 的 baseInfo，抓到后写 `NativeStore`。
 * - `NativeStore.setCaptureState/captureJson/clearCapture`：状态与结果（token 只在本地，不落日志）。
 * - `CaptureLog.read/clear`：诊断日志（不含 token 原文），页面的「已观察请求 / 抓到几条」
 *   就是从这份日志里数出来的。
 *
 * 为什么页面直接用这些类、而不是调 `CaptureProxy.start()`：`CaptureProxy` 只有一个
 * 「本地代理端口」入口，端口要靠 `VpnService.Builder.setHttpProxy` 才会被流量用到，
 * 而实测官方 App 的 WebView 不认系统代理——真正能抓到东西的是 TUN 模式
 * （`TunCapture` 里把 h5 的 IP 路由进隧道，再交给 `CaptureProxy.mitmSocket`）。
 * 所以页面启动的是 VPN 服务，不是裸代理。VPN 授权必须由 Activity 发起，
 * 这里用 `rememberLauncherForActivityResult` 拿结果，和旧壳的 `onActivityResult` 语义一致。
 */
@Composable
fun CouiCapturePage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val repoState by repository.state.collectAsState()

    var snapshot by remember { mutableStateOf(CaptureSnapshot()) }
    var counters by remember { mutableStateOf(CaptureCounters()) }
    // 系统授权弹窗开着的时候锁住按钮，避免连点两轮抓到同一份 token。
    var starting by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var imported by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    var diag by remember { mutableStateOf<String?>(null) }

    // 文案先取出来：下面几个本地函数不是 @Composable，不能在里面调 stringResource。
    val noneText = stringResource(R.string.ccap_none)
    val importFailed = stringResource(R.string.ccap_import_failed)
    val startedText = stringResource(R.string.ccap_started)
    val stoppedText = stringResource(R.string.ccap_stopped)
    val deniedText = stringResource(R.string.ccap_vpn_denied)
    val vpnUnavailableText = stringResource(R.string.ccap_vpn_unavailable)
    val notInstalledText = stringResource(R.string.ccap_not_installed)
    val copiedText = stringResource(R.string.ccap_diag_copied)
    val diagEmptyText = stringResource(R.string.ccap_diag_empty)

    /** 授权到手后真正起 VPN：先清上一轮诊断日志，再把状态写成 waiting（服务自己会再写一次）。 */
    fun beginCapture() {
        runCatching { CaptureLog.begin(context, "coui capture start") }
        NativeStore.setCaptureState(context, "waiting", null)
        AutoCaptureService.start(context)
    }

    // VPN 授权结果：旧壳走 onActivityResult(REQ_VPN)，这里用 launcher 等价承接。
    val vpnConsent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        starting = false
        if (result.resultCode == Activity.RESULT_OK) {
            NativeStore.setCaptureState(context, "ready", null)
            beginCapture()
            scope.launch { snackbar.showSnackbar(startedText) }
        } else {
            NativeStore.setCaptureState(context, "denied", deniedText)
            scope.launch { snackbar.showSnackbar(deniedText) }
        }
    }

    /** 开始抓包：没授权就先弹系统 VPN 授权，已授权则直接起服务。 */
    fun requestCapture() {
        if (starting) return
        starting = true
        // VpnService.prepare 返回 null 表示已有授权；非 null 必须交给 Activity 去启动。
        // 注意：异常 ≠ 已授权。旧写法用 getOrNull() 把两者混在一起，
        // 真异常时会绕过系统授权直接启服务，随后只报一句含糊的启动失败。
        val prep = try { VpnService.prepare(context) } catch (_: Exception) {
            starting = false
            NativeStore.setCaptureState(context, "error", vpnUnavailableText)
            scope.launch { snackbar.showSnackbar(vpnUnavailableText) }
            return
        }
        if (prep == null) {
            beginCapture()
            starting = false
            scope.launch { snackbar.showSnackbar(startedText) }
        } else {
            val launched = runCatching { vpnConsent.launch(prep) }.isSuccess
            if (!launched) {
                starting = false
                NativeStore.setCaptureState(context, "error", vpnUnavailableText)
                scope.launch { snackbar.showSnackbar(vpnUnavailableText) }
            }
        }
    }

    /** 停止抓包：与壳里的 postStopCapture 一样——先停服务，再把手动状态落回 idle。 */
    fun stopCapture() {
        // 只有确实停下来了才写 idle：旧实现无条件写 idle，服务其实还在抓 token，
        // 界面却说已停止（用户会以为不会再抓）。
        val stopped = runCatching {
            if (AutoCaptureService.isRunning()) AutoCaptureService.stop(context)
            !AutoCaptureService.isRunning()
        }.getOrDefault(false)
        if (stopped) {
            NativeStore.setCaptureState(context, "idle", null)
            scope.launch { snackbar.showSnackbar(stoppedText) }
        } else {
            NativeStore.setCaptureState(context, "error", context.getString(R.string.ccap_stop_failed))
            scope.launch { snackbar.showSnackbar(context.getString(R.string.ccap_stop_failed)) }
        }
    }

    fun openOfficialApp() {
        val intent = context.packageManager.getLaunchIntentForPackage("com.cfmoto")
        if (intent == null) {
            scope.launch { snackbar.showSnackbar(notInstalledText) }
            return
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isFailure) {
            scope.launch { snackbar.showSnackbar(notInstalledText) }
        }
    }

    fun openVpnSettings() {
        // 各家 ROM 不一定有 VPN_SETTINGS，退到系统设置首页，别让按钮点了没反应。
        val candidates = listOf(Intent("android.settings.VPN_SETTINGS"), Intent(Settings.ACTION_SETTINGS))
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }

    fun importToken(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || importing) return
        scope.launch {
            importing = true
            try {
                // addToken 内部会走 CouiCredentials.extractToken 解析（完整地址也能识别），
                // 再验证 token 有效后才落库并切换账号。
                repository.addToken(text)
                // 用掉之后清掉抓取结果，避免下次开页又弹一次同样的 token。
                withContext(Dispatchers.IO) { NativeStore.clearCapture(context) }
                imported = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                snackbar.showSnackbar(error.message?.takeIf { it.isNotBlank() } ?: importFailed)
            } finally {
                importing = false
            }
        }
    }

    fun copyDiag(text: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Zeeho capture diag", text))
        }
        scope.launch { snackbar.showSnackbar(copiedText) }
    }

    // 状态轮询：NativeStore 只是个 SharedPreferences 快照，读起来很便宜；
    // 计数要读诊断日志文件（最多 96KB），所以每三轮才读一次。
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            snapshot = withContext(Dispatchers.IO) { readCaptureSnapshot(context) }
            if (tick % 3 == 0) counters = withContext(Dispatchers.IO) { readCaptureCounters(context) }
            tick++
            delay(1_000)
        }
    }

    val phaseText = stringResource(
        when {
            snapshot.running || snapshot.state == "waiting" -> R.string.ccap_state_running
            snapshot.state == "vpn" -> R.string.ccap_state_authorizing
            snapshot.state == "ready" -> R.string.ccap_state_ready
            snapshot.state == "success" -> R.string.ccap_state_success
            snapshot.state == "error" -> R.string.ccap_state_error
            snapshot.state == "denied" -> R.string.ccap_state_denied
            snapshot.state == "manual" -> R.string.ccap_state_manual
            else -> R.string.ccap_state_idle
        }
    )
    val busy = starting || importing
    val canStart = !busy && !snapshot.running && snapshot.state != "vpn" && snapshot.state != "waiting"
    val canStop = snapshot.running || snapshot.state == "vpn" || snapshot.state == "ready" || snapshot.state == "waiting"
    // token 打码后的展示文本；抓不到时给一个占位符，界面不会被空串撑塌。
    val tokenSummary = if (snapshot.token.isEmpty()) noneText
    else maskCaptureToken(snapshot.token) + "\n" + stringResource(R.string.ccap_token_masked_hint)

    CouiPage(
        title = stringResource(R.string.ccap_title),
        onBack = onBack,
        modifier = modifier,
        snackbarHostState = snackbar,
        overlays = {
            // 导入成功后给一次明确反馈，确认后返回（返回时列表页已经能看到新账号）。
            CouiOverlayDialog(
                show = imported,
                title = stringResource(R.string.ccap_imported_title),
                summary = stringResource(R.string.ccap_imported_summary),
                onDismissRequest = { imported = false; onBack() },
            ) {
                DialogButtonBar(
                    negative = null,
                    positive = DialogButtonBarAction(stringResource(R.string.coui_confirm), recommended = true, onClick = { imported = false; onBack() }),
                    neutral = null,
                )
            }
            // 诊断日志只看不改行为：日志里没有 token 原文，可以安心复制给开发者。
            CouiOverlayDialog(
                show = diag != null,
                title = stringResource(R.string.ccap_diag),
                onDismissRequest = { diag = null },
                customContent = {
                    Column(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                            SelectionContainer {
                                Text(
                                    diag.orEmpty().ifBlank { diagEmptyText },
                                    style = COUITheme.textStyles.bodyS,
                                    color = COUITheme.colorScheme.labelSecondary,
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                            Button(
                                onClick = {
                                    runCatching { CaptureLog.clear(context) }
                                    diag = diagEmptyText
                                },
                                colors = ButtonDefaults.buttonColorsPrimary(),
                            ) { Text(stringResource(R.string.ccap_diag_clear)) }
                        }
                    }
                },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.coui_cancel), onClick = { diag = null }),
                    positive = DialogButtonBarAction(stringResource(R.string.ccap_diag_copy), recommended = true, onClick = { copyDiag(diag.orEmpty()) }),
                )
            }
        },
    ) {
        // 版式照原版抓取指引：先一句原理说明，然后 1→2→3→4 四步，每步一张卡、一颗整宽按钮。
        // 与网页的差别只有一处：状态徽标是真实轮询来的（原版也是），进度条/日志改为可选入口。

        // 原理说明（原版 .note）。
        item(key = "intro") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(COUIIcons.Info, null, Modifier.size(18.dp), tint = COUITheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.ccap_intro),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                }
            }
        }

        // 步骤 1：打开极核 App，进入「我的」。
        item(key = "step1") {
            CaptureStepCard(index = 1, title = stringResource(R.string.ccap_step1_title)) {
                LoadingButton(
                    text = stringResource(R.string.ccap_open_app),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { openOfficialApp() },
                )
            }
        }

        // 步骤 2：开 VPN，在极核里点「签到」。按钮文案随真实状态变化（原版 cpPoll 的口径）。
        item(key = "step2") {
            CaptureStepCard(
                index = 2,
                title = stringResource(R.string.ccap_step2_title),
                // 状态徽标：等待授权 / 已授权 / 已开启 / 正在关闭 / 未开启。
                badge = phaseText,
                badgeOk = snapshot.running || snapshot.state == "ready" || snapshot.state == "waiting",
                hint = stringResource(R.string.ccap_step2_hint),
                // 失败原因必须上屏（原版 #cpErr）。
                error = snapshot.error.takeIf {
                    it.isNotBlank() && (snapshot.state == "error" || snapshot.state == "denied")
                },
            ) {
                LoadingButton(
                    text = when (snapshot.state) {
                        "vpn" -> stringResource(R.string.ccap_btn_allow_vpn)
                        "ready", "waiting" -> stringResource(R.string.ccap_btn_go_signin)
                        "manual", "success", "error", "denied" -> stringResource(R.string.ccap_restart)
                        else -> stringResource(R.string.ccap_btn_start_vpn)
                    },
                    isLoading = starting,
                    colors = if (snapshot.state == "ready" || snapshot.state == "waiting")
                        ButtonDefaults.textButtonColors() else ButtonDefaults.textButtonColorsPrimary(),
                    enabled = canStart || snapshot.state == "ready" || snapshot.state == "waiting",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        // 已授权/已开启时这一颗等于「打开极核去签到」，与网页 cpStart 的分支一致。
                        if (snapshot.state == "ready" || snapshot.state == "waiting") openOfficialApp()
                        else requestCapture()
                    },
                )
                if (canStop) {
                    LoadingButton(
                        text = stringResource(R.string.ccap_stop),
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        onClick = { stopCapture() },
                    )
                }
                if (snapshot.running && counters.requests > 0) {
                    Text(
                        stringResource(R.string.ccap_seen_requests, counters.requests),
                        style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        // 步骤 3：粘贴地址。原版是一个 textarea + 识别状态 + 「使用新抓到的」按钮。
        item(key = "step3") {
            CaptureStepCard(
                index = 3,
                title = stringResource(R.string.ccap_step3_title),
                hint = stringResource(R.string.ccap_step3_hint),
            ) {
                InputView(
                    value = pasted,
                    onValueChange = { pasted = it },
                    title = stringResource(R.string.ccap_paste_title),
                    label = stringResource(R.string.ccap_paste_placeholder),
                    enabled = !importing,
                    singleLine = false,
                    maxLines = 4,
                    showClearButton = true,
                )
                // 识别结果（原版 #cpParse）：识别到就报尾号，没识别到就提示检查内容。
                val parsedToken = remember(pasted) { CouiCredentials.extractToken(pasted) }
                Text(
                    text = when {
                        parsedToken != null -> stringResource(R.string.ccap_parsed, parsedToken.takeLast(4))
                        pasted.isNotBlank() -> stringResource(R.string.ccap_parse_failed)
                        else -> stringResource(R.string.ccap_parse_idle)
                    },
                    style = COUITheme.textStyles.bodyXS,
                    color = if (parsedToken != null) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
                // 自动抓到了就一键填进输入框（原版「使用新抓到的 token」）。
                if (snapshot.token.isNotEmpty() && snapshot.token != parsedToken) {
                    SmallSecondaryButton(
                        text = stringResource(R.string.ccap_use_new, snapshot.token.takeLast(4)),
                        onClick = { pasted = snapshot.token },
                    )
                }
            }
        }

        // 步骤 4：确认并验证 token。成功后自动导入为账号并返回。
        item(key = "step4") {
            CaptureStepCard(
                index = 4,
                title = stringResource(R.string.ccap_step4_title),
                hint = stringResource(R.string.ccap_step4_hint),
            ) {
                val target = remember(pasted, snapshot.token) {
                    CouiCredentials.extractToken(pasted) ?: snapshot.token.takeIf { pasted.isBlank() }
                }
                LoadingButton(
                    text = stringResource(R.string.ccap_confirm),
                    isLoading = importing,
                    loadingText = stringResource(R.string.ccap_importing),
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    enabled = target != null && !importing && !repoState.busy,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { target?.let { importToken(it) } },
                )
                // 抓到的 token 打码预览（原版把 token 放进输入框；COUI 里单独一行更清楚，也避免误改）。
                if (snapshot.token.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.ccap_captured_masked, maskCaptureToken(snapshot.token)),
                        style = COUITheme.textStyles.bodyXS,
                        color = COUITheme.colorScheme.labelSecondary,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }

        // 原理与 VPN 说明（原版 .note 的补充说明）。
        item(key = "how") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.ccap_how_title),
                            summary = stringResource(R.string.ccap_how_body),
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.ccap_vpn_settings),
                            summary = stringResource(R.string.ccap_vpn_settings_hint),
                            onClick = { openVpnSettings() },
                        )
                    }
                }
            }
        }

        // 诊断日志入口（不含 token 原文，便于反馈问题）。
        item(key = "diag") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.ccap_diag_view),
                            summary = stringResource(R.string.ccap_diag_hint),
                            onClick = { scope.launch { diag = withContext(Dispatchers.IO) { runCatching { CaptureLog.read(context) }.getOrDefault("") } } },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 抓取步骤卡：序号 + 标题（+ 可选状态徽标）+ 说明 + 内容。
 *
 * 序号用圆形主题色底衬托，一眼能看出「第几步」，与网页上的「1. / 2. / 3.」一致。
 */
@Composable
private fun CaptureStepCard(
    index: Int,
    title: String,
    badge: String? = null,
    badgeOk: Boolean = false,
    hint: String? = null,
    error: String? = null,
    content: @Composable () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier.size(22.dp).clip(CircleShape)
                        .background(COUITheme.colorScheme.containerThemeHalftone),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(index.toString(), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelPrimary)
                }
                Text(title, style = COUITheme.textStyles.headlineS, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (!badge.isNullOrBlank()) {
                    // 状态徽标：普通态浅主题容器配主文字，关闭态中性容器配次文字。
                    val tone = if (badgeOk) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelSecondary
                    Text(
                        badge,
                        style = COUITheme.textStyles.bodyXS,
                        color = tone,
                        modifier = Modifier.clip(CircleShape)
                            .background(if (badgeOk) COUITheme.colorScheme.containerThemeHalftone else COUITheme.colorScheme.container8)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            if (!hint.isNullOrBlank()) {
                Text(hint, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
            }
            if (!error.isNullOrBlank()) {
                Text(error, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.error)
            }
            content()
        }
    }
}

/** token 打码：只留头尾便于用户确认抓的是哪一条，中间一律遮掉。
 *  名字不叫 `maskToken`：同包 CouiHomePage.kt 已经有一个 internal 的 `maskToken`，
 *  这里用不同的名字，避免撞名又不去动别的文件。 */
private fun maskCaptureToken(token: String): String = when {
    token.isEmpty() -> ""
    token.length <= 10 -> token.take(2) + "****"
    else -> token.take(6) + "****" + token.takeLast(4)
}

/** NativeStore.captureJson 的快照 + 服务是否还活着。 */
private class CaptureSnapshot(
    val state: String = "idle",
    val token: String = "",
    val uid: String = "",
    val error: String = "",
    val at: Long = 0L,
    val running: Boolean = false,
) {
    /** 抓到时间：日志里还没有新行时用它兜底。 */
    fun atText(fallback: String): String =
        if (at <= 0L) fallback else java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(at))
}

private class CaptureCounters(
    val requests: Int = 0,
    val captures: Int = 0,
    val lastAt: String = "",
)

private fun readCaptureSnapshot(context: Context): CaptureSnapshot {
    val json = runCatching { JSONObject(NativeStore.captureJson(context)) }.getOrNull()
    return CaptureSnapshot(
        state = json?.optString("state").orEmpty().ifBlank { "idle" },
        token = json?.optString("token").orEmpty(),
        uid = json?.optString("uid").orEmpty(),
        error = json?.optString("error").orEmpty(),
        at = json?.optLong("at", 0L) ?: 0L,
        running = runCatching { AutoCaptureService.isRunning() }.getOrDefault(false),
    )
}

/**
 * 从诊断日志里数出「观察到几条请求 / 抓到几条结果 / 最近一条的时间」。
 *
 * 为什么数日志而不加计数器：抓包链路上的计数只有 `CaptureProxy.stats()` 和
 * `TunCapture.stats()`，都是包内调试字符串，没有对外暴露的稳定入口；
 * 日志每行固定是「MM-dd HH:mm:ss.SSS [tag] message」，按 tag 计数既准确又不用改抓包代码。
 */
private fun readCaptureCounters(context: Context): CaptureCounters {
    val text = runCatching { CaptureLog.read(context) }.getOrDefault("")
    if (text.isBlank()) return CaptureCounters()
    var requests = 0
    var captures = 0
    var last = ""
    text.lineSequence().forEach { raw ->
        val line = raw.trim()
        if (line.isEmpty()) return@forEach
        // 明文代理是 [plain]、MITM 是 [https-req]、TUN 是 [http-req]，三种都算一次请求观察。
        if (line.contains("[plain]") || line.contains("[https-req]") || line.contains("[http-req]")) requests++
        if (line.contains("[capture]") && line.contains("success")) captures++
        last = if (line.length >= 18) line.take(18) else line
    }
    return CaptureCounters(requests, captures, last)
}
