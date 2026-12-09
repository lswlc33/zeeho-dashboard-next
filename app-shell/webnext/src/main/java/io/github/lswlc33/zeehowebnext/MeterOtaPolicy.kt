package io.github.lswlc33.zeehowebnext

/**
 * 仪表 OTA（手机 OTA 与离线整包刷写）的车型放行策略。
 *
 * 2026-12-09 用户要求：除 AE5i 外，**AE4 的非黑白屏（TFT）配置**同样开放 OTA 更新。
 * 型号复用 [meterVehicleModel]（同 VIN 才采信 `vehicle_home.vehicleType`，去空白转大写），
 * 精确匹配、不按前缀猜系列——AE4 旧款 / AE4 MY25 / AE4 SE+ 旧款仍是 LCD 黑白屏，保持不放行。
 * AE3 系列有自己的仪表包页面（`CouiAe3MeterPackagePage`），不属于本页放行范围。
 *
 * 依据 2026-11-12 官方屏幕资料表：AE4 Pro / Max MY25、AE4 Pro2、AE4 Pro2+ / Max2 / Max2+、
 * AE4 SE+ 升级版、AE4i Pro+ 为 TFT；新增同平台配置时在此追加一条精确型号即可。
 */
internal object MeterOtaPolicy {
    /** 手机 OTA 与离线整包刷写放行的仪表型号（去空白、大写）。 */
    val OTA_MODELS: Set<String> = setOf(
        "AE5I",          // AE5i 6.2" TFT
        "AE4PROMY25",    // AE4 Pro MY25 6.2" TFT
        "AE4MAXMY25",    // AE4 Max MY25 6.2" TFT
        "AE4PRO2",       // AE4 Pro2 5" TFT
        "AE4PRO2+",      // AE4 Pro2+ 6.2" TFT
        "AE4MAX2",       // AE4 Max2 6.2" TFT
        "AE4MAX2+",      // AE4 Max2+ 6.2" TFT
        "AE4SE+升级版",  // AE4 SE+ 升级版 5" TFT
        "AE4IPRO+"       // AE4i Pro+ 6.2" TFT
    )

    /** 型号是否命中放行表（型号需已按 [meterVehicleModel] 归一化）。 */
    fun modelAllowed(model: String): Boolean = model in OTA_MODELS

    /**
     * 手机 OTA / 离线整包刷写是否可用：自有车辆（非演示、非共享）且在放行型号表内。
     * 与 AE5i 专属的仪表显示/按键控制（[ae5iMeterVehicle]）分开，避免把显示控制一起放开。
     */
    fun available(state: CouiState): Boolean =
        !state.demo && state.vehicle?.isSharedVehicle() == false && modelAllowed(meterVehicleModel(state))

    /** 仅 AE5i：仪表显示与自定义按键控制的放行条件。 */
    fun ae5iOnly(state: CouiState): Boolean =
        !state.demo && state.vehicle?.isSharedVehicle() == false && meterVehicleModel(state) == "AE5I"

    /** 放行型号快照（只读，用于测试与排查）。 */
    fun allowedModels(): Set<String> = OTA_MODELS
}
