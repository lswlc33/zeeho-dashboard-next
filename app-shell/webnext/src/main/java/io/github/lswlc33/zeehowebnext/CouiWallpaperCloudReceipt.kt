package io.github.lswlc33.zeehowebnext

import org.json.JSONObject

/** 串行、单次同步；云端失败不会撤销车机已验证的本地使用状态。 */
internal suspend fun syncVerifiedWallpaper(
    repository: CouiRepository,
    session: NativeStore.Session,
    wallpaperId: String,
    isCurrent: () -> Boolean,
): Boolean {
    fun allowed(): Boolean = isCurrent() && wallpaperSessionMatches(repository.state.value, session) &&
        repository.state.value.vehicle?.raw?.optString("sharedFlag") !in setOf("1", "true")
    if (!allowed()) return false
    val numericId = wallpaperId.trim().toLongOrNull()?.takeIf { it > 0 } ?: return false
    val sent = repository.call("wallpaper_use", body = JSONObject().put("wallpaperId", numericId).put("vinNo", session.vin), isCurrent = { allowed() })
    if (!allowed() || !wallpaperMutationAccepted(sent)) return false
    val record = when (val data = sent.data) {
        is JSONObject -> listOf("jobId", "recordId", "id").firstNotNullOfOrNull { key ->
            data.opt(key)?.takeIf { it is Number || it is String }?.toString()?.trim()?.takeIf { it.isNotBlank() }
        }
        is Number, is String -> data.toString().trim()
        else -> null
    } ?: return false
    if (!record.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) || !allowed()) return false
    val reported = repository.call("wallpaper_bt_report", body = JSONObject().put("jobId", record).put("success", true).put("reason", ""), isCurrent = { allowed() })
    return allowed() && wallpaperMutationAccepted(reported)
}
