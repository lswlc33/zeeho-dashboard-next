package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.HomeSurfaceButton as Button
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.InstallLoadProgress
import io.github.suqi8.coui.kmp.basic.InstallLoadState
import io.github.suqi8.coui.kmp.basic.InstallLoadStyle
import io.github.suqi8.coui.kmp.basic.Text

/** The real byte progress fills the primary capsule; only the separate cancel action is interactive. */
@Composable
internal fun CouiUpdateDownloadActions(progress: Float, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val known = progress.isFinite() && progress >= 0f
    val fraction = if (known) progress.coerceIn(0f, 1f) else 0f
    val label = if (known) stringResource(R.string.cuu_downloading_percent, (fraction * 100).toInt())
        else stringResource(R.string.cuu_busy)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        InstallLoadProgress(
            text = label, onClick = {}, state = InstallLoadState.Loading, progress = fraction,
            style = InstallLoadStyle.Large,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clearAndSetSemantics {
                contentDescription = label
                progressBarRangeInfo = if (known) ProgressBarRangeInfo(fraction, 0f..1f)
                    else ProgressBarRangeInfo.Indeterminate
            },
        )
        Button(
            onClick = onCancel, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(), materialBackdrop = false,
        ) { Text(stringResource(R.string.cuu_cancel_download)) }
    }
}
