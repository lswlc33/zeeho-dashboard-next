package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.vehicle.settings.*
import kotlinx.serialization.json.*
import org.json.JSONObject

internal fun JSONObject?.settingsJson(): JsonObject? = this?.let { Json.parseToJsonElement(it.toString()) as? JsonObject }
internal fun Any?.settingsElement(): JsonElement? = when (this) {
    null, JSONObject.NULL -> null
    is org.json.JSONObject, is org.json.JSONArray -> Json.parseToJsonElement(toString())
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    else -> JsonPrimitive(toString())
}
internal fun CouiReply.settingsReply() = VehicleSettingsReply(ok, data.settingsElement(), message)
internal fun VehicleGroup.shared() = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleGroup.valueOf(name)
internal fun io.github.lswlc33.zeehocoui.vehicle.settings.VehicleGroup.android() = VehicleGroup.valueOf(name)
internal fun VehicleSetting.shared() = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSetting(group.shared(), vehicleSettingsCommonKey(title), key, capabilities, command,
    io.github.lswlc33.zeehocoui.vehicle.settings.VehicleControl.valueOf(control.name), options.map { it.first to if(it.second == 0) 0 else vehicleSettingsCommonKey(it.second) },
    range, steps, endpoint, supportParents, bodyKind, modelAe7, modelJoystick, version, noWrite, displayKey, gateKey, unit,
    valueCommand, fromBattery, dedupeKey, optionLabels, noState)
internal fun io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSetting.android() = VehicleSetting(group.android(), vehicleSettingsAndroidResource(title), key, capabilities, command,
    VehicleControl.valueOf(control.name), options.map { it.first to if(it.second == 0) 0 else vehicleSettingsAndroidResource(it.second) },
    range, steps, endpoint, supportParents, bodyKind, modelAe7, modelJoystick, version, noWrite, displayKey, gateKey, unit,
    valueCommand, fromBattery, dedupeKey, optionLabels, noState)
internal fun io.github.lswlc33.zeehocoui.vehicle.settings.VehicleEntryDefinition.android() = VehicleEntryDefinition(id, group?.android(), vehicleSettingsAndroidResource(title),
    setting?.android(), VehicleEntryKind.valueOf(kind.name), VehicleEntrySlot.valueOf(slot.name), destination,
    VehicleEntryNaming(VehicleValueNaming.valueOf(naming.value.name), VehicleOptionNaming.valueOf(naming.options.name)), afterId, visibleInLayout)
internal fun VehicleSettingsSnapshot.shared() = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsSnapshot(values.settingsJson(), battery.settingsJson(), capabilities.mapNotNull { it.settingsJson() },
    powers.map { io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy.ChargePowerOption(it.watts,it.gear) }, inductiveGeneration, speedReadValid, tireSettingsLoaded, meterBatteryConfirmed,
    itemsFreshness = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsFreshness.Live,
    infoFreshness = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsFreshness.Live,
    powersFreshness = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsFreshness.Live)
internal fun VehicleSettingsContext.shared() = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsContext(model,demo,shared,loading,writing,writingKeys,hasVehicle,combo,seatLoaded,seatEditable,seatSaving,showUnavailable, wsFirmware = wsFirmware)
internal fun io.github.lswlc33.zeehocoui.vehicle.settings.ResolvedVehicleSetting.android() = ResolvedVehicleSetting(spec.android(),raw,supported,visible,modelAllowed,
    issue?.let { CouiSettingDisplayPolicy.Issue.valueOf(it.name) },explanation,canOpen,canEdit)
internal fun io.github.lswlc33.zeehocoui.vehicle.settings.ResolvedVehicleEntry.android() = ResolvedVehicleEntry(definition.android(),setting?.android(),enabled,canOpen,canEdit)
internal fun io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsPageModel.android() = VehicleSettingsPageModel(groups.mapKeys { it.key.android() }.mapValues { it.value.map { r -> r.android() } }, independent.map { it.android() })
internal fun settingsText(text:(Int,List<Any>)->String): (Int,List<Any>)->String = { key,args -> text(vehicleSettingsAndroidResource(key),args) }
