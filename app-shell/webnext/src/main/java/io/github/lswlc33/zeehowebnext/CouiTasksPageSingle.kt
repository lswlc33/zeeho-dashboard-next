package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.sync.withLock
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/**
 * 单条「主动任务」完成：只做有真实完成接口的三项，流程与 CouiTaskService.runDaily 的单步一致
 * （同一个发帖日闸门、同一套删帖证据），只是不必跑完整流程。
 *
 * 任务码来自原版 public/js/tasks.js 的 ACTION 表：
 *   1023 = 每日首次发帖（POST /social/.../commonArticle，按证据清理）
 *   1026 = 点赞内容（广场最新帖 → likeFavoriteInfo）
 *   1024 = 分享内容（广场最新帖 → article/share/{id} + integral/adjustByShare）
 * 不在这张表里的都是被动任务，页面不给「完成」按钮，这里也不假装完成。
 *
 * 与 CouiTaskService 的差别：目标是全局当前账号时每一步改走 CouiRepository.call，借仓库层的
 * 账号帧／ticket 校验负责「换账号后丢弃迟到响应」；目标是签到/任务页里浏览的其它账号时，
 * 没有可借的会话帧，直接带该账号自己的 token 调同一批接口，并在调用前后核对账号条目。
 */
internal class CouiTaskSingleRunner(context: Context, private val repository: CouiRepository) {
    private val app = context.applicationContext

    /** 把「账号已切换 / 登录态失效」这两种可解释的失败单独拿出来，界面按资源键落日志。 */
    private class Halt(val note: Int) : Exception()
    /** bound = 目标任务就是全局当前账号；只有它才需要会话代次，其它账号按账号条目核对。 */
    private class Identity(val id: String, val token: String, val userid: String, val epoch: Long, val bound: Boolean)

    /** 返回本次执行的文案键（R.string.*），界面按时间倒序写进任务日志。 */
    suspend fun complete(code: String, content: String, target: CouiAccount? = null): List<Int> {
        // 排队等同一把锁之前捕获账号，避免等待期间切号后改用新账号发送。
        val state = repository.state.value
        val current = state.account
        val account = if (target == null) {
            current ?: return listOf(R.string.cat_task_none)
        } else {
            // 签到/任务页只把本页查看的账号当目标；账号被删除或换了 token 就不发请求。
            state.accounts.firstOrNull { CouiAccountNamePolicy.sameIdentity(it, target) }
                ?: return listOf(R.string.cat_task_stale)
        }
        val bound = CouiAccountNamePolicy.sameIdentity(account, current)
        return complete(Identity(account.id, account.token, account.userid, state.accountEpoch, bound), code, content)
    }

