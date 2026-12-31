package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** 页面捕获的双身份；代次同时防止 A→B→A 后旧回执重新生效。凭据只参与比较，不写日志。 */
internal data class CouiAccessIdentity(
    val accountId: String, val accountToken: String, val accountUserId: String,
    val ownerId: String, val ownerToken: String, val ownerUserId: String,
    val vin: String, val accountEpoch: Long, val vehicleEpoch: Long,
)

internal data class CouiAccessRequest(
    val endpoint: String,
    val query: Map<String, String> = emptyMap(),
    val body: Map<String, Any?>? = null,
)

internal data class CouiAccessReply(
    val ok: Boolean,
    val data: Any? = null,
    val code: String = "",
    val message: String = "",
    val auth: Boolean = false,
)

internal enum class CouiAccessProblem {
    Stale, Request, InvalidPhone, MissingShareIdentity, InvalidName, MissingSlot,
    InvalidData, LearnFailed, LearnTimeout, ExitFailed,
}
internal class CouiAccessFailure(val problem: CouiAccessProblem, val detail: String = "") : Exception(problem.name)

/** 每次发送与异步返回都复核属主及 VIN；卸载后仅允许同身份的退出学习指令收尾。 */
internal class CouiAccessSession(
    val identity: CouiAccessIdentity,
    private val currentIdentity: () -> CouiAccessIdentity?,
    private val transport: suspend (CouiAccessRequest) -> CouiAccessReply,
) {
    @Volatile private var attached = true
    fun isCurrent(): Boolean = currentIdentity() == identity
    fun isActive(): Boolean = attached && isCurrent()
    fun retire() { attached = false }
    fun requireActive() { if (!isActive()) throw CouiAccessFailure(CouiAccessProblem.Stale) }

    suspend fun call(request: CouiAccessRequest, cleanup: Boolean = false): CouiAccessReply {
        currentCoroutineContext().ensureActive()
        fun valid() = isCurrent() && (attached || cleanup)
        if (!valid()) throw CouiAccessFailure(CouiAccessProblem.Stale)
        // 退出清理必须严格限制为 91/1，不能借 cleanup 绕过页面生命周期做其他写入。
        if (cleanup && (request.endpoint != "set_property" || request.body?.get("commond") != "91" ||
                request.body["commondParam"] != "1" || request.body["vcu"] != identity.vin)) {
            throw CouiAccessFailure(CouiAccessProblem.Stale)
        }
        val result = transport(request.copy(query = request.query + ("vin" to identity.vin)))
        currentCoroutineContext().ensureActive()
        if (!valid() || result.code == "STALE") throw CouiAccessFailure(CouiAccessProblem.Stale)
        return result
    }
}

private fun CouiAccessReply.accepted(): Boolean = ok && data != false

private fun CouiAccessReply.checked(): CouiAccessReply {
    if (!accepted()) throw CouiAccessFailure(CouiAccessProblem.Request, message)
    return this
}
private fun Map<*, *>.text(key: String) = this[key]?.toString()?.takeUnless { it == "null" }.orEmpty()
private fun Map<*, *>.flag(key: String) = text(key) in setOf("1", "true")
internal fun couiMaskSharePhone(value: String): String {
    val text = value.trim()
    return if (text.matches(Regex("[0-9]{11}"))) text.take(3) + "****" + text.takeLast(4) else text
}

internal data class CouiPermanentShare(
    val id: String, val phone: String, val userId: String, val name: String,
    val positioning: Boolean, val rideHistory: Boolean,
    val abnormalRide: Boolean = false, val scalingRatio: Double = 15.0,
    val avatar: String = "",
)

internal class CouiVehicleShareAccess(private val session: CouiAccessSession) {
    suspend fun load(): List<CouiPermanentShare> {
        val data = session.call(CouiAccessRequest("car_share_list")).checked().data
        val rows = data as? List<*> ?: throw CouiAccessFailure(CouiAccessProblem.InvalidData)
        return rows.map { entry ->
            val row = entry as? Map<*, *> ?: throw CouiAccessFailure(CouiAccessProblem.InvalidData)
            CouiPermanentShare(row.text("id"), row.text("sharePhone"), row.text("shareUserId"),
                listOf("shareName", "shareUserNickName", "nickName", "userName").firstNotNullOfOrNull {
                    row.text(it).takeIf(String::isNotBlank)
                }.orEmpty(), row.flag("positioning"), row.flag("rideHistory"), row.flag("abnormalRideStatus"),
                row.text("scalingRatio").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 15.0, row.text("userAvatar"))
        }
    }

