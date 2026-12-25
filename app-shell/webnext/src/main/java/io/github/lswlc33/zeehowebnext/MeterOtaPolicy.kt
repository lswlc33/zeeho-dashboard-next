package io.github.lswlc33.zeehowebnext

/**
 * 仪表 OTA（手机 OTA 与离线整包刷写）的车辆使用范围。
 *
 * 车型/固件兼容性不再在推送前拦截：自有车辆（非演示、非共享）选择包后即可直接发起推送，
 * 是否接受由仪表侧决定。AE3 系列仍走自己的本地 OTA 页面。
 */
internal object MeterOtaPolicy {
    /**
     * 手机 OTA / 离线整包刷写是否可用：仅要求自有车辆（非演示、非共享），不检测车型。
     * 与 AE5i 专属的仪表显示/按键控制（[ae5iMeterVehicle]）分开，避免把显示控制一起放开。
     */
    fun available(state: CouiState): Boolean =
        !state.demo && state.vehicle?.isSharedVehicle() == false

    /** 仅 AE5i：仪表显示与自定义按键控制的放行条件。 */
    fun ae5iOnly(state: CouiState): Boolean =
        !state.demo && state.vehicle?.isSharedVehicle() == false && meterVehicleModel(state) == "AE5I"
}
