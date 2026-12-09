package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import kotlinx.serialization.json.*
import kotlin.math.round

/** Pure projection of already published replies. Does not request or synthesize missing data.
 * The repository owns request identity/epoch isolation; explicit profile UIDs are checked here too.
 * Optional Android reply keys are understood when present, without adding endpoint requests.
 */
public fun profileModelFromResponses(
    state: AppState,
    fallbackAccountLabel: String,
    credentialPresent: Boolean = false,
    credentialPresentLabel: String = "",
): ProfileModel {
    val account = state.account
    val accounts = ProfileAccountsModel(
        count = state.accounts.size,
        currentLabel = fallbackAccountLabel.takeIf { account != null }.orEmpty(),
    )
    if (account == null) return ProfileModel(accounts = accounts)
    fun source(key: String): JsonObject = state.responses[key]
        ?.takeIf { it.ok && !it.auth }?.obj() ?: JsonObject(emptyMap())
    val profile = ownProfile(state.responses["user_info"], account.userid)
    val statReply = state.responses["account_uid_like"]?.takeIf { it.ok && !it.auth }
    fun stat(key: String) = ownProfile(statReply?.copy(data = statReply.obj()[key]), account.userid)
    val statProfile = stat("ps0004_01_004_VO")
    val social = profile.takeIf { it.isNotEmpty() }
        ?: stat("ps0004_01_002_VO").takeIf { it.isNotEmpty() } ?: statProfile
    val integral = source("integral_total")
    val home = source("vehicle_home")
    val ride = source("ride_home")
    val serviceVehicles = (source("service_recharge")["serviceRechargeVehicleList"] as? JsonArray)
        .orEmpty().mapNotNull { it as? JsonObject }
    val service = serviceVehicles.firstOrNull { it.text("vinNo") == state.selectedVin }
        ?: serviceVehicles.firstOrNull() ?: JsonObject(emptyMap())
    fun socialValue(vararg keys: String): String = social.text(*keys, fallback = "—").let {
        if (it == "—") statProfile.text(*keys, fallback = "—") else it
    }
    fun extra(key: String): String? = ride.profileNumber(key)?.takeIf { it > 0 }
        ?.let { round(it).toLong().toString() }
    val minutes = ride.profileNumber("ridingTimeUnitMinute", "ridingTime")?.takeIf { it > 0 }
    return ProfileModel(
        user = ProfileUserModel(
            nickname = social.text("nickName").ifBlank { statProfile.text("nickName") }
                .ifBlank { account.name.ifBlank { fallbackAccountLabel } },
            signature = social.text("signature").ifBlank { statProfile.text("signature") },
            avatarUrl = social.text("avatar").ifBlank { statProfile.text("avatar") },
            serviceEndDate = service.text("rechargeEndDate", "rechargeEndTime").take(10),
            // No clock or derived zero-day expiry. Missing server days remain unknown.
            serviceDaysLeft = service.profileNumber("lastUseDate")?.toInt(),
            points = social.text("score").ifBlank {
                integral.text("integralTotal", "availableIntegralTotal", fallback = "—")
            },
            signDays = source("signin_count").text("signCount", "count", fallback = "—"),
            green = home.text("greenContribution", "green", fallback = "—"),
            posts = socialValue("postsNum", "postCount"),
            follows = social.text("followCount", "followersNum", "attentionNum", fallback = "—").let {
                if (it == "—") statProfile.text("followersNum", "followCount", fallback = "—") else it
            },
            fans = social.text("fansCount", "fansNum", "fans", fallback = "—").let {
                if (it == "—") statProfile.text("fansNum", "fansCount", fallback = "—") else it
            },
        ),
        ride = ProfileRideModel(
            month = ride.text("month"),
            mileage = ride.text("rideMileage", fallback = "—"),
            duration = minutes?.let(::profileDuration) ?: "—",
            maxSpeed = ride.text("maxSpeed", fallback = "—"),
            acceleration = ride.text("accelerationTimes", fallback = "—"),
            brakes = extra("brakesTimes"),
            overspeed = extra("extremeSpeedNumber"),
        ),
        accounts = accounts.copy(
            currentLabel = social.text("nickName").ifBlank { statProfile.text("nickName") }
                .ifBlank { accounts.currentLabel },
            // The host supplies presence only; no credential content enters display values.
            credentialSummary = if (credentialPresent) credentialPresentLabel else "",
        ),
        vehicle = state.vehicle?.let { vehicle ->
            ProfileVehicleModel(
                name = vehicle.name,
                model = home.text("vehicleType", "type", "typeName"),
                vin = vehicle.vin,
                cloudBoxVersion = (home["iotProperties"] as? JsonArray).orEmpty()
                    .mapNotNull { it as? JsonObject }.firstOrNull { it.text("identify") == "TBOX_Firmware" }?.text("value").orEmpty(),
                activationDate = home.text("activationDate"),
            )
        } ?: ProfileVehicleModel(),
    )
}

private fun JsonObject.profileNumber(vararg keys: String): Double? = keys.firstNotNullOfOrNull {
    (this[it] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite)
}

/** Same compact h/m display convention used by the shared home page; input is minutes. */
private fun profileDuration(minutes: Double): String {
    val total = minutes.toInt()
    return if (total < 60) total.toString() + "m"
    else (total / 60).toString() + "h" + (total % 60).takeIf { it != 0 }?.let { it.toString() + "m" }.orEmpty()
}

/** Android CouiProfilePolicy's wrappers, identity aliases and scalar-only merge. */
private fun ownProfile(reply: AppReply?, expectedUid: String): JsonObject {
    val empty = JsonObject(emptyMap())
    if (reply?.ok != true || reply.auth || expectedUid.isBlank()) return empty
    val root = reply.data as? JsonObject ?: return empty
    val layers = mutableListOf<JsonObject>()
    fun collect(value: JsonObject, depth: Int) {
        if (depth < 4) listOf("userInfo", "data").forEach { key ->
            (value[key] as? JsonObject)?.let { collect(it, depth + 1) }
        }
        layers += value
    }
    collect(root, 0)
    if (layers.any { value -> listOf("uid", "userId", "userid").any { key ->
        value[key]?.takeUnless { it is JsonNull }?.let { field ->
            val scalar = field as? JsonPrimitive
            val uid = scalar?.takeIf { it.isString || it.doubleOrNull != null }?.content
            uid != expectedUid
        } == true
    } }) return empty
    val values = mutableMapOf<String, JsonElement>()
    layers.asReversed().forEach { value -> value.forEach { (key, field) ->
        if (field is JsonPrimitive && field !is JsonNull) {
            if (field.isString) cleanProfileText(field.content)?.let { values[key] = JsonPrimitive(it) }
            else if (field.doubleOrNull?.isFinite() == true && key !in listOf("avatar", "signature", "nickName", "nickname", "userName", "username")) {
                values[key] = field
            }
        }
    } }
    val name = layers.firstNotNullOfOrNull { value ->
        listOf("nickName", "nickname", "userName", "username").firstNotNullOfOrNull { key ->
            (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::cleanProfileText)?.take(80)
        }
    }
    if (name != null) values["nickName"] = JsonPrimitive(name)
    return JsonObject(values)
}

private fun cleanProfileText(value: String): String? = value.trim().takeIf {
    it.isNotEmpty() && !it.equals("null", ignoreCase = true) && it.none { c -> c.code < 32 || c.code == 127 }
}
