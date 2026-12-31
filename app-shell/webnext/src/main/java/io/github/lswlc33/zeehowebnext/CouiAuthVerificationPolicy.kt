package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray

internal enum class CouiAuthProgress { CAPTCHA, SMS, LOGIN, VERIFYING, IDENTITY, VEHICLES, NAME, SAVING, SAVED }
internal enum class CouiAuthFailure { EXPIRED, VEHICLES, IDENTITY, MISMATCH, TIMEOUT }
internal class CouiAuthValidationException(val reason: CouiAuthFailure) : Exception(reason.name)

/** 仓库仍提供可记录的安全文案；界面用资源 ID 按当前语言重新取文案。 */
internal class CouiAuthRequestException(val messageId: Int, message: String) : IllegalStateException(message)

/** 仅登录验证使用这些时限；不调整全局 API 或车辆写操作。身份只认服务端只读回执。 */
internal class CouiAuthVerificationPolicy(
    private val totalMillis: Long = 16_000,
    private val identityRequestMillis: Long = 4_000,
    private val vehicleMillis: Long = 8_000,
    private val nameMillis: Long = 750,
) {
    data class Result(val uid: String, val vehicles: JSONArray, val profile: CouiReply?)

    suspend fun verify(
        expectedUid: String?,
        request: suspend (id: String, uid: String?) -> CouiReply,
        onProgress: (CouiAuthProgress) -> Unit = {},
    ): Result = withTimeout(totalMillis) {
        coroutineScope {
            onProgress(CouiAuthProgress.VERIFYING)
            // 列表和真实 UID 都只依赖同一个 token，互不依赖，可安全并发。
            val vehicles = async {
                val reply = withTimeoutOrNull(vehicleMillis) { request("vehicle_list", null) }
                    ?: throw CouiAuthValidationException(CouiAuthFailure.TIMEOUT)
                if (reply.auth) throw CouiAuthValidationException(CouiAuthFailure.EXPIRED)
                if (!reply.ok || reply.data !is JSONArray) throw CouiAuthValidationException(CouiAuthFailure.VEHICLES)
                reply.data
            }
            onProgress(CouiAuthProgress.IDENTITY)
            var uid: String? = null
            var timedOut = false
            // 备用 UID 路径按需尝试，不竞速选取未经核实的 token 字段，也不额外并发打三个接口。
            for (id in listOf("account_uid_like", "account_uid_favorite", "account_uid_activity")) {
                val reply = withTimeoutOrNull(identityRequestMillis) { request(id, null) }
                if (reply == null) { timedOut = true; continue }
                if (reply.auth) throw CouiAuthValidationException(CouiAuthFailure.EXPIRED)
                if (reply.ok) uid = CouiCredentials.normalizeUid(reply.obj().optJSONObject("ps0004_01_004_VO")?.opt("id"))
                    ?.takeUnless { it == "0" }
                if (uid != null) break
            }
            val identity = uid ?: throw CouiAuthValidationException(
                if (timedOut) CouiAuthFailure.TIMEOUT else CouiAuthFailure.IDENTITY,
            )
            if (expectedUid != null && expectedUid != identity) throw CouiAuthValidationException(CouiAuthFailure.MISMATCH)
            // 名称是可选元数据，短等待与剩余列表验证重叠；慢档案取消后由保存后的后台补全。
            val profile = async { withTimeoutOrNull(nameMillis) { request("user_info", identity) } }
            onProgress(if (vehicles.isCompleted) CouiAuthProgress.NAME else CouiAuthProgress.VEHICLES)
            val list = vehicles.await()
            if (!profile.isCompleted) onProgress(CouiAuthProgress.NAME)
            val details = profile.await()
            if (details?.auth == true) throw CouiAuthValidationException(CouiAuthFailure.EXPIRED)
            Result(identity, list, details)
        }
    }
}