    private suspend fun complete(account: Identity, code: String, content: String): List<Int> = CouiTaskService.singleRun.withLock {
        val notes = ArrayList<Int>()
        val body = content.trim().take(2000).ifBlank { app.getString(R.string.cat_task_default_post) }
        try {
            checkCurrent(account)
            val wrote = when (code) {
                "1023" -> publish(account, body, notes)
                "1026" -> react(account, share = false, notes)
                "1024" -> react(account, share = true, notes)
                else -> { notes += R.string.cat_task_passive; false }
            }
            if (wrote) verify(account, code, notes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (halt: Halt) {
            notes += halt.note
        } catch (_: Exception) {
            notes += R.string.cat_task_failed
        }
        notes
    }

    /** 每次调用前核对账号身份：中途切换账号就立刻停下，不能让旧账号的写操作落到新会话上。 */
    private suspend fun call(
        account: Identity,
        id: String,
        values: Map<String, String> = emptyMap(),
        body: JSONObject? = null,
    ): CouiReply {
        checkCurrent(account)
        // 目标不是全局当前账号时，仓库的会话帧属于当前账号，不能借用；改用该账号自己的 token 直发。
        if (!account.bound) {
            val direct = directCall(account, id, values, body)
            checkCurrent(account)
            if (direct.auth) throw Halt(R.string.cat_task_auth)
            return direct
        }
        // 仓库进入临界区后再次判断，关闭「检查完成后、账号帧捕获前」的切号窗口。
        val reply = repository.call(id, values, body, isCurrent = { isCurrent(account) })
        checkCurrent(account)
        // 仓库层在抽到旧帧时给 STALE，登录态失效给 auth=true；两者都不能当业务结果继续跑。
        if (reply.auth) throw Halt(R.string.cat_task_auth)
        if (reply.code == "STALE") throw Halt(R.string.cat_task_stale)
        return reply
    }

    private fun isCurrent(account: Identity): Boolean {
        val state = repository.state.value
        if (state.demo || !listed(account)) return false
        if (!account.bound) return true
        val now = state.account
        return state.accountEpoch == account.epoch && now?.id == account.id && now.token == account.token && now.userid == account.userid
    }

    /** 账号必须还在列表里，且 id/token/UID 都没被替换（只改备注名不算换身份）。 */
    private fun listed(account: Identity): Boolean =
        repository.state.value.accounts.any { it.id == account.id && it.token == account.token && it.userid == account.userid }

    /** 本地记账写回前：绑定当前账号时比对原生会话，本页浏览的其它账号比对账号条目。 */
    private fun sameAccountEvidence(account: Identity, native: NativeStore.Session): Boolean =
        if (account.bound) NativeStore.sameAccount(app, native) else listed(account)

    /**
     * 本页选中的不是当前账号时没有仓库会话帧可借：只带该账号自己的 token 调同一批接口，
     * 调用前后仍核对账号条目，不能把结果写进别的账号。
     */
    private suspend fun directCall(
        account: Identity,
        id: String,
        values: Map<String, String>,
        body: JSONObject?,
    ): CouiReply = runInterruptible(Dispatchers.IO) {
        val api = ApiClient(account.token)
        val result = when (id) {
            "post_square" -> api.postSquare()
            "post_like" -> api.like(values["postId"] ?: body?.optString("postId").orEmpty())
            "post_share" -> api.share(values["postId"].orEmpty())
            "adjust_by_share" -> api.adjustShare()
            "post_mine" -> api.postMine(account.userid)
            "post_publish" -> api.publish(body?.optString("postcontent").orEmpty())
            "post_delete" -> api.deletePost(values["postId"].orEmpty())
            "integral_tasks" -> api.integralTasks(account.userid)
            else -> ApiClient.Result().apply { ok = false; code = "UNKNOWN_ENDPOINT" }
        }
        CouiReply(ok = result.ok, code = result.code, message = result.message, data = result.data,
            http = result.http, auth = result.auth)
    }

    private suspend fun checkCurrent(account: Identity) {
        currentCoroutineContext().ensureActive()
        if (repository.state.value.demo) throw Halt(R.string.coui_demo_readonly)
        if (!isCurrent(account)) throw Halt(R.string.cat_task_stale)
    }

    /** CouiReply → ApiClient.Result，复用 NativeStore/SocialPosts 那套已核验的解析（同包可见）。 */
    private fun CouiReply.native(): ApiClient.Result = ApiClient.Result().apply {
        ok = this@native.ok
        auth = this@native.auth
        http = this@native.http
        code = this@native.code
        message = this@native.message
        data = this@native.data
    }

    private suspend fun react(account: Identity, share: Boolean, notes: MutableList<Int>): Boolean {
        val square = call(account, "post_square")
        val id = ApiClient.squarePostId(square.native())
        if (!square.ok || id.isNullOrBlank()) {
            notes += R.string.cat_task_square_failed
            return false
        }
        val done = if (share) call(account, "post_share", values = mapOf("postId" to id))
        else call(account, "post_like", body = JSONObject().put("postId", id).put("kindFlag", "0"))
        if (!done.ok) {
            notes += if (share) R.string.cat_task_share_failed else R.string.cat_task_like_failed
            return false
        }
        if (!share) {
            notes += R.string.cat_task_like_ok
            return true
        }
        val adjusted = call(account, "adjust_by_share")
        notes += if (adjusted.ok) R.string.cat_task_share_ok else R.string.cat_task_share_failed
        return true
    }

    /**
     * 发帖任务：与 CouiTaskService.publish 同一顺序——先取发布前证据、再记日闸门、再发、
     * 最后只在「证据唯一」时删掉本次动态。日闸门是账号级的（同一天同账号只发一次）。
     */
    private suspend fun publish(account: Identity, content: String, notes: MutableList<Int>): Boolean {
        val today = LocalDate.now().toString()
        // 与 CouiTaskService.publish 同一口径：日闸门「读 + 占位写」在同一临界区内，
        // 并且同样走 CouiTaskService.singleRun 那把锁（见 complete()），否则一键完成与单条完成
        // 并发时两边都会判定「今天还没发」而重复发帖。
        val native = withContext(Dispatchers.IO) { NativeStore.snapshot(app) }
        checkCurrent(account)
        val gate = withContext(Dispatchers.IO) {
            synchronized(NativeStore.LOCK) {
                if (!isCurrent(account) || !sameAccountEvidence(account, native)) return@synchronized 2
                val already = NativeStore.autoPostedOn(app, account.id, today) ||
                    app.getSharedPreferences("coui_manual_tasks", Context.MODE_PRIVATE)
                        .getString(account.id, "") == today
                if (already) return@synchronized 1
                val saved = app.getSharedPreferences("coui_manual_tasks", Context.MODE_PRIVATE).edit()
                    .putString(account.id, today).commit()
                if (saved) NativeStore.setAutoPostDate(app, account.id, today)
                if (saved) 0 else 2
            }
        }
        when (gate) {
            1 -> { notes += R.string.cat_task_post_skipped; return false }
            2 -> { notes += R.string.cat_task_gate_failed; return false }
        }
        val before = call(account, "post_mine")
        val baseline = if (before.ok) SocialPosts.baseline(ApiClient.socialPosts(before.native())) else null
        if (baseline == null) {
            notes += R.string.cat_task_post_baseline_failed
            return false
        }
        val started = System.currentTimeMillis()
        val published = call(account, "post_publish", body = JSONObject()
            .put("postSubInfo", JSONObject().put("topicList", JSONArray()))
            .put("topicid", "")
            .put("postcontent", content))
        val ended = System.currentTimeMillis()
        notes += if (published.ok) R.string.cat_task_post_ok else R.string.cat_task_post_failed
        // 业务明确拒绝（2xx + 有业务码）不可能建出动态，省掉一轮删除查询。
        if (!published.ok && published.http in 200..299 && published.code.isNotEmpty()) return true
        for (attempt in 0 until SocialPosts.LOOKUP_ATTEMPTS) {
            if (attempt > 0) delay(SocialPosts.LOOKUP_GAP_MS.toLong())
            val after = call(account, "post_mine")
            if (!after.ok) continue
            val match = SocialPosts.match(baseline, ApiClient.socialPosts(after.native()), account.userid, content, started, ended)
            if (match.unsafe) break
            if (match.id.isNullOrEmpty()) continue
            val removed = call(account, "post_delete", values = mapOf("postId" to match.id))
            notes += if (removed.ok) R.string.cat_task_post_deleted else R.string.cat_task_post_retained
            return true
        }
        notes += R.string.cat_task_post_retained
        return true
    }

    /** 收尾复核：以服务端任务表的 completeFlag（"0" = 已完成）为准，不用「请求成功」冒充完成。 */
    private suspend fun verify(account: Identity, code: String, notes: MutableList<Int>) {
        val reply = call(account, "integral_tasks")
        val rows = if (reply.ok) reply.obj().optJSONArray("ps0003_01_002_VOList") else null
        val row = rows?.let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                .firstOrNull { it.optString("code") == code }
        }
        notes += if (row != null && row.optString("completeFlag") == "0") {
            R.string.cat_task_verified
        } else {
            R.string.cat_task_verify_failed
        }
    }
}