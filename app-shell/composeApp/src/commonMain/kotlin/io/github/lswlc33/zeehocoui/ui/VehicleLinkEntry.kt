package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.resources.Res
import io.github.lswlc33.zeehocoui.resources.vs_cl_title
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_cast
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_cast_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_carlife
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_carlife_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_navigation
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_navigation_hint
import io.github.lswlc33.zeehocoui.resources.vs_vehicle_link_subtitle
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.jetbrains.compose.resources.stringResource

/** Top level vehicle settings entry for the three outputs that share the vehicle link. */
@Composable
internal fun VehicleLinkEntry(onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    MediaHomeSurfaceCard(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
        cornerRadius = 20.dp,
        insideMargin = PaddingValues(0.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(Res.string.vs_cl_title), style = COUITheme.textStyles.headlineS)
            Text(stringResource(Res.string.vs_vehicle_link_subtitle), style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VehicleLinkAction(stringResource(Res.string.vs_vehicle_link_cast), stringResource(Res.string.vs_vehicle_link_cast_hint), { onOpen("cast") }, Modifier.fillMaxWidth(0.32f))
                VehicleLinkAction(stringResource(Res.string.vs_vehicle_link_carlife), stringResource(Res.string.vs_vehicle_link_carlife_hint), { onOpen("vehicle_link") }, Modifier.fillMaxWidth(0.32f))
                VehicleLinkAction(stringResource(Res.string.vs_vehicle_link_navigation), stringResource(Res.string.vs_vehicle_link_navigation_hint), { onOpen("projection_navigation") }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun VehicleLinkAction(title: String, summary: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(COUITheme.colorScheme.backgroundWithCard)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelPrimary)
        Text(summary, style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary, maxLines = 2)
    }
}
