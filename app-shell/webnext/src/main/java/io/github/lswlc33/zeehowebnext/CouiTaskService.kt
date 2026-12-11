package io.github.lswlc33.zeehowebnext

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Foreground tasks reuse the validated Java API, daily gate and unique-post evidence rules. */
internal class CouiTaskService(context: Context, private val repository: CouiRepository) {
    private val app = context.applicationContext
    data class Snapshot(val signin: CouiReply, val tasks: CouiReply, val integral: CouiReply)
    data class Outcome(val notes: List<Int>, val snapshot: Snapshot, val prizeMessage: String? = null)
    // native 只有目标正好是全局当前账号时才有值：页面内浏览的其它账号没有可绑定的原生会话，
    // 它的身份证据改用账号条目本身（id/token/uid），写回仍落在该账号自己的本机记账槽里。
    private data class Identity(val account: CouiAccount, val native: NativeStore.Session?, val epoch: Long)
    private class Halt(val resource: Int) : Exception()

    suspend fun read(target: CouiAccount? = null): Snapshot {
        val identity = capture(target)
        return read(identity)
    }

    suspend fun signIn(target: CouiAccount? = null): Outcome = withIdentityLock(target) { identity ->
        val notes = ArrayList<Int>()
        sign(identity, notes)
        Outcome(notes, read(identity))
    }

    suspend fun claimPrize(target: CouiAccount? = null): Outcome = withIdentityLock(target) { identity ->
        val notes = ArrayList<Int>()
        val message = claimPrize(identity, notes)
        Outcome(notes, read(identity), message)
    }

    /**
     * Caller shows confirmation including the actual public post content before entering.
     * target 为空时沿用全局当前账号；签到/任务页传入本页查看的账号时，操作只落在那个账号上。
     */
    suspend fun runDaily(content: String, target: CouiAccount? = null): Outcome = withIdentityLock(target) { identity ->
        val notes = ArrayList<Int>()
        val body = content.trim().take(2000).ifBlank { app.getString(R.string.cat_task_default_post) }
        sign(identity, notes)
        val tasks = call(identity) { it.integralTasks(identity.account.userid) }
        val rows = ApiClient.obj(tasks)?.optJSONArray("ps0003_01_002_VOList")
        if (!tasks.ok || rows == null) {
            notes += R.string.cat_task_read_failed
            val prizeMessage = claimPrize(identity, notes)
            return@withIdentityLock Outcome(notes, read(identity), prizeMessage)
        }
        val attempted = HashSet<String>()
        for (i in 0 until rows.length()) {
            check(identity)
            val task = rows.optJSONObject(i) ?: continue
            val code = task.optString("code")
            if (task.optString("completeFlag") == "0" || !attempted.add(code)) continue
            when (code) {
                "1023" -> publish(identity, body, notes)
                "1026", "1024" -> {
                    val square = call(identity) { it.postSquare() }
                    val id = ApiClient.squarePostId(square)
                    if (!square.ok || id.isNullOrBlank()) notes += R.string.cat_task_square_failed
                    else if (code == "1026") {
                        val like = call(identity) { it.like(id) }
                        notes += if (like.ok) R.string.cat_task_like_ok else R.string.cat_task_like_failed
                    } else {
                        val share = call(identity) { it.share(id) }
                        val adjusted = if (share.ok) call(identity) { it.adjustShare() } else null
                        notes += if (share.ok && adjusted?.ok == true) R.string.cat_task_share_ok else R.string.cat_task_share_failed
                    }
                }
                else -> continue
            }
            delay(1500)
        }
        val result = read(identity)
        val final = result.tasks.obj().optJSONArray("ps0003_01_002_VOList")
        val verified = result.tasks.ok && final != null && (0 until final.length()).mapNotNull(final::optJSONObject)
            .filter { it.optString("code") in attempted && ApiClient.actionFor(it.optString("code")).isNotEmpty() }
            .all { it.optString("completeFlag") == "0" }
        notes += if (verified) R.string.cat_task_verified else R.string.cat_task_verify_failed
        val prizeMessage = claimPrize(identity, notes)
        Outcome(notes, if (prizeMessage != null) read(identity) else result, prizeMessage)
    }

