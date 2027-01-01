package io.github.lswlc33.zeehocoui.profile

import io.github.lswlc33.zeehocoui.data.AppReply
import io.github.lswlc33.zeehocoui.data.AppState
import io.github.lswlc33.zeehocoui.data.text
import io.github.lswlc33.zeehocoui.data.profileSignDays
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
    localDate: String = "",
): ProfileModel {
    val account = state.account
    val accounts = ProfileAccountsModel(
        count = state.accounts.size,
        currentLabel = fallbackAccountLabel.takeIf { account != null }.orEmpty(),
    )
    if (account == null) return ProfileModel(accounts = accounts)
    fun reply(key: String): AppReply? = if (key == "analyse")
        state.responses["profile:analyse:" + localDate.take(7)]
    else state.responses["profile:" + key] ?: state.responses[key]
    fun source(key: String): JsonObject = reply(key)
        ?.takeIf { it.ok && !it.auth }?.obj() ?: JsonObject(emptyMap())
    val profile = ownProfile(reply("user_info"), account.userid)
    val statReply = reply("account_uid_like")?.takeIf { profileReplyIdentityMatches(it, account.userid) }
    fun stat(key: String) = ownProfile(statReply?.copy(data = statReply.obj()[key]), account.userid)
    val statProfile = stat("ps0004_01_004_VO")
    val social = profile.takeIf { it.isNotEmpty() }
        ?: stat("ps0004_01_002_VO").takeIf { it.isNotEmpty() } ?: statProfile
    val integral = source("integral_total")
    val growth = profileGrowthFromResponses(reply("user_growth_level"), reply("user_growth_equity"), reply("user_growth_statistic"))
    val badges = profileBadgesFromResponses(state)
    val home = source("vehicle_home")
    // homeRideInfo is a daily/home summary. The native Profile card uses monthly analyse.
    val ride = source("analyse")
    val serviceVehicles = (source("service_recharge")["serviceRechargeVehicleList"] as? JsonArray)
        .orEmpty().mapNotNull { it as? JsonObject }
    val service = serviceVehicles.firstOrNull { state.selectedVin.isNotBlank() && it.text("vinNo") == state.selectedVin }
        ?: JsonObject(emptyMap())
    val endDate = service.text("rechargeEndDate", "rechargeEndTime").take(10)
    fun socialValue(vararg keys: String): String = social.text(*keys, fallback = "—").let {
        if (it == "—") statProfile.text(*keys, fallback = "—") else it
    }
    fun extra(key: String): String? = ride.profileNumber(key)?.takeIf { it > 0 }
        ?.let { round(it).toLong().toString() }
    val minutes = ride.profileNumber("ridingTimeUnitMinute", "ridingTime")?.takeIf { it > 0 }
    return ProfileModel(
        user = ProfileUserModel(
            nickname = social.text("nickName").ifBlank { statProfile.text("nickName") }
                .ifBlank { account.confirmedName.ifBlank { account.name.ifBlank { fallbackAccountLabel } } },
            signature = social.text("signature").ifBlank { statProfile.text("signature") },
            avatarUrl = social.text("avatar").ifBlank { statProfile.text("avatar") },
            serviceEndDate = endDate,
            // Native falls back to the verified expiry date, using an explicitly supplied local day.
            serviceDaysLeft = service.profileNumber("lastUseDate")?.takeIf { it % 1.0 == 0.0 && it in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() }?.toInt()
                ?: profileServiceDays(endDate, localDate),
            points = social.text("score").ifBlank {
                integral.text("integralTotal", "availableIntegralTotal", fallback = "—")
            },
            signDays = state.profileSignDays(),
            green = home.text("greenContribution", "green", fallback = "—"),
            posts = socialValue("postsNum", "postCount"),
            // Vendor profile contract: followersNum is following; fansNum is fans.
            follows = social.text("followCount", "followersNum", "attentionNum", fallback = "—").let {
                if (it == "—") statProfile.text("followCount", "followersNum", "attentionNum", fallback = "—") else it
            },
            fans = social.text("fansCount", "fansNum", "fans", fallback = "—").let {
                if (it == "—") statProfile.text("fansNum", "fansCount", fallback = "—") else it
            },
            badges = if (badges.isEmpty()) "—" else badges.count { it.acquired }.toString() + "/" + badges.size,
        ),
        growth = growth,
        badges = badges,
        ride = ProfileRideModel(
            month = ride.text("month").ifBlank { localDate.take(7).takeIf { ride.isNotEmpty() }.orEmpty() },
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

/** Unwraps one nested data object unless the root already carries known profile fields. */
internal fun profilePayload(reply: AppReply?): JsonObject {
    if (reply?.ok != true || reply.auth) return JsonObject(emptyMap())
    val root = reply.obj()
    val nested = root["data"] as? JsonObject
    val businessKeys = setOf(
        "userGrowthValue", "userGrowthLevel", "badgeList", "rows",
        "currentBadge", "leftBadge", "rightBadge", "userGrowthEquityConfigList", "userGrowthTaskConfigList",
    )
    return if (nested != null && root.keys.none { it in businessKeys }) nested else root
}

private fun profileGrowthFromResponses(levelReply: AppReply?, equityReply: AppReply?, statisticReply: AppReply?): ProfileGrowthModel {
    val level = profilePayload(levelReply)
    val equity = profilePayload(equityReply)
    val statistic = profilePayload(statisticReply)
    val total = equity.text("totalEquityNumber").toIntOrNull()
    val unlocked = equity.text("unLuckedEquityNumber", "unlockedEquityNumber").toIntOrNull()
    return ProfileGrowthModel(
        value = level.text("userGrowthValue", fallback = "—"),
        level = level.text("userGrowthLevel", fallback = "—"),
        nextLevelValue = level.text("nextLevelGrowthValue", fallback = "—"),
        totalEquityNumber = total,
        unlockedEquityNumber = if (total != null && total >= 0 && unlocked != null) unlocked.coerceIn(0, total) else null,
        monthValue = statistic.text("monthGrowthValue", fallback = "—"),
        dayValue = statistic.text("dayGrowthValue", fallback = "—"),
    )
}

internal fun JsonObject.growthTaskDescription(): String =
    text("taskDescription", "taskDesc", "description", "remark").trim()

private fun profileGrowthTaskKey(row: JsonObject): String {
    val stableId = row.text("taskId", "taskCode", "id").trim()
    if (stableId.isNotBlank()) return "id:" + stableId
    val name = row.text("taskName").trim().lowercase()
    val description = row.growthTaskDescription().trim().lowercase()
    val reward = row.text("singleGrowthValue").trim()
    return "fallback:$name|$description|$reward"
}

internal fun profileGrowthTasks(reply: AppReply?): List<JsonObject>? {
    if (reply?.ok != true || reply.auth) return null
    val configs = (reply.data as? JsonArray)
        ?: (profilePayload(reply)["userGrowthTaskConfigList"] as? JsonArray)
        ?: return null
    return configs.filterIsInstance<JsonObject>()
        .filterNot { it.text("ifEnable") == "0" }
        .distinctBy(::profileGrowthTaskKey)
}

internal fun profileGrowthHistory(reply: AppReply?): List<JsonObject>? {
    if (reply?.ok != true || reply.auth) return null
    val page = profilePayload(reply)
    val rows = reply.data as? JsonArray ?: page["rows"] as? JsonArray ?: page["list"] as? JsonArray ?: return null
    return rows.filterIsInstance<JsonObject>()
}

internal fun profileSignedGrowth(value: String): String = when {
    value.isBlank() || value == "—" -> "—"
    value.startsWith("-") || value.startsWith("+") -> value
    else -> "+$value"
}

private fun profileBadgeFlag(value: String): Boolean = value in setOf("1", "true", "TRUE")

private fun profileBadgeReplies(state: AppState): List<AppReply> = state.responses
    .filter { (key, _) ->
        val id = key.removePrefix("profile:")
        id == "user_growth_badge_list" || id == "user_growth_badge_detail" || id.startsWith("user_growth_badge_detail:")
    }.values.filter { it.ok && !it.auth }

private fun profileBadgeRows(reply: AppReply): List<JsonObject> {
    val root = profilePayload(reply)
    val list = when (val value = root["rows"] ?: root["badgeList"] ?: root["list"]) {
        is JsonArray -> value
        else -> reply.array()
    }
    return list.mapNotNull { it as? JsonObject } + listOfNotNull(
        root["currentBadge"] as? JsonObject,
        root["leftBadge"] as? JsonObject,
        root["rightBadge"] as? JsonObject,
    )
}

private fun profileBadgeFromObject(row: JsonObject, fallback: ProfileBadgeModel?): ProfileBadgeModel? {
    val badgeId = row.text("badgeId").ifBlank { fallback?.badgeId.orEmpty() }
    val name = row.text("badgeName").ifBlank { fallback?.name.orEmpty() }
    if (badgeId.isBlank() && name.isBlank()) return null
    val same = fallback?.takeIf { it.badgeId == badgeId }
    val resolvedName = name.ifBlank { badgeId }
    return ProfileBadgeModel(
        userBadgeId = row.text("userBadgeId").ifBlank { same?.userBadgeId.orEmpty() },
        badgeId = badgeId,
        name = resolvedName,
        imageUrl = row.text("badgeImageUrl").ifBlank { same?.imageUrl.orEmpty() },
        level = row.text("badgeLevel").ifBlank { same?.level.orEmpty() },
        totalTimes = row.text("totalTimes").ifBlank { same?.totalTimes.orEmpty() },
        condition = row.text("acquireConditionDesc").ifBlank { same?.condition.orEmpty() },
        ifWear = profileBadgeFlag(row.text("ifWear").ifBlank { same?.ifWear?.toString().orEmpty() }),
        currentTimes = row.text("currentTimes").ifBlank { same?.currentTimes.orEmpty() },
        badgeType = row.text("badgeType").ifBlank { same?.badgeType.orEmpty() }
            .ifBlank { profileBadgeCatalogType(badgeId, resolvedName) },
        acquireTime = row.text("acquireTime").ifBlank { same?.acquireTime.orEmpty() },
        ifAcquires = row.text("ifAcquires").ifBlank { same?.ifAcquires.orEmpty() },
    )
}

private fun mergeProfileBadge(old: ProfileBadgeModel, raw: ProfileBadgeModel): ProfileBadgeModel {
    val name = listOf(old.name, raw.name)
        .firstOrNull { it.isNotBlank() && it != old.badgeId && it != raw.badgeId }
        ?: old.name.ifBlank { raw.name }
    val userBadgeId = raw.userBadgeId.takeIf { it.isNotBlank() && it != "0" }
        ?: old.userBadgeId.takeIf { it.isNotBlank() && it != "0" }
        ?: old.userBadgeId.ifBlank { raw.userBadgeId }
    return old.copy(
        userBadgeId = userBadgeId,
        name = name,
        imageUrl = raw.imageUrl.ifBlank { old.imageUrl },
        level = raw.level.ifBlank { old.level },
        totalTimes = raw.totalTimes.ifBlank { old.totalTimes },
        condition = raw.condition.ifBlank { old.condition },
        ifWear = old.ifWear || raw.ifWear,
        currentTimes = raw.currentTimes.ifBlank { old.currentTimes },
        badgeType = raw.badgeType.ifBlank { old.badgeType }
            .ifBlank { profileBadgeCatalogType(old.badgeId, name) },
        acquireTime = listOf(old.acquireTime, raw.acquireTime).filter(String::isNotBlank).maxOrNull().orEmpty(),
        ifAcquires = when {
            profileBadgeFlag(old.ifAcquires) || profileBadgeFlag(raw.ifAcquires) -> "1"
            raw.ifAcquires.isNotBlank() -> raw.ifAcquires
            else -> old.ifAcquires
        },
    )
}

/** Distinct badge families: earned first, one representative level per family, all tiers merged. */
private fun profileBadgesFromResponses(state: AppState): List<ProfileBadgeModel> {
    val replies = profileBadgeReplies(state)
    if (replies.isEmpty()) return emptyList()
    val known = linkedMapOf<String, ProfileBadgeModel>()
    fun add(badge: ProfileBadgeModel) {
        known[badge.badgeId] = known[badge.badgeId]?.let { mergeProfileBadge(it, badge) } ?: badge
    }
    replies.flatMap(::profileBadgeRows).forEach { row ->
        profileBadgeFromObject(row, null)?.let(::add)
    }
    profileBadgeCatalog.forEach { entry ->
        if (known.values.none { it.name == entry.name }) {
            add(ProfileBadgeModel(
                badgeId = entry.badgeId,
                name = entry.name,
                level = entry.initialLevel,
                badgeType = entry.badgeType,
            ))
        }
    }
    return known.values.groupBy { it.name }.values.map { members ->
        val acquired = members.filter { it.acquired }
        val selected = acquired.sortedWith(
            compareByDescending<ProfileBadgeModel> { it.ifWear }
                .thenByDescending { it.level.toIntOrNull() ?: -1 },
        ).firstOrNull() ?: members.minWith(compareBy { it.level.toIntOrNull() ?: Int.MAX_VALUE })
        selected.copy(ifAcquires = if (selected.acquired) "1" else "0")
    }.sortedWith(
        compareByDescending<ProfileBadgeModel> { it.acquired }
            .thenBy { it.badgeType.toIntOrNull() ?: Int.MAX_VALUE }
            .thenBy { it.badgeId.toIntOrNull() ?: Int.MAX_VALUE },
    )
}

/** All loaded tiers of one badge family, including the clicked fallback. */
internal fun profileBadgeDetailFamily(state: AppState, badge: ProfileBadgeModel): List<ProfileBadgeModel> {
    val known = linkedMapOf<String, ProfileBadgeModel>()
    fun add(item: ProfileBadgeModel) {
        known[item.badgeId] = known[item.badgeId]?.let { mergeProfileBadge(it, item) } ?: item
    }
    profileBadgeReplies(state).flatMap(::profileBadgeRows).forEach { row ->
        val parsed = profileBadgeFromObject(row, null) ?: return@forEach
        if (parsed.badgeId != badge.badgeId && (badge.name.isBlank() || parsed.name != badge.name)) return@forEach
        add(parsed)
    }
    if (known.values.none { it.badgeId == badge.badgeId }) add(badge)
    return known.values.sortedWith(
        compareBy<ProfileBadgeModel> { it.level.toIntOrNull() ?: Int.MAX_VALUE }
            .thenBy { it.badgeId.toIntOrNull() ?: Int.MAX_VALUE },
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

/** The verified profile name available to account labels; never reads another account's response. */
public fun profileNicknameFromResponses(state: AppState): String {
    val account = state.account ?: return ""
    fun reply(key: String): AppReply? = state.responses["profile:" + key] ?: state.responses[key]
    val direct = ownProfile(reply("user_info"), account.userid).text("nickName")
    if (direct.isNotBlank()) return direct
    val statReply = reply("account_uid_like")?.takeIf { profileReplyIdentityMatches(it, account.userid) } ?: return ""
    val statData = statReply.data as? JsonObject ?: return ""
    return listOf("ps0004_01_002_VO", "ps0004_01_004_VO").firstNotNullOfOrNull { key ->
        statData[key]?.let { profile -> ownProfile(statReply.copy(data = profile), account.userid) }
            ?.text("nickName")?.takeIf(String::isNotBlank)
    }.orEmpty()
}

/** Validate every known response wrapper before extracting a nested account profile. */
private fun profileReplyIdentityMatches(reply: AppReply, expectedUid: String): Boolean {
    if (!reply.ok || reply.auth || expectedUid.isBlank()) return false
    val root = reply.data as? JsonObject ?: return false
    val layers = mutableListOf<JsonObject>()
    fun collect(value: JsonObject, depth: Int) {
        if (depth < 4) listOf("userInfo", "data").forEach { key ->
            (value[key] as? JsonObject)?.let { collect(it, depth + 1) }
        }
        layers += value
    }
    collect(root, 0)
    return layers.all { value -> listOf("uid", "userId", "userid").all { key ->
        val field = value[key] ?: return@all true
        if (field is JsonNull) true else (field as? JsonPrimitive)?.let { scalar ->
            (scalar.isString || scalar.doubleOrNull != null) && scalar.content == expectedUid
        } == true
    } }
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

/** Calendar subtraction only: absent/malformed dates never become a made-up zero. */
internal fun profileServiceDays(endDate: String, today: String): Int? {
    val end = profileDayNumber(endDate) ?: return null
    val start = profileDayNumber(today) ?: return null
    return end - start
}

private fun profileDayNumber(date: String): Int? {
    if (!date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) return null
    val year = date.take(4).toInt(); val month = date.substring(5, 7).toInt(); val day = date.takeLast(2).toInt()
    if (year !in 1..9999 || month !in 1..12) return null
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val months = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    if (day !in 1..months[month - 1]) return null
    val previous = year - 1
    return previous * 365 + previous / 4 - previous / 100 + previous / 400 + months.take(month - 1).sum() + day
}

private fun cleanProfileText(value: String): String? = value.trim().takeIf {
    it.isNotEmpty() && !it.equals("null", ignoreCase = true) && it.none { c -> c.code < 32 || c.code == 127 }
}
