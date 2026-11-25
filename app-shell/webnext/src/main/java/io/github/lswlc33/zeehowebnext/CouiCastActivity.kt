package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.cast.CastProfile
import io.github.lswlc33.zeehowebnext.cast.CastService
import io.github.lswlc33.zeehowebnext.cast.CastTiers
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastBridge
import io.github.lswlc33.zeehowebnext.cast.ZeehoCastShell
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
import kotlinx.coroutines.delay
import org.json.JSONObject
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import io.github.suqi8.coui.kmp.basic.Text

/** 直接承接系统权限和录屏结果，不创建 WebView。需由主代理注册 exported=false。 */
class CouiCastActivity : ComponentActivity() {
    private var feedback by mutableStateOf(0)
    private var pendingConsent by mutableStateOf(false)
    private var ownsProjection = false
    private var finishRequested = false
    private var ignorePendingConsent = false
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        feedback = if (ZeehoCastShell.hasPermissions(this)) R.string.cm_permissions_ready else R.string.cm_permissions_denied
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        pendingConsent = false
        if (ignorePendingConsent || finishRequested || isFinishing || isDestroyed) return@registerForActivityResult
        ownsProjection = result.resultCode == Activity.RESULT_OK && result.data != null &&
            CastService.deliverProjectionResult(this, result.resultCode, result.data)
        feedback = if (ownsProjection) R.string.cm_projection_pending else R.string.cm_projection_denied
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 二维码携带临时 Wi-Fi 凭据，不写 SavedState、日志或截图；不要设置 FLAG_SECURE，
        // 否则 MediaProjection 会把这个投屏控制页录成黑屏。
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val theme = remember(dark) { ThemeController(if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light) }
            COUITheme(controller = theme) {
                NativeCastContent(
                    feedback = feedback,
                    pendingConsent = pendingConsent,
                    onPermissions = {
                        val missing = ZeehoCastShell.missingPermissions(this)
                        if (missing.isEmpty()) feedback = R.string.cm_permissions_ready
                        else permissions.launch(missing)
                    },
                    onProjection = {
                        if (!pendingConsent && !CastService.isSessionActive()) {
                            val manager = getSystemService(MediaProjectionManager::class.java)
                            if (manager == null) feedback = R.string.cm_projection_denied
                            else {
                                ignorePendingConsent = false
                                pendingConsent = true
                                try { projection.launch(manager.createScreenCaptureIntent()) }
                                catch (_: RuntimeException) { pendingConsent = false; feedback = R.string.cm_projection_denied }
                            }
                        }
                    },
                    onStart = { options ->
                        if (!ZeehoCastShell.hasPermissions(this)) feedback = R.string.cm_permissions_denied
                        else if (!CastService.isProjectionReady()) feedback = R.string.cm_projection_denied
                        else {
                            val accepted = CastService.startSession(this, options.toString())
                            feedback = if (accepted) R.string.cm_cast_requested else R.string.cm_cast_failed
                        }
                    },
                    onStop = {
                        ignorePendingConsent = pendingConsent
                        CastService.stopSession(this)
                        ownsProjection = false
                        feedback = R.string.cm_stop_requested
                    },
                    onBack = {
                        finishRequested = true
                        ignorePendingConsent = pendingConsent
                        finish()
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        // 未开始投屏就离开时回收本页申请的闲置录屏；真正运行中的服务由停止按钮/系统通知管理。
        if (!isChangingConfigurations && !ignorePendingConsent && ownsProjection && !CastService.isSessionActive()) CastService.stopSession(this)
        super.onDestroy()
    }
}

@Composable
private fun NativeCastContent(
    feedback: Int,
    pendingConsent: Boolean,
    onPermissions: () -> Unit,
    onProjection: () -> Unit,
    onStart: (JSONObject) -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var status by remember { mutableStateOf(CastService.statusSnapshot()) }
    var pairingText by remember { mutableStateOf("") }
    var profile by remember { mutableStateOf<CastProfile?>(null) }
    var pairingError by remember { mutableStateOf(false) }
    var tier by remember { mutableStateOf(CastTiers.COMPATIBILITY) }
    var confirm by remember { mutableStateOf(false) }
    // 诊断信息：null = 未打开。内容在点击时一次性取快照，弹窗里只读、不轮询、不写文件。
    var diagnostics by remember { mutableStateOf<CastDiagnostics?>(null) }
    // 「忘掉这个车机」：只有真的把原生落盘材料清掉（或本来就没有）才显示已清除。
    var forgotten by remember { mutableStateOf(false) }
    var forgetFailed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) { status = CastService.statusSnapshot(); delay(1000) }
    }
    val active = status.optBoolean("sessionActive")
    val ready = status.optBoolean("projectionReady")
    CouiPage(
        title = stringResource(R.string.cm_cast_title),
        modifier = modifier,
        onBack = onBack,
        overlays = {
            CouiOverlayDialog(
                show = confirm,
                title = stringResource(R.string.cm_cast_confirm),
                summary = stringResource(R.string.cm_cast_privacy),
                onDismissRequest = { confirm = false },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cm_cancel)) { confirm = false },
                    positive = DialogButtonBarAction(stringResource(R.string.cm_start), enabled = ready && !active) {
                        confirm = false
                        val options = JSONObject().put("captureSource", "screen").put("frameFormat", "traditional").put("tier", tier)
                        profile?.let { options.put("profile", it.toJson()) }
                        pairingText = ""
                        onStart(options)
                    },
                )
            }
            CouiOverlayDialog(
                show = diagnostics != null,
                title = stringResource(R.string.cm_diagnostics),
                onDismissRequest = { diagnostics = null },
                customContent = {
                    val snapshot = diagnostics
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = 440.dp)
                            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    ) {
                        // 只读、可复制：状态快照 + 最近 50 条诊断（原生侧已脱敏，这里再按敏感键打码一遍）。
                        SelectionContainer {
                            Text(
                                text = snapshot?.text?.takeIf { it.isNotBlank() }
                                    ?: stringResource(if (snapshot?.failed == true) R.string.cm_load_failed else R.string.cm_unavailable),
                                style = COUITheme.textStyles.bodyXS,
                            )
                        }
                        if (snapshot?.failed != true) Text(
                            text = stringResource(R.string.cm_status_notice),
                            style = COUITheme.textStyles.bodyXS,
                            color = COUITheme.colorScheme.labelSecondary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                },
            ) {
                DialogButtonBar(
                    negative = null,
                    positive = DialogButtonBarAction(stringResource(R.string.cf_done)) { diagnostics = null },
                )
            }
        },
    ) {
        item(key = "notice") {
            MediaCard {
                item { BasicComponent(summary = stringResource(R.string.cm_cast_guide)) }
                if (feedback != 0) item { BasicComponent(summary = stringResource(feedback)) }
            }
        }
        item(key = "pair") {
            PreferenceCategory(title = stringResource(R.string.cm_pairing))
            MediaCard {
                item {
                    InputPreference(
                        value = pairingText,
                        onValueChange = { pairingText = it.take(CastProfile.QR_MAX_CHARS); profile = null; pairingError = false
                            forgotten = false; forgetFailed = false },
                        title = stringResource(R.string.cm_pairing_text),
                        hint = stringResource(R.string.cm_pairing_hint),
                        enabled = !active,
                        maxCount = CastProfile.QR_MAX_CHARS,
                        errorMessage = if (pairingError) stringResource(R.string.cm_pairing_invalid) else "",
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(R.string.cm_pairing_validate),
                        enabled = pairingText.isNotBlank() && !active,
                        onClick = {
                            val parsed = CastProfile.parse(pairingText)
                            profile = if (parsed.ok) parsed.profile else null
                            pairingError = !parsed.ok
                            if (parsed.ok) pairingText = ""
                        },
                    )
                }
                profile?.let { paired -> item {
                    BasicComponent(title = stringResource(R.string.cm_pairing_valid), summary = paired.toMaskedJson().optString("ssid"))
                } }
                item { BasicComponent(summary = stringResource(R.string.cm_pairing_optional)) }
            }
        }
        item(key = "permissions") {
            PreferenceCategory(title = stringResource(R.string.cm_permissions))
            MediaCard {
                item { BasicComponent(title = stringResource(R.string.cm_request_permissions), enabled = !active, onClick = onPermissions) }
                item { BasicComponent(title = stringResource(R.string.cm_request_projection), enabled = !active && !pendingConsent && !ready, onClick = onProjection,
                    summary = stringResource(if (ready) R.string.cm_projection_ready else R.string.cm_projection_required)) }
            }
        }
        item(key = "quality") {
            PreferenceCategory(title = stringResource(R.string.cm_quality))
            // 三档画质用 COUI 分段按钮，替代普通行 + selected 的伪单选。
            // 原版档位是「自动（推荐）」+ 三档；自动由客户端按网络/解码能力挑。
            val tiers = listOf("auto" to R.string.cm_quality_auto,
                CastTiers.COMPATIBILITY to R.string.cm_quality_compatibility,
                CastTiers.PERFORMANCE to R.string.cm_quality_performance,
                CastTiers.DECODER_SAFE to R.string.cm_quality_safe)
            io.github.suqi8.coui.kmp.basic.SegmentButton(
                items = tiers.map { stringResource(it.second) },
                selectedIndex = tiers.indexOfFirst { it.first == tier }.coerceAtLeast(0),
                onSelectedIndexChange = { tier = tiers[it].first },
                enabled = !active,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            )
        }
        item(key = "control") {
            MediaCard {
                item { BasicComponent(title = stringResource(R.string.cm_start), enabled = ready && !active && !pendingConsent, onClick = { confirm = true }) }
                item { BasicComponent(title = stringResource(R.string.cm_stop), enabled = active || ready || pendingConsent, onClick = onStop) }
            }
        }
        item(key = "steps") {
            // 原版三步清单：连接车机 Wi-Fi → 允许录屏 → 车机显示画面。
            val stepWifi = status.optBoolean("vehicleConnected")
            val stepProjection = ready || active
            val stepCasting = status.optString("phase") == "casting"
            MediaCard {
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            stringResource(R.string.cm_step_wifi) to stepWifi,
                            stringResource(R.string.cm_step_projection) to stepProjection,
                            stringResource(R.string.cm_step_display) to stepCasting,
                        ).forEachIndexed { index, (label, done) ->
                            Text(
                                text = (index + 1).toString() + ". " + label + if (done) " ✓" else "",
                                style = COUITheme.textStyles.bodyS,
                                color = if (done) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
        item(key = "status") {
            PreferenceCategory(title = stringResource(R.string.cm_status))
            MediaCard {
                item { BasicComponent(title = stringResource(R.string.cm_phase), summary = stringResource(castPhaseString(status.optString("phase")))) }
                item { BasicComponent(title = stringResource(R.string.cm_vehicle_connected), summary = stringResource(if (status.optBoolean("vehicleConnected")) R.string.cm_yes else R.string.cm_no)) }
                item { BasicComponent(title = stringResource(R.string.cm_projection), summary = stringResource(if (ready) R.string.cm_yes else R.string.cm_no)) }
                val stats = status.optJSONObject("stats") ?: JSONObject()
                item { BasicComponent(title = stringResource(R.string.cm_sent_frames), summary = stats.optLong("sentFrames").toString()) }
                item { BasicComponent(title = stringResource(R.string.cm_sent_bytes), summary = stats.optLong("sentBytes").toString()) }
                item { BasicComponent(title = stringResource(R.string.cm_fps), summary = stats.optDouble("fps", 0.0).toString()) }
                if (status.optString("reason").isNotBlank()) item {
                    BasicComponent(title = stringResource(R.string.cm_error_code), summary = status.optString("reason"))
                }
                item { BasicComponent(summary = stringResource(R.string.cm_status_notice)) }
                // 原版「诊断信息 / 忘掉这个车机」两个小动作。
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallSecondaryButton(text = stringResource(R.string.cm_diagnostics), onClick = {
                            // 打开时一次性取快照 + 最近 50 条诊断；原生侧已按敏感键打码，
                            // 这里再走一遍 CastProfile.redact，口令/SN 之类绝不原样展示。
                            diagnostics = castDiagnosticsText()
                        })
                        SmallSecondaryButton(text = stringResource(R.string.cm_forget), onClick = {
                            // 每秒快照可能略旧，这里再问一次服务：会话进行中不许动落盘材料。
                            if (active || CastService.isSessionActive()) return@SmallSecondaryButton
                            // 真正清掉原生落盘的配对材料；只有删后回读确实没有材料才置为已清除。
                            val cleared = ZeehoCastBridge.forgetProfile(context)
                            profile = null
                            pairingText = ""
                            pairingError = false
                            forgotten = cleared
                            forgetFailed = !cleared
                        })
                    }
                }
                if (forgotten) item { BasicComponent(summary = stringResource(R.string.cm_profile_forgotten)) }
                if (forgetFailed) item { BasicComponent(summary = stringResource(R.string.cu_failed)) }
            }
        }
    }
}

