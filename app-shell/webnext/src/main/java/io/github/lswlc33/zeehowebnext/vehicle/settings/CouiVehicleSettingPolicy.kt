package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPolicy as SharedPolicy

/** Compatibility DTOs preserve Android callers; all protocol decisions execute in commonMain. */
internal object CouiVehicleSettingPolicy {
    enum class SeatVisibility(val key: String, val hidesStatus: Boolean, val hidesOpenAction: Boolean) {
        ShowAll("off", false, false), HideStatus("status", true, false),
        HideOpenAction("cushion", false, true), HideAll("all", true, true);

        companion object {
            fun fromKey(key: String): SeatVisibility = entries.firstOrNull { it.key == key } ?: ShowAll
        }
    }

    enum class CkMode(val key: String) {
        Independent("independent"), Combo("combo");

        companion object {
            fun fromKey(key: String?): CkMode = if (key == Combo.key) Combo else Independent
        }
    }

    data class ButtonAction(
        val value: Int,
        val label: String,
        val fromCloud: Boolean = false,
        val functionCode: String? = null,
    )
    data class ChargePowerOption(val watts: Int, val gear: String)
    data class PropertyWrite(val command: String, val parameter: String, val version: String = "v2") {
        fun body(vin: String): Map<String, Any?> = linkedMapOf(
            "commond" to command, "commondParam" to parameter,
            "relatedFunctions" to null, "vcu" to vin, "version" to version,
        )
    }

    fun isAe5(model:String)=SharedPolicy.isAe5(model)
    fun isAe5Family(model:String)=SharedPolicy.isAe5Family(model)
    fun isAe7(model:String)=SharedPolicy.isAe7(model)
    fun isJoystick(model:String)=SharedPolicy.isJoystick(model)
    fun customKeyRowVisible(rowKey:String,joystick:Boolean,combo:Boolean,demo:Boolean)=SharedPolicy.customKeyRowVisible(rowKey,joystick,combo,demo)
    fun modeTopSpeedSupported(model:String,capabilitySupported:Boolean,current:String)=SharedPolicy.modeTopSpeedSupported(model,capabilitySupported,current)
    fun ae4ControllerSupported(model:String)=SharedPolicy.ae4ControllerSupported(model)
    fun controllerSupported(model:String)=SharedPolicy.controllerSupported(model)
    val ae4VoltageOptions=SharedPolicy.ae4VoltageOptions
    val ae4CurrentOptions=SharedPolicy.ae4CurrentOptions
    fun writeAccepted(ok:Boolean,data:Any?)=SharedPolicy.writeAccepted(ok,data)
    fun managementPanelSupported(shared:Boolean,reportedSupport:List<Boolean?>)=SharedPolicy.managementPanelSupported(shared,reportedSupport)
    fun canEditValue(current:String,kind:String,noState:Boolean=false)=SharedPolicy.canEditValue(current,kind,noState)
    fun validButtonCode(command:String,value:Int)=SharedPolicy.validButtonCode(command,value)
    fun buttonActions(cloud:List<ButtonAction>,inductiveGeneration:Int):List<ButtonAction> = SharedPolicy.buttonActions(cloud.map { SharedPolicy.ButtonAction(it.value,it.label,it.fromCloud,it.functionCode) },inductiveGeneration).map { ButtonAction(it.value,it.label,it.fromCloud,it.functionCode) }
    val chargePowerSlideWatts=SharedPolicy.chargePowerSlideWatts
    fun chargePowerStepText(watts:Int)=SharedPolicy.chargePowerStepText(watts)
    fun chargePowerWriteValue(index:Int,watts:List<Int>)=SharedPolicy.chargePowerWriteValue(index,watts)
    fun chargePowerOptions(raw:List<Pair<String,String>>):List<ChargePowerOption> = SharedPolicy.chargePowerOptions(raw).map { ChargePowerOption(it.watts,it.gear) }
    fun isLithiumBattery(tempC:Double?,soh:Double?)=SharedPolicy.isLithiumBattery(tempC,soh)
    fun batteryInfoNumber(root:Map<String,Any?>,key:String)=SharedPolicy.batteryInfoNumber(root,key)
    fun telemetryVoltage(value:Double?)=SharedPolicy.telemetryVoltage(value)
    fun telemetryTemperature(value:Double?)=SharedPolicy.telemetryTemperature(value)
    fun telemetrySame(a:Double?,b:Double?,eps:Double)=SharedPolicy.telemetrySame(a,b,eps)
    fun speedPresets(mode:String,minimum:String?,maximum:String?)=SharedPolicy.speedPresets(mode,minimum,maximum)
    fun customValue(raw:String,speed:Boolean)=SharedPolicy.customValue(raw,speed)
    fun propertyWrites(command:String,value:String,kind:String,version:String="v2",valueCommand:String="69"):List<PropertyWrite> = SharedPolicy.propertyWrites(command,value,kind,version,valueCommand).map { PropertyWrite(it.command,it.parameter,it.version) }
    fun phoneReminderBody(enabled:Boolean,vin:String,start:String,end:String)=SharedPolicy.phoneReminderBody(enabled,vin,start,end)
}