    /** 三道资格闸门与旧版 doLottery 一致；跨北京零点、账号失效或读取失败都不发领取写请求。 */
    private suspend fun claimPrize(identity: Identity, notes: MutableList<Int>): String? {
        val day = AutoTaskRunner.beijingDay(System.currentTimeMillis())
        fun today() = day == AutoTaskRunner.beijingDay(System.currentTimeMillis())
        fun report(resource: Int): String {
            notes += resource
            return app.getString(resource)
        }
        check(identity)
        if (withContext(Dispatchers.IO) { NativeStore.prizeOn(app, identity.account.id, day) }) {
            return report(R.string.cfr_task_prize_already)
        }
        val count = call(identity) { it.signinCount() }
        if (!today()) return report(R.string.cfr_task_prize_day_changed)
        val data = ApiClient.obj(count)
        val days = if (count.ok) ApiClient.nonNegativeInt(data, "count") else -1
        if (!count.ok || days < 0 || signStatus(data) == null) return report(R.string.cfr_task_prize_unavailable)
        if (!signed(data) || days == 0 || days % 30 != 0) return null
        val info = call(identity) { it.signinInfo(day.substring(0, 7)) }
        if (!today()) return report(R.string.cfr_task_prize_day_changed)
        if (!info.ok) return report(R.string.cfr_task_prize_unavailable)
        if (ApiClient.text(ApiClient.obj(info), "signPrizeDate").trim() != day) {
            return report(R.string.cfr_task_prize_not_today)
        }
        check(identity)
        if (!today()) return report(R.string.cfr_task_prize_day_changed)
        if (withContext(Dispatchers.IO) { NativeStore.prizeOn(app, identity.account.id, day) }) {
            return report(R.string.cfr_task_prize_already)
        }
        val prize = call(identity) { it.supplementPrize(day) }
        if (!today()) return report(R.string.cfr_task_prize_day_changed)
        val success = prize.ok && !prize.auth && !ApiClient.isWafReject(prize) && prize.code == "10000"
        val already = prize.already && !prize.auth && !ApiClient.isWafReject(prize)
        if (!success && !already) return report(R.string.cfr_task_prize_failed)
        val integral = ApiClient.prizeIntegral(prize)
        val name = ApiClient.prizeName(prize).ifBlank {
            app.getString(if (integral >= 0) R.string.native_blindbox_points_name else R.string.native_blindbox_prize_name)
        }
        withContext(Dispatchers.IO) {
            synchronized(NativeStore.LOCK) {
                // 写回仍检查原账号与原北京日，不能把迟到回执记到后来切换的账号。
                check(nativeMatches(identity)) { app.getString(R.string.cat_task_stale) }
                check(today()) { app.getString(R.string.cfr_task_prize_day_changed) }
                if (success) NativeStore.setPrize(app, identity.account.id, name, integral, ApiClient.prizeType(prize), day)
                else NativeStore.setPrizeClaimed(app, identity.account.id, day)
            }
        }
        if (already) return report(R.string.cfr_task_prize_already)
        notes += R.string.cfr_task_prize_claimed
        return app.getString(R.string.cfr_task_prize_result, name)
    }

    private suspend fun <T> withIdentityLock(target: CouiAccount?, operation: suspend (Identity) -> T): T {
        // 用户确认绑定锁前会话，等待期间切号不能改用新会话执行。
        val identity = capture(target)
        return singleRun.withLock {
            check(identity)
            operation(identity)
        }
    }

    private suspend fun capture(target: CouiAccount? = null): Identity {
        val state = repository.state.value
        check(!state.demo) { app.getString(R.string.coui_demo_readonly) }
        val current = state.account
        val account = if (target == null) {
            current ?: throw IllegalStateException(app.getString(R.string.cat_task_none))
        } else {
            state.accounts.firstOrNull { CouiAccountNamePolicy.sameIdentity(it, target) }
                ?: throw IllegalStateException(app.getString(R.string.cat_task_stale))
        }
        // 只有目标就是全局当前账号时才把原生会话当护栏并参与会话代次；其它账号按账号条目核对。
        val native = if (CouiAccountNamePolicy.sameIdentity(account, current)) {
            withContext(Dispatchers.IO) { NativeStore.snapshot(app) }
        } else null
        val identity = Identity(account, native, state.accountEpoch)
        check(identity)
        return identity
    }

    private suspend fun check(identity: Identity) {
        currentCoroutineContext().ensureActive()
        val state = repository.state.value
        // 账号被删除或换 token／UID 都等于换了身份；只是改了备注名则继续。
        if (state.demo || !listed(identity.account)) throw IllegalStateException(app.getString(R.string.cat_task_stale))
        val native = identity.native ?: return
        val account = state.account
        val bound = state.accountEpoch == identity.epoch && account?.id == identity.account.id &&
            account.token == identity.account.token && account.userid == identity.account.userid &&
            withContext(Dispatchers.IO) { NativeStore.sameAccount(app, native) }
        if (!bound) throw IllegalStateException(app.getString(R.string.cat_task_stale))
    }

    private fun listed(account: CouiAccount): Boolean =
        repository.state.value.accounts.any { CouiAccountNamePolicy.sameIdentity(it, account) }

