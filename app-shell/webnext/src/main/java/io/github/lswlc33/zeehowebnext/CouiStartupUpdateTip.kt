package io.github.lswlc33.zeehowebnext

import android.content.SharedPreferences
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.TopTips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

@Composable
internal fun rememberCouiStartupUpdateTip(foregroundOpen: Int, updates: CouiUpdateDialogsState?): (@Composable () -> Unit)? {
    val context = LocalContext.current
    val host = remember(context) { updateActivity(context) }
    val preferences = remember(context) { context.getSharedPreferences("webnext", 0) }
    var line by remember(preferences) { mutableStateOf(UpdateChecker.softwareLine(context)) }
    var update by remember { mutableStateOf<UpdateChecker.Metadata?>(null) }
    var dismissedVersion by rememberSaveable { mutableStateOf<Long?>(null) }
    DisposableEffect(preferences) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == WebCache.K_PANEL_LINE) line = UpdateChecker.softwareLine(context)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(host, foregroundOpen, line) {
        if (host == null || foregroundOpen == 0) return@LaunchedEffect
        val result = runInterruptible(Dispatchers.IO) { UpdateChecker.queryStartupTip(host) }
        update = result?.takeIf { it.line == line && it.current(host) }
    }
    val candidate = update?.takeIf { it.line == line && it.current(host) && it.code != dismissedVersion }
    return if (host != null && candidate != null) {
        {
            CouiStartupUpdateBanner(
                onUpdate = { updates?.choose(candidate) },
                onDismiss = { dismissedVersion = candidate.code },
            )
        }
    } else null
}

@Composable
internal fun CouiStartupUpdateBanner(onUpdate: () -> Unit, onDismiss: () -> Unit) {
    TopTips(
        text = stringResource(R.string.cuu_home_available),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        actionText = stringResource(R.string.cuu_home_update),
        onAction = onUpdate,
        onClose = onDismiss,
    )
}