    /** 不做乐观开关：写入成功后回读，返回的列表是界面唯一权限来源。 */
    suspend fun save(row: CouiPermanentShare): List<CouiPermanentShare> {
        session.requireActive()
        if (!row.phone.trim().matches(Regex("[0-9]{11}"))) throw CouiAccessFailure(CouiAccessProblem.InvalidPhone)
        session.call(CouiAccessRequest("car_share_save", body = shareBody(row))).checked()
        session.requireActive()
        return load()
    }

    suspend fun cancel(row: CouiPermanentShare): List<CouiPermanentShare> {
        session.requireActive()
        if (row.phone.isBlank() || row.userId.isBlank()) throw CouiAccessFailure(CouiAccessProblem.MissingShareIdentity)
        session.call(CouiAccessRequest("car_share_cancel", mapOf("sharePhone" to row.phone, "sharedUserId" to row.userId))).checked()
        session.requireActive()
        return load()
    }

    private fun shareBody(row: CouiPermanentShare): Map<String, Any?> = linkedMapOf<String, Any?>(
        "abnormalRideRule" to "", "abnormalRideStatus" to if (row.abnormalRide) "1" else "0",
        "addrPosition" to "", "allowUnregistered" to true, "beforeSetUserFlag" to "0",
        "carUserId" to "", "eco" to "", "endTime" to "", "endTimestamp" to "", "firstClaimType" to "",
        "id" to row.id, "isOrNotContinue" to "0", "naturalMode" to "", "nickName" to "", "phone" to "",
        "positioning" to if (row.positioning) "1" else "0", "qrCodeInfo" to null, "radius" to "",
        "recordExpireTime" to "", "registerStatus" to 1, "registered" to null, "remainingTime" to 0,
        "residualSeconds" to 0, "rideHistory" to if (row.rideHistory) "1" else "0",
        "rideRangeName" to "", "rideRangeRule" to "", "rideRangeStatus" to "0", "rideTimeFrom" to "", "rideTimeTo" to "",
        "scalingRatio" to row.scalingRatio, "shareEndDate" to "", "shareHours" to 0, "shareMode" to "", "shareName" to "",
        "sharePhone" to row.phone.trim(), "shareStartDate" to "", "shareType" to "permanent", "shareUserId" to "",
        "shareUserNickName" to "", "sport" to "", "status" to 0, "useDays" to 0, "userAvatar" to "",
        "userName" to "", "userPhone" to "", "vehicleName" to "", "vinNo" to session.identity.vin,
    )
}

internal data class CouiNfcKey(val id: String, val slot: String, val name: String, val createdAt: String)
internal enum class CouiNfcStage { Idle, Starting, Waiting, Stopping, Naming }
internal data class CouiNfcLearnResult(val named: Boolean)

