package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import io.github.suqi8.coui.kmp.basic.FullPageStatement
import io.github.suqi8.coui.kmp.theme.COUITheme

internal fun startupInstallStamp(context: Context): String {
    val info = context.packageManager.getPackageInfo(context.packageName, 0)
    return "${BuildConfig.VERSION_CODE}:${info.firstInstallTime}:${info.lastUpdateTime}"
}

@Composable
internal fun CouiWelcome(onContinue: () -> Unit, onExit: () -> Unit, onDarkChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
    val controller = rememberCouiThemeController(prefs.getString("theme_mode", "system").orEmpty(),
        accentColor(prefs.getString("accent", "blue").orEmpty()))
    BackHandler(onBack = onExit)
    COUITheme(controller = controller, textStyles = CouiFonts.textStyles()) {
        val dark = COUITheme.colorScheme.isDark
        DisposableEffect(dark) { onDarkChanged(dark); onDispose {} }
        FullPageStatement(
            title = stringResource(R.string.cuu_first_install),
            content = AnnotatedString(stringResource(R.string.cuu_welcome_body)),
            primaryButtonText = stringResource(R.string.cuu_welcome_continue),
            onPrimaryButtonClick = onContinue,
            modifier = Modifier.fillMaxSize().background(COUITheme.colorScheme.backgroundWithCard)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        )
    }
}
