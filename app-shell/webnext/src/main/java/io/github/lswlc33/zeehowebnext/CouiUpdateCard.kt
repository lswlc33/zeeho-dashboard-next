package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.LinearProgressIndicator
import io.github.suqi8.coui.kmp.layout.ListDialogItem
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject



@Composable
private fun updateSourceLabel(id: String): String = stringResource(when (id) {
    "cf" -> R.string.cuu_route_cloudflare
    "raw" -> R.string.cuu_route_github_file
    "origin" -> R.string.cuu_route_github_page
    "ghfast" -> R.string.cuu_route_ghfast
    "ghproxy" -> R.string.cuu_route_ghproxy
    "jsdelivr" -> R.string.cuu_route_jsdelivr
    else -> R.string.cuu_source
})

internal fun updateActivity(context: Context): Activity? {
    var next = context
    repeat(12) {
        if (next is Activity) return next as Activity
        next = (next as? ContextWrapper)?.baseContext ?: return null
    }
    return null
}

/** 无账号也可更新；只消费独立 Android 清单，沿用有取消/验证/来源选择的下载与安装通道。 */
@Composable
internal fun CouiUpdateCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val host = remember(context) { updateActivity(context) }
    val updateDialogs = LocalCouiUpdateDialogs.current
    val scope = rememberCoroutineScope()
    val updatePrefs = remember(context) { context.getSharedPreferences("coui_update", Context.MODE_PRIVATE) }
    var line by remember(context) { mutableStateOf(UpdateChecker.softwareLine(context)) }
    var sourceId by remember(updatePrefs) { mutableStateOf(updatePrefs.getString("apk_source", "cf") ?: "cf") }
    var current by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var metadata by remember { mutableStateOf<UpdateChecker.Metadata?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf("") }
    val routeIds = remember(line) { (0 until RemoteSources.apkSourceCount()).map { RemoteSources.apkSourceId(it) } }
    val selectedSourceId = sourceId.takeIf { it in routeIds } ?: "cf"
    val labels = routeIds.map { updateSourceLabel(it) }
    val selectedIndex = routeIds.indexOf(selectedSourceId)
    val selectedLabel = labels.getOrNull(selectedIndex).orEmpty()
    val cardProgress = updateDialogs?.cardProgress ?: -2f
    val cardDownloading = cardProgress >= -1f
    val downloading = cardDownloading || (updateDialogs?.progress ?: -2f) >= -1f || updateDialogs?.downloadBusy == true
    val cardError = updateDialogs?.cardError.orEmpty()
    val answer = result
    val available = answer?.optBoolean("ok") == true && answer.optBoolean("hasUpdate") &&
        host != null && metadata?.current(host) == true
    LaunchedEffect(sourceId, selectedSourceId) {
        if (sourceId != selectedSourceId) {
            sourceId = selectedSourceId
            updatePrefs.edit().putString("apk_source", selectedSourceId).apply()
        }
    }
    LaunchedEffect(host) {
        if (host == null) return@LaunchedEffect
        val status = withContext(Dispatchers.IO) { JSONObject(UpdateChecker.statusJson(host)) }
        current = context.getString(R.string.cuu_version, status.optString("currentName"), status.optLong("currentCode"))
        line = withContext(Dispatchers.IO) { UpdateChecker.softwareLine(context) }
    }
    fun check() {
        val activity = host ?: return
        if (busy || downloading) return
        busy = true
        actionError = ""
        updateDialogs?.clearCardError()
        result = null
        metadata = null
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) { JSONObject(UpdateChecker.queryNativeCard(activity)) }
                // 更新查询自身核对线路代次；页面只展示属于当前线路的结果。
                if (answer.optString("line", line) == line) {
                    result = answer
                    metadata = UpdateChecker.composeLatest(activity)?.takeIf {
                        it.line == answer.optString("line") && it.epoch == answer.optLong("epoch", -1) &&
                            it.code == answer.optLong("latestCode")
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { result = JSONObject().put("ok", false) }
            finally { busy = false }
        }
    }
    fun beginDownload() {
        val activity = host ?: return
        val candidate = metadata ?: return
        if (!candidate.current(activity) || !UpdateChecker.hasUpdateSource(candidate, selectedSourceId)) {
            result = null
            metadata = null
            return
        }
        actionError = ""
        val started = updateDialogs?.startFromCard(candidate, selectedSourceId) == true
        if (!started && updateDialogs?.cardError.isNullOrBlank()) {
            actionError = context.getString(R.string.cuu_download_start_failed)
        }
    }
    fun action() { if (available) beginDownload() else check() }
    if (choosing) {
        CouiUpdateLineDialog(items = labels.map { ListDialogItem(it) }, selectedIndex = selectedIndex,
            onDismiss = { choosing = false },
            onSelect = select@ { index ->
                choosing = false
                val selected = routeIds.getOrNull(index) ?: return@select
                if (busy || downloading) return@select
                sourceId = selected
                actionError = ""
                updatePrefs.edit().putString("apk_source", selected).apply()
            })
    }
    Column(modifier) {
        PreferenceCategory(title = stringResource(R.string.cuu_title))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { BasicComponent(title = stringResource(R.string.cuu_current),
                    endActions = { CouiTrailingValue(current.ifBlank { BuildConfig.VERSION_NAME }) }) }
                item { ArrowPreference(
                    title = stringResource(R.string.cuu_source), endActions = { CouiTrailingValue(selectedLabel) },
                    enabled = !busy && !downloading, onClick = { choosing = true },
                ) }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.cuu_source_hint), style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary)
                        Text(when {
                            busy -> stringResource(R.string.cuu_checking)
                            downloading -> stringResource(R.string.cuu_busy)
                            answer == null -> stringResource(R.string.cuu_idle)
                            !answer.optBoolean("ok") -> stringResource(R.string.cuu_failed)
                            available -> stringResource(R.string.cuu_available, answer.optString("latestName"))
                            else -> stringResource(R.string.cuu_latest)
                        }, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        if (cardDownloading) {
                            LinearProgressIndicator(
                                progress = cardProgress.takeIf { it >= 0f }?.coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        val visibleError = actionError.ifBlank { cardError }
                        if (visibleError.isNotBlank()) Text(visibleError, style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.error)
                        Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (cardDownloading) Button(
                                onClick = { updateDialogs?.cancel() }, modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(), materialBackdrop = false,
                            ) {
                                Text(stringResource(R.string.cuu_cancel_download))
                            }
                            LoadingButton(
                                text = stringResource(if (available) R.string.cuu_download else R.string.cuu_check),
                                onClick = { action() },
                                modifier = if (cardDownloading) Modifier.weight(1f) else Modifier,
                                isLoading = busy || cardDownloading,
                                loadingText = stringResource(if (busy) R.string.cuu_checking else R.string.cuu_busy),
                                enabled = host != null && !busy && !downloading,
                                colors = ButtonDefaults.textButtonColorsPrimary(), materialBackdrop = false,
                            )
                        }
                        if (answer?.optBoolean("ok") == true) {
                            Text(stringResource(R.string.cuu_notes), style = COUITheme.textStyles.bodyM,
                                color = COUITheme.colorScheme.labelPrimary)
                            Text(answer.optString("notes").ifBlank { stringResource(R.string.update_no_notes) },
                                style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                }
            }
        }
    }
}
