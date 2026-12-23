package io.github.lswlc33.zeehowebnext

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

internal data class CouiRangeSnapshot(
    val preferences: CouiRangePreferences, val reading: CouiRangeReading,
    val estimate: CouiRangeEstimate, val display: CouiRangeDisplay,
    val usage: CouiRangeUsage, val perAh: Double?,
) {
    /** Canonical display value; legacy per10 remains an independent statistic. */
    val remaining: Double? get() = display.value
}

/** 沿用旧 Web 的属主账号命名空间和 [属主 ID, UID, VIN] 键，迁移后可直接读取。 */
internal object CouiRangeStore {
    private const val KEY = "zeeho.battery.range.v1"
    private const val DYNAMIC_KEY = "zeeho.battery.range.dynamic.v1"
    fun storageKey(ownerId: String) = "$KEY@$ownerId"
    private fun dynamicStorageKey(ownerId: String) = "$DYNAMIC_KEY@$ownerId"
    fun readDynamicFullKm(context: Context, session: NativeStore.Session): Double? = runCatching {
        val item = JSONObject(PanelStore.get(context, dynamicStorageKey(session.vehicleAccountId)) ?: "{}").optJSONObject(key(session))
        number(item?.opt("fullKm"))?.takeIf { it > 0.0 && it <= 2000.0 }
    }.getOrNull()
    private fun saveDynamicFullKm(context: Context, captured: NativeStore.Session, fullKm: Double?) {
        if (!captured.vehicleReady() || fullKm == null || !fullKm.isFinite() || fullKm <= 0.0 || fullKm > 2000.0) return
        runCatching {
            val storage = dynamicStorageKey(captured.vehicleAccountId)
            val before = PanelStore.get(context, storage)
            val next = JSONObject(before ?: "{}").put(key(captured), JSONObject().put("fullKm", fullKm))
            NativeStore.withVehicle(context, captured) {
                PanelStore.commit(context, JSONObject().put("puts", JSONObject().put(storage, next.toString())).put("removes", JSONArray()).toString())
            }
        }
    }
    fun scopeKey(ownerId: String, ownerUid: String, vin: String) = JSONArray().put(ownerId).put(ownerUid).put(vin).toString()
    private fun key(session: NativeStore.Session) = scopeKey(session.vehicleAccountId, session.vehicleUid, session.vin)
    fun matches(context: Context, state: CouiState, captured: NativeStore.Session): Boolean {
        val account = state.account ?: return false
        val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId } ?: return false
        return !state.demo && captured.accountId == account.id && captured.token == account.token && captured.uid == account.userid &&
            captured.vin == state.selectedVin && captured.vehicleAccountId == owner.id && captured.vehicleUid == owner.userid &&
            captured.vehicleToken == owner.token && NativeStore.sameVehicle(context, captured)
    }
    fun read(context: Context, session: NativeStore.Session): CouiRangePreferences = runCatching {
        val item = JSONObject(PanelStore.get(context, storageKey(session.vehicleAccountId)) ?: "{}").optJSONObject(key(session))
        CouiRangePolicy.preferences(item?.optString("mode"), number(item?.opt("fullKm")))
    }.getOrDefault(CouiRangePreferences())

    fun save(context: Context, captured: NativeStore.Session, value: CouiRangePreferences): Boolean {
        if (!captured.vehicleReady() || value.mode !in CouiRangePolicy.modes ||
            value.mode == "custom" && (value.fullKm == null || !value.fullKm.isFinite() || value.fullKm <= 0 || value.fullKm > 2000)) return false
        return runCatching {
            val storage = storageKey(captured.vehicleAccountId)
            val revision = PanelStore.revision()
            val before = PanelStore.get(context, storage)
            // 坏库不可被空对象覆盖；CAS 防止并行设置/清理后旧值复活。
            val next = JSONObject(before ?: "{}").put(key(captured), JSONObject().put("mode", value.mode)
                .put("fullKm", value.fullKm ?: JSONObject.NULL))
            var saved = false
            NativeStore.withVehicle(context, captured) {
                saved = PanelStore.commitConditional(context, JSONObject().put("puts", JSONObject().put(storage, next.toString()))
                    .put("removes", JSONArray()).put("expected", JSONObject().put(storage, before ?: JSONObject.NULL)).toString(), revision)
            } && saved
        }.getOrDefault(false)
    }

    fun number(value: Any?): Double? = when (value) {
        null, JSONObject.NULL, is Boolean -> null
        is Number -> value.toDouble()
        is String -> value.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }
    private fun number(row: JSONObject, vararg keys: String) = keys.firstNotNullOfOrNull { number(row.opt(it)) }

    fun reading(state: CouiState): CouiRangeReading {
        fun reply(id: String) = state.responses[id]?.takeIf { it.ok && it.requestAt > 0 && it.receivedAt >= it.requestAt }
        val homeReply = reply("vehicle_home")
        val batteryReply = reply("battery_info")
        return reading(homeReply?.obj() ?: JSONObject(), batteryReply?.obj() ?: JSONObject(),
            homeReply?.receivedAt ?: 0L, batteryReply?.receivedAt ?: 0L)
    }

    private fun reading(home: JSONObject, battery: JSONObject, homeAt: Long, batteryAt: Long): CouiRangeReading {
        val batterySoc = number(battery, "bmssoc", "soc", "batteryLevel")
        val soc = batterySoc ?: number(home, "bmssoc", "soc", "batteryLevel")
        val code = home.optString("chargeState")
        return CouiRangeReading(soc, when (code) { "1" -> true; "0", "2" -> false; else -> null },
            number(home, "totalRideMile"), homeAt, if (batterySoc != null) batteryAt else homeAt)
    }

    @Volatile private var lastRangeCacheKey: String = ""
    @Volatile private var lastRangeCacheAt: Long = 0L
    @Volatile private var lastRangeCacheResult: JSONObject? = null

    /** 在锁外（IO 线程）批量计算并写入小组件所需的充后统计与剩余续航，避免在 NativeStore.LOCK 内做 Keystore 解密引发卡顿。 */
    @JvmStatic
    fun attachDerivedRangeMetrics(context: Context, session: NativeStore.Session, packet: JSONObject, old: NativeStore.Status) {
        val vin = session.vin
        if (vin.isBlank()) return
        val soc = if (packet.has("soc") && !packet.isNull("soc")) packet.optDouble("soc", Double.NaN) else old.soc.takeIf { it in 0..100 }?.toDouble() ?: Double.NaN
        val totalM = if (packet.has("totalMile") && !packet.isNull("totalMile")) packet.optInt("totalMile", -1) else old.totalMile
        val rangeM = if (packet.has("rangeMile") && !packet.isNull("rangeMile")) packet.optInt("rangeMile", -1) else old.rangeMile
        val charge = if (packet.has("charging") && !packet.isNull("charging")) packet.optInt("charging", -1) else if (old.chargeKnown) old.charge else -1
        val now = System.currentTimeMillis()
        val prefs = runCatching { read(context, session) }.getOrElse { CouiRangePreferences() }
        val dynamicFullKm = if (prefs.mode == "estimated") readDynamicFullKm(context, session) else null
        val cacheKey = "$vin|${prefs.mode}|${prefs.fullKm}|$dynamicFullKm|$soc|$totalM|$rangeM|$charge"
        val cached = lastRangeCacheResult
        if (cached != null && cacheKey == lastRangeCacheKey && now - lastRangeCacheAt < 30_000L) {
            for (k in arrayOf("chargeDays", "chargeKm", "chargeUsed", "per10", "remaining", "perAh")) {
                if (cached.has(k) && !packet.has(k)) packet.put(k, cached.opt(k))
            }
            return
        }
        val ledger = runCatching { readChargeLedger(context, session) }.getOrElse { ChargeLedger() }
        val totalKm = totalM.takeIf { it >= 0 }?.let { it / 1000.0 }
        val reading = CouiRangeReading(
            soc.takeIf { it.isFinite() && it in 0.0..100.0 },
            when (charge) { 1 -> true; 0, 2 -> false; else -> null },
            totalKm,
            packet.optLong("vehicleAt", old.updatedAt),
            packet.optLong("batteryAt", old.batteryAt),
        )
        val rows = ledger.sessions.filter { it.ended }.mapNotNull { it.rangeCycle }
        val usage = CouiRangePolicy.usage(rows.maxByOrNull { it.endAt }, reading, now)
        // Reuse the foreground dynamic full-range estimate cached for this vehicle so background
        // polling keeps remaining range updated as SOC changes without falling back to charge anchors.
        val estimate = if (prefs.mode == "estimated" && dynamicFullKm != null && reading.soc != null) {
            val rem = kotlin.math.floor((dynamicFullKm * CouiRangePolicy.usable(reading.soc) / 100.0) * 10.0 + 0.5) / 10.0
            CouiRangeEstimate(fullKm = dynamicFullKm, remainingKm = rem, basis = "dynamic", reason = "")
        } else CouiRangeEstimate()
        fun homeApiKm(raw: String): Double? = runCatching {
            if (raw.isBlank()) null else number(JSONObject(raw).opt("hmiRidableMile"))?.takeIf { it >= 0.0 }
        }.getOrNull()
        val apiKm = rangeM.takeIf { it >= 0 }?.let { it / 1000.0 }
            ?: homeApiKm(packet.optString("homeRangeInputs", ""))
            ?: homeApiKm(old.homeRangeInputs)
        val display = CouiRangePolicy.display(prefs, reading, apiKm, estimate)
        val nominal = runCatching { CouiBatteryStore.nominal(context, vin) }.getOrNull()
        val ah = nominal?.let { number(it.opt("ah")) }?.takeIf { it.isFinite() && it > 0 }
        val perAh = if (usage.per10 != null && ah != null) (usage.per10 * 10.0 / ah).takeIf { it.isFinite() && it > 0 } else null
        val out = JSONObject()
        if (usage.days != null) out.put("chargeDays", usage.days)
        if (usage.km != null) out.put("chargeKm", usage.km)
        if (usage.used != null) out.put("chargeUsed", usage.used)
        if (usage.per10 != null) out.put("per10", usage.per10)
        if (display.value != null) out.put("remaining", display.value)
        if (perAh != null) out.put("perAh", perAh)
        lastRangeCacheKey = cacheKey
        lastRangeCacheAt = now
        lastRangeCacheResult = out
        for (k in arrayOf("chargeDays", "chargeKm", "chargeUsed", "per10", "remaining", "perAh")) {
            if (out.has(k) && !packet.has(k)) packet.put(k, out.opt(k))
        }
    }

    /** 按电池设置的「续航来源」从最新车况快照同步计算剩余续航（km），供状态栏通知与小组件统一使用。 */
    @JvmStatic
    fun computeRemaining(context: Context, status: NativeStore.Status, vin: String): Double {
        if (vin.isBlank()) return Double.NaN
        val cached = lastRangeCacheResult
        val now = System.currentTimeMillis()
        if (cached != null && now - lastRangeCacheAt < 30_000L && lastRangeCacheKey.startsWith("$vin|") && cached.has("remaining")) {
            val v = cached.optDouble("remaining", Double.NaN)
            if (v.isFinite()) return v
        }
        val session = runCatching { NativeStore.snapshot(context) }.getOrNull()?.takeIf { it.vin == vin }
        val prefs = if (session != null) read(context, session) else CouiRangePreferences()
        val homeJson = runCatching { if (status.homeRangeInputs.isNotBlank()) JSONObject(status.homeRangeInputs) else null }.getOrNull()
        val batteryJson = runCatching { if (status.batteryRangeInputs.isNotBlank()) JSONObject(status.batteryRangeInputs) else null }.getOrNull()
        val soc = batteryJson?.let { number(it, "bmssoc", "soc", "batteryLevel") }
            ?: homeJson?.let { number(it, "bmssoc", "soc", "batteryLevel") }
            ?: status.soc.takeIf { it in 0..100 }?.toDouble()
        val charging = when (homeJson?.optString("chargeState")) {
            "1" -> true
            "0", "2" -> false
            else -> when (status.charge) {
                1 -> true
                0, 2 -> false
                else -> null
            }
        }
        val totalKm = homeJson?.let { number(it, "totalRideMile") } ?: status.totalMile.takeIf { it >= 0 }?.let { it / 1000.0 }
        val reading = CouiRangeReading(soc, charging, totalKm, status.updatedAt, status.batteryAt)
        val apiKm = homeJson?.let { number(it, "hmiRidableMile") }
            ?: status.rangeMile.takeIf { it >= 0 }?.let { it / 1000.0 }
        val estimate = if (prefs.mode == "estimated" && session != null) {
            val ledger = runCatching { readChargeLedger(context, session) }.getOrElse { ChargeLedger() }
            estimate(ledger, reading, System.currentTimeMillis())
        } else CouiRangeEstimate()
        val display = CouiRangePolicy.display(prefs, reading, apiKm, estimate)
        return display.value ?: Double.NaN
    }

    /** 只随各自接口的采样时钟合并，不使用小组件的仪表读数或里程兜底。 */
    @JvmStatic
    fun attachStatusInputs(packet: JSONObject, home: JSONObject?, battery: JSONObject?) {
        if (home != null) packet.put("homeRangeInputs", JSONObject()
            .put("bmssoc", number(home, "bmssoc", "soc", "batteryLevel") ?: JSONObject.NULL)
            .put("chargeState", home.optString("chargeState"))
            .put("totalRideMile", number(home, "totalRideMile") ?: JSONObject.NULL)
            .put("hmiRidableMile", number(home, "hmiRidableMile") ?: JSONObject.NULL).toString())
        if (battery != null) packet.put("batteryRangeInputs", JSONObject()
            .put("bmssoc", number(battery, "bmssoc", "soc", "batteryLevel") ?: JSONObject.NULL).toString())
    }

    fun statusDisplay(status: NativeStore.Status, ledger: ChargeLedger, prefs: CouiRangePreferences,
        now: Long = System.currentTimeMillis()): CouiRangeDisplay {
        // Status already contains the canonical value projected by the native feed.
        // Keep the old parameters for source compatibility, but never recompute from per10/SOC.
        val value = status.remaining.takeIf { it.isFinite() }
        fun inputSoc(raw: String): Double? = runCatching {
            JSONObject(raw).let { number(it, "bmssoc", "soc", "batteryLevel") }
        }.getOrNull()
        val soc = inputSoc(status.batteryRangeInputs) ?: inputSoc(status.homeRangeInputs)
        return CouiRangeDisplay(
            value,
            low = prefs.mode != "default" && soc != null && soc > 0 && soc <= 5,
            empty = soc == 0.0,
        )
    }

    private fun estimate(ledger: ChargeLedger, reading: CouiRangeReading, now: Long) = CouiRangePolicy.estimate(
        ledger.sessions.filter { it.ended }.mapNotNull { it.rangeCycle }, reading, now, ledger.current?.rangeCycle)

    fun snapshot(state: CouiState, ledger: ChargeLedger, prefs: CouiRangePreferences,
        manualAh: Double? = null, now: Long = System.currentTimeMillis(),
        dischargeTrips: List<CouiDischargeTrip> = state.dischargeTrips): CouiRangeSnapshot {
        val reading = reading(state)
        val rows = ledger.sessions.filter { it.ended }.mapNotNull { it.rangeCycle }
        val estimate = if (prefs.mode == "estimated") CouiRangePolicy.estimateDynamic(dischargeTrips, reading, now)
            else CouiRangeEstimate()
        val usage = CouiRangePolicy.usage(rows.maxByOrNull { it.endAt }, reading, now)
        val api = state.responses["vehicle_home"]?.takeIf { it.ok }?.obj()?.let { number(it, "hmiRidableMile") }
            ?: state.responses["battery_info"]?.takeIf { it.ok }?.obj()?.let { number(it, "hmiRidableMile") }
        val display = CouiRangePolicy.display(prefs, reading, api, estimate)
        val perAh = if (usage.per10 != null && manualAh != null && manualAh.isFinite() && manualAh > 0)
            (usage.per10 * 10 / manualAh).takeIf { it.isFinite() } else null
        return CouiRangeSnapshot(prefs, reading, estimate, display, usage, perAh)
    }

    fun load(context: Context, state: CouiState, captured: NativeStore.Session, ledger: ChargeLedger,
        dischargeTrips: List<CouiDischargeTrip> = emptyList()): CouiRangeSnapshot {
        val nominal = CouiBatteryStore.nominal(context, captured.vin)
        return snapshot(state, ledger, read(context, captured),
            if (nominal.optString("src") == "manual") number(nominal.opt("ah")) else null,
            dischargeTrips = dischargeTrips)
    }

    fun attach(packet: JSONObject, data: CouiRangeSnapshot) {
        packet.put("chargeDays", data.usage.days ?: JSONObject.NULL)
            .put("chargeKm", data.usage.km ?: JSONObject.NULL).put("chargeUsed", data.usage.used ?: JSONObject.NULL)
            .put("per10", data.usage.per10 ?: JSONObject.NULL).put("remaining", data.display.value ?: JSONObject.NULL)
            .put("perAh", data.perAh ?: JSONObject.NULL)
    }

    /** 本地切换来源后仅重算派生字段，不抬高真实接口采样时钟。 */
    fun syncSaved(context: Context, state: CouiState, captured: NativeStore.Session,
        dischargeTrips: List<CouiDischargeTrip> = state.dischargeTrips) {
        if (!matches(context, state, captured)) return
        val data = load(
            context, state, captured, readChargeLedger(context, captured),
            dischargeTrips = dischargeTrips,
        )
        if (data.estimate.basis == "dynamic" && data.estimate.fullKm != null) {
            saveDynamicFullKm(context, captured, data.estimate.fullKm)
        }
        val metrics = JSONObject()
        attach(metrics, data)
        val remainingOnly = data.display.value?.let { JSONObject().put("remaining", it) }
        NativeStore.withVehicle(context, captured) {
            val old = NativeStore.localStatus(context)
            val homeAt = state.responses["vehicle_home"]?.receivedAt ?: 0L
            val batteryAt = state.responses["battery_info"]?.receivedAt ?: 0L
            var changed = false
            if (old != null && old.vin == captured.vin) {
                if (old.updatedAt == homeAt && old.batteryAt == batteryAt) {
                    val next = old.copy()
                    next.apply(metrics)
                    NativeStore.saveStatus(context, captured, next)
                    changed = true
                } else if (!old.remaining.isFinite() && remainingOnly != null) {
                    val next = old.copy()
                    next.apply(remainingOnly)
                    NativeStore.saveStatus(context, captured, next)
                    changed = true
                }
            }
            // Read only the captured owner's raw source inside its commit, never a shared display copy.
            NativeStore.updateStatusFor(context, captured, captured.vin) { vehicle ->
                if (vehicle == null || vehicle.vin != captured.vin) null
                else if (vehicle.updatedAt == homeAt && vehicle.batteryAt == batteryAt) {
                    vehicle.copy().also { it.apply(metrics); changed = true }
                } else if (!vehicle.remaining.isFinite() && remainingOnly != null) {
                    vehicle.copy().also { it.apply(remainingOnly); changed = true }
                } else null
            }
            if (changed) WidgetProviders.updateAll(context)
        }
    }
}

