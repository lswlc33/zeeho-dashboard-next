package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

// 合成车型与状态：验证 OTA 车型放行策略，不连接真实设备或账号。
private fun state(
    model: String = "AE5i",
    demo: Boolean = false,
    shared: Boolean = false,
    homeVin: String = "SYNVIN0000000001",
    homeModel: String? = null,
    vehicleModel: String? = null,
): CouiState {
    val vehicle = CouiVehicle(
        vin = "SYNVIN0000000001",
        name = "合成车辆",
        ownerAccountId = "synthetic-account",
        raw = JSONObject().apply {
            put("vehicleType", vehicleModel ?: model)
            if (shared) put("sharedFlag", "1")
        },
    )
    val home = JSONObject().apply {
        put("vinNo", homeVin)
        put("vehicleType", homeModel ?: model)
    }
    return CouiState(
        accounts = listOf(CouiAccount(id = "synthetic-account", token = "synthetic", userid = "1")),
        currentAccountId = "synthetic-account",
        vehicles = listOf(vehicle),
        selectedVin = vehicle.vin,
        selectedVehicleAccountId = "synthetic-account",
        responses = mapOf("vehicle_home" to CouiReply(ok = true, code = "OK", data = home)),
        demo = demo,
    )
}

fun main() {
    // 归一化：空格（含全角）与大小写不影响判定。
    val policy = MeterOtaPolicy
    check(policy.allowedModels().isNotEmpty())

    // AE5i 仍放行；AE4 非黑白屏（TFT）配置本次一并放行。
    val tftModels = listOf(
        "AE5i", "AE5I", " ae5i ",
        "AE4 Pro MY25", "AE4 Max MY25",
        "AE4 Pro2", "AE4 Pro2+", "AE4 Max2", "AE4 Max2+",
        "AE4 SE+ 升级版", "AE4i Pro+",
    )
    for (model in tftModels) {
        check(policy.available(state(model = model))) { "手机 OTA 应可用：$model" }
    }

    // 黑白屏（LCD）配置与其它车型保持不放行。
    val lcdModels = listOf(
        "AE4 旧款", "AE4 MY25", "AE4 SE+ 旧款",
        "AE3", "AE3 Pro", "AE3i Pro", "AE6 26款", "AE7", "EZ4 Pro", "MO3 Pro", "AE5", "AE4", "AE4 SE+",
    )
    for (model in lcdModels) {
        check(!policy.available(state(model = model))) { "手机 OTA 不应可用：$model" }
    }

    // 放行表本身只含非黑白屏配置，且不含 AE3 系列。
    check(policy.allowedModels().none { it.startsWith("AE4MY") || it.contains("旧款") || it.startsWith("AE3") })

    // 演示车辆与共享车辆始终不放行。
    check(!policy.available(state(model = "AE4 Pro MY25", demo = true)))
    check(!policy.available(state(model = "AE4 Pro MY25", shared = true)))

    // 首页 vehicle_home 只在同 VIN 时采信；VIN 不一致或型号为空时退回车辆原始数据。
    check(meterVehicleModel(state(model = "AE4 MY25", homeVin = "OTHER", homeModel = "AE5i")) == "AE4MY25")
    check(meterVehicleModel(state(model = "AE5i", homeVin = "SYNVIN0000000001", homeModel = "AE4 Pro2+")) == "AE4PRO2+")
    check(meterVehicleModel(state(model = "AE4 Max2", homeVin = "OTHER", homeModel = "")) == "AE4MAX2")

    // AE5i 专属控制不被 AE4 TFT 车型继承。
    check(policy.ae5iOnly(state(model = "AE5i")))
    check(!policy.ae5iOnly(state(model = "AE4 Pro MY25")))

    // 没有车辆时不放行。
    check(!policy.available(CouiState()))
    check(!policy.ae5iOnly(CouiState()))

    println("Meter OTA model policy checks passed: " + policy.allowedModels().size + " allowed models")
}
