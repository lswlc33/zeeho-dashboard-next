package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppVehicleStatus
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.JsonObject

/** Do not even inspect location fields while hidden. No coordinates, geometry or geocoding here. */
internal fun serverAddressForDisplay(visible: Boolean, status: AppVehicleStatus?): String? {
    if (!visible) return null
    val home = status?.raw ?: return null
    val address = home.text("address").ifBlank {
        (home["location"] as? JsonObject)?.text("address", "addressName").orEmpty()
    }
    return address.takeIf { it.isNotBlank() }?.take(512)
}
