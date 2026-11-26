package io.github.lswlc33.zeehowebnext

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.CardButtonPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.RadioButtonPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun CouiLocationPage(state: CouiState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val visibility = rememberCouiMapVisibility("home", listOf("home"))
    val home = state.obj("vehicle_home")
    val location = home.optJSONObject("location") ?: org.json.JSONObject()
    val longitude = location.optDouble("longitude", Double.NaN)
    val latitude = location.optDouble("latitude", Double.NaN)
    val valid = longitude.isFinite() && latitude.isFinite() && longitude in -180.0..180.0 && latitude in -90.0..90.0 && (longitude != 0.0 || latitude != 0.0)
    CouiPage(
        title = stringResource(R.string.coui_location), onBack = onBack, modifier = modifier,
        actions = { CouiMapPrivacyButton(visibility, track = false) },
    ) {
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                CardListGroup {
                item { BasicComponent(
                    title = if (visibility.shown) location.couiText("address", "locationAddress", fallback = state.vehicle?.name.orEmpty())
                        else stringResource(R.string.cp_address_hidden),
                    summary = when {
                        !visibility.shown -> stringResource(R.string.cp_location_hidden)
                        valid -> "$latitude, $longitude"
                        else -> stringResource(R.string.coui_no_data)
                    },
                ) }
                item { BasicComponent(title = stringResource(R.string.coui_open_map), enabled = visibility.shown && valid, onClick = {
                    if (!visibility.shown || !valid) return@BasicComponent
                    val uri = Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude")
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                }) }
                }
            }
        }
    }
}
