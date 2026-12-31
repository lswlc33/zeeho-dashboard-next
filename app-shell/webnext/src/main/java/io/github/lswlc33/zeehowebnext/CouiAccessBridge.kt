package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun CouiState.accessIdentity(): CouiAccessIdentity? {
    if (demo) return null
    val current = account ?: return null
    val selected = vehicle ?: return null
    val owner = accounts.firstOrNull { it.id == selected.ownerAccountId } ?: return null
    if (current.token.isBlank() || owner.token.isBlank() || selected.vin.isBlank()) return null
    return CouiAccessIdentity(current.id, current.token, current.userid, owner.id, owner.token, owner.userid,
        selected.vin, accountEpoch, vehicleEpoch)
}

/** 页面生命周期拥有任务；离页先退休回调，再取消轮询并用原身份执行有界清理。 */
internal class CouiAccessPageHandle(repository: CouiRepository, identity: CouiAccessIdentity) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val session = CouiAccessSession(identity, { repository.state.value.accessIdentity() }) { request ->
        val body = request.body?.let { values -> JSONObject().apply {
            values.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
        } }
        val result = repository.call(request.endpoint, request.query, body,
            isCurrent = { repository.state.value.accessIdentity() == identity })
        CouiAccessReply(result.ok, plain(result.data), result.code, result.message, result.auth)
    }
    val shares = CouiVehicleShareAccess(session)
    val nfc = CouiNfcAccess(session)
    private var closed = false
    fun close() {
        if (closed) return
        closed = true
        session.retire()
        scope.cancel()
        if (nfc.needsCleanup && !nfc.isLearning) {
            val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            cleanupScope.launch { try { nfc.stopLearning() } finally { cleanupScope.cancel() } }
        }
    }
}

private fun plain(value: Any?): Any? = when (value) {
    null, JSONObject.NULL -> null
    is JSONObject -> value.keys().asSequence().associateWith { plain(value.opt(it)) }
    is JSONArray -> (0 until value.length()).map { plain(value.opt(it)) }
    else -> value
}

internal fun couiAccessMessage(problem: CouiAccessProblem): Int = when (problem) {
    CouiAccessProblem.InvalidPhone -> R.string.cap_invalid_phone
    CouiAccessProblem.MissingShareIdentity -> R.string.cap_missing_share_identity
    CouiAccessProblem.InvalidName -> R.string.cap_invalid_name
    CouiAccessProblem.MissingSlot -> R.string.cap_missing_slot
    CouiAccessProblem.InvalidData -> R.string.cap_invalid_data
    CouiAccessProblem.LearnFailed -> R.string.cap_learn_failed
    CouiAccessProblem.LearnTimeout -> R.string.cap_learn_timeout
    CouiAccessProblem.ExitFailed -> R.string.cap_exit_failed
    CouiAccessProblem.Stale -> R.string.cap_identity_changed
    CouiAccessProblem.Request -> R.string.cap_request_failed
}
