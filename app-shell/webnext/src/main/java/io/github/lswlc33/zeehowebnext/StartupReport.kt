package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.data.StartupTiming
import io.github.lswlc33.zeehocoui.data.StartupTiming.Stage.*
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Debug-only. All values except application init are measured from this Activity's creation.
 * A new process can start long before the user opens the home page. */
internal class StartupReport : StartupTiming() {
    private val start = System.nanoTime()
    private val times = AtomicLongArray(Stage.entries.size)
    private val drawn = CompletableDeferred<Unit>()
    @Volatile private var closed = false

    override fun mark(stage: Stage) {
        if (closed || times.get(stage.ordinal) != 0L) return
        val elapsed = (System.nanoTime() - start).coerceAtLeast(1L)
        if (times.compareAndSet(stage.ordinal, 0, elapsed) && stage == COMPLETE_DRAW) drawn.complete(Unit)
    }

    // No disk or formatting work in the frame callback. Missing events stay missing (e.g. logged out).
    suspend fun finish(appInitNs: Long, expectLive: Boolean): String {
        if (expectLive) withTimeoutOrNull(2_500) { drawn.await() }
        closed = true
        fun at(stage: Stage) = times.get(stage.ordinal)
        fun value(ns: Long) = if (ns <= 0) "—" else (ns / 1_000_000).toString()
        fun ms(stage: Stage) = value(at(stage))
        fun span(a: Stage, b: Stage) = if (at(a) == 0L || at(b) < at(a)) "—" else value(at(b) - at(a))
        val requests = listOf(LIST_START, HOME_START, BATTERY_START).map(::at).filter { it > 0L }
        return listOf(
            "单位 ms（诊断版5），应用初始化单计 " + value(appInitNs),
            "从页面启动累计 · 首绘 " + ms(FIRST_DRAW) + "，缓存绘制 " + ms(CACHE_DRAW) +
                "，首个实时数据绘制 " + ms(LIVE_DRAW) + "，车况与电池绘制 " + ms(COMPLETE_DRAW),
            "恢复耗时 " + span(REFRESH_STARTED, RESTORED) + "，首次请求时刻 " + value(requests.minOrNull() ?: 0),
            "列表首个返回 " + ms(LIST_END) + "，当前车主返回 " + ms(OWNER_LIST_END) + "，全部列表返回 " + ms(ALL_LISTS),
            "车况请求耗时 " + span(HOME_START, HOME_END) + "，返回 " + ms(HOME_END) + "，发布 " + ms(HOME_PUBLISHED),
            "电池请求耗时 " + span(BATTERY_START, BATTERY_END) + "，返回 " + ms(BATTERY_END) + "，发布 " + ms(BATTERY_PUBLISHED),
            "提交细节 等待结束 " + ms(CORE_WAIT_END) + "，取得锁 " + ms(GARAGE_LOCKED) + "，开始 " + ms(GARAGE_COMMIT) + "，保存 " + ms(GARAGE_SAVED) + "，发布 " + ms(HOME_PUBLISHED),
            "车库写入耗时 " + span(GARAGE_COMMIT, GARAGE_SAVED) + "，首轮结束 " + ms(REFRESH_END),
        ).joinToString("\n")
    }
}