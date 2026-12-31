package io.github.lswlc33.zeehocoui.ui

import kotlinx.serialization.json.*
import io.github.lswlc33.zeehocoui.data.signinDays

internal data class ProfileTaskRow(val code: String, val name: String, val points: String,
    val remarks: String, val complete: Boolean, val actionable: Boolean)
internal enum class ProfileBlindState { Unknown, Claimed, Ready, Waiting }
internal data class ProfileTaskSnapshot(val signStatus: Int?, val days: Int?, val points: String,
    val groups: List<List<ProfileTaskRow>>, val blind: ProfileBlindState, val remaining: Int?)

/** Same fields/grouping as native CouiTasksPage, with malformed or absent readings kept unknown. */
internal fun profileTaskSnapshot(data: JsonObject): ProfileTaskSnapshot {
    fun obj(key: String): JsonObject? {
        val reply = data[key] as? JsonObject ?: return null
        if ((reply["ok"] as? JsonPrimitive)?.booleanOrNull != true || (reply["auth"] as? JsonPrimitive)?.booleanOrNull == true) return null
        return reply["data"] as? JsonObject
    }
    fun JsonObject.scalar(key: String): String = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull || it.booleanOrNull != null }
        ?.content?.trim()?.takeUnless { it.equals("null", true) }.orEmpty()
    fun JsonObject.nonnegative(key: String): Int? = scalar(key).toDoubleOrNull()
        ?.takeIf { it.isFinite() && it >= 0 && it % 1.0 == 0.0 && it <= Int.MAX_VALUE }?.toInt()
    val count = obj("count")
    val status = count?.nonnegative("signStatus")?.takeIf { it in 0..9 }
    val days = count?.signinDays("count", "signCount")
    val tasks = obj("tasks")
    val integral = obj("integral")
    val points = tasks?.scalar("integralTotal")?.takeIf(String::isNotBlank)
        ?: integral?.scalar("integralTotal")?.takeIf(String::isNotBlank)
        ?: integral?.scalar("availableIntegralTotal")?.takeIf(String::isNotBlank) ?: "—"
    val active = setOf("1023", "1026", "1024")
    val hidden = setOf("1012", "1017", "1001")
    val rows = (tasks?.get("ps0003_01_002_VOList") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        .filter { it.scalar("code") !in hidden }.map { row ->
            val code = row.scalar("code")
            val flag = row["completeFlag"] as? JsonPrimitive
            val complete = if (flag?.isString == true) flag.content.trim() == "0" else flag?.doubleOrNull == 0.0
            ProfileTaskRow(code, row.scalar("name").ifBlank { code }, row.scalar("integralNumber").ifBlank { "—" },
                row.scalar("remarks"), complete, code in active)
        }
    val groups = listOf(rows.filter { it.actionable && !it.complete }, rows.filter { it.actionable && it.complete },
        rows.filter { !it.actionable && !it.complete }, rows.filter { !it.actionable && it.complete })
    val blind = when {
        days == null || status == null -> ProfileBlindState.Unknown
        days > 0 && days % 30 == 0 && status == 1 -> if ((data["claimed"] as? JsonPrimitive)?.booleanOrNull == true) ProfileBlindState.Claimed else ProfileBlindState.Ready
        else -> ProfileBlindState.Waiting
    }
    return ProfileTaskSnapshot(status, days, points, groups, blind,
        days?.let { if (it > 0 && it % 30 != 0) 30 - it % 30 else 30 })
}
