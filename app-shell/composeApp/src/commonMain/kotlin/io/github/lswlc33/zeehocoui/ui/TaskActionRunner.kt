package io.github.lswlc33.zeehocoui.ui

import io.github.lswlc33.zeehocoui.data.AppReply
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

/**
 * Result codes for completing one official daily task through the shared repository transport.
 * The UI maps each code to a localized log row; none of them is a fabricated success — [Verified]
 * is only produced after the task table itself reports completeFlag "0" for that task code.
 */
internal enum class TaskNote {
    Signed, SignFailed, AlreadyDone, NotListed, ReadFailed, AuthExpired, Stale,
    SquareUnavailable, WriteFailed, PostPublished, PostDeleted, PostRetained, PostBaselineFailed,
    Verified, VerifyFailed, Claimed, ClaimUnavailable,
}

/** The only host surface the runner needs. Implementations must recheck the captured identity. */
internal interface TaskActionHost {
    fun current(): Boolean
    suspend fun read(endpointId: String, params: Map<String, String> = emptyMap()): AppReply

    /** Prepare and confirm one write; only called after the user confirmed the dialog. */
    suspend fun write(endpointId: String, params: Map<String, String> = emptyMap(), body: JsonObject? = null): AppReply
}

/**
 * 单条/一键任务在「共享仓库宿主」（例如 iOS）上的真实执行。
 *
 * 与 Android 原生 `taskAction` 保持同一顺序与安全口径：
 *   · 1026 点赞 / 1024 分享：先读官方广场最新帖，再写同一批端点；
 *   · 1023 发帖：先取发布前证据，只有能唯一证明是本次发布的动态才删除，否则保留；
 *   · 每次写入后都以任务表回读（completeFlag == "0"）判定完成，不把「请求成功」当完成；
 *   · 账号/车辆帧变化时立即停止后续请求（[TaskActionHost.current]）。
 *
 * 这里是纯逻辑：没有 Compose、Android 或网络依赖，可用合成宿主做离线回归。
 */
