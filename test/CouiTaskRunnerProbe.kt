package io.github.lswlc33.zeehocoui.ui

// 合成宿主 + 纯执行器回归；不连接真实账号、车辆或网络。
// AppReply 由 coui-daily-task-single-contract.mjs 生成同名最小声明，
// 只保留 TaskActionRunner 需要的 ok/auth/http/code/data。
import io.github.lswlc33.zeehocoui.data.AppReply
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

private fun reply(data: JsonElement? = null, ok: Boolean = true, auth: Boolean = false, code: String = "10000", http: Int = 200) =
    AppReply(ok = ok, code = code, data = data, auth = auth, http = http)

private data class TaskSpec(val code: String, var complete: Boolean)

private open class FakeHost(
    val tasks: MutableList<TaskSpec> = mutableListOf(TaskSpec("1023", false), TaskSpec("1026", false), TaskSpec("1024", false)),
    val square: JsonArray = buildJsonArray { add(buildJsonObject { put("tuuid", "post-1"); put("createDate", "2026-12-14 08:00:00") }) },
    val signStatus: Int = 0,
    val days: Int = 30,
    val prizeDate: String = "",
    var mine: List<JsonObject> = emptyList(),
    val likeCompletes: Boolean = true,
) : TaskActionHost {
    val reads = mutableListOf<String>()
    val writes = mutableListOf<String>()
    var current = true
    override fun current(): Boolean = current
    override suspend fun read(endpointId: String, params: Map<String, String>): AppReply {
        reads += endpointId
        if (!current) throw IllegalStateException("STALE")
        return when (endpointId) {
            "integral_tasks" -> reply(buildJsonObject {
                put("ps0003_01_002_VOList", buildJsonArray { tasks.forEach { add(buildJsonObject { put("code", it.code); put("completeFlag", if (it.complete) "0" else "1") }) } })
            })
            "post_square" -> reply(square)
            "post_mine" -> reply(buildJsonArray { mine.forEach { add(it) } })
            "signin_count" -> reply(buildJsonObject { put("signStatus", signStatus); put("count", days) })
            "signin_info" -> reply(buildJsonObject { put("signPrizeDate", prizeDate) })
            else -> reply(buildJsonObject {})
        }
    }
    override suspend fun write(endpointId: String, params: Map<String, String>, body: JsonObject?): AppReply {
        writes += endpointId
        if (!current) throw IllegalStateException("STALE")
        when (endpointId) {
            "post_like" -> if (likeCompletes) tasks.firstOrNull { it.code == "1026" }?.complete = true
            "post_share" -> tasks.firstOrNull { it.code == "1024" }?.complete = true
            "post_publish" -> mine = listOf(buildJsonObject {
                put("tuuid", "new-post"); put("userid", "uid-1")
                put("tcontent", body?.get("postcontent")?.jsonPrimitive?.content ?: "")
                put("createDate", "2026-12-14 08:00:02")
            })
            "post_delete" -> tasks.firstOrNull { it.code == "1023" }?.complete = true
            else -> {}
        }
        return reply(buildJsonObject {})
    }
}

private var checks = 0
private fun expect(value: Boolean, message: String) { checks++; check(value) { message } }

