package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.navigation.CouiRoute
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.*
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun SharedNativeSettingsEntries(widgetsAvailable: Boolean, onOpen: (String) -> Unit) {
    val route = CouiRoute.SystemSurfaces.path
    val capabilities = LocalAppHostCapabilities.current
    if (!widgetsAvailable || !capabilities.allowsRoute(route)) return
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 10.dp)) {
        CardListGroup {
            item {
                ArrowPreference(title = stringResource(Res.string.widget_title), onClick = { onOpen(route) })
            }
            if (capabilities.allowsRoute(CouiRoute.Notifications.path)) item {
                ArrowPreference(title = stringResource(Res.string.widget_notifications_title),
                    onClick = { onOpen(CouiRoute.Notifications.path) })
            }
        }
    }
}
