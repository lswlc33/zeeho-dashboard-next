package io.github.lswlc33.zeehowebnext

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.preference.MarkWithDividerPreference
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * APP 设置底部面板（原版 accountsSheet）。
 *
 * 首页齿轮与「我的」页底部按钮打开的是**同一个**面板（用户要求统一）：
 * 账号列表（勾选切换 + 点行进详情）→ 添加账号 → 车辆显示 / 地图 / 欢迎与恢复。
 * 账号详情（复制 token / 删除 / 选中）也由本组件自己承载，两个入口表现完全一致。
 */
@Composable
internal fun CouiAppSettingsSheet(
    show: Boolean,
    state: CouiState,
    repository: CouiRepository,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val appFeedback = LocalCouiAppFeedback.current
    fun notifyUser(message: Int) {
        if (appFeedback != null) scope.launch { appFeedback.showSnackbar(context.getString(message)) }
        else Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    val preferences = remember { context.getSharedPreferences("coui_ui", 0) }
    var detailAccount by remember { mutableStateOf<CouiAccount?>(null) }
    var pendingDelete by remember { mutableStateOf("") }
    var pendingRoute by remember { mutableStateOf<String?>(null) }
    var confirmExport by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show) repository.refreshVehicleLists()
    }

    CouiBottomSheet(
        show = show,
        title = stringResource(R.string.home_topbar_settings),
        // 用户要求：整行副标题完全去掉（账号数量与当前账号在列表里都一目了然）。
        onDismiss = onDismiss,
        onDismissFinished = {
            val route = pendingRoute
            pendingRoute = null
            if (route != null) onOpen(route)
        },
    ) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                if (state.accounts.isEmpty()) {
                    item { BasicComponent(summary = stringResource(R.string.home_settings_no_account)) }
                }
                state.accounts.forEachIndexed { index, account ->
                    item(key = account.id) {
                        // 勾选圈只负责切换当前账号；点整行进账号详情（复制/删除/选中）。
                        MarkWithDividerPreference(
                            checked = account.id == state.currentAccountId,
                            onCheckedChange = {
                                if (account.id != state.currentAccountId) scope.launch {
                                    runCatching {
                                        repository.selectAccount(
                                            account.id,
                                            followVehicle = preferences.getString("acc_mode", "separate") != "aggregate",
                                        )
                                    }
                                }
                            },
                            title = homeAccountLabel(account, state, index),
                            summary = if (account.id in state.failedAccountIds) {
                                stringResource(R.string.cvl_expired_count, state.vehicles.count { it.ownerAccountId == account.id })
                            } else state.vehicles.count { it.ownerAccountId == account.id }
                                .takeIf { it > 0 }?.let {
                                    stringResource(R.string.home_settings_vehicle_count, it)
                                },
                            onClick = { detailAccount = account },
                        )
                    }
                }
            }
        }
        Button(
            onClick = { pendingRoute = "accounts"; onDismiss() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp),
            minHeight = 48.dp,
            colors = ButtonDefaults.buttonColors(
                color = COUITheme.colorScheme.primary,
                contentColor = COUITheme.colorScheme.onPrimary,
            ),
        ) {
            Text("＋ " + stringResource(R.string.home_settings_add_account), style = COUITheme.textStyles.bodyL)
        }
        var accMode by remember { mutableStateOf(preferences.getString("acc_mode", "separate").orEmpty()) }
        var map by remember { mutableStateOf(CouiMapProvider.normalize(preferences.getString(CouiMapProvider.KEY, null))) }
        LaunchedEffect(show) {
            if (show) {
                accMode = preferences.getString("acc_mode", "separate").orEmpty()
                map = CouiMapProvider.normalize(preferences.getString(CouiMapProvider.KEY, null))
            }
        }
        // COUI 还没有独立更新清单，旧 WebCache/RemoteSources 指向原面板产物，不能拿来更新新包。
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp)) {
            CardListGroup {
                item {
                    OverlayDropdownPreference(
                        items = listOf(
                            stringResource(R.string.home_settings_mode_separate),
                            stringResource(R.string.home_settings_mode_aggregate),
                        ),
                        selectedIndex = if (accMode == "aggregate") 1 else 0,
                        title = stringResource(R.string.home_settings_vehicle_display),
                        onSelectedIndexChange = { index ->
                            accMode = if (index == 1) "aggregate" else "separate"
                            preferences.edit().putString("acc_mode", accMode).apply()
                        },
                    )
                }
                item {
                    OverlayDropdownPreference(
                        items = listOf(
                            stringResource(R.string.home_settings_map_amap),
                            stringResource(R.string.home_settings_map_amap2),
                            stringResource(R.string.home_settings_map_amap3),
                        ),
                        selectedIndex = when (map) {
                            CouiMapProvider.AMAP2 -> 1
                            CouiMapProvider.AMAP3 -> 2
                            else -> 0
                        },
                        title = stringResource(R.string.home_settings_map),
                        onSelectedIndexChange = { index ->
                            map = when (index) {
                                1 -> CouiMapProvider.AMAP2
                                2 -> CouiMapProvider.AMAP3
                                else -> CouiMapProvider.AMAP
                            }
                            preferences.edit().putString(CouiMapProvider.KEY, map).apply()
                        },
                    )
                }
                item {
                    ArrowPreference(
                        title = stringResource(R.string.cm_title),
                        onClick = { pendingRoute = "recovery"; onDismiss() },
                    )
                }
                item {
                    BasicComponent(
                        title = stringResource(R.string.cu_export),
                        enabled = !exporting,
                        onClick = { confirmExport = true },
                    )
                }
            }
        }
    }


    // ---- 账号详情（与列表同一个组件承载，两个入口表现一致）----
    val shown = detailAccount
    CouiBottomSheet(
        show = shown != null,
        title = stringResource(R.string.home_settings_account_detail),
        subtitle = shown?.let { account ->
            homeAccountLabel(account, state, state.accounts.indexOfFirst { it.id == account.id })
        },
        onDismiss = { detailAccount = null },
    ) {
        if (shown != null) {
            val isCurrent = shown.id == state.currentAccountId
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                CardListGroup {
                    item {
                        BasicComponent(
                            title = stringResource(R.string.home_settings_account_name),
                            summary = homeAccountLabel(shown, state, state.accounts.indexOfFirst { it.id == shown.id }),
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.coui_login_credential),
                            summary = maskToken(shown.token),
                            endActions = {
                                SmallSecondaryButton(
                                    text = stringResource(R.string.coui_copy_token),
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("token", shown.token))
                                        notifyUser(R.string.coui_copied_token)
                                    },
                                )
                            },
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.home_settings_login_state),
                            summary = stringResource(if (shown.id in state.failedAccountIds)
                                R.string.cvl_token_expired else R.string.home_settings_logged_in),
                        )
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.home_settings_vehicles),
                            summary = stringResource(
                                R.string.home_settings_vehicle_count,
                                state.vehicles.count { it.ownerAccountId == shown.id },
                            ),
                        )
                    }
                }
            }
            // 顺序按用户要求：左「删除」、右「选中」；当前账号写「已选中」并置灰。
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { detailAccount = null; pendingDelete = shown.id },
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) { Text(stringResource(R.string.coui_delete), style = COUITheme.textStyles.bodyM) }
                Button(
                    onClick = {
                        detailAccount = null
                        if (!isCurrent) scope.launch {
                            runCatching {
                                repository.selectAccount(
                                    shown.id,
                                    followVehicle = preferences.getString("acc_mode", "separate") != "aggregate",
                                )
                            }
                        }
                    },
                    enabled = !isCurrent,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                    minHeight = 44.dp,
                ) {
                    Text(
                        stringResource(if (isCurrent) R.string.coui_selected else R.string.coui_select),
                        style = COUITheme.textStyles.bodyM,
                    )
                }
            }
        }
    }

    CouiOverlayDialog(
        show = show && confirmExport,
        title = stringResource(R.string.cu_export_title),
        summary = stringResource(R.string.cu_export_body),
        onDismissRequest = { confirmExport = false },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.home_cancel)) { confirmExport = false },
            positive = DialogButtonBarAction(stringResource(R.string.cu_confirm), recommended = true) {
                confirmExport = false
                exporting = true
                scope.launch {
                    try {
                        val receipt = withContext(Dispatchers.IO) { AppLogExport.export(context) }
                        notifyUser(if (receipt.isNotBlank()) R.string.cu_exported else R.string.cu_failed)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: java.io.IOException) {
                        if (error.message != "export_cancelled") notifyUser(R.string.cu_failed)
                    } finally {
                        exporting = false
                    }
                }
            },
        )
    }

    CouiOverlayDialog(
        show = pendingDelete.isNotBlank(),
        title = stringResource(R.string.coui_remove_account),
        summary = stringResource(R.string.coui_account_retention_remove_hint),
        onDismissRequest = { pendingDelete = "" },
    ) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.home_cancel)) { pendingDelete = "" },
            positive = DialogButtonBarAction(stringResource(R.string.coui_delete), recommended = true) {
                val id = pendingDelete
                pendingDelete = ""
                if (id.isNotBlank()) scope.launch {
                    runCatching { repository.removeAccount(id) }
                        .onFailure { notifyUser(R.string.coui_request_failed) }
                }
            },
        )
    }
}