    /** 本地记账写回前的身份核对：绑定当前账号时比对原生会话，其它账号比对账号条目。 */
    private fun nativeMatches(identity: Identity): Boolean {
        val native = identity.native
        return if (native != null) NativeStore.sameAccount(app, native) else listed(identity.account)
    }

    private suspend fun call(identity: Identity, operation: (ApiClient) -> ApiClient.Result): ApiClient.Result {
        check(identity)
        val result = runInterruptible(Dispatchers.IO) { operation(ApiClient(identity.account.token)) }
        check(identity)
        if (result.auth) throw IllegalStateException(app.getString(R.string.cat_task_auth))
        return result
    }

    private suspend fun read(identity: Identity): Snapshot = Snapshot(
        call(identity) { it.signinCount() }.reply(),
        call(identity) { it.integralTasks(identity.account.userid) }.reply(),
        call(identity) { it.integralTotal(identity.account.userid) }.reply(),
    )

    private suspend fun sign(identity: Identity, notes: MutableList<Int>) {
        val count = call(identity) { it.signinCount() }
        if (count.ok && signed(ApiClient.obj(count))) {
            notes += R.string.cat_task_signed
            return
        }
        val sign = call(identity) { it.signin() }
        notes += when {
            sign.ok -> R.string.cat_task_sign_ok
            sign.already -> R.string.cat_task_signed
            else -> R.string.cat_task_sign_failed
        }
    }

    private suspend fun publish(identity: Identity, content: String, notes: MutableList<Int>) {
        val today = LocalDate.now().toString()
        // 日闸门必须「读 + 占位写」在同一个临界区完成（原实现是锁外读、锁内写，
        // 手动一键完成与后台自动任务并发时两边都能读到「今天还没发」，于是重复发帖）。
        val gate = withContext(Dispatchers.IO) {
            synchronized(NativeStore.LOCK) {
                if (!nativeMatches(identity)) return@synchronized 2
                val already = NativeStore.autoPostedOn(app, identity.account.id, today) ||
                    app.getSharedPreferences("coui_manual_tasks", Context.MODE_PRIVATE)
                        .getString(identity.account.id, "") == today
                if (already) return@synchronized 1
                val saved = app.getSharedPreferences("coui_manual_tasks", Context.MODE_PRIVATE).edit()
                    .putString(identity.account.id, today).commit()
                if (saved) NativeStore.setAutoPostDate(app, identity.account.id, today)
                if (saved) 0 else 2
            }
        }
        when (gate) {
            1 -> { notes += R.string.cat_task_post_skipped; return }
            2 -> { notes += R.string.cat_task_gate_failed; return }
        }
        val before = call(identity) { it.postMine(identity.account.userid) }
        val baseline = if (before.ok) SocialPosts.baseline(ApiClient.socialPosts(before)) else null
        if (baseline == null) { notes += R.string.cat_task_post_baseline_failed; return }
        check(identity)
        val started = System.currentTimeMillis()
        val published = call(identity) { it.publish(content) }
        val ended = System.currentTimeMillis()
        notes += if (published.ok) R.string.cat_task_post_ok else R.string.cat_task_post_failed
        // A rejected business request cannot have created a post; ambiguous transport results still need evidence.
        if (!published.ok && published.http in 200..299 && published.code.isNotEmpty()) return
        for (attempt in 0 until SocialPosts.LOOKUP_ATTEMPTS) {
            if (attempt > 0) delay(SocialPosts.LOOKUP_GAP_MS.toLong())
            val after = call(identity) { it.postMine(identity.account.userid) }
            if (!after.ok) continue
            val match = SocialPosts.match(baseline, ApiClient.socialPosts(after), identity.account.userid, content, started, ended)
            if (match.unsafe) break
            if (match.id.isNullOrEmpty()) continue
            val removed = call(identity) { it.deletePost(match.id) }
            notes += if (removed.ok) R.string.cat_task_post_deleted else R.string.cat_task_post_retained
            return
        }
        notes += R.string.cat_task_post_retained
    }

    private fun ApiClient.Result.reply() = CouiReply(ok = ok, code = code, message = message, data = data, http = http, auth = auth)
    companion object {
        internal val singleRun = Mutex()
        fun signed(data: JSONObject?): Boolean = signStatus(data) == 1

        // AutoTaskRunner 的 SignStatus 是私有类；这里沿用相同的原始 JSON 类型校验。
        private fun signStatus(data: JSONObject?): Int? = when (val raw = data?.opt("signStatus")) {
            is Number -> raw.toDouble().takeIf { it.isFinite() && it in 0.0..9.0 && it % 1.0 == 0.0 }?.toInt()
            is String -> raw.trim().takeIf { it.matches(Regex("[0-9]+")) }
                ?.trimStart('0')?.ifEmpty { "0" }?.takeIf { it.length == 1 }?.toIntOrNull()
            else -> null
        }
    }
}
