package io.github.lswlc33.zeehowebnext

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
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
import io.github.suqi8.coui.kmp.layout.ListDialogItem
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    var line by remember { mutableStateOf("github") }
    var current by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var metadata by remember { mutableStateOf<UpdateChecker.Metadata?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val lines = listOf("github", "cf")
    val labels = listOf(stringResource(R.string.cuu_github), stringResource(R.string.cuu_cf))
    LaunchedEffect(host) {
        if (host == null) return@LaunchedEffect
        val status = withContext(Dispatchers.IO) { JSONObject(UpdateChecker.statusJson(host)) }
        current = context.getString(R.string.cuu_version, status.optString("currentName"), status.optLong("currentCode"))
        line = withContext(Dispatchers.IO) { UpdateChecker.softwareLine(context) }
    }
    LaunchedEffect(host) {
        if (host == null) return@LaunchedEffect
        while (true) {
            downloading = UpdateChecker.downloadInProgress()
            kotlinx.coroutines.delay(1000)
        }
    }
    fun check() {
        val activity = host ?: return
        if (busy || downloading) return
        busy = true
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
    val answer = result
    val available = answer?.optBoolean("ok") == true && answer.optBoolean("hasUpdate") &&
        host != null && metadata?.current(host) == true
    val lineIndex = lines.indexOf(line).coerceAtLeast(0)
    if (choosing) {
        CouiUpdateLineDialog(items = labels.map { ListDialogItem(it) }, selectedIndex = lineIndex,
            onDismiss = { choosing = false },
            onSelect = select@ { index ->
                choosing = false
                val selected = lines.getOrNull(index) ?: return@select
                val activity = host ?: return@select
                if (busy || downloading || selected == line) return@select
                busy = true
                scope.launch {
                    try {
                        if (withContext(Dispatchers.IO) { UpdateChecker.setSoftwareLine(activity, selected) }) {
                            line = selected
                            result = null
                            metadata = null
                        }
                    } finally { busy = false }
                }
            })
    }
    Column(modifier) {
        PreferenceCategory(title = stringResource(R.string.cuu_title))
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            CardListGroup {
                item { BasicComponent(title = stringResource(R.string.cuu_current),
                    endActions = { CouiTrailingValue(current.ifBlank { BuildConfig.VERSION_NAME }) }) }
                item { ArrowPreference(
                    title = stringResource(R.string.cuu_source), endActions = { CouiTrailingValue(labels[lineIndex]) },
                    enabled = !busy && !downloading, onClick = { choosing = true },
                ) }
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                        Text(when {
                            busy -> stringResource(R.string.cuu_checking)
                            downloading -> stringResource(R.string.cuu_busy)
                            answer == null -> stringResource(R.string.cuu_idle)
                            !answer.optBoolean("ok") -> stringResource(R.string.cuu_failed)
                            available -> stringResource(R.string.cuu_available, answer.optString("latestName"))
                            else -> stringResource(R.string.cuu_latest)
                        }, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        LoadingButton(
                            text = stringResource(R.string.cuu_check), onClick = { check() },
                            modifier = Modifier.fillMaxWidth(), isLoading = busy,
                            loadingText = stringResource(R.string.cuu_checking),
                            enabled = host != null && !downloading,
                            colors = ButtonDefaults.textButtonColorsPrimary(), materialBackdrop = false,
                        )
                    }
                }
                if (answer?.optBoolean("ok") == true && answer.optString("notes").isNotBlank()) {
                    item { Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                        Text(stringResource(R.string.cuu_notes), style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
                        Text(answer.optString("notes"), Modifier.padding(top = 8.dp), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                    } }
                }
                if (available) item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 16.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { updateDialogs?.choose(metadata) },
                            modifier = Modifier.fillMaxWidth(), enabled = !busy && !downloading,
                            colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false,
                        ) { Text(stringResource(R.string.cuu_download)) }
                        Button(onClick = { updateDialogs?.choose(metadata, copy = true) },
                            modifier = Modifier.fillMaxWidth(), enabled = !busy && !downloading,
                            materialBackdrop = false,
                        ) { Text(stringResource(R.string.cuu_copy)) }
                    }
                }
            }
        }
    }
}
