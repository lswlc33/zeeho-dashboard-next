package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingPreview as SharedPreview

internal object CouiVehicleSettingPreview {
    fun required(preview:Boolean,accountsLoaded:Boolean,noVehicleConfirmed:Boolean=false) = SharedPreview.required(preview,accountsLoaded,noVehicleConfirmed)
    fun resolve(text:(Int,List<Any>)->String = { _,_-> "" }) = SharedPreview.resolve(settingsText(text)).android()
    fun rawValue(spec:VehicleSetting) = SharedPreview.rawValue(spec.shared())
}
