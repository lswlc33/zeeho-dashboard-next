package io.github.lswlc33.zeehowebnext

import org.json.JSONObject
import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingResolver as SharedResolver

/** 只含设置读取证据；失败不会被补成 false、0 或伪造选项。 */
internal data class VehicleSettingsSnapshot(
    val values: JSONObject? = null,
    val battery: JSONObject? = null,
    val capabilities: List<JSONObject> = emptyList(),
    val powers: List<CouiVehicleSettingPolicy.ChargePowerOption> = emptyList(),
    val inductiveGeneration: Int = 0,
    val speedReadValid: Boolean = false,
    val tireSettingsLoaded: Boolean = false,
    val meterBatteryConfirmed: Boolean = false,
)

/** 页面会话的展示上下文；凭据和写入授权仍由 Guard/Repository 校验。 */
internal data class VehicleSettingsContext(
    val model: String = "",
    val demo: Boolean = false,
    val shared: Boolean = false,
    val loading: Boolean = false,
    val writing: Boolean = false,
    val writingKeys: Set<String> = emptySet(),
    val hasVehicle: Boolean = true,
    val combo: Boolean = false,
    val seatLoaded: Boolean = false,
    val seatEditable: Boolean = false,
    val seatSaving: Boolean = false,
    val showUnavailable: Boolean = false,
    val wsFirmware: Boolean = false,
)

internal data class ResolvedVehicleSetting(
    val spec: VehicleSetting,
    val raw: String,
    val supported: Boolean,
    val visible: Boolean,
    val modelAllowed: Boolean,
    val issue: CouiSettingDisplayPolicy.Issue?,
    val explanation: String?,
    val canOpen: Boolean,
    val canEdit: Boolean,
)

internal data class ResolvedVehicleEntry(
    val definition: VehicleEntryDefinition,
    val setting: ResolvedVehicleSetting? = null,
    val enabled: Boolean,
    val canOpen: Boolean,
    val canEdit: Boolean,
)

internal data class VehicleSettingsPageModel(
    val groups: Map<VehicleGroup, List<ResolvedVehicleEntry>>,
    val independent: List<ResolvedVehicleEntry>,
) {
    val visibleCount: Int get() = groups.values.sumOf { it.size } + independent.size
    val openableCount: Int get() = groups.values.flatten().count { it.canOpen } + independent.count { it.canOpen }
    val editableCount: Int get() = groups.values.flatten().count { it.canEdit } + independent.count { it.canEdit }
}

/** Android DTO/JSON projection; all availability and option resolution is common production code. */
internal object CouiVehicleSettingResolver {
    fun orderForDisplay(rows:List<ResolvedVehicleEntry>):List<ResolvedVehicleEntry> {
        val ids = SharedResolver.orderForDisplay(rows.map { row ->
            val definition = io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingCatalog.entries.first { it.id == row.definition.id }
            io.github.lswlc33.zeehocoui.vehicle.settings.ResolvedVehicleEntry(definition, row.setting?.let { io.github.lswlc33.zeehocoui.vehicle.settings.ResolvedVehicleSetting(it.spec.shared(),it.raw,it.supported,it.visible,it.modelAllowed,it.issue?.let { issue -> io.github.lswlc33.zeehocoui.vehicle.settings.CouiSettingDisplayPolicy.Issue.valueOf(issue.name) },it.explanation,it.canOpen,it.canEdit) },row.enabled,row.canOpen,row.canEdit)
        }).map { it.definition.id }
        return ids.map { id -> rows.first { it.definition.id == id } }
    }
    fun withReadbackField(spec:VehicleSetting,values:JSONObject?) = SharedResolver.withReadbackField(spec.shared(),values.settingsJson()).android()
    fun vehicleNotes(spec:VehicleSetting,values:JSONObject?) = SharedResolver.vehicleNotes(spec.shared(),values.settingsJson())
    fun valueOf(spec:VehicleSetting,snapshot:VehicleSettingsSnapshot) = SharedResolver.valueOf(spec.shared(),snapshot.shared())
    fun supported(spec:VehicleSetting,context:VehicleSettingsContext,snapshot:VehicleSettingsSnapshot) = SharedResolver.supported(spec.shared(),context.shared(),snapshot.shared())
    fun resolve(original:VehicleSetting,context:VehicleSettingsContext,snapshot:VehicleSettingsSnapshot,text:(Int,List<Any>)->String) = SharedResolver.resolve(original.shared(),context.shared(),snapshot.shared(),settingsText(text)).android()
    fun resolvePage(context:VehicleSettingsContext,snapshot:VehicleSettingsSnapshot,text:(Int,List<Any>)->String) = SharedResolver.resolvePage(context.shared(),snapshot.shared(),settingsText(text)).android()
    fun parseChargePowerOptions(data:Any?) = SharedResolver.parseChargePowerOptions(data.settingsElement()).map { CouiVehicleSettingPolicy.ChargePowerOption(it.watts,it.gear) }
    fun hasLithiumReadings(snapshot:VehicleSettingsSnapshot) = SharedResolver.hasLithiumReadings(snapshot.shared())
    fun options(spec:VehicleSetting,snapshot:VehicleSettingsSnapshot,text:(Int,List<Any>)->String) = SharedResolver.options(spec.shared(),snapshot.shared(),settingsText(text)).android()
}
