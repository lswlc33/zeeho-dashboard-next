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
        val account = frozenState.account ?: return null
        val owner = frozenState.accounts.firstOrNull { it.id == frozenState.vehicle?.ownerAccountId } ?: return null
        if (frozenState.selectedVin != vin || frozenState.accountEpoch != accountEpoch || frozenState.vehicleEpoch != vehicleEpoch) return null
        val identity = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity(
            account.id, owner.id, vin, accountEpoch, vehicleEpoch, account.toString(), owner.toString())
        val frozen = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsState(
            identity = identity, shared = frozenState.vehicle?.isSharedVehicle() == true, demo = frozenState.demo,
            preview = couiPreviewMode(frozenState.accountsLoaded, frozenState.accounts.size, frozenState.selectedVin) != CouiPreviewMode.None,
            accountsLoaded = frozenState.accountsLoaded)
        val prepared = io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleWriteGuard.prepare(
            spec.shared(), value, values.settingsJson(), currentValue, supported, frozen, loading, writing) ?: return null
        return PreparedVehicleWrite(spec, prepared.value, prepared.before, account, owner, vin, accountEpoch, vehicleEpoch)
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
        val receipt = object : io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsReceipt {}
        val identity = io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsIdentity(write.account.id, write.owner.id, write.vin, write.accountEpoch, write.vehicleEpoch,
            write.account.toString(), write.owner.toString())
        val shared = io.github.lswlc33.zeehocoui.vehicle.settings.PendingVehicleWrite(write.setting.shared(), write.value, write.before, identity, receipt)
        io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingsService(object : io.github.lswlc33.zeehocoui.vehicle.settings.CouiVehicleSettingsService.Host {
            override fun validIdentity(ignored:io.github.lswlc33.zeehocoui.vehicle.settings.PendingVehicleWrite) = host.validIdentity(write)
            override fun supported(spec:io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSetting) = host.supported(spec.android())
            override suspend fun beforeWrite(ignored:io.github.lswlc33.zeehocoui.vehicle.settings.PendingVehicleWrite) = host.beforeWrite(write)
            override suspend fun call(id:String,body:kotlinx.serialization.json.JsonObject?,isCurrent:(()->Boolean)?) =
                host.call(id,body?.let { JSONObject(it.toString()) },isCurrent).settingsReply()
            override fun updateValues(values:kotlinx.serialization.json.JsonObject) = host.updateValues(JSONObject(values.toString()))
            override fun speedReadValid(valid:Boolean) = host.speedReadValid(valid)
            override fun writing(key:String?) = host.writing(key)
            override fun status(message:String) = host.status(message)
            override fun text(resource:Int,vararg args:Any) = host.text(vehicleSettingsAndroidResource(resource),*args)
        }, pause).execute(shared)
    }
}
