package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject as JSONObject

data class PendingVehicleWrite(val setting: VehicleSetting, val value: String, val before: String,
    val identity: VehicleSettingsIdentity, val receipt: VehicleSettingsReceipt) { val vin: String get() = identity.vin }
data class PreparedVehicleWrite(val setting: VehicleSetting, val value: String, val before: String,
    val identity: VehicleSettingsIdentity) {
    fun capture(receipt: VehicleSettingsReceipt) = PendingVehicleWrite(setting, value, before, identity, receipt)
}

/** No credentials or mutable account lookup are permitted in a prepared operation. */
object CouiVehicleWriteGuard {
    fun validIdentity(write: PendingVehicleWrite, now: VehicleSettingsState, validReceipt: Boolean): Boolean =
        now.identity == write.identity && validReceipt && !now.demo && !now.preview

    fun prepare(spec: VehicleSetting, value: String, values: JSONObject?, currentValue: String,
        supported: Boolean, frozenState: VehicleSettingsState, loading: Boolean, writing: Boolean): PreparedVehicleWrite? {
        // Role-specific permissions come from the production Resolver; ordinary shared-vehicle settings remain editable.
        if (spec.noWrite || !supported || frozenState.demo || frozenState.preview ||
            frozenState.identity.accountId.isBlank() || frozenState.identity.ownerId.isBlank() ||
            frozenState.identity.vin.isBlank() || loading || writing ||
            !CouiVehicleSettingPolicy.canEditValue(currentValue, spec.bodyKind, spec.noState)) return null
        if ((spec.control == VehicleControl.Choice || spec.control == VehicleControl.Palette) &&
            spec.bodyKind != "button_test" && !spec.bodyKind.startsWith("speed:") && spec.options.none { it.first == value }) return null
        if (spec.bodyKind == "chargePower" && spec.options.none { it.first == value }) return null
        if (spec.bodyKind == "button_test" && CouiVehicleSettingPolicy.customValue(value, false) == null) return null
        if (spec.bodyKind.startsWith("speed:") && CouiVehicleSettingPolicy.customValue(value, true) == null) return null
        return PreparedVehicleWrite(spec, value, CouiVehicleSettingActions.comparisonValue(values, spec), frozenState.identity)
    }
}

/** 每次确认独立收集状态，只将最终结果送到本次页面会话的提示队列。 */
internal class VehicleSettingsFeedback {
    private val queue = Channel<String>(Channel.UNLIMITED)
    val messages = queue.receiveAsFlow()

    fun post(message: String) { queue.trySend(message) }

    suspend fun reportWrite(title: String, execute: suspend ((String) -> Unit) -> Unit) {
        var result = ""
        execute { result = it }
        if (result.isNotBlank()) post("$title · $result")
    }
}

data class VehicleSettingsRead(
    val items: VehicleSettingsReply,
    val info: VehicleSettingsReply,
    val home: VehicleSettingsReply,
    val powers: VehicleSettingsReply,
)

/** 四份原始回执一同返回，页面继续负责晚到身份校验、读取失败提示与结果应用。 */
object CouiVehicleSettingsLoader {
    suspend fun load(call: suspend (String, Map<String, String>) -> VehicleSettingsReply): VehicleSettingsRead = coroutineScope {
        val itemsRequest = async { call("vehicle_set_items", emptyMap()) }
        val infoRequest = async { call("vehicle_set_info", emptyMap()) }
        val homeRequest = async { call("vehicle_home", emptyMap()) }
        // 某车型尚未开放 options 时仍保留其原始失败回执，不阻断其余设置结果。
        val powerRequest = async { call("charge_power_options", mapOf("flag" to "0")) }
        VehicleSettingsRead(itemsRequest.await(), infoRequest.await(), homeRequest.await(), powerRequest.await())
    }
}

