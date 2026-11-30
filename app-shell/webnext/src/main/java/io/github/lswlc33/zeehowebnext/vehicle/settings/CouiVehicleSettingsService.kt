package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.json.JSONObject

/** 用户确认时冻结的账号、车辆属主与原生会话；任何一步都不能换用当前账号兜底。 */
internal data class PendingVehicleWrite(
    val setting: VehicleSetting,
    val value: String,
    val before: String,
    val account: CouiAccount,
    val owner: CouiAccount,
    val vin: String,
    val native: NativeStore.Session,
    val accountEpoch: Long,
    val vehicleEpoch: Long,
)

/** 在取得原生 snapshot 前冻结页面确认所需数据，避免挂起期间重新捕获账号或车辆。 */
internal data class PreparedVehicleWrite(
    val setting: VehicleSetting,
    val value: String,
    val before: String,
    val account: CouiAccount,
    val owner: CouiAccount,
    val vin: String,
    val accountEpoch: Long,
    val vehicleEpoch: Long,
) {
    fun capture(native: NativeStore.Session): PendingVehicleWrite = PendingVehicleWrite(
        setting, value, before, account, owner, vin, native, accountEpoch, vehicleEpoch,
    )
}

/** 只判定传入快照；页面负责取得原生回执，并在 snapshot 返回后再次检查完整身份。 */
internal object CouiVehicleWriteGuard {
    fun validIdentity(write: PendingVehicleWrite, now: CouiState, nativeReceipt: Int): Boolean {
        val owner = now.accounts.firstOrNull { it.id == now.vehicle?.ownerAccountId }
        return now.accountEpoch == write.accountEpoch && now.vehicleEpoch == write.vehicleEpoch &&
            now.account == write.account && owner == write.owner && now.selectedVin == write.vin &&
            nativeReceipt == 1
    }

    fun prepare(
        spec: VehicleSetting,
        value: String,
        values: JSONObject?,
        currentValue: String,
        supported: Boolean,
        frozenState: CouiState,
        vin: String,
        accountEpoch: Long,
        vehicleEpoch: Long,
        loading: Boolean,
        writing: Boolean,
    ): PreparedVehicleWrite? {
        // 只读行既不能弹确认框，也不能生成可执行草稿。
        if (spec.noWrite || !supported) return null
        val account = frozenState.account ?: return null
        val owner = frozenState.accounts.firstOrNull { it.id == frozenState.vehicle?.ownerAccountId } ?: return null
        if (!CouiVehicleSettingPolicy.canEditValue(currentValue, spec.bodyKind, spec.noState) || frozenState.selectedVin != vin ||
            frozenState.accountEpoch != accountEpoch || frozenState.vehicleEpoch != vehicleEpoch || loading || writing) return null
        if ((spec.control == VehicleControl.Choice || spec.control == VehicleControl.Palette) &&
            spec.bodyKind != "button_test" && !spec.bodyKind.startsWith("speed:") && spec.options.none { it.first == value }) return null
        if (spec.bodyKind == "chargePower" && spec.options.none { it.first == value }) return null
        if (spec.bodyKind == "button_test" && CouiVehicleSettingPolicy.customValue(value, speed = false) == null) return null
        if (spec.bodyKind.startsWith("speed:") && CouiVehicleSettingPolicy.customValue(value, speed = true) == null) return null
        return PreparedVehicleWrite(
            spec, value, CouiVehicleSettingActions.comparisonValue(values, spec), account, owner, vin,
            frozenState.accountEpoch, frozenState.vehicleEpoch,
        )
    }
}

internal data class VehicleSettingsRead(
    val items: CouiReply,
    val info: CouiReply,
    val home: CouiReply,
    val powers: CouiReply,
)

/** 四份原始回执一同返回，页面继续负责晚到身份校验、读取失败提示与结果应用。 */
internal object CouiVehicleSettingsLoader {
    suspend fun load(call: suspend (String, Map<String, String>) -> CouiReply): VehicleSettingsRead = coroutineScope {
        val itemsRequest = async { call("vehicle_set_items", emptyMap()) }
        val infoRequest = async { call("vehicle_set_info", emptyMap()) }
        val homeRequest = async { call("vehicle_home", emptyMap()) }
        // 某车型尚未开放 options 时仍保留其原始失败回执，不阻断其余设置结果。
        val powerRequest = async { call("charge_power_options", mapOf("flag" to "0")) }
        VehicleSettingsRead(itemsRequest.await(), infoRequest.await(), homeRequest.await(), powerRequest.await())
    }
}