fun main() = runBlocking {
    // 单条点赞：只写一条点赞，且以任务表回读判完成。
    var host = FakeHost()
    var notes = TaskActionRunner(host, "uid-1").complete("1026", "")
    expect(notes.last() == TaskNote.Verified && TaskNote.VerifyFailed !in notes, "like must end verified: " + notes)
    expect(host.writes == listOf("post_like"), "like writes only the like: " + host.writes)
    expect(host.reads.first() == "integral_tasks" && "post_square" in host.reads, "read order")

    // 已完成 / 不在列表：不发写请求。
    host = FakeHost(tasks = mutableListOf(TaskSpec("1026", true)))
    notes = TaskActionRunner(host, "uid-1").complete("1026", "")
    expect(notes == listOf(TaskNote.AlreadyDone) && host.writes.isEmpty(), "already done")
    host = FakeHost(tasks = mutableListOf(TaskSpec("1023", false)))
    notes = TaskActionRunner(host, "uid-1").complete("1026", "")
    expect(notes == listOf(TaskNote.NotListed) && host.writes.isEmpty(), "not listed")

    // 登录态失效：广场读取失败后不得继续写。
    host = object : FakeHost() {
        override suspend fun read(endpointId: String, params: Map<String, String>): AppReply =
            if (endpointId == "post_square") AppReply(ok = false, auth = true) else super.read(endpointId, params)
    }
    notes = TaskActionRunner(host, "uid-1").complete("1026", "")
    expect(notes == listOf(TaskNote.AuthExpired) && host.writes.isEmpty(), "auth stops writes")

    // 分享：先分享，再读分享积分，最后回读任务表。
    host = FakeHost()
    notes = TaskActionRunner(host, "uid-1").complete("1024", "")
    expect(host.writes == listOf("post_share", "adjust_by_share"), "share writes: " + host.writes)
    expect(TaskNote.Verified in notes, "share verifies")

    // 发帖：唯一命中才删；两条候选保留。
    host = FakeHost(mine = emptyList())
    notes = TaskActionRunner(host, "uid-1", now = { 1_797_206_400_000L }).complete("1023", "synthetic-content")
    expect(host.writes == listOf("post_publish", "post_delete"), "post writes: " + host.writes)
    expect(TaskNote.PostDeleted in notes && TaskNote.Verified in notes, "post deleted + verified: " + notes)
    host = object : FakeHost() {
        override suspend fun read(endpointId: String, params: Map<String, String>): AppReply =
            if (endpointId == "post_mine" && mine.isNotEmpty()) reply(buildJsonArray {
                add(buildJsonObject { put("tuuid", "new-post"); put("userid", "uid-1"); put("tcontent", "synthetic-content"); put("createDate", "2026-12-14 08:00:02") })
                add(buildJsonObject { put("tuuid", "new-post-2"); put("userid", "uid-1"); put("tcontent", "synthetic-content"); put("createDate", "2026-12-14 08:00:02") })
            }) else super.read(endpointId, params)
    }
    notes = TaskActionRunner(host, "uid-1", now = { 1_797_206_400_000L }).complete("1023", "synthetic-content")
    expect("post_delete" !in host.writes && TaskNote.PostRetained in notes, "ambiguous retained: " + notes)

    // 一键：先签到，再逐条完成。
    host = FakeHost(tasks = mutableListOf(TaskSpec("1026", false)))
    notes = TaskActionRunner(host, "uid-1").completeAll("")
    expect(host.writes.first() == "signin" && "post_like" in host.writes, "quick order: " + host.writes)
    expect(TaskNote.Signed in notes && TaskNote.Verified in notes, "quick notes: " + notes)

    // 盲盒：闸门不满足不写；满足后只写 supplementPrize。
    host = FakeHost(signStatus = 1, days = 12)
    notes = TaskActionRunner(host, "uid-1").claimPrize()
    expect(notes == listOf(TaskNote.ClaimUnavailable) && host.writes.isEmpty(), "claim gate")
    val day = beijingDay(System.currentTimeMillis())
    host = FakeHost(signStatus = 1, days = 30, prizeDate = day)
    notes = TaskActionRunner(host, "uid-1").claimPrize()
    expect(notes == listOf(TaskNote.Claimed) && host.writes == listOf("signin_prize"), "claim write: " + notes)

    // 切换身份后立即停止。
    host = FakeHost()
    host.current = false
    notes = TaskActionRunner(host, "uid-1").complete("1026", "")
    expect(notes == listOf(TaskNote.Stale) && host.writes.isEmpty(), "stale stops")

    // 单项确认映射：单条不再复用一键文案，发帖才显示正文输入。
    expect(taskConfirmKind("task.single", "1023") == TaskConfirmKind.SinglePost && TaskConfirmKind.SinglePost.showsContent, "single post kind")
    expect(taskConfirmKind("task.single", "1026") == TaskConfirmKind.SingleLike && !TaskConfirmKind.SingleLike.showsContent, "single like kind")
    expect(taskConfirmKind("task.single", "1024") == TaskConfirmKind.SingleShare, "single share kind")
    expect(taskConfirmKind("task.single", "9999") == TaskConfirmKind.SingleUnsupported && !TaskConfirmKind.SingleUnsupported.supported, "unknown single kind")
    expect(taskConfirmKind("task.quick", "1026") == TaskConfirmKind.Quick && TaskConfirmKind.Quick.showsContent, "quick kind")

    // 北京时间解析与安全 ID。
    expect(taskEpochMillis("2026-12-14 08:00:00") == 1_797_206_400_000L, "beijing epoch: " + taskEpochMillis("2026-12-14 08:00:00"))
    expect(taskEpochMillis("not-a-date") == null, "bad date")
    expect(taskSafeId(JsonPrimitive("0")) == null && taskSafeId(JsonPrimitive("p-1")) == "p-1", "safe id")

    println("PASS: " + checks + " 项单条任务执行器断言（合成宿主；无真实账号或网络）")
}
