package io.github.lswlc33.zeehowebnext

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.InputView
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val couiRangeRevision = MutableStateFlow(0L)

@Composable
internal fun rememberCouiRangeSnapshot(state: CouiState, ledger: ChargeLedger): CouiRangeSnapshot {
    val context = LocalContext.current
    val identity = couiBatteryIdentity(state)
    val revision by couiRangeRevision.collectAsState()
    var prefs by remember(identity) { mutableStateOf(CouiRangePreferences()) }
    LaunchedEffect(identity, state.updatedAt, revision) {
        val loaded = withContext(Dispatchers.IO) {
            val captured = NativeStore.snapshot(context)
            if (!CouiRangeStore.matches(context, state, captured)) null
            else CouiRangeStore.read(context, captured)
        }
        if (loaded != null) prefs = loaded
    }
    return CouiRangeStore.snapshot(state, ledger, prefs)
}

/** 电池详情的电池设置内提供来源选择；没有充电记录时也可设置默认/自定义来源。 */
@Composable
internal fun CouiRangeSourceCard(
    repository: CouiRepository, state: CouiState, data: CouiRangeSnapshot, modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val identity = couiBatteryIdentity(state)
    var mode by remember(identity, data.preferences) { mutableStateOf(data.preferences.mode) }
    var fullKm by remember(identity, data.preferences) {
        mutableStateOf(data.preferences.fullKm?.toString().orEmpty())
    }
    var busy by remember(identity) { mutableStateOf(false) }
    fun save(nextMode: String) {
        if (busy) return
        val value = CouiRangePolicy.preferences(nextMode, fullKm.trim().toDoubleOrNull())
        if (nextMode == "custom" && value.fullKm == null) {
            Toast.makeText(context, R.string.crp_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val captured = NativeStore.snapshot(context)
                    if (!CouiRangeStore.matches(context, state, captured)) false
                    else CouiRangeStore.save(context, captured, value).also {
                        if (it) {
                            CouiRangeStore.syncSaved(context, state, captured)
                            MonitorService.refreshServiceReadingNow()
                        }
                    }
                }
                if (couiBatteryIdentity(repository.state.value) == identity) {
                    if (saved) couiRangeRevision.value += 1
                    else Toast.makeText(context, R.string.crp_save_failed, Toast.LENGTH_SHORT).show()
                }
            } finally { busy = false }
        }
    }
    Column(modifier.fillMaxWidth()) {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
            CardListGroup {
                item {
                    OverlayDropdownPreference(
                        items = listOf(stringResource(R.string.crp_default), stringResource(R.string.crp_custom), stringResource(R.string.crp_estimated)),
                        selectedIndex = CouiRangePolicy.modes.indexOf(mode).coerceAtLeast(0),
                        title = stringResource(R.string.crp_source),
                        onSelectedIndexChange = { index ->
                            if (!busy) {
                                mode = CouiRangePolicy.modes[index]
                                if (mode != "custom" || data.preferences.fullKm != null) save(mode)
                            }
                        },
                    )
                }
                if (mode != "default") item {
                    BasicComponent(title = stringResource(R.string.crp_reserve_note), summary = when (data.estimate.basis) {
                        "previous" -> if (mode == "estimated") stringResource(R.string.crp_previous) else null
                        "current" -> if (mode == "estimated") stringResource(R.string.crp_current) else null
                        else -> if (mode == "estimated") stringResource(R.string.crp_no_history) else null
                    })
                }
            }
        }
        if (mode == "custom") {
            InputView(value = fullKm, onValueChange = { fullKm = it }, enabled = !busy,
                title = stringResource(R.string.crp_full_title), label = stringResource(R.string.crp_full_hint),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp))
            androidx.compose.foundation.layout.Box(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Button(onClick = { save("custom") }, enabled = !busy,
                    colors = ButtonDefaults.buttonColorsPrimary(), materialBackdrop = false) {
                    Text(stringResource(R.string.crp_save))
                }
            }
        }
    }
}
