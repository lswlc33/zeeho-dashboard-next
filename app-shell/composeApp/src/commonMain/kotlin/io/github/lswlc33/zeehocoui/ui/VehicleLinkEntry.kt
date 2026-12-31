package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.platform.LocalAppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_carlife
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_carlife_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_carplay_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_cast
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_cast_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_navigation
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_navigation_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_title
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

/** Top-level vehicle settings card for the three projection workspaces. */
@Composable
internal fun VehicleLinkEntry(onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val linkHint = stringResource(
        if (LocalAppHostCapabilities.current.carPlay) Res.string.vs_vehicle_link_carplay_hint
        else Res.string.vs_vehicle_link_carlife_hint
    )
    MediaHomeSurfaceCard(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        cornerRadius = 20.dp,
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(Res.string.vs_vehicle_link_title), style = COUITheme.textStyles.headlineS)
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VehicleLinkAction(stringResource(Res.string.vs_vehicle_link_cast), stringResource(Res.string.vs_vehicle_link_cast_hint), { onOpen("projection_mirror") }, Modifier.weight(1f).fillMaxHeight())
                VehicleLinkAction(stringResource(Res.string.vs_vehicle_link_carlife), linkHint, { onOpen("projection_car_link") }, Modifier.weight(1f).fillMaxHeight())
                VehicleLinkAction(stringResource(Res.string.vs_vehicle_link_navigation), stringResource(Res.string.vs_vehicle_link_navigation_hint), { onOpen("projection_navigation") }, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun VehicleLinkAction(title: String, summary: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.mediaHomeSurfaceBackground(
            RoundedCornerShape(14.dp),
            defaultColor = COUITheme.colorScheme.backgroundWithCard,
            surfaceAlpha = if (LocalMediaRootWallpaper.current) 0.42f else null,
        )
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(summary, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
