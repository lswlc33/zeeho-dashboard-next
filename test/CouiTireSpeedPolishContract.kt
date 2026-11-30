package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences

/** 仅使用合成身份和假磁盘，执行实际纯策略及从页面提取的 TireBandStore。 */
fun main() {
    val p = CouiTireSpeedPolicy
    var assertions = 0
    fun expect(ok: Boolean, message: String) { assertions++; check(ok) { message } }
    fun <T> equal(actual: T, expected: T, message: String) = expect(actual == expected, "$message: $actual != $expected")

    val invalid = listOf(null, "", "  ", "null", "invalid", "NaN", "Infinity", "-1", "+1", "1.2", "1e2",
        "1000", "0x10", "１２", true, false, -1, 1000, 12.5, Double.NaN, Double.POSITIVE_INFINITY, Any())
    for (value in invalid) equal(p.currentSpeed(value), null, "缺失、空和非法速度不可伪造0/1")
    for ((raw, wanted) in listOf(0 to "0", 49 to "49", 65.0 to "65", 86L to "86", 999 to "999", " 049 " to "49")) {
        equal(p.currentSpeed(raw), wanted, "真实整数回读规范化")
    }
    for (mode in listOf("eco", "street", "sport")) {
        for (raw in invalid) expect(!CouiVehicleSettingPolicy.canEditValue(p.currentSpeed(raw).orEmpty(), "speed:$mode"),
            "每个模式必须独立拒绝缺值，能力表不参与此门禁")
        expect(CouiVehicleSettingPolicy.canEditValue("49", "speed:$mode"), "有效模式当前值仍可编辑")
        expect(!CouiVehicleSettingPolicy.canEditValue("", "speed:$mode", noState = true), "无状态例外不能绕过极速回读")
        expect(!CouiVehicleSettingPolicy.canEditValue("invalid", "speed:$mode"), "非法非空速度仍禁用")
    }
    val modes = listOf(49, null, 86).map(p::currentSpeed)
    equal(modes.map { CouiVehicleSettingPolicy.canEditValue(it.orEmpty(), "speed:eco") }, listOf(true, false, true), "三模式互不借值放行")
    equal(CouiVehicleSettingPolicy.speedPresets("eco", "15", "54"), (15..54).toList(), "原车型范围保留")
    equal(CouiVehicleSettingPolicy.speedPresets("sport", "70", "86").last(), 999, "原无限制选项保留")
    expect(CouiVehicleSettingPolicy.propertyWrites("63", "1000", "speed:eco").isEmpty(), "原写入范围校验保留")
    println("PASS 逐模式真实速度门禁、类型校验及原范围/写入校验")

    equal(p.band(1.5, 3.0), CouiTireSpeedPolicy.Band(1.5, 3.0), "合法边界")
    equal(p.band(1.900000095, 2.799999952), CouiTireSpeedPolicy.Band(1.9, 2.8), "滑块浮点值按0.1步长归一")
    for ((low, high) in listOf(1.9 to 1.9, 2.8 to 1.9, 1.49 to 2.8, 1.9 to 3.01,
        Double.NaN to 2.8, 1.9 to Double.POSITIVE_INFINITY, 1.91 to 1.94)) {
        equal(p.band(low, high), null, "交叉、相等、越界、非有限及归一后重合均拒绝")
    }
    for (raw in listOf(null, "", "bad", "1.9", "1.9,2.8,3.0", "2.8,1.9", "NaN,2.8", "1.4,2.8")) {
        equal(p.readBand(raw), p.defaultBand, "损坏的本地偏好整组安全回退")
    }
    equal(p.readBand("1.7,2.9"), CouiTireSpeedPolicy.Band(1.7, 2.9), "合法原偏好兼容")

    val account = CouiTireSpeedPolicy.AccountIdentity("SYNTHETIC-ACCOUNT", "SYNTHETIC-TOKEN", "SYNTHETIC-USER")
    val owner = CouiTireSpeedPolicy.AccountIdentity("SYNTHETIC-OWNER", "SYNTHETIC-OWNER-TOKEN", "SYNTHETIC-OWNER-USER")
    val identity = CouiTireSpeedPolicy.EditIdentity(7, 9, account, owner, "SYNTHETIC-VIN", false, false)
    val front = CouiTireSpeedPolicy.Band(1.9, 2.8)
    val rear = CouiTireSpeedPolicy.Band(2.0, 2.9)
    var writes = 0
    fun save(current: CouiTireSpeedPolicy.EditIdentity, f: CouiTireSpeedPolicy.Band = front,
        r: CouiTireSpeedPolicy.Band = rear): CouiTireSpeedPolicy.SaveResult =
        p.saveBands(identity, current, f, r) { _, _ -> writes++; true }
    for (changed in listOf(identity.copy(accountEpoch = 8), identity.copy(vehicleEpoch = 10),
        identity.copy(account = account.copy(id = "OTHER")), identity.copy(account = account.copy(token = "ROTATED")),
        identity.copy(account = account.copy(userId = "OTHER")), identity.copy(owner = owner.copy(id = "OTHER")),
        identity.copy(owner = owner.copy(token = "ROTATED")), identity.copy(owner = owner.copy(userId = "OTHER")),
        identity.copy(vin = "OTHER-VIN"), identity.copy(account = null), identity.copy(owner = null), identity.copy(demo = true))) {
        equal(save(changed), CouiTireSpeedPolicy.SaveResult.Stale, "任一账号/属主/车辆身份变化必须拒绝旧会话")
    }
    equal(writes, 0, "过期会话没有持久化副作用")
    for (readOnly in listOf(identity.copy(demo = true), identity.copy(shared = true), identity.copy(vin = ""),
        identity.copy(account = null), identity.copy(owner = null), identity.copy(owner = owner.copy(token = "")))) {
        equal(p.saveBands(readOnly, readOnly, front, rear) { _, _ -> writes++; true }, CouiTireSpeedPolicy.SaveResult.ReadOnly,
            "演示、共享、缺账号/VIN/属主必须只读")
    }
    equal(writes, 0, "只读会话没有持久化副作用")
    equal(save(identity, front.copy(low = front.high)), CouiTireSpeedPolicy.SaveResult.Invalid, "前轮无效禁止两轮落盘")
    equal(save(identity, r = rear.copy(high = rear.low)), CouiTireSpeedPolicy.SaveResult.Invalid, "后轮无效禁止两轮落盘")
    equal(writes, 0, "任一阈值无效都不允许部分保存")
    equal(p.saveBands(identity, identity, front, rear) { _, _ -> false }, CouiTireSpeedPolicy.SaveResult.Failed, "磁盘失败不能报成功")
    equal(p.saveBands(identity, identity, front, rear) { _, _ -> error("synthetic disk failure") }, CouiTireSpeedPolicy.SaveResult.Failed, "持久化异常不能报成功")
    equal(save(identity), CouiTireSpeedPolicy.SaveResult.Saved, "用户确认后合法会话可保存")
    equal(writes, 1, "两轮只触发一次持久化")
    println("PASS 胎压阈值、账号/VIN捕获、同VIN换属主、演示只读和失败报告")

    val context = SyntheticContext()
    expect(TireBandStore.write(context, identity.vin, front, rear), "生产存储成功返回true")
    equal(context.prefs.commits, 1, "生产前后轮只有一次commit")
    equal(context.prefs.values.keys, setOf("band_front_SYNTHETIC-VIN", "band_rear_SYNTHETIC-VIN"), "只能写捕获VIN的前后轮键")
    equal(TireBandStore.read(context, identity.vin, true), front, "前轮回读")
    equal(TireBandStore.read(context, identity.vin, false), rear, "后轮回读")
    expect(!TireBandStore.write(context, "", front, rear), "空VIN不得写入")
    expect(!TireBandStore.write(context, identity.vin, front.copy(high = front.low), rear), "存储层再次拒绝相等阈值")
    equal(context.prefs.commits, 1, "存储层拒绝时没有commit")
    context.prefs.succeed = false
    equal(p.saveBands(identity, identity, front, rear) { f, r -> TireBandStore.write(context, identity.vin, f, r) },
        CouiTireSpeedPolicy.SaveResult.Failed, "生产commit=false沿调用链传播失败")
    context.prefs.throwOnCommit = true
    equal(p.saveBands(identity, identity, front, rear) { f, r -> TireBandStore.write(context, identity.vin, f, r) },
        CouiTireSpeedPolicy.SaveResult.Failed, "生产commit异常沿调用链传播失败")
    println("PASS 生产TireBandStore双轮提交和错误传播（Android存储边界为合成替身）")
    kotlinx.coroutines.runBlocking {
        val prefs = SyntheticContext()
        val caller = Thread.currentThread()
        expect(CkModeStore.write(prefs, identity.vin, true) { true }, "组合模式可保存")
        expect(prefs.prefs.commitThread !== caller, "快捷键模式的磁盘提交不得阻塞调用线程")
        expect(CkModeStore.isCombo(prefs, identity.vin), "成功后可回读组合模式")
        expect(!CkModeStore.isCombo(prefs, "OTHER-VIN"), "车型模式仍只按原 VIN 保存")
        expect(!CkModeStore.write(prefs, identity.vin, false) { false }, "失效会话不得开始写入")
        var checks = 0
        expect(!CkModeStore.write(prefs, identity.vin, false) { ++checks == 1 }, "准备写入期间失效不得提交")
        equal(prefs.prefs.commits, 1, "两个失效会话无持久化副作用")
        prefs.prefs.succeed = false
        expect(!CkModeStore.write(prefs, identity.vin, false) { true }, "写盘失败不能视作已恢复独立模式")
        expect(CkModeStore.isCombo(prefs, identity.vin), "合成失败保留原有效快照")
    }
    println("PASS 快捷键模式生产存储离开调用线程、拒绝失效与反馈保存失败")
    println("$assertions assertions passed; no Gradle, account, vehicle or network access")
}

private class SyntheticContext : Context() {
    val prefs = SyntheticPreferences()
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
}
private class SyntheticPreferences : SharedPreferences {
    val values = linkedMapOf<String, String>()
    var commits = 0
    var commitThread: Thread? = null
    var succeed = true
    var throwOnCommit = false
    override fun getString(key: String, fallback: String?): String? = values[key] ?: fallback
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val staged = linkedMapOf<String, String>()
        override fun putString(key: String, value: String): SharedPreferences.Editor { staged[key] = value; return this }
        override fun commit(): Boolean {
            commits++
            commitThread = Thread.currentThread()
            if (throwOnCommit) error("synthetic commit failure")
            if (succeed) values.putAll(staged)
            return succeed
        }
    }
}
