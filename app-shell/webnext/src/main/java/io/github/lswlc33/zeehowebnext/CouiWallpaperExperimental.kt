package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.cast.CastProfile
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.EmptyState
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.SecureRandom

/** 实验性传输的身份快照：账号 + 车辆属主 + 已提交回执的 session，和「我的壁纸」同一套判据。 */
private data class ExpFrame(
    val account: CouiAccount,
    val owner: CouiAccount,
    val vin: String,
    val session: NativeStore.Session,
)

/** 下发入口判据：只有全部通过才放行；任何一项不满足都把真实原因写出来，不做假成功。 */
private sealed class ExpGate {
    object Ready : ExpGate()
    class Blocked(val message: String) : ExpGate()
}

/**
 * 实验性壁纸页：照原网页版（public/js/app/wallpaper-experiment.js）改写成**自上而下的步骤指引**。
 *
 * 原网页是「1 准备壁纸 → 2 下发壁纸」的折叠步骤流，每步先说清做什么、再给一个动作按钮；
 * 用户能一路往下走。迁移初期这里被套成了「能力/权限核对页」（Wi-Fi Direct、附近设备权限清单），
 * 那是过时的入口页面形态：权限本来由本地传输页在真正需要时申请，提前罗列只会让人以为被拦住。
 *
 * 所以本页只保留三件事，按步骤纵向排列：
 * 1. 准备本地图片（图片只在本机制作，不上云）；
 * 2. 核对车机配对资料（缺哪项就写哪项，刷新车况是这里唯一的动作）；
 * 3. 进入本地传输页直连下发（选图、打包、10950 端口发送都在那边完成）。
 *
 * 数据来源不变：配对串与车机地址只取 vehicle_home 的真实字段，不猜地址、不伪造车机数据。
 */