/** 由调用者的页面协程执行；本服务不持有作用域，也不延长页面或请求的生命周期。 */
internal class CouiVehicleSettingsService(
    private val host: Host,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    interface Host {
        fun validIdentity(write: PendingVehicleWrite): Boolean
        fun supported(spec: VehicleSetting): Boolean
        suspend fun beforeWrite(write: PendingVehicleWrite): Boolean = true
        suspend fun call(id: String, body: JSONObject? = null, isCurrent: (() -> Boolean)? = null): CouiReply
        fun updateValues(values: JSONObject)
        fun speedReadValid(valid: Boolean)
        fun writing(key: String?)
        fun status(message: String)
        fun text(resource: Int, vararg args: Any): String
    }

    suspend fun execute(write: PendingVehicleWrite) {
        if (!host.validIdentity(write)) {
            host.status(host.text(R.string.cv_stale)); return
        }
        host.writing(write.setting.rowKey); host.status("")
        try {
            if (write.setting.bodyKind.startsWith("speed:")) host.speedReadValid(false)
            val before = host.call("vehicle_set_info")
            if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
            if (!before.ok || before.data !is JSONObject) {
                host.status(before.message.ifBlank { host.text(R.string.cv_read_error) }); return
            }
            if (write.setting.bodyKind.startsWith("speed:")) { host.updateValues(before.obj()); host.speedReadValid(true) }
            if (write.setting.bodyKind.startsWith("speed:") &&
                CouiTireSpeedPolicy.currentSpeed(before.obj().opt(write.setting.key)) == null) {
                host.updateValues(before.obj()); host.status(host.text(R.string.cvs_speed_not_applicable)); return
            }
            val currentSpecValue = CouiVehicleSettingActions.comparisonValue(before.obj(), write.setting)
            if (currentSpecValue != write.before ||
                CouiVehicleSettingResolver.withReadbackField(write.setting, before.obj()).key != write.setting.key) {
                host.updateValues(before.obj()); host.status(host.text(R.string.cv_current_changed)); return
            }
            if (!host.validIdentity(write) || !host.supported(write.setting)) {
                host.status(host.text(R.string.cv_stale)); return
            }
            val plan = CouiVehicleSettingActions.requests(write.setting, write.value, write.vin, before.obj())
            if (plan.isEmpty()) { host.status(host.text(R.string.cv_unconfirmed)); return }
            if (!host.beforeWrite(write)) return
            var result: CouiReply? = null
            for (step in plan) {
                // 每一步都守住原捕获身份；首步等待期间同 VIN 换属主也必须取消第二步。
                if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
                result = host.call(step.endpoint, body = step.body, isCurrent = { host.validIdentity(write) })
                if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
                if (!CouiVehicleSettingPolicy.writeAccepted(result.ok, result.data)) break
            }
            val sent = result ?: return
            if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
            if (!CouiVehicleSettingPolicy.writeAccepted(sent.ok, sent.data)) {
                host.status(host.text(R.string.cv_toast_failed))
                return
            }
            host.status(host.text(R.string.cv_accepted))
            if (write.setting.noState) {
                // 电话提醒只确认服务端应答；刷新资料以保留时段，绝不伪造开关回读成功。
                pause(650)
                if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
                val refreshed = host.call("vehicle_set_info")
                if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
                if (refreshed.ok && refreshed.data is JSONObject) host.updateValues(refreshed.data)
                host.status(host.text(R.string.cvp_phone_accepted))
                return
            }
            var verified = false
            // 最高车速限制核对开关位与限速值；关闭态只核对开关位。
            val targets = CouiVehicleSettingActions.verifyTargets(write.setting, write.value)
            val observed = CouiVehicleSettingActions.observedFields(write.setting)
            var sideChanges = emptyList<String>()
            for (attempt in 0 until 3) {
                pause(650)
                if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
                val read = host.call("vehicle_set_info")
                if (!host.validIdentity(write)) { host.status(host.text(R.string.cv_stale)); return }
                val snapshot = read.data
                if (read.ok && snapshot is JSONObject) {
                    host.updateValues(snapshot)
                    verified = CouiVehicleSettingResolver.withReadbackField(write.setting, snapshot).key == write.setting.key &&
                        targets.all { (key, want) ->
                            val actual = if (write.setting.bodyKind.startsWith("speed:"))
                                CouiTireSpeedPolicy.currentSpeed(snapshot.opt(key)) else snapshot.vehicleSettingValue(key)
                            actual == want
                        }
                    sideChanges = observed.filter { before.obj().vehicleSettingValue(it) != snapshot.vehicleSettingValue(it) }
                }
                if (verified) break
            }
            host.status(host.text(if (verified) R.string.cv_verified else R.string.cv_toast_not_applied) +
                if (sideChanges.isEmpty()) "" else "\n" + host.text(R.string.cv_side_changed,
                    sideChanges.joinToString("、") { host.text(settingFieldTitle(it)) }))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            host.status(host.text(R.string.cv_unconfirmed))
        }
        finally { host.writing(null) }
    }
}
