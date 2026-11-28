package io.github.lswlc33.zeehowebnext

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.graphics.drawable.toBitmap
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.layout.UserStatementListItem
import io.github.suqi8.coui.kmp.overlay.OverlayUserStatementDialog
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
        prefs.getString("accent", "blue").orEmpty(), prefs.getBoolean("monet_enabled", false))
    COUITheme(controller = controller, textStyles = CouiFonts.textStyles()) {
        val dark = COUITheme.colorScheme.isDark
        DisposableEffect(dark) { onDarkChanged(dark); onDispose {} }
        val logo = remember(context) {
            BitmapPainter(context.applicationInfo.loadIcon(context.packageManager).toBitmap(160, 160).asImageBitmap())
        }
        Scaffold {
            Box(Modifier.fillMaxSize().background(COUITheme.colorScheme.backgroundWithCard))
            // 返回不绕过首次声明；显式退出也不会记为已确认。
            BackHandler { }
            CouiOverlayLifetime {
                OverlayUserStatementDialog(
                    show = true, onConfirm = onContinue, onExit = onExit,
                    logo = logo, appName = stringResource(R.string.app_name),
                    // COUI 的 appMessage 和 listItems 二选一；首行保留软件介绍。
                    listItems = listOf(
                        UserStatementListItem(stringResource(R.string.cuu_welcome_body)),
                        UserStatementListItem(stringResource(R.string.cuu_permission_network), stringResource(R.string.cuu_permission_network_hint)),
                        UserStatementListItem(stringResource(R.string.cuu_permission_nearby), stringResource(R.string.cuu_permission_nearby_hint)),
                        UserStatementListItem(stringResource(R.string.cuu_permission_location), stringResource(R.string.cuu_permission_location_hint)),
                        UserStatementListItem(stringResource(R.string.cuu_permission_notifications), stringResource(R.string.cuu_permission_notifications_hint)),
                        UserStatementListItem(stringResource(R.string.cuu_permission_projection), stringResource(R.string.cuu_permission_projection_hint)),
                        UserStatementListItem(stringResource(R.string.cuu_permission_microphone), stringResource(R.string.cuu_permission_microphone_hint)),
                    ),
                    confirmText = stringResource(R.string.cuu_welcome_continue),
                    exitText = stringResource(R.string.cuu_welcome_exit),
                    enableWindowDim = true, onDismissRequest = null,
                )
            }
        }
    }
}
