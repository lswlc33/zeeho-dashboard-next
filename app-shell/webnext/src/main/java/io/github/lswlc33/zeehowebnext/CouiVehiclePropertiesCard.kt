package io.github.lswlc33.zeehowebnext

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.CloudFill
import io.github.suqi8.coui.kmp.icon.extended.GridView
import io.github.suqi8.coui.kmp.icon.extended.Months
import io.github.suqi8.coui.kmp.icon.extended.Scan
import io.github.suqi8.coui.kmp.theme.COUITheme
import org.json.JSONObject

@Composable
internal fun CouiVehiclePropertiesCard(
    vehicle: CouiVehicle,
    home: JSONObject,
    modifier: Modifier = Modifier,
) {
    val cloudBoxVersion = home.optJSONArray("iotProperties")?.couiObjects()
        ?.firstOrNull { it.optString("identify") == "TBOX_Firmware" }
        ?.couiText("value", fallback = "").orEmpty()

    Card(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
                Text(stringResource(R.string.me_vehicle_props), style = COUITheme.textStyles.headlineS)
                if (vehicle.name.isNotBlank() && vehicle.name != vehicle.vin) {
                    Text(
                        text = vehicle.name,
                        style = COUITheme.textStyles.bodyS,
                        color = COUITheme.colorScheme.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            CardListGroup {
                item {
                    VehiclePropertyRow(
                        title = stringResource(R.string.coui_model),
                        value = home.couiText("vehicleType", "type", "typeName"),
                        icon = COUIIcons.GridView,
                    )
                }
                item {
                    VehiclePropertyRow(
                        title = stringResource(R.string.coui_vin),
                        value = vehicle.vin.ifBlank { "—" },
                        icon = COUIIcons.Scan,
                    )
                }
                item {
                    VehiclePropertyRow(
                        title = stringResource(R.string.coui_cloud_box),
                        value = cloudBoxVersion,
                        icon = COUIIcons.CloudFill,
                    )
                }
                item {
                    VehiclePropertyRow(
                        title = stringResource(R.string.coui_activate_date),
                        value = home.couiText("activationDate"),
                        icon = COUIIcons.Months,
                    )
                }
            }
        }
    }
}

@Composable
private fun VehiclePropertyRow(title: String, value: String, icon: ImageVector) {
    val text = value.ifBlank { stringResource(R.string.cf_not_available) }
    BasicComponent(
        title = title,
        startAction = { Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp)) },
        endActions = { CouiTrailingValue(text) },
    )
}
