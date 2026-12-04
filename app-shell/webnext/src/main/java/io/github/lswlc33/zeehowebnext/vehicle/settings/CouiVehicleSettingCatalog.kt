package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingCatalog as SharedCatalog

/** Android resource/DTO projection; the common catalog is the only production registration. */
internal object CouiVehicleSettingCatalog {
    const val meterBatteryId = SharedCatalog.meterBatteryId
    val orderedGroups = SharedCatalog.orderedGroups.map { it.android() }
    val entries = SharedCatalog.entries.map { it.android() }
    val visibleEntries = entries.filter { it.visibleInLayout }
    val settings = entries.mapNotNull { it.setting }
    val independentEntries = SharedCatalog.independentEntries.map { it.android() }
    fun rows(group:VehicleGroup,joystick:Boolean,combo:Boolean,demo:Boolean) = SharedCatalog.rows(group.shared(),joystick,combo,demo).map { it.android() }
    fun <T> orderGroups(entries:List<T>,id:(T)->String):List<T> = SharedCatalog.orderGroups(entries,id)
    fun <T> orderRows(group:String,entries:List<T>,id:(T)->String):List<T> = SharedCatalog.orderRows(group,entries,id)
}
