package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject

/** 合成 journal 只替代磁盘边界，执行真实分页/取消/去重扫描器。 */
@OptIn(ExperimentalCoroutinesApi::class)
fun main() = runBlocking {
    data class Row(val id: String, val text: String)
    var assertions = 0
    fun expect(value: Boolean, label: String) { assertions++; check(value) { label } }
    fun <T> equal(value: T, wanted: T, label: String) = expect(value == wanted, "$label: $value != $wanted")
    val scanner = CouiLogSearch
    val text = Row::text
    val id = Row::id
    var reads = 0
    val history = (0 until 2505).map { Row("row-$it", if (it == 1201) "response body: Deep Needle" else "request $it") }
    val progressive = mutableListOf<CouiLogSearch.Progress<Row>>()
    scanner.scan("  deep needle  ", read = { after, limit ->
        reads++
        val from = after.toIntOrNull() ?: 0
        val end = minOf(from + limit, history.size)
        CouiLogSearch.Page(history.subList(from, end), if (end < history.size) end.toString() else "", 8L)
    }, id, text, current = { true }, publish = { progressive += it })
    equal(reads, 13, "遍历超出120/1000的全部分页")
    equal(progressive.last().matches.map { it.id }, listOf("row-1201"), "1201位置正文命中不能丢")
    equal(progressive.last().scanned, 2505, "扫描计数是候选数而非匹配数")
    expect(progressive.dropLast(1).all { !it.complete } && progressive.last().complete, "每页渐进直至终页")
    expect(progressive.first { it.matches.isNotEmpty() }.scanned < 2505, "完成前已经公布深页匹配")
    expect(!progressive.last().limited, "真实读尽不误报到上限")
    println("PASS 全文跨页命中与逐页渐进")

    reads = 0
    val capped = mutableListOf<CouiLogSearch.Progress<Row>>()
    scanner.scan("hit", read = { after, limit ->
        reads++
        expect(limit in 1..200, "原生每页不得超过200")
        val from = after.toIntOrNull() ?: 0
        CouiLogSearch.Page((from until from + limit).map { Row("$it", "hit") }, (from + limit).toString(), 1L)
    }, id, text, { true }, { capped += it })
    equal(reads, 30, "有更多历史时在第30页停止")
    equal(capped.last().scanned, 6000, "最多扫描6000候选")
    equal(capped.last().matches.size, 6000, "6000匹配均可展示，不再截1000")
    expect(capped.last().limited && capped.last().complete, "仍有游标时标记有界截断")
    var terminal: CouiLogSearch.Progress<Row>? = null
    scanner.scan("hit", read = { after, limit ->
        val from = after.toIntOrNull() ?: 0
        val end = from + limit
        CouiLogSearch.Page((from until end).map { Row("$it", "hit") }, if (end < 6000) end.toString() else "", 1L)
    }, id, text, { true }, { terminal = it })
    expect(terminal?.scanned == 6000 && terminal?.limited == false, "刚好6000条且无续页时不得误报遗漏")
    var shortPages: CouiLogSearch.Progress<Row>? = null
    scanner.scan("needle", read = { after, limit ->
        val from = after.toIntOrNull() ?: 0
        val end = minOf(from + minOf(limit, 37), 1210)
        CouiLogSearch.Page((from until end).map { Row("$it", if (it == 1205) "needle" else "other") }, if (end < 1210) end.toString() else "", 1L)
    }, id, text, { true }, { shortPages = it })
    equal(shortPages?.matches?.map { it.id }, listOf("1205"), "原生字节上限导致短页时仍须按游标继续")
    equal(shortPages?.scanned, 1210, "短页不能被当作已读尽")
    println("PASS 6000条边界和原生200条页上限")

    reads = 0
    scanner.scan(" ", read = { _, _ -> reads++; error("空查询不能主动全盘扫描") }, id, text, { true }, { error("空查询不能发布搜索结果") })
    equal(reads, 0, "空query保留正常分页")
    var current = true
    var publications = 0
    scanner.scan("hit", read = { _, _ -> reads++; current = false; CouiLogSearch.Page(listOf(Row("late", "hit")), "next", 1L) },
        id, text, { current }, { publications++ })
    equal(publications, 0, "换查询/身份后的迟到页不可发布")
    equal(reads, 1, "过时之后不再读取下一页")
    current = true; reads = 0
    scanner.scan("hit", read = { _, _ -> reads++; CouiLogSearch.Page(listOf(Row("first", "hit")), "next", 1L) },
        id, text, { current }, { current = false })
    equal(reads, 1, "第一批公布后请求失效立即停止续页")
    println("PASS 空查询与过时结果丢弃")

    val entered = CompletableDeferred<Unit>()
    val never = CompletableDeferred<Unit>()
    var cancelledPublications = 0
    reads = 0
    val job = launch {
        scanner.scan("hit", read = { after, _ ->
            reads++
            if (after.isNotEmpty()) { entered.complete(Unit); never.await() }
            CouiLogSearch.Page(listOf(Row("$reads", "hit")), "second", 1L)
        }, id, text, { true }, { cancelledPublications++ })
    }
    entered.await()
    job.cancelAndJoin()
    equal(cancelledPublications, 1, "取消不能发布悬挂读取的迟到页")
    equal(reads, 2, "取消后不得发第三页")
    expect(job.isCancelled, "使用协程取消语义")
    println("PASS 真正协程取消")

    suspend fun invalid(label: String, read: suspend (String, Int) -> CouiLogSearch.Page<Row>) {
        var rejected = false
        try { scanner.scan("hit", read, id, text, { true }, {}) }
        catch (_: CouiLogSearch.Invalidated) { rejected = true }
        expect(rejected, label)
    }
    invalid("清空换代不可混合", { after, _ -> CouiLogSearch.Page(listOf(Row(after, "hit")), if (after.isEmpty()) "next" else "", if (after.isEmpty()) 1L else 2L) })
    invalid("非空游标配空页必须停止", { _, _ -> CouiLogSearch.Page(emptyList(), "stalled", 1L) })
    invalid("相同游标必须停止", { _, _ -> CouiLogSearch.Page(listOf(Row("a", "hit")), "same", 1L) })
    invalid("循环游标必须停止", { after, _ -> CouiLogSearch.Page(listOf(Row(after, "hit")), if (after == "A") "B" else "A", 1L) })
    invalid("超出请求limit的页必须拒绝", { _, _ -> CouiLogSearch.Page((0..200).map { Row("$it", "hit") }, "", 1L) })
    invalid("非法代次拒绝", { _, _ -> CouiLogSearch.Page(listOf(Row("a", "hit")), "", -1L) })
    println("PASS 换代、坏游标和分页形状保护")

    var final: CouiLogSearch.Progress<Row>? = null
    scanner.scan("hit", read = { after, _ ->
        if (after.isEmpty()) CouiLogSearch.Page(listOf(Row("a", "hit first")), "next", 1L, scanned = 2)
        else CouiLogSearch.Page(listOf(Row("a", "hit duplicate"), Row("b", "hit second")), "", 1L)
    }, id, text, { true }, { final = it })
    val finished = checkNotNull(final)
    equal(finished.matches.map { it.id }, listOf("a", "b"), "匹配按记录ID去重并保留初次顺序")
    equal(finished.scanned, 4, "跳过脏记录仍计入扫描预算")
    println("PASS 重复记录与扫描预算")
    val context = android.content.Context()
    val common = "fixture-credential"
    val longer = "${common}-long"
    val nested = "first line\n\"second line\""
    val records = JSONArray().put(JSONObject().put("id", "synthetic-1").put("title", "$longer + $common")
        .put("method", "get").put("url", "https://example.invalid/v1/vehicles/abc/status?token=fixture-credential")
        .put("Authorization", "synthetic-unlisted-value").put("detail", JSONArray().put(JSONObject().put("nestedKey", nested))))
    AppLog.fixture = JSONObject().put("entries", records).put("generation", 12L).toString()
    val secrets = listOf(common, longer, common)
    val parsed = CouiLogReader.read(context, "", secrets)
    equal(context.stringReads, 1, "每页只初始化一次脱敏词表及本地化占位文案")
    val row = parsed.rows.single()
    equal(row.title, "[hidden] + [hidden]", "相互包含的脱敏词从最长开始替换")
    equal(CouiLogReader.requestSummary(row), "GET /v1/vehicles/abc/status", "网络摘要保留方法和完整路径且省略域名查询")
    suspend fun summary(url: String, method: String = "get"): String? {
        AppLog.fixture = JSONObject().put("entries", JSONArray().put(JSONObject().put("id", "edge").put("method", method).put("url", url))).toString()
        return CouiLogReader.read(context, "", secrets).rows.single().let(CouiLogReader::requestSummary)
    }
    equal(summary("https://example.invalid/a/b?token=[hidden]#fragment[hidden]"), "GET /a/b", "已脱敏 query/fragment 不影响摘要")
    equal(summary("https://example.invalid/v1/%E8%BD%A6/%2Fstatus?token=x"), "GET /v1/%E8%BD%A6/%2Fstatus", "percent 编码路径保持原样")
    equal(summary("/relative/path/with/multiple/segments?x=[hidden]"), "GET /relative/path/with/multiple/segments", "相对路径保留完整路径")
    equal(summary("https://bad host/path?x=x"), null, "非法 URI 不伪造摘要")
    equal(summary("https://example.invalid/event", ""), null, "非请求记录不生成网络摘要")
    equal(row.json.optString("Authorization"), "[hidden]", "敏感字段即使未列入已知值也遮蔽")
    expect(!CouiLogReader.displayJson(row, false).contains(common), "浏览 JSON 不保留凭据原值")
    AppLog.fixture = JSONObject().put("entries", records).put("generation", 12L).toString()
    Dispatchers.setMain(Dispatchers.Unconfined)
    try {
        suspend fun matches(query: String): List<String> {
            var result = emptyList<String>()
            CouiLogReader.search(context, query, secrets, { true }) { result = it.matches.map(CouiJournalRow::id) }
            return result
        }
        equal(matches(nested), listOf(row.id), "可按实际引号和换行搜索嵌套正文")
        equal(matches("nestedKey"), listOf(row.id), "仍支持按 JSON 字段名搜索")
        equal(matches(common), emptyList(), "搜索不得命中已知凭据原值")
        equal(matches("synthetic-unlisted-value"), emptyList(), "搜索不得命中已遮蔽字段的原值")
    } finally { Dispatchers.resetMain() }
    println("PASS 生产日志行的嵌套搜索与脱敏")
    println("$assertions assertions passed; production coroutine scanner executed offline")
}
