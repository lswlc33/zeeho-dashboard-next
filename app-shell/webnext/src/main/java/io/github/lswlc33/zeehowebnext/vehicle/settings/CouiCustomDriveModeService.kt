package io.github.lswlc33.zeehowebnext.vehicle.settings

import io.github.lswlc33.zeehowebnext.CouiReply
import io.github.lswlc33.zeehowebnext.CouiRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * 自定义驾驶模式与模式极速读写服务。
 * 遵循项目身份捕获、确认后执行、写后回读核验约定，不持有全局协程作用域。
 */
internal class CouiCustomDriveModeService(
    private val repository: CouiRepository,
) {
    data class Snapshot(
        val vin: String,
        val ownerId: String,
        val accountId: String,
        val shared: Boolean,
        val capabilities: CouiCustomDriveModePolicy.Capabilities,
        val modes: List<CouiCustomDriveModePolicy.DrivingModeItem>,
        val modeSpeeds: Map<CouiCustomDriveModePolicy.DrivingModeCode, Int?>,
        val modesReplyOk: Boolean,
        val infoReplyOk: Boolean,
        val itemsReplyOk: Boolean,
        val error: String? = null,
    )

    data class WriteResult(
        val ok: Boolean,
        val verified: Boolean,
        val message: String,
        val snapshot: Snapshot? = null,
    )

    private data class Identity(val accountId: String, val ownerId: String, val vin: String)

    private fun captureIdentity(): Identity? {
        val state = repository.state.value
        val vehicle = state.vehicle ?: return null
        val account = state.account ?: return null
        return Identity(account.id, vehicle.ownerAccountId, vehicle.vin)
    }

    private fun sameIdentity(captured: Identity): Boolean {
        val now = captureIdentity() ?: return false
        return now == captured
    }

    /** Only this request's successful, non-auth and non-retained/stale envelope is live evidence. */
    private fun live(reply: CouiReply): Boolean {
        if (!reply.ok || reply.auth || reply.code.equals("STALE", true) || reply.code.equals("RETAINED", true)) return false
        val payload = reply.data as? JSONObject ?: return true
        return !payload.optBoolean("retained", false) && !payload.optBoolean("stale", false)
    }

    suspend fun load(): Snapshot? = coroutineScope {
        val captured = captureIdentity() ?: return@coroutineScope null
        val state = repository.state.value
        val shared = state.vehicle?.raw?.optString("sharedFlag") in setOf("1", "true")

        val itemsDeferred = async { repository.call("vehicle_set_items") }
        val infoDeferred = async { repository.call("vehicle_set_info") }
        val modesDeferred = async { repository.call("custom_driving_mode") }

        val itemsReply = itemsDeferred.await()
        val infoReply = infoDeferred.await()
        val modesReply = modesDeferred.await()

        if (!sameIdentity(captured)) return@coroutineScope null

        // Every capability input must come from this request. Cached responses can be
        // retained for display elsewhere, but must never make this write-capable page Ready.
        val itemsLive = live(itemsReply) && itemsReply.data is org.json.JSONArray
        val infoLive = live(infoReply) && infoReply.data is JSONObject
        val modesLive = live(modesReply)
        val itemsData = itemsReply.data.takeIf { itemsLive }
        val infoData = infoReply.data.takeIf { infoLive } as? JSONObject

        val capabilities = CouiCustomDriveModePolicy.parseCapabilities(itemsData)
        val parsedModes = if (modesLive) {
            CouiCustomDriveModePolicy.parseModes(modesReply.data, capabilities.customSpeedRange)
        } else {
            emptyList()
        }
        val modeSpeeds = CouiCustomDriveModePolicy.parseModeSpeeds(infoData)
        val error = when {
            !modesLive && capabilities.supportsDrivingModeSetting -> modesReply.message.ifBlank { "获取驾驶模式失败" }
            !infoLive -> infoReply.message.ifBlank { "车辆设置读取失败" }
            !itemsLive -> itemsReply.message.ifBlank { "车辆能力读取失败" }
            parsedModes.isEmpty() -> "未读取到驾驶模式"
            else -> null
        }

        Snapshot(
            vin = captured.vin,
            ownerId = captured.ownerId,
            accountId = captured.accountId,
            shared = shared,
            capabilities = capabilities,
            modes = parsedModes,
            modeSpeeds = modeSpeeds,
            modesReplyOk = modesLive && parsedModes.isNotEmpty(),
            infoReplyOk = infoLive,
            itemsReplyOk = itemsLive,
            error = error,
        )
    }

    suspend fun toggleMode(
        current: Snapshot,
        item: CouiCustomDriveModePolicy.DrivingModeItem,
        targetEnabled: Boolean,
    ): WriteResult {
        val captured = Identity(current.accountId, current.ownerId, current.vin)
        if (!sameIdentity(captured)) {
            return WriteResult(false, false, "账号或车辆已切换，已取消操作")
        }
        val body = CouiCustomDriveModePolicy.enableBody(
            vin = captured.vin,
            item = item,
            targetEnabled = targetEnabled,
            speedRange = current.capabilities.customSpeedRange,
        )
        val reply = repository.call("set_custom_driving_mode_enable", body = body)
        if (!sameIdentity(captured)) {
            return WriteResult(false, false, "账号或车辆已切换，已丢弃结果")
        }
        if (!reply.ok || reply.data == false) {
            return WriteResult(false, false, reply.message.ifBlank { "设置模式开关失败" })
        }
        return verifyModeState(captured, current) { refreshed ->
            refreshed.modes.firstOrNull { it.mode == item.mode }?.enabled == targetEnabled
        }
    }

    suspend fun saveCustomParam(
        current: Snapshot,
        item: CouiCustomDriveModePolicy.DrivingModeItem,
        edited: CouiCustomDriveModePolicy.CustomDriveModeParam,
    ): WriteResult {
        val captured = Identity(current.accountId, current.ownerId, current.vin)
        if (!sameIdentity(captured)) {
            return WriteResult(false, false, "账号或车辆已切换，已取消操作")
        }
        val body = CouiCustomDriveModePolicy.settingBody(
            vin = captured.vin,
            item = item,
            editedParam = edited,
            speedRange = current.capabilities.customSpeedRange,
        )
        val reply = repository.call("set_custom_driving_mode_setting", body = body)
        if (!sameIdentity(captured)) {
            return WriteResult(false, false, "账号或车辆已切换，已丢弃结果")
        }
        if (!reply.ok || reply.data == false) {
            return WriteResult(false, false, reply.message.ifBlank { "保存自定义模式参数失败" })
        }
        val expectedSpeed = edited.effectiveMaxSpeed(current.capabilities.customSpeedRange)
        return verifyModeState(captured, current) { refreshed ->
            val updated = refreshed.modes.firstOrNull { it.mode == item.mode }?.param ?: return@verifyModeState false
            updated.energyRecLevel == edited.energyRecLevel &&
                updated.throttleSen == edited.throttleSen &&
                updated.eleBrake == edited.eleBrake &&
                updated.eleTcs == edited.eleTcs &&
                updated.maxSpeed == expectedSpeed &&
                updated.powerCurve == edited.powerCurve
        }
    }

    suspend fun saveModeMaxSpeed(
        current: Snapshot,
        mode: CouiCustomDriveModePolicy.DrivingModeCode,
        targetSpeed: Int,
    ): WriteResult {
        val rideModel = mode.rideModel ?: return WriteResult(false, false, "该模式不支持极速设置")
        val captured = Identity(current.accountId, current.ownerId, current.vin)
        if (!sameIdentity(captured)) {
            return WriteResult(false, false, "账号或车辆已切换，已取消操作")
        }
        val paramJson = JSONObject()
            .put("rideModel", rideModel)
            .put("speed", targetSpeed)
            .toString()
        val body = JSONObject()
            .put("commond", "63")
            .put("commondParam", paramJson)
            .put("relatedFunctions", JSONObject.NULL)
            .put("vcu", captured.vin)
            .put("version", "v2")
        val reply: CouiReply = repository.call("set_property", body = body)
        if (!sameIdentity(captured)) {
            return WriteResult(false, false, "账号或车辆已切换，已丢弃结果")
        }
        if (!reply.ok || reply.data == false) {
            return WriteResult(false, false, reply.message.ifBlank { "设置极速失败" })
        }
        var lastSnapshot: Snapshot? = null
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(650L)
            if (!sameIdentity(captured)) return WriteResult(false, false, "账号或车辆已切换，已丢弃回读")
            val refreshed = load() ?: return WriteResult(false, false, "账号或车辆已切换")
            lastSnapshot = refreshed
            if (refreshed.modeSpeeds[mode] == targetSpeed) {
                return WriteResult(true, true, "已保存并核实生效", refreshed)
            }
        }
        return WriteResult(true, false, "服务端已接受，等待车端同步生效", lastSnapshot)
    }

    private suspend fun verifyModeState(
        captured: Identity,
        previous: Snapshot,
        matcher: (Snapshot) -> Boolean,
    ): WriteResult {
        var lastSnapshot: Snapshot? = previous
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(650L)
            if (!sameIdentity(captured)) return WriteResult(false, false, "账号或车辆已切换，已丢弃回读")
            val refreshed = load() ?: return WriteResult(false, false, "账号或车辆已切换")
            lastSnapshot = refreshed
            if (matcher(refreshed)) {
                return WriteResult(true, true, "已保存并核实生效", refreshed)
            }
        }
        return WriteResult(true, false, "服务端已接受，等待车端同步生效", lastSnapshot)
    }
}
