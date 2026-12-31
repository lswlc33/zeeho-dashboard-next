package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** 仅由页面的用户保存操作调用；不持有独立作用域，不回滚或自动重发已发送的写入。 */
internal class CouiTirePressureService(private val host: Host) {
    interface Host {
        fun identity(): CouiTireSpeedPolicy.EditIdentity
        suspend fun call(id: String, values: Map<String, String>, body: JSONObject?, isCurrent: () -> Boolean): CouiReply
        /** 生产页面实现为 delay(650)；离线测试只推进假网络。 */
        suspend fun pause()
    }
    data class Draft(val identity: CouiTireSpeedPolicy.EditIdentity, val settings: List<CouiTirePressurePolicy.Setting>)
    sealed interface LoadResult {
        data class Loaded(val draft: Draft) : LoadResult
        data object Failed : LoadResult
        data object Stale : LoadResult
    }
    enum class SaveResult { Saved, Invalid, Stale, ReadOnly, ReadFailed, Changed, Rejected, Unverified, Partial }

    suspend fun load(identity: CouiTireSpeedPolicy.EditIdentity): LoadResult {
        if (!current(identity)) return LoadResult.Stale
        if (identity.demo || identity.vin.isBlank() || identity.account?.valid() != true || identity.owner?.valid() != true) return LoadResult.Failed
        val monitoring = call(identity, "tire_monitor")
        if (!current(identity)) return LoadResult.Stale
        if (!readable(monitoring)) return LoadResult.Failed
        val sensors = CouiTirePressurePolicy.sensors(monitoring?.data, identity.vin)
        if (sensors.isEmpty()) return LoadResult.Failed
        val settings = ArrayList<CouiTirePressurePolicy.Setting>(sensors.size)
        for (sensor in sensors) {
            val read = call(identity, "tire_sensor_setting", sensor)
            if (!current(identity)) return LoadResult.Stale
            if (!readable(read)) return LoadResult.Failed
            settings += CouiTirePressurePolicy.setting(read?.data, sensor, identity.vin) ?: return LoadResult.Failed
        }
        return LoadResult.Loaded(Draft(identity, settings.toList()))
    }

    suspend fun save(draft: Draft, bands: Map<String, CouiTirePressurePolicy.Band>): SaveResult {
        val identity = draft.identity
        if (!current(identity)) return SaveResult.Stale
        if (!CouiTireSpeedPolicy.editable(identity)) return SaveResult.ReadOnly
        val settings = draft.settings.sortedBy { it.sensor.position }
        if (settings.size != 2 || settings.map { it.sensor.position }.toSet() != setOf(1, 2) ||
            settings.map { it.sensor.id }.toSet().size != 2 || settings.any {
                CouiTirePressurePolicy.sensorId(it.sensor.id) == null ||
                    CouiTirePressurePolicy.band(it, it.band.low, it.band.high) != it.band
            } || bands.keys != settings.map { it.sensor.id }.toSet()) return SaveResult.Invalid
        val wanted = settings.associate { setting ->
            val input = bands.getValue(setting.sensor.id)
            setting.sensor.id to (CouiTirePressurePolicy.band(setting, input.low, input.high) ?: return SaveResult.Invalid)
        }

        // 两轮归属和所有初值在第一个 POST 前全部重读；变化不允许覆盖旧草稿。
        val monitoring = call(identity, "tire_monitor")
        if (!current(identity)) return SaveResult.Stale
        if (!readable(monitoring)) return SaveResult.ReadFailed
        val sensors = CouiTirePressurePolicy.sensors(monitoring?.data, identity.vin)
        if (sensors.isEmpty()) return SaveResult.ReadFailed
        if (sensors != settings.map { it.sensor }) return SaveResult.Changed
        for (setting in settings) {
            val read = call(identity, "tire_sensor_setting", setting.sensor)
            if (!current(identity)) return SaveResult.Stale
            if (!readable(read)) return SaveResult.ReadFailed
            val fresh = CouiTirePressurePolicy.setting(read?.data, setting.sensor, identity.vin) ?: return SaveResult.ReadFailed
            if (fresh != setting) return SaveResult.Changed
        }

        var completed = 0
        fun failed(result: SaveResult): SaveResult = if (completed > 0) SaveResult.Partial else result
        for (setting in settings.filter { it.band != wanted.getValue(it.sensor.id) }) {
            if (!current(identity)) return failed(SaveResult.Stale)
            val target = wanted.getValue(setting.sensor.id)
            val body = JSONObject().put("safePressureMax", target.high.toString())
                .put("safePressureMin", target.low.toString()).put("sensorId", setting.sensor.id)
            val sent = call(identity, "set_tire_sensor_setting", body = body)
            if (!current(identity)) return failed(SaveResult.Stale)
            // 传输异常可能已送达；既不能宣称拒绝，也不能自动再发。
            if (sent == null || sent.code == "NETWORK" || sent.http >= 500 ||
                (!sent.ok && !sent.auth && sent.code.isBlank())) return failed(SaveResult.Unverified)
            if (sent.code == "STALE") return failed(SaveResult.Stale)
            if (!sent.ok || sent.auth || sent.data != true) return failed(SaveResult.Rejected)
            var verified = false
            for (attempt in 0 until 3) {
                host.pause()
                if (!current(identity)) return failed(SaveResult.Stale)
                val read = call(identity, "tire_sensor_setting", setting.sensor)
                if (!current(identity)) return failed(SaveResult.Stale)
                val observed = if (readable(read)) CouiTirePressurePolicy.setting(read?.data, setting.sensor, identity.vin) else null
                if (observed?.band == target && observed.minimum == setting.minimum && observed.maximum == setting.maximum) {
                    verified = true
                    break
                }
            }
            if (!verified) return failed(SaveResult.Unverified)
            completed++
        }
        return SaveResult.Saved
    }

    private fun current(identity: CouiTireSpeedPolicy.EditIdentity): Boolean = host.identity() == identity
    private fun readable(reply: CouiReply?): Boolean = reply?.ok == true && !reply.auth
    private suspend fun call(
        identity: CouiTireSpeedPolicy.EditIdentity,
        id: String,
        sensor: CouiTirePressurePolicy.Sensor? = null,
        body: JSONObject? = null,
    ): CouiReply? {
        if (!current(identity)) return null
        return try {
            host.call(id, if (sensor == null) emptyMap() else mapOf("sensorId" to sensor.id), body) { current(identity) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}