private fun castPhaseString(phase: String): Int = when (phase) {
    CastService.PHASE_PROVISIONING -> R.string.cm_phase_provisioning
    CastService.PHASE_HANDSHAKING -> R.string.cm_phase_handshaking
    CastService.PHASE_READY -> R.string.cm_phase_ready
    CastService.PHASE_ADAPTING -> R.string.cm_phase_adapting
    CastService.PHASE_CASTING -> R.string.cm_phase_casting
    CastService.PHASE_STOPPING -> R.string.cm_phase_stopping
    CastService.PHASE_FAILED -> R.string.cm_phase_failed
    else -> R.string.cm_phase_idle
}

/**
 * 诊断弹窗的内容。
 *
 * @param text 已格式化的 JSON（缩进 2）；取数失败时为空串
 * @param failed 取数是否失败（失败不显示半截内容，也不假装“已刷新”）
 */
private data class CastDiagnostics(val text: String, val failed: Boolean)

/**
 * 组装诊断文本：当前状态快照 + 最近 50 条原生诊断。
 *
 * <p>两段都来自原生层（{@code CastService}），诊断条目在 record 时已按敏感键打码；状态快照
 * 这里再过一遍 [CastProfile.redact]，避免将来快照里新增字段时把凭据带进弹窗。取数只读、
 * 不发请求、不写文件。
 */
private fun castDiagnosticsText(): CastDiagnostics = try {
    val status = CastProfile.redact(CastService.statusSnapshot())
    val items = CastService.diagnostics(50)
    val payload = JSONObject().put("status", status).put("diagnostics", items)
    CastDiagnostics(payload.toString(2), false)
} catch (_: Exception) {
    CastDiagnostics("", true)
}