/** 最终 15e56eea 协议：91/0 → writeStatus → 91/1 → rename；删除只使用卡槽号。 */
internal class CouiNfcAccess(
    private val session: CouiAccessSession,
    private val pollMs: Long = 2_000,
    private val timeoutMs: Long = 90_000,
    private val cleanupTimeoutMs: Long = 12_000,
) {
    var needsCleanup: Boolean = false
        private set
    private var running = false
    val isLearning: Boolean get() = running
    private val cleanupMutex = Mutex()

    suspend fun load(): List<CouiNfcKey> {
        val data = session.call(CouiAccessRequest("nfc_list")).checked().data
        val rows = data as? List<*> ?: throw CouiAccessFailure(CouiAccessProblem.InvalidData)
        return rows.map { entry ->
            val row = entry as? Map<*, *> ?: throw CouiAccessFailure(CouiAccessProblem.InvalidData)
            CouiNfcKey(row.text("id"), row.text("nfcNo"), row.text("nfcName"), row.text("createDate"))
        }
    }

    suspend fun rename(row: CouiNfcKey, name: String): List<CouiNfcKey> {
        check(!running && !needsCleanup)
        nameCard(row.id, name)
        return load()
    }

    suspend fun remove(row: CouiNfcKey): List<CouiNfcKey> {
        check(!running && !needsCleanup)
        if (row.slot.toIntOrNull()?.let { it > 0 } != true) throw CouiAccessFailure(CouiAccessProblem.MissingSlot)
        session.call(property("92", row.slot)).checked()
        return load()
    }

    private fun property(command: String, value: String) = CouiAccessRequest("set_property", body = mapOf(
        "commond" to command, "commondParam" to value, "relatedFunctions" to null,
        "vcu" to session.identity.vin, "version" to "v2",
    ))

    private suspend fun nameCard(id: String, name: String) {
        session.requireActive()
        val clean = name.trim()
        if (id.isBlank() || clean.isEmpty() || clean.length > 20) throw CouiAccessFailure(CouiAccessProblem.InvalidName)
        session.call(CouiAccessRequest("nfc_rename", body = mapOf(
            "nfcId" to id, "nfcName" to clean, "vinNo" to session.identity.vin,
        ))).checked()
    }

    /** 取消/超时/卸载都进入同一 finally；不将迟到的进入回执误当成仍应继续轮询。 */
    suspend fun learn(defaultName: (String) -> String, onStage: (CouiNfcStage) -> Unit): CouiNfcLearnResult {
        session.requireActive()
        check(!running && !needsCleanup)
        running = true
        fun stage(value: CouiNfcStage) { if (session.isActive()) onStage(value) }
        var card: Pair<String, String>? = null
        try {
            try {
                withTimeout(timeoutMs) {
                    stage(CouiNfcStage.Starting)
                    // 进入请求即使丢失回执也可能已在车端生效，必须安排退出。
                    needsCleanup = true
                    session.call(property("91", "0")).checked()
                    stage(CouiNfcStage.Waiting)
                    while (card == null) {
                        session.requireActive()
                        val reply = session.call(CouiAccessRequest("nfc_write_status"))
                        if (reply.auth) throw CouiAccessFailure(CouiAccessProblem.Request, reply.message)
                        if (reply.ok) {
                            val data = reply.checked().data as? Map<*, *> ?: throw CouiAccessFailure(CouiAccessProblem.InvalidData)
                            val status = data.text("status").toIntOrNull()
                            val error = data.text("errCode").let { it.isNotBlank() && it != "0" }
                            if (status == 1 || error || data.text("errMsg").isNotBlank()) {
                                throw CouiAccessFailure(CouiAccessProblem.LearnFailed,
                                    data.text("advice").ifBlank { data.text("errMsg") })
                            }
                            when (status) {
                                0 -> {
                                    val id = data.text("nfcId")
                                    if (id.isBlank()) throw CouiAccessFailure(CouiAccessProblem.InvalidData)
                                    card = id to data.text("nfcNo")
                                }
                                2 -> Unit
                                else -> throw CouiAccessFailure(CouiAccessProblem.InvalidData)
                            }
                        }
                        if (card == null) delay(pollMs)
                    }
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                // 外部取消仍交还调用者；只有本流程超时显示超时结果。
                currentCoroutineContext().ensureActive()
                throw CouiAccessFailure(CouiAccessProblem.LearnTimeout)
            } finally {
                stage(CouiNfcStage.Stopping)
                stopLearning()
            }
            session.requireActive()
            if (needsCleanup) throw CouiAccessFailure(CouiAccessProblem.ExitFailed)
            val written = checkNotNull(card)
            stage(CouiNfcStage.Naming)
            return try {
                nameCard(written.first, defaultName(written.second))
                CouiNfcLearnResult(named = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: CouiAccessFailure) {
                if (failure.problem == CouiAccessProblem.Stale) throw failure
                CouiNfcLearnResult(named = false)
            }
        } finally {
            running = false
            stage(CouiNfcStage.Idle)
        }
    }

    /** NonCancellable 只覆盖有时限的清理；换账号/属主/VIN 后绝不借新身份退出旧会话。 */
    suspend fun stopLearning(): Boolean = withContext(NonCancellable) { cleanupMutex.withLock {
        if (!needsCleanup) return@withLock true
        if (!session.isCurrent()) return@withLock false
        val stopped = withTimeoutOrNull(cleanupTimeoutMs) {
            for (attempt in 0..1) {
                try {
                    if (session.call(property("91", "1"), cleanup = true).accepted()) return@withTimeoutOrNull true
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (!session.isCurrent()) return@withTimeoutOrNull false }
            }
            false
        } == true
        if (stopped) needsCleanup = false
        stopped
    } }
}
