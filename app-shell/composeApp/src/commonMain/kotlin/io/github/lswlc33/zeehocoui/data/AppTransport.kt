package io.github.lswlc33.zeehocoui.data

import io.ktor.client.HttpClient
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

public class AppRequest(
    val endpointId: String, val path: String, val token: String,
    val query: Map<String, String> = emptyMap(), val method: String = "GET",
    val body: JsonObject? = null, val h5: Boolean = false,
    val multipart: AppFeatureMultipart? = null, val guard: (() -> Unit)? = null,
) { override fun toString(): String = "AppRequest(endpoint=$endpointId,redacted)" }

public fun interface AppTransport { public suspend fun execute(request: AppRequest): AppReply }

internal data class AppEndpoint(val id: String, val path: String, val method: String = "GET", val vehicle: Boolean = false)
internal object AppEndpoints {
    private fun e(id: String, path: String, method: String = "GET", vehicle: Boolean = false) = AppEndpoint(id,path,method,vehicle)
    val all = listOf(
        e("vehicle_list", "/v1.0/app/cfmotoserverapp/vehicle/list"),
        e("account_uid_like", "/v1.0/mine/cfmotoservermine/mine/myLikeInfo"),
        e("account_uid_favorite", "/v1.0/mine/cfmotoservermine/mine/myfavoriteInfo"),
        e("account_uid_activity", "/v1.0/mine/cfmotoservermine/mine/myActivityInfo"),
        e("user_info", "/v1.0/mine/cfmotoservermine/setting/other/{uid}"),
        e("integral_total", "/v1.0/mine/cfmotoservermine/integral/totalIntegral"),
        e("vehicle_home", "/v1.0/app/cfmotoserverapp/vehicleHomePageV2/{vin}", vehicle=true),
        e("battery_info", "/v1.0/app/cfmotoserverapp/batteryInfo/{vin}", vehicle=true),
        e("vehicle_set_info", "/v1.0/app/cfmotoserverapp/vehicleSet/vehicleSetInfo/{vin}", vehicle=true),
        e("vehicle_set_items", "/v1.0/app/cfmotoserverapp/vehicleSet/items", vehicle=true),
        e("custom_audio_list", "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/list", vehicle=true),
        e("custom_audio_delete", "/v1.0/app/cfmotoserverapp/vehicleSet/customAudio/del", "POST", true),
        e("charge_power_options", "/v1.0/app/cfmotoserverapp/vehicleSet/chargePower/options", vehicle=true),
        e("ride_home", "/v1.0/app/cfmotoserverapp/homeRideInfo", vehicle=true),
        e("ride_month", "/v1.0/app/cfmotoserverapp/myRideInfo", vehicle=true),
        e("ota_records", "/v1.0/app/cfmotoserverapp/otaRecord", vehicle=true),
        e("vcu_lock_status", "/v1.0/app/cfmotoserverapp/vehicleSet/vcuLockStatus/{vin}", vehicle=true),
        e("car_cmd", "/v1.0/app/cfmotoserverapp/dbpoint/send", "POST", true),
        e("car_horn", "/v1.0/app/cfmotoserverapp/vehicleInfo/control/{vin}", "PUT", true),
        e("car_ctrl_v2", "/v1.0/app/cfmotoserverapp/vehicleInfo/controlV2", "POST", true),
        e("set_property", "/v1.0/app/cfmotoserverapp/vehicleSet/propertyOne/one", "PUT", true),
        e("set_property2", "/v1.0/app/cfmotoserverapp/vehicleSet/propertyTwo/one", "PUT", true),
        e("set_sound_size", "/v1.0/app/cfmotoserverapp/vehicleSet/soundSize", "PUT", true),
        e("set_lowpower", "/v1.0/app/cfmotoserverapp/vehicleSet/lowPowerRule/one", "PUT", true),
        e("set_motoPlay", "/v1.0/app/cfmotoserverapp/vehicleSet/motoPlay/one", "PUT", true),
        e("set_low_power_phone_remind", "/v1.0/app/cfmotoserverapp/vehicleSet/lowPowerPhoneReminder", "POST", true),
    ).associateBy { it.id }
}

/** No retry, redirect, cookie or cache plugin belongs on the injected client. The iOS factory
 * also disables NSURLSession cookies/cache. Only server envelope code 10000 is success. */
