package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

private var checks = 0
private fun eq(actual: Any?, expected: Any?, label: String) {
    checks++
    check(if (actual is Number && expected is Number) abs(actual.toDouble() - expected.toDouble()) < 1e-8 else actual == expected) {
        "$label: expected=$expected actual=$actual"
    }
}
private fun num(row: JSONObject, key: String) = CouiRangeStore.number(row.opt(key))
private fun cycle(row: JSONObject) = CouiRangeCycle(row.optLong("s"), row.optLong("e"), num(row, "odo0"), num(row, "odo0Soc"),
    num(row, "odo0At")?.toLong(), num(row, "odo1"), num(row, "odo1Soc"), num(row, "soc1") ?: num(row, "odo1Soc"))

fun main(args: Array<String>) {
    val cases = JSONArray(File(args[0]).readText())
    for (index in 0 until cases.length()) {
        val item = cases.optJSONObject(index)!!
        val home = item.optJSONObject("home")!!
        val battery = item.optJSONObject("battery")!!
        val rows = item.optJSONArray("sessions")!!
        val reading = CouiRangeReading(num(battery, "soc") ?: num(home, "soc"),
            home.optJSONObject("charge")?.let { if (it.optBoolean("known", true) && it.has("charging")) it.optBoolean("charging") else null },
            num(home, "totalMile"), num(home, "sampleAt")?.toLong(),
            (if (num(battery, "soc") != null) num(battery, "sampleAt") else num(home, "sampleAt"))?.toLong())
        val sessions = (0 until rows.length()).map { cycle(rows.optJSONObject(it)!!) }
        val actual = CouiRangePolicy.estimate(sessions, reading, item.optLong("now"), item.optJSONObject("current")?.let(::cycle))
        val expected = item.optJSONObject("expected")!!
        eq(actual.fullKm, num(expected, "fullKm"), "case $index full")
        eq(actual.remainingKm, num(expected, "remainingKm"), "case $index remaining")
        eq(actual.km, num(expected, "km"), "case $index km")
        eq(actual.used, num(expected, "used"), "case $index used")
        eq(actual.basis, expected.optString("basis"), "case $index basis")
        eq(actual.reason, expected.optString("reason"), "case $index reason")
    }

    val now = 1_800_000_000_000L
    val older = CouiRangeCycle(now - 20_000_000, now - 18_000_000, odo1 = 1_000_000.0, odo1Soc = 95.0)
    val latest = CouiRangeCycle(now - 10_000_000, now - 7_200_000, 1_040_000.0, 45.0, now - 10_000_000,
        1_040_000.0, 95.0)
    val reading = CouiRangeReading(90.0, false, 1042.0, now, now)
    val result = CouiRangePolicy.estimate(listOf(latest, older), reading, now)
    eq(result.remainingKm, 68.0, "90% 上轮40km/50% -> 68km")
    eq(result.basis, "previous", "高电不用本轮2km/5%")
    val usage = CouiRangePolicy.usage(latest, reading, now)
    eq(usage.km, 2.0, "充后里程")
    eq(usage.used, 5.0, "充后耗电")
    eq(usage.per10, 4.0, "每10%里程仍是实测本轮")
    eq(usage.days, 0, "充后天数")
    eq(CouiRangePolicy.usage(latest, reading.copy(socAt = now - 100_000), now).per10, null, "错位不算效率")
    eq(CouiRangePolicy.usage(latest, reading.copy(totalKm = 1039.0), now).km, null, "里程倒退")
    eq(CouiRangePolicy.usage(latest, reading.copy(soc = 96.0), now).used, null, "SOC倒退")
    eq(CouiRangePolicy.usage(latest, reading.copy(charging = true), now), CouiRangeUsage(), "充电中不冒充放电")
    val default = CouiRangePreferences()
    val custom = CouiRangePreferences("custom", 100.0)
    val software = CouiRangePreferences("estimated")
    eq(CouiRangePolicy.display(default, reading, 123.0, result).value, 123.0, "默认原值不打折")
    eq(CouiRangePolicy.display(custom, reading, 123.0, result).value, 85.0, "自定义扣5%")
    eq(CouiRangePolicy.display(software, reading, 123.0, result).value, 68.0, "软件不被API掩盖")
    eq(CouiRangePolicy.display(software, reading, 123.0, CouiRangeEstimate()).value, null, "软件无锚点仍未知")
    for (soc in listOf(0.0, 1.0, 5.0)) {
        val low = reading.copy(soc = soc)
        eq(CouiRangePolicy.display(custom, low, 123.0, result).value, 0.0, "底电数值 $soc")
        eq(CouiRangePolicy.display(custom, low, 123.0, result).empty, soc == 0.0, "耗尽 $soc")
        eq(CouiRangePolicy.display(custom, low, 123.0, result).low, soc > 0, "保底 $soc")
        eq(CouiRangePolicy.display(default, low, 123.0, result).low, false, "默认不二次扣底电 $soc")
    }
    eq(CouiRangePolicy.widgetRemaining(null, 8.0, 90.0), null, "无canonical不回退")
    eq(CouiRangePolicy.widgetRemaining(0.0, 8.0, 90.0), 0.0, "显式零保留")
    eq(CouiRangePolicy.widgetRemaining(null, 8.0, 5.0), null, "保底无canonical仍未知")
    eq(CouiRangePolicy.widgetRemaining(null, null, 90.0), null, "无基准未知")
    eq(CouiRangePolicy.widgetRemaining(null, 300.0, 100.0), null, "per10不生成续航")
    eq(CouiRangePolicy.preferences("custom", Double.NaN).fullKm, null, "拒绝NaN")
    eq(CouiRangePolicy.preferences("custom", 2001.0).fullKm, null, "拒绝超上限自定义")

    val context = Context()
    val session = NativeStore.Session("viewer", "viewer-token", "viewer-uid", "VIN-A", "owner", "owner-token", "owner-uid")
    NativeStore.active = session
    val prefKey = CouiRangeStore.storageKey("owner")
    val scope = CouiRangeStore.scopeKey("owner", "owner-uid", "VIN-A")
    eq(scope, "[\"owner\",\"owner-uid\",\"VIN-A\"]", "兼容旧Web scope键")
    eq(CouiRangeStore.save(context, session, software), true, "保存软件来源")
    eq(CouiRangeStore.read(context, session), software, "重读持久化来源")
    eq(CouiRangeStore.read(context, session.copy(accountId = "other-viewer")), software, "观察账号变化不改变属主设置")
    eq(CouiRangeStore.read(context, session.copy(vin = "VIN-B")), default, "VIN隔离")
    eq(CouiRangeStore.read(context, session.copy(vehicleUid = "other-uid")), default, "属主UID隔离")
    eq(CouiRangeStore.read(context, session.copy(vehicleAccountId = "other-owner")), default, "属主账号隔离")
    val other = session.copy(vin = "VIN-B")
    NativeStore.active = other
    eq(CouiRangeStore.save(context, session, custom), false, "换车后迟到写入拒绝")
    NativeStore.active = session
    PanelStore.beforeCommit = { PanelStore.values[prefKey] = "{\"concurrent\":{}}"; PanelStore.version++ }
    eq(CouiRangeStore.save(context, session, custom), false, "CAS并发写入拒绝")
    eq(PanelStore.values[prefKey], "{\"concurrent\":{}}", "保留并发数据")
    PanelStore.values[prefKey] = "broken"
    eq(CouiRangeStore.save(context, session, software), false, "不覆盖损坏设置")
    eq(PanelStore.values[prefKey], "broken", "损坏数据保持原样")
    PanelStore.values.remove(prefKey)
    eq(CouiRangeStore.save(context, session, custom), true, "保存自定义")
    eq(CouiRangeStore.read(context, session), custom, "重读自定义满电值")

    val oldPinned = NativeStore.Status("VIN-B", now, now, 38.0, homeRangeInputs = JSONObject().put("hmiRidableMile", 40).toString(),
        soc = 80, rangeMile = 40000)
    fun pinned(packet: JSONObject, target: NativeStore.Session = other): JSONObject {
        CouiRangeStore.attachDerivedRangeMetrics(context, target, packet, oldPinned)
        return packet
    }
    eq(num(pinned(JSONObject().put("soc", 56).put("rangeMile", 21000)), "remaining"), 21.0, "固定车使用本轮仪表")
    val missingRange = pinned(JSONObject().put("soc", 56).put("rangeMile", JSONObject.NULL))
    eq(missingRange.has("remaining") && missingRange.isNull("remaining"), true, "显式缺测不回填旧仪表或旧首页")
    eq(pinned(JSONObject().put("soc", 56)).has("remaining"), false, "未请求仪表不清空默认续航")
    NativeStore.active = other
    eq(num(pinned(JSONObject().put("soc", 56).put("rangeMile", 21000), session), "remaining"), 51.0,
        "非当前车按自己保存的自定义满电续航计算")
    eq(num(pinned(JSONObject().put("soc", 56).put("rangeMile", 21000), session.copy(vehicleUid = "other-uid")),
        "remaining"), 21.0, "同 VIN 不复用其他属主的续航配置和缓存")
    NativeStore.active = session

    val nominalKey = "zeeho.cap.v1.nominal"
    val seriesKey = "zeeho.cap.v1.series"
    val dualKey = "zeeho.cap.v1.dual"
    val specKeys = listOf(nominalKey, seriesKey, dualKey)
    fun seedSpecs() { specKeys.forEach { PanelStore.values[it] = "{\"VIN-OTHER\":{\"preserve\":true}}" } }
    seedSpecs()
    eq(CouiBatteryStore.saveNominal(context, "VIN-A", 72.0, 40.0, 20, true), true, "保存电池规格")
    eq(CouiBatteryStore.nominal(context, "VIN-A").optDouble("ah"), 40.0, "生产规格读取")
    for (key in specKeys) eq(JSONObject(PanelStore.values.getValue(key)).has("VIN-OTHER"), true, "保留其他VIN $key")
    for (brokenKey in specKeys) {
        seedSpecs(); PanelStore.values[brokenKey] = "broken"
        val before = PanelStore.values.toMap()
        eq(CouiBatteryStore.saveNominal(context, "VIN-A", 72.0, 40.0, 20, true), false, "坏规格不覆盖 $brokenKey")
        eq(PanelStore.values.toMap(), before, "保存失败三键均不变 $brokenKey")
    }
    seedSpecs()
    PanelStore.beforeCommit = { PanelStore.values[nominalKey] = "{\"concurrent\":{}}"; PanelStore.version++ }
    eq(CouiBatteryStore.saveNominal(context, "VIN-A", 72.0, 40.0, 20, true), false, "电池规格CAS拒绝覆盖并发写入")
    eq(PanelStore.values[nominalKey], "{\"concurrent\":{}}", "保留并发电池规格")
    seedSpecs()
    NativeStore.active = other
    val beforeStaleSpecs = PanelStore.values.toMap()
    eq(CouiBatteryStore.saveNominal(context, "VIN-A", 72.0, 40.0, 20, true), false, "换车后拒绝迟到电池规格写入")
    eq(PanelStore.values.toMap(), beforeStaleSpecs, "旧车规格不变")
    NativeStore.active = session
    for ((v, ah, series) in listOf(Triple(72.0, null, 20), Triple(null, 40.0, 20), Triple(0.0, 40.0, 20),
        Triple(72.0, 0.0, 20), Triple(72.0, 40.0, 41), Triple(Double.NaN, 40.0, 20))) {
        val before = PanelStore.values.toMap()
        eq(CouiBatteryStore.saveNominal(context, "VIN-A", v, ah, series, false), false, "非法电池规格拒绝")
        eq(PanelStore.values.toMap(), before, "非法输入不改库")
    }
    eq(CouiBatteryStore.saveNominal(context, "VIN-A", null, null, null, false), true, "清除本车规格")
    eq(JSONObject(PanelStore.values.getValue(nominalKey)).has("VIN-A"), false, "清除本车额定规格")
    eq(JSONObject(PanelStore.values.getValue(nominalKey)).has("VIN-OTHER"), true, "清除保留其他车")

    val points = listOf(JSONObject().put("t", now - 10_000_000).put("soc", 45).put("odo", 1_040_000),
        JSONObject().put("t", now - 7_200_000).put("soc", 95).put("odo", 1_040_000))
    eq(couiRangeCycle(JSONObject(), points, false)?.odo1Soc, 95.0, "真实末点成对SOC")
    eq(couiRangeCycle(JSONObject(), points, true)?.odo0, null, "裁剪后不伪造首锚点")
    eq(couiRangeCycle(JSONObject().put("odo0", JSONObject.NULL), points, false)?.odo0, null, "显式缺失首锚点不回填")
    eq(couiRangeCycle(JSONObject().put("odo1", JSONObject.NULL), points, false)?.odo1, null, "显式缺失末锚点不回填")
    val anchored = JSONObject().put("odo0", 1_000_000).put("odo0Soc", 90).put("odo0At", now - 20_000_000)
    eq(couiRangeCycle(anchored, points, true)?.odo0, 1_000_000.0, "保留迁移首锚点扩展")
    val missingEnd = points.dropLast(1) + JSONObject().put("t", now - 7_200_000).put("soc", 95)
    eq(couiRangeCycle(JSONObject(), missingEnd, false)?.odo1, null, "末点缺里程不借早期里程")
    val owner = CouiAccount("owner", "owner-token", "owner-uid")
    val viewer = CouiAccount("viewer", "viewer-token", "viewer-uid")
    val state = CouiState(accounts = listOf(viewer, owner), currentAccountId = viewer.id, selectedVin = "VIN-A",
        vehicles = listOf(CouiVehicle("VIN-A", "test", "owner")), responses = mapOf(
            "vehicle_home" to CouiReply(ok = true, requestAt = now - 1000, receivedAt = now,
                data = JSONObject().put("bmssoc", 90).put("totalRideMile", 1042).put("chargeState", "0").put("hmiRidableMile", 999)),
            "battery_info" to CouiReply(ok = true, requestAt = now - 1000, receivedAt = now, data = JSONObject().put("bmssoc", 90))))
    eq(CouiRangeStore.matches(context, state, session), true, "账号与属主身份同时匹配")
    eq(CouiRangeStore.matches(context, state, session.copy(vehicleUid = "replaced-uid")), false, "属主UID变化失效")
    NativeStore.stored = NativeStore.Status("VIN-A", now, now)
    NativeStore.vehicleStored = NativeStore.Status("VIN-A", now, now)
    CouiRangeStore.syncSaved(context, state, session)
    eq(NativeStore.stored?.remaining, 85.0, "保存设置后同步主状态")
    eq(NativeStore.vehicleStored?.remaining, 85.0, "保存设置后同步小组件每VIN状态")
    eq(NativeStore.stored?.batteryAt, now, "派生统计不抬采样时间")
    NativeStore.stored = NativeStore.Status("VIN-A", now + 1, now + 1, 66.0)
    NativeStore.vehicleStored = NativeStore.Status("VIN-A", now + 1, now + 1, 66.0)
    CouiRangeStore.syncSaved(context, state, session)
    eq(NativeStore.stored?.remaining, 66.0, "迟到设置投影不覆盖新样本")
    eq(NativeStore.vehicleStored?.remaining, 66.0, "迟到设置投影不覆盖每VIN新样本")
    NativeStore.stored = NativeStore.Status("VIN-A", now + 1, now + 1)
    NativeStore.vehicleStored = NativeStore.Status("VIN-A", now + 1, now + 1)
    CouiRangeStore.syncSaved(context, state, session)
    eq(NativeStore.stored?.remaining?.isNaN(), true, "旧设置不回填更新样本的未知续航")
    eq(NativeStore.vehicleStored?.remaining?.isNaN(), true, "旧设置不复活已清空的桌面续航")
    NativeStore.projection = NativeStore.Status("VIN-A", now, now, 123.0)
    NativeStore.stored = null
    NativeStore.vehicleStored = null
    CouiRangeStore.syncSaved(context, state, session)
    eq(NativeStore.stored, null, "只读共享投影不能回存为本账号页面样本")
    eq(NativeStore.vehicleStored, null, "只读共享投影不能写入本账号车辆scope")
    NativeStore.projection = null
    NativeStore.stored = NativeStore.Status("VIN-A", now, now)
    NativeStore.vehicleStored = NativeStore.Status("VIN-A", now, now)
    NativeStore.beforeSourceUpdate = { NativeStore.vehicleStored = NativeStore.Status("VIN-A", now + 1, now + 1, 66.0) }
    CouiRangeStore.syncSaved(context, state, session)
    eq(NativeStore.vehicleStored?.remaining, 66.0, "设置派生提交重验并保留并发后台新样本")
    eq(NativeStore.vehicleStored?.batteryAt, now + 1, "设置派生提交不回退并发源时钟")
    NativeStore.beforeSourceUpdate = null
    val ledger = ChargeLedger(listOf(ChargeSession("last", true, latest), ChargeSession("old", true, older)))
    val snapshot = CouiRangeStore.snapshot(state, ledger, software, 40.0, now)
    val inputs = JSONObject()
    CouiRangeStore.attachStatusInputs(inputs, state.responses.getValue("vehicle_home").obj(),
        state.responses.getValue("battery_info").obj().put("hmiRidableMile", 33))
    val trips = listOf(CouiDischargeTrip(now - 3_600_000, now - 1_800_000, 40.0, 50.0))
    val dynamicState = state.copy(dischargeTrips = trips)
    for ((prefs, expected) in listOf(CouiRangePreferences() to 999.0, custom to 85.0, software to 68.0)) {
        val canonical = CouiRangeStore.snapshot(dynamicState, ledger, prefs, now = now).display
        val status = NativeStore.Status("VIN-A", now, now, remaining = canonical.value ?: Double.NaN,
            homeRangeInputs = inputs.optString("homeRangeInputs"), batteryRangeInputs = inputs.optString("batteryRangeInputs"))
        val notification = CouiRangeStore.statusDisplay(status, ledger, prefs, now)
        eq(notification, canonical, "通知和爱车同口径 ${prefs.mode}")
        eq(notification.value, expected, "通知消费 canonical 续航 ${prefs.mode}")
    }
    val canonicalStatus = NativeStore.Status("VIN-A", now, now, remaining = 666.0,
        homeRangeInputs = inputs.optString("homeRangeInputs"), batteryRangeInputs = inputs.optString("batteryRangeInputs"))
    eq(CouiRangeStore.statusDisplay(canonicalStatus.copy(homeRangeInputs = "{}"), ledger, CouiRangePreferences(), now).value,
        666.0, "缺原始输入不覆盖 canonical 续航")
    eq(CouiRangeStore.statusDisplay(canonicalStatus.copy(batteryRangeInputs = "{\"bmssoc\":0}"), ledger, custom, now).empty,
        true, "耗尽状态沿用爱车规则")
    eq(CouiRangeStore.statusDisplay(NativeStore.Status("VIN-A", now, now), ChargeLedger(), software, now).value, null, "无canonical不猜智能续航")
    val packet = JSONObject()
    CouiRangeStore.attach(packet, CouiRangeStore.snapshot(dynamicState, ledger, software, 40.0, now))
    for (field in listOf("chargeDays", "chargeKm", "chargeUsed", "per10", "remaining", "perAh")) eq(packet.has(field), true, "六字段接线 $field")
    eq(num(packet, "remaining"), 68.0, "原生包软件续航68")
    eq(num(packet, "per10"), 4.0, "原生包本轮效率4")
    eq(num(packet, "perAh"), 1.0, "perAh仅按手填40Ah")
    val failed = state.copy(responses = state.responses + ("battery_info" to CouiReply(ok = false, receivedAt = now, data = JSONObject().put("bmssoc", 10))))
    eq(CouiRangeStore.reading(failed).soc, 90.0, "失败电池响应不污染SOC")
    CouiRangeStore.attach(packet, CouiRangeStore.snapshot(state.copy(responses = emptyMap()), ChargeLedger(), software, now = now))
    for (field in listOf("chargeDays", "chargeKm", "chargeUsed", "per10", "remaining", "perAh")) eq(packet.isNull(field), true, "缺值清理 $field")
    WidgetRemainingContract.run()
    println("PASS: $checks Kotlin assertions; differential cases=" + cases.length() + "; widget assertions=" + WidgetRemainingContract.checks)
}
