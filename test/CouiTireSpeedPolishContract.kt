package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.SharedPreferences

/** 仅使用合成身份和假磁盘，执行极速/身份纯策略及从页面提取的 CkModeStore。 */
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

    val account = CouiTireSpeedPolicy.AccountIdentity("SYNTHETIC-ACCOUNT", "SYNTHETIC-TOKEN", "SYNTHETIC-USER")
    val owner = CouiTireSpeedPolicy.AccountIdentity("SYNTHETIC-OWNER", "SYNTHETIC-OWNER-TOKEN", "SYNTHETIC-OWNER-USER")
    val identity = CouiTireSpeedPolicy.EditIdentity(7, 9, account, owner, "SYNTHETIC-VIN", false, false)
    expect(p.editable(identity), "完整自有车辆身份允许编辑")
    for (readOnly in listOf(identity.copy(demo = true), identity.copy(shared = true), identity.copy(vin = ""),
        identity.copy(account = null), identity.copy(owner = null), identity.copy(owner = owner.copy(token = "")))) {
        expect(!p.editable(readOnly), "演示、共享、缺账号/VIN/属主必须只读")
    }
    println("PASS 设置编辑身份与演示/共享只读门禁；云端胎压另由 cloud contract 验证")

    // 坐垫感知显隐是纯本机显示偏好，共享车辆也必须能改；其余身份门禁与 editable 保持一致。
    expect(p.seatVisibilityEditable(identity), "自有车辆可修改本机坐垫显隐")
    expect(p.seatVisibilityEditable(identity.copy(shared = true)), "共享车辆仍可修改本机坐垫显隐")
    for (readOnly in listOf(identity.copy(demo = true), identity.copy(vin = ""),
        identity.copy(account = null), identity.copy(owner = null), identity.copy(owner = owner.copy(token = "")))) {
        expect(!p.seatVisibilityEditable(readOnly), "演示、缺账号/VIN/属主仍必须只读")
    }
    println("PASS 坐垫显隐本机偏好允许共享车辆，演示与缺身份仍只读")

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