/** 由调用者的页面协程执行；本服务不持有作用域，也不延长页面或请求的生命周期。 */
class CouiVehicleSettingsService(
    private val host: Host,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    interface Host {
        fun validIdentity(write: PendingVehicleWrite): Boolean
        fun supported(spec: VehicleSetting): Boolean
        suspend fun beforeWrite(write: PendingVehicleWrite): Boolean = true
        suspend fun call(id: String, body: JSONObject? = null, isCurrent: (() -> Boolean)? = null): VehicleSettingsReply
        fun updateValues(values: JSONObject)
        fun speedReadValid(valid: Boolean)
        fun writing(key: String?)
        fun status(message: String)
        fun text(resource: Int, vararg args: Any): String
    }

    suspend fun execute(write: PendingVehicleWrite) {
        if (!host.validIdentity(write)) {
            host.status(host.text(VehicleSettingsText.cv_stale)); return
        }
        host.writing(write.setting.rowKey); host.status("")
        try {
            if (write.setting.bodyKind.startsWith("speed:")) host.speedReadValid(false)
            val before = host.call("vehicle_set_info")
            if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
            if (!before.ok || before.data !is JSONObject) {
                host.status(before.message.ifBlank { host.text(VehicleSettingsText.cv_read_error) }); return
            }
            if (write.setting.bodyKind.startsWith("speed:")) { host.updateValues((before.data as JSONObject)); host.speedReadValid(true) }
            if (write.setting.bodyKind.startsWith("speed:") &&
                CouiTireSpeedPolicy.currentSpeed((before.data as JSONObject).opt(write.setting.key)) == null) {
                host.updateValues((before.data as JSONObject)); host.status(host.text(VehicleSettingsText.cvs_speed_not_applicable)); return
            }
            val currentSpecValue = CouiVehicleSettingActions.comparisonValue((before.data as JSONObject), write.setting)
            if (currentSpecValue != write.before ||
                CouiVehicleSettingResolver.withReadbackField(write.setting, (before.data as JSONObject)).key != write.setting.key) {
                host.updateValues((before.data as JSONObject)); host.status(host.text(VehicleSettingsText.cv_current_changed)); return
            }
            if (!host.validIdentity(write) || !host.supported(write.setting)) {
                host.status(host.text(VehicleSettingsText.cv_stale)); return
            }
            val plan = CouiVehicleSettingActions.requests(write.setting, write.value, write.vin, (before.data as JSONObject))
            if (plan.isEmpty()) { host.status(host.text(VehicleSettingsText.cv_unconfirmed)); return }
            if (!host.beforeWrite(write)) return
            var result: VehicleSettingsReply? = null
            for (step in plan) {
                // 每一步都守住原捕获身份；首步等待期间同 VIN 换属主也必须取消第二步。
                if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
                result = host.call(step.endpoint, body = step.body, isCurrent = { host.validIdentity(write) })
                if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
                if (!CouiVehicleSettingPolicy.writeAccepted(result.ok, result.data?.let(::vehicleSettingsValue))) break
            }
            val sent = result ?: return
            if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
            if (!CouiVehicleSettingPolicy.writeAccepted(sent.ok, sent.data?.let(::vehicleSettingsValue))) {
                host.status(host.text(VehicleSettingsText.cv_toast_failed))
                return
            }
            host.status(host.text(VehicleSettingsText.cv_accepted))
            if (write.setting.noState) {
                // 电话提醒只确认服务端应答；刷新资料以保留时段，绝不伪造开关回读成功。
                pause(650)
                if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
                val refreshed = host.call("vehicle_set_info")
                if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
                if (refreshed.ok && refreshed.data is JSONObject) host.updateValues(refreshed.data)
                host.status(host.text(VehicleSettingsText.cvp_phone_accepted))
                return
            }
            var verified = false
            // 最高车速限制核对开关位与限速值；关闭态只核对开关位。
            val targets = CouiVehicleSettingActions.verifyTargets(write.setting, write.value)
            val observed = CouiVehicleSettingActions.observedFields(write.setting)
            var sideChanges = emptyList<String>()
            for (attempt in 0 until 3) {
                pause(650)
                if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
                val read = host.call("vehicle_set_info")
                if (!host.validIdentity(write)) { host.status(host.text(VehicleSettingsText.cv_stale)); return }
                val snapshot = read.data
                if (read.ok && snapshot is JSONObject) {
                    host.updateValues(snapshot)
                    verified = CouiVehicleSettingResolver.withReadbackField(write.setting, snapshot).key == write.setting.key &&
                        targets.all { (key, want) ->
                            val actual = if (write.setting.bodyKind.startsWith("speed:"))
                                CouiTireSpeedPolicy.currentSpeed(snapshot.opt(key)) else snapshot.vehicleSettingValue(key)
                            actual == want
                        }
                    sideChanges = observed.filter { (before.data as JSONObject).vehicleSettingValue(it) != snapshot.vehicleSettingValue(it) }
                }
                if (verified) break
            }
            host.status(host.text(if (verified) VehicleSettingsText.cv_verified else VehicleSettingsText.cv_toast_not_applied) +
                if (sideChanges.isEmpty()) "" else "\n" + host.text(VehicleSettingsText.cv_side_changed,
                    sideChanges.joinToString("、") { host.text(settingFieldTitle(it)) }))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            host.status(host.text(VehicleSettingsText.cv_unconfirmed))
        }
        finally { host.writing(null) }
    }
}