public class KtorAppTransport(
    client: HttpClient, private val platform: AppPlatform, credentials: AppProtocolCredentials,
) : AppTransport {
    private val signer = AppRequestSigner(platform, credentials)
    private val http = client.config {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 20_000
        }
    }

    public fun close() { http.close() }

    override suspend fun execute(request: AppRequest): AppReply {
        val started = platform.nowMillis()
        var uploadBytes: ByteArray? = null
        return try {
            currentCoroutineContext().ensureActive()
            validate(request)
            val bodyText = request.body?.toString()
            request.guard?.invoke()
            val unsigned = request.endpointId == "custom_audio_add" && request.multipart != null
            val signed = if (unsigned) null else signer.sign(request.query, bodyText, request.h5, request.endpointId.startsWith("signin") && request.h5)
            val multipart = request.multipart?.let { appFeatureMultipartBody(request.endpointId, it, "----CouiFeature" + platform.randomId().replace("-", "")) }
            uploadBytes = multipart?.bytes
            val base = if (request.h5) "https://h5.zeehoev.com" else "https://tapi.zeehoev.com"
            request.guard?.invoke()
            currentCoroutineContext().ensureActive()
            http.prepareRequest(base + request.path) {
                request.guard?.invoke()
                method = HttpMethod.parse(request.method)
                url { request.query.entries.filter { it.value.isNotEmpty() }.sortedBy { it.key }.forEach { parameters.append(it.key, it.value) } }
                headers {
                    append(HttpHeaders.UserAgent, "okhttp/4.9.2")
                    append(HttpHeaders.ContentType, multipart?.contentType ?: "application/json;charset=UTF-8")
                    append(HttpHeaders.AcceptLanguage, "zh-CN")
                    if (signed != null) {
                        append("interfaceversion", "2")
                        append("cfmoto-x-param", signed.param)
                        append("cfmoto-x-sign", signed.sign)
                        append("cfmoto-x-sign-type", "0")
                    }
                    if (request.token.isNotEmpty()) append(HttpHeaders.Authorization, "Bearer " + request.token)
                }
                if (multipart != null) setBody(object : OutgoingContent.ByteArrayContent() {
                    override val contentLength: Long = multipart.bytes.size.toLong()
                    override fun bytes(): ByteArray = multipart.bytes
                }) else if (bodyText != null) setBody(bodyText)
                request.guard?.invoke()
            }.execute { response ->
                request.guard?.invoke()
                val code = response.status.value
                if (code in 300..399) return@execute AppReply(code="HTTP_REDIRECT",http=code,requestAt=started,receivedAt=platform.nowMillis())
                val channel = response.bodyAsChannel()
                val chunks = mutableListOf<ByteArray>()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    request.guard?.invoke()
                    val count = channel.readAvailable(buffer,0,buffer.size)
                    request.guard?.invoke()
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    if (total > MAX_RESPONSE_BYTES) { channel.cancel(); return@execute AppReply(code="RESPONSE_SIZE",http=code,requestAt=started,receivedAt=platform.nowMillis()) }
                    chunks += buffer.copyOf(count)
                }
                val bytes = ByteArray(total); var offset = 0
                for (chunk in chunks) { chunk.copyInto(bytes,offset); offset += chunk.size }
                val root = try { StrictJson.parse(bytes.decodeToString(throwOnInvalidSequence=true), MAX_RESPONSE_BYTES) as? JsonObject }
                    catch (_: Exception) { null }
                request.guard?.invoke()
                val envelopeCode = root?.text("code").orEmpty()
                val serverMessage = root?.text("message").orEmpty()
                val ok = code in 200..299 && envelopeCode == "10000"
                val auth = code == 401 || (!ok && listOf("invalid_token","invalidtoken","登录已过期","登录失效","请重新登录","未登录","token过期","token失效")
                    .any { (envelopeCode + " " + serverMessage).lowercase().contains(it) })
                // Never expose arbitrary server messages (may contain tokens, VIN or upstream URLs).
                AppReply(ok=ok, code=when { auth -> "AUTH_EXPIRED"; root==null -> "RESPONSE_JSON"; ok -> envelopeCode; else -> "SERVER_REJECTED" },
                    data=root?.get("data")?.takeUnless { it is JsonNull }, http=code,auth=auth,
                    requestAt=started,receivedAt=platform.nowMillis())
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: HttpRequestTimeoutException) { AppReply(code="NETWORK_TIMEOUT",requestAt=started,receivedAt=platform.nowMillis()) }
        catch (failure: AppFailure) {
            if (failure.code == "STALE_RESULT" || failure.code == "VEHICLE_VERIFICATION_REQUIRED") throw failure
            AppReply(code="REQUEST_INVALID",requestAt=started,receivedAt=platform.nowMillis())
        }
        catch (_: Exception) { AppReply(code="NETWORK",requestAt=started,receivedAt=platform.nowMillis()) }
        finally { uploadBytes?.fill(0) }
    }

    private fun validate(r: AppRequest) {
        val endpoint = AppFeatureEndpoints.byId[r.endpointId] ?: fail("REQUEST_INVALID")
        val pathPattern = endpoint.path.split(Regex("[{][A-Za-z_][A-Za-z0-9_]*[}]")).joinToString("[A-Za-z0-9%_.~-]+") { Regex.escape(it) }
        if (!Regex(pathPattern).matches(r.path) || r.method != endpoint.method || r.h5 != endpoint.h5 ||
            r.multipart != null && (!endpoint.upload || r.body != null) || r.body != null && r.method == "GET") fail("REQUEST_INVALID")
        if (!r.path.startsWith("/") || r.path.startsWith("//") || r.path.any { it.code < 32 || it in "?#\\" } ||
            r.path.split('/').any { it == "." || it == ".." } || r.method !in setOf("GET","POST","PUT","DELETE")) fail("REQUEST_INVALID")
        if (!AppCredentials.validToken(r.token)) fail("TOKEN_INVALID")
        if (r.query.size > 32 || r.query.any { (k,v) -> k.length > 128 || v.length > 8192 || (k+v).any { it.code < 32 || it.code == 127 } }) fail("REQUEST_INVALID")
        if ((r.body?.toString()?.encodeToByteArray()?.size ?: 0) > 64 * 1024) fail("REQUEST_SIZE")
    }
    public companion object { public const val MAX_RESPONSE_BYTES: Int = 512 * 1024 }
}