internal class TaskActionRunner(
    private val host: TaskActionHost,
    private val uid: String,
    private val now: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    /** 完成单个主动任务；返回给界面写的日志行。 */
    suspend fun complete(code: String, content: String): List<TaskNote> {
        if (!host.current()) return listOf(TaskNote.Stale)
        val read = host.read("integral_tasks")
        if (read.auth) return listOf(TaskNote.AuthExpired)
        val rows = parseRows(read) ?: return listOf(TaskNote.ReadFailed)
        val row = rows.firstOrNull { it.code == code } ?: return listOf(TaskNote.NotListed)
        if (row.complete) return listOf(TaskNote.AlreadyDone)
        val notes = ArrayList<TaskNote>()
        when (code) {
            "1026" -> notes += like()
            "1024" -> notes += share()
            "1023" -> notes += post(content)
            else -> return listOf(TaskNote.NotListed)
        }
        if (TaskNote.AuthExpired in notes || TaskNote.Stale in notes) return notes
        notes += verify(code)
        return notes
    }

    /** 一键完成：先签到，再逐条尝试仍未完成的主动任务；每条仍各自回读。 */
    suspend fun completeAll(content: String): List<TaskNote> {
        if (!host.current()) return listOf(TaskNote.Stale)
        val notes = ArrayList<TaskNote>()
        val count = host.read("signin_count")
        if (count.auth) return listOf(TaskNote.AuthExpired)
        if (!count.live || intField(count.obj(), "signStatus") != 1) {
            val sign = host.write("signin")
            notes += when {
                sign.auth -> TaskNote.AuthExpired
                sign.live -> TaskNote.Signed
                else -> TaskNote.SignFailed
            }
            if (sign.auth) return notes
        }
        val read = host.read("integral_tasks")
        if (read.auth) { notes += TaskNote.AuthExpired; return notes }
        val rows = parseRows(read)
        if (rows == null) { notes += TaskNote.ReadFailed; return notes }
        for (code in ACTION_CODES) {
            val row = rows.firstOrNull { it.code == code } ?: continue
            if (row.complete) continue
            notes += complete(code, content)
            if (TaskNote.AuthExpired in notes || TaskNote.Stale in notes) break
        }
        return notes
    }

    /**
     * 连签盲盒补领：三个闸门（已签到 / 连签 30 天整 / 服务端 signPrizeDate 等于北京今天）
     * 全部满足才写 supplementPrize；缺一项就明确返回不可领取，不拿签到冒充领取。
     */
    suspend fun claimPrize(): List<TaskNote> {
        if (!host.current()) return listOf(TaskNote.Stale)
        val count = host.read("signin_count")
        if (count.auth) return listOf(TaskNote.AuthExpired)
        if (!count.live) return listOf(TaskNote.ReadFailed)
        val data = count.obj()
        val status = intField(data, "signStatus") ?: -1
        val days = intField(data, "count") ?: -1
        if (status != 1 || days <= 0 || days % 30 != 0) return listOf(TaskNote.ClaimUnavailable)
        val day = beijingDay(now())
        val info = host.read("signin_info")
        if (info.auth) return listOf(TaskNote.AuthExpired)
        if (!info.live) return listOf(TaskNote.ClaimUnavailable)
        val prizeDate = (info.obj()["signPrizeDate"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (prizeDate != day) return listOf(TaskNote.ClaimUnavailable)
        val reply = host.write("signin_prize", params = mapOf("supplementDate" to day))
        if (reply.auth) return listOf(TaskNote.AuthExpired)
        return if (reply.live && reply.code == "10000") listOf(TaskNote.Claimed) else listOf(TaskNote.ClaimUnavailable)
    }

    private suspend fun like(): List<TaskNote> {
        val square = host.read("post_square")
        if (square.auth) return listOf(TaskNote.AuthExpired)
        if (!square.live) return listOf(TaskNote.SquareUnavailable)
        val id = newestSquarePostId(square) ?: return listOf(TaskNote.SquareUnavailable)
        if (!host.current()) return listOf(TaskNote.Stale)
        val reply = host.write("post_like", body = buildJsonObject {
            put("postId", id)
            put("kindFlag", "0")
        })
        return when {
            reply.auth -> listOf(TaskNote.AuthExpired)
            !reply.live -> listOf(TaskNote.WriteFailed)
            !host.current() -> listOf(TaskNote.Stale)
            else -> emptyList()
        }
    }

    private suspend fun share(): List<TaskNote> {
        val square = host.read("post_square")
        if (square.auth) return listOf(TaskNote.AuthExpired)
        if (!square.live) return listOf(TaskNote.SquareUnavailable)
        val id = newestSquarePostId(square) ?: return listOf(TaskNote.SquareUnavailable)
        if (!host.current()) return listOf(TaskNote.Stale)
        val shared = host.write("post_share", params = mapOf("postId" to id))
        if (shared.auth) return listOf(TaskNote.AuthExpired)
        if (!shared.live) return listOf(TaskNote.WriteFailed)
        if (!host.current()) return listOf(TaskNote.Stale)
        val adjusted = host.write("adjust_by_share")
        return when {
            adjusted.auth -> listOf(TaskNote.AuthExpired)
            adjusted.live -> emptyList()
            else -> listOf(TaskNote.WriteFailed)
        }
    }

    private suspend fun post(content: String): List<TaskNote> {
        val text = content.trim().take(2000)
        if (text.isBlank()) return listOf(TaskNote.WriteFailed)
        val before = host.read("post_mine")
        if (before.auth) return listOf(TaskNote.AuthExpired)
        val baseline = if (before.live) mineIds(before) else null
        if (baseline == null) return listOf(TaskNote.PostBaselineFailed)
        if (!host.current()) return listOf(TaskNote.Stale)
        val started = now()
        val published = host.write("post_publish", body = buildJsonObject {
            put("postSubInfo", buildJsonObject { put("topicList", JsonArray(emptyList())) })
            put("topicid", "")
            put("postcontent", text)
        })
        if (published.auth) return listOf(TaskNote.AuthExpired)
        val notes = ArrayList<TaskNote>()
        notes += if (published.live) TaskNote.PostPublished else TaskNote.WriteFailed
        // 服务端明确业务拒绝（2xx + 业务码）不可能建出动态，省掉一轮删除查询。
        if (!published.live && published.http in 200..299 && published.code.isNotEmpty()) return notes
        val ended = now()
        for (attempt in 0 until LOOKUP_ATTEMPTS) {
            if (attempt > 0) pause(LOOKUP_GAP_MS)
            if (!host.current()) { notes += TaskNote.Stale; return notes }
            val after = host.read("post_mine")
            if (after.auth) { notes += TaskNote.AuthExpired; return notes }
            if (!after.live) continue
            when (val match = matchNewPost(baseline, after, text, started, ended)) {
                PostMatch.Unsafe -> break
                is PostMatch.Found -> {
                    if (!host.current()) { notes += TaskNote.Stale; return notes }
                    val removed = host.write("post_delete", params = mapOf("postId" to match.id))
                    notes += if (removed.live) TaskNote.PostDeleted else TaskNote.PostRetained
                    return notes
                }
                PostMatch.None -> Unit
            }
        }
        notes += TaskNote.PostRetained
        return notes
    }

    private suspend fun verify(code: String): TaskNote {
        val reply = host.read("integral_tasks")
        if (reply.auth) return TaskNote.AuthExpired
        if (!reply.live) return TaskNote.VerifyFailed
        if (!host.current()) return TaskNote.Stale
        val row = parseRows(reply)?.firstOrNull { it.code == code }
        return if (row?.complete == true) TaskNote.Verified else TaskNote.VerifyFailed
    }

    private data class TaskRow(val code: String, val complete: Boolean)

    private fun parseRows(reply: AppReply): List<TaskRow>? {
        if (!reply.live) return null
        val list = reply.obj()["ps0003_01_002_VOList"] as? JsonArray ?: return null
        return list.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val code = (row["code"] as? JsonPrimitive)?.contentOrNullCompat() ?: return@mapNotNull null
            TaskRow(code, completeFlag(row["completeFlag"]))
        }
    }

    private fun completeFlag(value: JsonElement?): Boolean {
        val primitive = value as? JsonPrimitive ?: return false
        if (primitive.isString) return primitive.content.trim() == "0"
        return primitive.content.toDoubleOrNull() == 0.0
    }

    private fun intField(obj: JsonObject, key: String): Int? =
        (obj[key] as? JsonPrimitive)?.content?.trim()?.toIntOrNull()

    /** 官方广场最新帖：按服务端真实时间选最新，不把列表首项当最新。 */
    private fun newestSquarePostId(reply: AppReply): String? {
        val rows = reply.data as? JsonArray ?: return null
        var newest = ""
        var newestAt = -1L
        for (element in rows) {
            val row = element as? JsonObject ?: return null
            val id = taskSafeId(row["tuuid"]) ?: return null
            val at = epoch(row["createDate"]) ?: epoch(row["publishDate"]) ?: return null
            if (at > newestAt) { newestAt = at; newest = id }
        }
        return newest.ifBlank { null }
    }

    private fun mineIds(reply: AppReply): Set<String>? {
        val rows = reply.data as? JsonArray ?: return null
        val ids = LinkedHashSet<String>()
        for (element in rows) {
            val row = element as? JsonObject ?: return null
            ids += taskSafeId(row["tuuid"]) ?: return null
        }
        return ids
    }

    private sealed interface PostMatch {
        data object None : PostMatch
        data object Unsafe : PostMatch
        data class Found(val id: String) : PostMatch
    }

    /** 只认「发布前没有 + 本次窗口内 + 同账号 + 正文完全一致」的唯一新动态。 */
    private fun matchNewPost(before: Set<String>, reply: AppReply, content: String, started: Long, ended: Long): PostMatch {
        if (!reply.ok || ended < started || uid.isBlank()) return PostMatch.Unsafe
        val rows = reply.data as? JsonArray ?: return PostMatch.Unsafe
        val candidates = LinkedHashSet<String>()
        for (element in rows) {
            val row = element as? JsonObject ?: return PostMatch.Unsafe
            val id = taskSafeId(row["tuuid"]) ?: return PostMatch.Unsafe
            if (id in before) continue
            val at = epoch(row["createDate"]) ?: return PostMatch.Unsafe
            val author = (row["userid"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return PostMatch.Unsafe
            val text = (row["tcontent"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return PostMatch.Unsafe
            if (author == uid && text == content && at >= started - WINDOW_SLACK_MS && at <= ended + WINDOW_SLACK_MS) {
                candidates += id
            }
        }
        if (candidates.size > 1) return PostMatch.Unsafe
        return candidates.firstOrNull()?.let { PostMatch.Found(it) } ?: PostMatch.None
    }

    private companion object {
        val ACTION_CODES = listOf("1023", "1026", "1024")
        const val LOOKUP_ATTEMPTS = 5
        const val LOOKUP_GAP_MS = 1000L
        const val WINDOW_SLACK_MS = 2000L
    }
}

private fun JsonPrimitive.contentOrNullCompat(): String? = if (isString) content else content.takeIf { it.isNotBlank() }

/** 安全 ID：拒绝空、纯零、布尔/null 字样与超过 128 字符的非 [A-Za-z0-9_-] 值。 */
internal fun taskSafeId(value: JsonElement?): String? {
    val primitive = value as? JsonPrimitive ?: return null
    val id = primitive.content
    if (id.isEmpty() || id.length > 128 || !Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,127}").matches(id)) return null
    if (id.all { it == '0' }) return null
    if (id.lowercase() in setOf("true", "false", "null", "undefined")) return null
    return id
}

/** 服务端 SQL 时间是北京时间（+08:00），不受手机时区影响；无法解析就返回 null。 */
internal fun taskEpochMillis(sqlDate: String): Long? {
    val match = Regex("^(\\d{4})-(\\d{2})-(\\d{2})[ T](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?$").matchEntire(sqlDate.trim()) ?: return null
    val year = match.groupValues[1].toIntOrNull() ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val day = match.groupValues[3].toIntOrNull() ?: return null
    val hour = match.groupValues[4].toIntOrNull() ?: return null
    val minute = match.groupValues[5].toIntOrNull() ?: return null
    val second = match.groupValues[6].toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..60) return null
    val fraction = match.groupValues[7]
    val millis = if (fraction.isEmpty()) 0 else fraction.padEnd(3, '0').take(3).toInt()
    val days = daysFromCivil(year, month, day) ?: return null
    return days * 86_400_000L + hour * 3_600_000L + minute * 60_000L + second * 1000L + millis - 8 * 3_600_000L
}

private fun epoch(value: JsonElement?): Long? {
    val primitive = value as? JsonPrimitive ?: return null
    val text = primitive.content
    return taskEpochMillis(text)
}

/** 北京日期（yyyy-MM-dd），用于盲盒闸门与发帖日闸门。 */
internal fun beijingDay(nowMillis: Long): String = dayText((nowMillis + 8 * 3_600_000L) / 86_400_000L)

internal fun dayText(days: Long): String {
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

private fun daysFromCivil(year: Int, month: Int, day: Int): Long? {
    var y = year.toLong()
    val m = month.toLong()
    val d = day.toLong()
    if (day > daysInMonth(year, month)) return null
    y -= if (m <= 2) 1 else 0
    val era = if (y >= 0) y / 400 else (y - 399) / 400
    val yoe = y - era * 400
    val mp = if (m > 2) m - 3 else m + 9
    val doy = (153 * mp + 2) / 5 + d - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146_097 + doe - 719_468
}

private fun daysInMonth(year: Int, month: Int): Int = when (month) {
    1, 3, 5, 7, 8, 10, 12 -> 31
    4, 6, 9, 11 -> 30
    2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
    else -> 0
}