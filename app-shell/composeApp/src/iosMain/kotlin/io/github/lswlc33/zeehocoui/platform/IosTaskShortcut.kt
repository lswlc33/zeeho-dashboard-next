@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.KtorAppTransport
import io.github.lswlc33.zeehocoui.data.generatedProtocolCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Shortcut entry for iOS App Intents. Runs only the daily cloud tasks the user already
 * confirmed in the app (check-in, plus a 30-day blind box when the server says it is claimable).
 * Every write still goes through prepareFeatureWrite/confirmFeatureWrite so the identity,
 * vehicle verification and single-use ticket semantics stay identical to the in-app flow.
 */
public object IosTaskShortcut {
    /** Returns a short machine code: SIGNED / ALREADY / NO_ACCOUNT / AUTH / <error>. */
    public suspend fun runDaily(): String {
        val client = createIosHttpClient()
        val transport = KtorAppTransport(client, IosAppPlatform(), generatedProtocolCredentials())
        try {
            val repository = AppRepository(
                KeychainAppStore(), IosAppPlatform(), transport,
                snapshotDispatcher = Dispatchers.Default,
            )
            repository.loadAndRefresh()
            if (repository.state.value.account == null) return "NO_ACCOUNT"
            val identity: AppFeatureIdentity = repository.captureFeatureIdentity()
            if (identity.accountId.isBlank() || !repository.featureIdentityCurrent(identity)) return "NO_ACCOUNT"

            val count = repository.callFeature(identity, "signin_count")
            if (!repository.featureIdentityCurrent(identity)) return "NO_ACCOUNT"
            if (count.auth) return "AUTH"
            val data = count.obj()
            val status = (data["signStatus"] as? JsonPrimitive)?.intOrNull
            val days = (data["count"] as? JsonPrimitive)?.intOrNull ?: 0

            var result = "ALREADY"
            if (status != 1) {
                val ticket = repository.prepareFeatureWrite(identity, "signin")
                val reply = repository.confirmFeatureWrite(ticket.id)
                if (!repository.featureIdentityCurrent(identity)) return "NO_ACCOUNT"
                if (reply.auth) return "AUTH"
                if (!reply.ok) return reply.code.ifBlank { "SIGN_FAILED" }
                result = "SIGNED"
            }
            // 30 天盲盒：只在服务端明确「本期可领」时补一次，失败不影响签到结果。
            if (days > 0 && days % 30 == 0) {
                val info = repository.callFeature(identity, "signin_info")
                val day = todayText()
                val claimable = (info.obj()["signPrizeDate"] as? JsonPrimitive)?.contentOrNullCompat() == day
                if (claimable) {
                    try {
                        val prize = repository.prepareFeatureWrite(
                            identity, "signin_prize", params = mapOf("supplementDate" to day),
                        )
                        val reply = repository.confirmFeatureWrite(prize.id)
                        if (reply.ok && repository.featureIdentityCurrent(identity)) result = result + "+PRIZE"
                    } catch (_: Exception) {
                        // 盲盒是附加收益；失败保留签到结论，不伪造成功。
                    }
                }
            }
            return result
        } catch (failure: Exception) {
            return (failure as? io.github.lswlc33.zeehocoui.data.AppFailure)?.code ?: "SHORTCUT_FAILED"
        } finally {
            transport.close()
            client.close()
        }
    }

    private fun todayText(): String {
        val millis = IosAppPlatform().nowMillis() + 8 * 60 * 60 * 1000L
        return formatUtcDate(millis)
    }

    private fun formatUtcDate(epochMs: Long): String {
        val days = epochMs / 86_400_000L
        var z = days + 719_468L
        val era = if (z >= 0) z / 146_097L else (z - 146_096L) / 146_097L
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val year = if (m <= 2) y + 1 else y
        fun two(v: Long) = v.toString().padStart(2, '0')
        return year.toString() + "-" + two(m) + "-" + two(d)
    }

    private fun JsonPrimitive.contentOrNullCompat(): String? = if (isString) content else null
}