@Composable
fun CouiWallpaperExperimentalPage(repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val scope = rememberCoroutineScope()
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    val frameKey = listOf(state.demo, state.account, owner, state.selectedVin)
    var frame by remember(frameKey) { mutableStateOf<ExpFrame?>(null) }
    var refreshing by remember(frameKey) { mutableStateOf(false) }
    var feedback by remember(frameKey) { mutableIntStateOf(0) }
    // 槽位 1..10 只在进入本页时取一次；重试沿用同一个号，避免每次失败都占用别的槽位。
    val slot = remember(frameKey) { experimentalSlot() }

    LaunchedEffect(frameKey) {
        val account = state.account
        if (state.demo || account == null || owner == null || state.vehicle == null) return@LaunchedEffect
        val session = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
        val captured = ExpFrame(account, owner, state.selectedVin, session)
        if (expCurrent(repository, captured)) frame = captured
    }

    val vehicle = state.vehicle
    val home = state.obj("vehicle_home")
    val homeVin = home.optString("vinNo")
    val wifiAddress = (home.opt("wifiAddress") as? String).orEmpty()
    val carIp = (home.opt("mmiWifiIp") as? String).orEmpty()
    val parsed = remember(wifiAddress) {
        if (wifiAddress.isBlank()) null else runCatching { CastProfile.parseForWallpaper(wifiAddress) }.getOrNull()
    }
    val profile = parsed?.takeIf { it.ok }?.profile
    val masked = remember(profile) { runCatching { profile?.toMaskedJson() }.getOrNull() }
    val maskedName = masked?.optString("ssid").orEmpty()
    val maskedMac = masked?.optString("p2pMac").orEmpty()
    val shared = vehicle?.raw?.optString("sharedFlag") in setOf("1", "true")
    // 只支持 192.168.0.1 这条已确认的车机地址；空值沿用原生页默认，不额外猜地址。
    val ipSupported = carIp.isBlank() || carIp == "192.168.0.1"

    // 判据只保留「数据是否齐备」：账号/车辆是否还有效、配对资料能不能解析、地址是否已知。
    // 权限与 Wi-Fi Direct 能力交给本地传输页在真正连接时判定（那里才知道用户当时的选择），
    // 本页提前拦一次只会得到「明明能连却被劝退」的假阻止。
    val gate: ExpGate = when {
        state.demo -> ExpGate.Blocked(context.getString(R.string.cw_exp_blocked_demo))
        vehicle == null -> ExpGate.Blocked(context.getString(R.string.cw_no_vehicle))
        frame == null -> ExpGate.Blocked(context.getString(R.string.cw_exp_blocked_stale))
        shared -> ExpGate.Blocked(context.getString(R.string.cw_exp_blocked_shared))
        homeVin != vehicle.vin -> ExpGate.Blocked(context.getString(R.string.cw_exp_blocked_refresh))
        wifiAddress.isBlank() -> ExpGate.Blocked(context.getString(R.string.cw_exp_pairing_missing))
        parsed == null || !parsed.ok -> ExpGate.Blocked(
            context.getString(R.string.cw_exp_pairing_invalid, parsed?.errors?.firstOrNull().orEmpty()),
        )
        profile == null || profile.p2pMac.isBlank() -> ExpGate.Blocked(context.getString(R.string.cw_exp_blocked_mac))
        !ipSupported -> ExpGate.Blocked(context.getString(R.string.cw_exp_blocked_ip, carIp))
        else -> ExpGate.Ready
    }

    fun refreshHome() {
        if (refreshing || vehicle == null) return
        scope.launch {
            refreshing = true
            feedback = 0
            try { repository.call("vehicle_home") }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = R.string.cw_error }
            finally { refreshing = false }
        }
    }

    fun launch() {
        val captured = frame ?: return
        val ready = gate
        if (profile == null || ready !is ExpGate.Ready) return
        feedback = 0
        // 槽位在进入本页时固定（1..10），重试沿用同一个号，不额外占用其它槽位。
        val payload = JSONObject()
            .put("wallpaperNum", slot)
            .put("displayWallpaperSet", "1")
            .put("wifiAddress", wifiAddress)
        if (carIp.isNotBlank()) payload.put("carIp", carIp)
        val spec = runCatching { WallpaperActivity.Spec.parse(payload.toString()) }.getOrNull()
        if (spec == null || spec.profile == null) { feedback = R.string.cw_native_metadata; return }
        val intent = WallpaperActivity.entryIntent(context, captured.session, spec)
        try { context.startActivity(intent) }
        catch (_: Exception) {
            WallpaperActivity.discardEntry(intent)
            feedback = R.string.cw_exp_launch_failed
        }
    }

    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(refreshing) { refreshHome() }

    CouiPage(
        title = stringResource(R.string.cw_exp_title),
        onBack = onBack,
        modifier = modifier,
        // 刷新车况留在顶栏（步骤 2 里还有一行同样的入口，方便走到那一步时顺手点）。
        actions = {
            IconButton(onClick = { refreshHome() }, enabled = !refreshing) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cw_exp_refresh))
            }
        },
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
    ) {
        item("warning") {
            ExpCard {
                item { BasicComponent(summary = stringResource(R.string.cw_exp_warning)) }
            }
        }
        // ---- 步骤 1：准备本地图片（只在说明层，动作在最后一步的统一入口里）----
        item("step_prepare") {
            PreferenceCategory(title = stringResource(R.string.cw_exp_step_prepare))
            ExpCard {
                item { BasicComponent(summary = stringResource(R.string.cw_exp_intro)) }
                item { BasicComponent(summary = stringResource(R.string.cw_exp_step_prepare_body)) }
            }
        }
        // ---- 步骤 2：核对车机配对资料（缺哪项写哪项；这里唯一的动作是刷新车况）----
        item("step_pairing") {
            PreferenceCategory(title = stringResource(R.string.cw_exp_step_pairing))
            ExpCard {
                item {
                    BasicComponent(
                        title = stringResource(R.string.cw_exp_pairing_title),
                        summary = when {
                            wifiAddress.isBlank() -> stringResource(R.string.cw_exp_pairing_missing)
                            parsed == null || !parsed.ok -> context.getString(
                                R.string.cw_exp_pairing_invalid, parsed?.errors?.firstOrNull().orEmpty(),
                            )
                            else -> stringResource(R.string.cw_exp_pairing_ok)
                        },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(R.string.cw_exp_device),
                        summary = maskedMac.ifBlank { stringResource(R.string.cw_exp_not_provided) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(R.string.cw_exp_network),
                        summary = maskedName.ifBlank { stringResource(R.string.cw_exp_not_provided) },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(R.string.cw_exp_car_ip),
                        summary = carIp.ifBlank { "192.168.0.1" },
                    )
                }
                item {
                    ArrowPreference(
                        title = stringResource(R.string.cw_exp_refresh),
                        summary = stringResource(if (refreshing) R.string.cw_exp_loading else R.string.cw_exp_step_pairing_body),
                        enabled = !refreshing && vehicle != null,
                        onClick = { refreshHome() },
                    )
                }
            }
        }
        // ---- 步骤 3：进入本地传输页直连下发（选图 / 打包 / 发送都在原生页完成）----
        item("step_send") {
            PreferenceCategory(title = stringResource(R.string.cw_exp_step_send))
            ExpCard {
                item { BasicComponent(summary = stringResource(R.string.cw_exp_step_send_body)) }
                item { BasicComponent(summary = context.getString(R.string.cw_exp_slot, slot)) }
                item {
                    ArrowPreference(
                        title = stringResource(R.string.cw_exp_open),
                        summary = stringResource(R.string.cw_exp_open_hint),
                        enabled = gate is ExpGate.Ready && !refreshing,
                        onClick = { launch() },
                    )
                }
                // 条件不满足时把具体原因写在下面（不是权限清单，只是当前这一步还缺什么）。
                val blocked = gate
                if (blocked is ExpGate.Blocked) item { BasicComponent(summary = blocked.message) }
                if (feedback != 0) item { BasicComponent(summary = context.getString(feedback)) }
            }
        }
        item("native_note") {
            ExpCard(bottom = 16.dp) {
                item { BasicComponent(summary = stringResource(R.string.cw_exp_native_note)) }
            }
        }
        if (state.demo || vehicle == null) item("state") {
            EmptyState(title = stringResource(if (state.demo) R.string.cw_demo_readonly else R.string.cw_no_vehicle))
        }
    }
}

