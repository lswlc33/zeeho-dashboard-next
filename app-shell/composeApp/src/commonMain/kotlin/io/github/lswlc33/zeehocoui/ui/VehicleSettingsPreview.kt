package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlin.math.roundToInt

/** 无真实车辆时的离线样例；不接收账号、VIN、网络回读或写入入口。 */
object CouiVehicleSettingPreview {
    // 空车辆本身不是无车证明；只接受已知预览或成功列表确认的空车库。
    fun required(preview: Boolean, accountsLoaded: Boolean, noVehicleConfirmed: Boolean = false): Boolean =
        accountsLoaded && (preview || noVehicleConfirmed)

    fun resolve(text: (Int, List<Any>) -> String = { _, _ -> "" }): VehicleSettingsPageModel {
        val entries = CouiVehicleSettingCatalog.visibleEntries.filterNot {
            it.visibilityRule == VehicleVisibilityRule.MeterBattery || it.visibilityRule == VehicleVisibilityRule.WsFirmware
        }.map { definition ->
            val setting = definition.setting?.let { original ->
                val spec = CouiVehicleSettingResolver.options(original, VehicleSettingsSnapshot(), text)
                ResolvedVehicleSetting(
                    spec = spec, raw = rawValue(spec), supported = false, visible = true,
                    modelAllowed = true, issue = null, explanation = null, canOpen = false, canEdit = false,
                )
            }
            ResolvedVehicleEntry(definition, setting, enabled = false, canOpen = false, canEdit = false)
        }
        return VehicleSettingsPageModel(
            groups = CouiVehicleSettingCatalog.orderedGroups.associateWith { group ->
                CouiVehicleSettingResolver.orderForDisplay(entries.filter { it.definition.group == group })
            }.filterValues { it.isNotEmpty() },
            independent = entries.filter { it.definition.slot == VehicleEntrySlot.Independent },
        )
    }

    /** 合成值只供只读列表显示，不能充当真实车辆的状态证据或保存参数。 */
    fun rawValue(spec: VehicleSetting): String = when {
        spec.bodyKind in setOf("nfc", "share") -> ""
        spec.bodyKind == "ck_mode" -> CouiVehicleSettingPolicy.CkMode.Independent.key
        spec.bodyKind == "tire_band" -> "1.9–2.8"
        spec.bodyKind.startsWith("speed:") -> CouiVehicleSettingPolicy.speedPresets(
            spec.bodyKind.substringAfter(':'), null, null,
        ).filter { it != 999 }.let { it[it.size / 2].toString() }
        spec.bodyKind == "chargePower" -> CouiVehicleSettingPolicy.chargePowerOptions(emptyList()).first().watts.toString()
        spec.fromBattery -> if (spec.key == "voltage") "71.6" else "9.8"
        spec.noState || spec.control == VehicleControl.Switch -> "1"
        spec.control == VehicleControl.Slider -> {
            val intervals = spec.steps + 1
            val fraction = if (spec.steps > 0) (intervals * 0.7f).roundToInt().toFloat() / intervals else 0.7f
            (spec.range.start + (spec.range.endInclusive - spec.range.start) * fraction).roundToInt().toString()
        }
        spec.options.isNotEmpty() -> spec.options.last().first
        spec.group == VehicleGroup.Shortcut -> CouiVehicleSettingPolicy.buttonActions(emptyList(), 0).last().value.toString()
        spec.control == VehicleControl.Value && spec.unit == "W" -> "702"
        else -> "1"
    }
}