/** 锚点只来自保存的成对锚点或真实首尾样本；不以当前里程补写历史。 */
internal fun couiRangeCycle(row: JSONObject, points: List<JSONObject>, truncated: Boolean): CouiRangeCycle? {
    val first = points.firstOrNull() ?: return null
    val last = points.lastOrNull() ?: return null
    fun num(value: Any?) = CouiRangeStore.number(value)
    val firstAt = num(first.opt("t"))?.toLong() ?: return null
    val endAt = num(last.opt("t"))?.toLong() ?: return null
    val anchor = row.optJSONObject("rangeAnchor") ?: row
    fun start(key: String, field: String): Double? = if (anchor.has(key)) num(anchor.opt(key))
        else if (!truncated) num(first.opt(field)) else null
    fun end(key: String, field: String): Double? = if (row.has(key)) num(row.opt(key)) else num(last.opt(field))
    val odo0 = start("odo0", "odo")?.takeIf { it >= 0 }
    val odo1 = end("odo1", "odo")?.takeIf { it >= 0 }
    return CouiRangeCycle(num(row.opt("s"))?.toLong() ?: firstAt, num(row.opt("e"))?.toLong() ?: endAt,
        odo0, if (odo0 != null) start("odo0Soc", "soc") else null,
        if (odo0 != null) start("odo0At", "t")?.toLong() else null,
        odo1, if (odo1 != null) end("odo1Soc", "soc") else null, num(last.opt("soc")))
}