/** 步骤卡：统一的外边距（Card 自身没有外距，页面必须自己补 16dp）。 */
@Composable
private fun ExpCard(bottom: Dp = 12.dp, content: CardListGroupScope.() -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = bottom)) {
        CardListGroup(content = content)
    }
}

/** 身份判据：与「我的壁纸」一致（账号 / 属主 / VIN / 回执全部对齐才算有效）。 */
private fun expCurrent(repository: CouiRepository, frame: ExpFrame): Boolean {
    val state = repository.state.value
    val vehicle = state.vehicle ?: return false
    return !state.demo && state.account == frame.account && vehicle.vin == frame.vin &&
        vehicle.ownerAccountId == frame.owner.id && state.accounts.any { it == frame.owner } &&
        frame.session.accountId == frame.account.id && frame.session.token == frame.account.token &&
        frame.session.uid == frame.account.userid && frame.session.vin == frame.vin &&
        frame.session.vehicleAccountId == frame.owner.id && frame.session.vehicleToken == frame.owner.token &&
        frame.session.vehicleUid == frame.owner.userid && NativeStore.receiptState(frame.session) == 1
}

/** 1..10 的槽位编号：SecureRandom.nextInt(bound) 本身无取模偏差。 */
private fun experimentalSlot(): String = (SecureRandom().nextInt(10) + 1).toString()
