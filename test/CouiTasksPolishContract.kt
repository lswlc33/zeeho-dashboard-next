package io.github.lswlc33.zeehowebnext

// 合成账号与外部边界替身；生产两个任务页和 TaskService 原样参与编译。
import android.content.Context
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.suqi8.coui.kmp.basic.SnackbarHostState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

private var checks = 0
private fun expect(value: Boolean, message: String) { checks++; check(value) { message } }

data class CouiAccount(val id: String, val token: String, val userid: String)
data class CouiState(
    val account: CouiAccount? = null,
    val demo: Boolean = false,
    val accounts: List<CouiAccount> = listOfNotNull(account),
    val currentAccountId: String? = account?.id,
)
data class CouiReply(
    val ok: Boolean = true, val auth: Boolean = false, val http: Int = 200,
    val code: String = "10000", val message: String = "", val data: Any? = null,
) { fun obj(): JSONObject = data as? JSONObject ?: JSONObject() }

class CouiRepository(initial: CouiState) {
    val state = MutableStateFlow(initial)
    var beforeCapture: (suspend () -> Unit)? = null
    var afterCall: (suspend (String) -> Unit)? = null
    suspend fun call(id: String, values: Map<String, String> = emptyMap(), body: JSONObject? = null,
                     isCurrent: (() -> Boolean)? = null): CouiReply {
        beforeCapture?.invoke()
        if (isCurrent != null && !isCurrent()) return CouiReply(ok = false, code = "STALE")
        val reply = TaskProbe.reply(state.value.account!!.token, id)
        afterCall?.invoke(id)
        return CouiReply(reply.ok, reply.auth, reply.http, reply.code, reply.message, reply.data)
    }
    suspend fun selectAccount(id: String, followVehicle: Boolean) { error("UI 编译边界不得执行") }
}

object TaskProbe {
    val a = CouiAccount("synthetic-a", "synthetic-token-a", "synthetic-user-a")
    val b = CouiAccount("synthetic-b", "synthetic-token-b", "synthetic-user-b")
    var nativeAccount = a
    val calls = mutableListOf<Pair<String, String>>()
    var signed = false
    var task = "1026"
    var done = false
    var authEndpoint = ""
    val writes = setOf("signin", "post_like", "post_share", "adjust_by_share", "post_publish", "post_delete", "supplement_prize")
    fun reset(): CouiRepository {
        calls.clear(); nativeAccount = a; signed = false; done = false; task = "1026"; authEndpoint = ""
        return CouiRepository(CouiState(a))
    }
    fun reply(token: String, id: String): ApiClient.Result {
        calls += token to id
        if (id == authEndpoint) return ApiClient.Result().apply { ok = false; auth = true }
        if (id == "signin") signed = true
        if (id == "post_like" || id == "adjust_by_share") done = true
        return ApiClient.Result().apply {
            data = when (id) {
                "signin_count" -> JSONObject().put("signStatus", if (signed) 1 else 0).put("count", 3)
                "integral_tasks" -> JSONObject().put("ps0003_01_002_VOList", JSONArray().put(
                    JSONObject().put("code", task).put("completeFlag", if (done) "0" else "1")))
                "integral_total" -> JSONObject().put("integralTotal", 42)
                "post_square" -> JSONObject().put("postId", "synthetic-post")
                else -> JSONObject()
            }
        }
    }
    fun sent() = calls.map { it.second }
    fun sentWrites() = sent().filter { it in writes }
}

class ApiClient(private val token: String) {
    class Result {
        var ok = true; var already = false; var auth = false; var http = 200
        var code = "10000"; var message = ""; var data: Any? = null
    }
    fun signinCount() = TaskProbe.reply(token, "signin_count")
    fun signin() = TaskProbe.reply(token, "signin")
    fun integralTasks(uid: String) = TaskProbe.reply(token, "integral_tasks")
    fun integralTotal(uid: String) = TaskProbe.reply(token, "integral_total")
    fun postSquare() = TaskProbe.reply(token, "post_square")
    fun like(id: String) = TaskProbe.reply(token, "post_like")
    fun share(id: String) = TaskProbe.reply(token, "post_share")
    fun adjustShare() = TaskProbe.reply(token, "adjust_by_share")
    fun signinInfo(month: String) = TaskProbe.reply(token, "signin_info")
    fun supplementPrize(day: String) = TaskProbe.reply(token, "supplement_prize")
    fun postMine(uid: String) = TaskProbe.reply(token, "post_mine")
    fun publish(content: String) = TaskProbe.reply(token, "post_publish")
    fun deletePost(id: String) = TaskProbe.reply(token, "post_delete")
    companion object {
        fun obj(result: Result) = result.data as? JSONObject ?: JSONObject()
        fun squarePostId(result: Result): String? = obj(result).optString("postId").ifBlank { null }
        fun socialPosts(result: Result): List<Any> = emptyList()
        fun actionFor(code: String) = if (code in setOf("1023", "1026", "1024")) code else ""
        fun nonNegativeInt(data: JSONObject?, key: String) = data?.optInt(key, -1) ?: -1
        fun text(data: JSONObject?, key: String) = data?.optString(key).orEmpty()
        fun isWafReject(result: Result) = false
        fun prizeIntegral(result: Result) = -1
        fun prizeName(result: Result) = ""
        fun prizeType(result: Result) = ""
    }
}
object NativeStore {
    val LOCK = Any()
    data class Session(val account: CouiAccount)
    fun snapshot(context: Context) = Session(TaskProbe.nativeAccount)
    fun sameAccount(context: Context, session: Session) = TaskProbe.nativeAccount == session.account
    fun autoPostedOn(context: Context, id: String, day: String) = false
    fun setAutoPostDate(context: Context, id: String, day: String) {}
    fun prizeOn(context: Context, id: String, day: String) = false
    fun setPrize(context: Context, id: String, name: String, integral: Int, type: String, day: String) {}
    fun setPrizeClaimed(context: Context, id: String, day: String) {}
}
object SocialPosts {
    const val LOOKUP_ATTEMPTS = 1
    const val LOOKUP_GAP_MS = 1
    data class Match(val unsafe: Boolean = true, val id: String? = null)
    fun baseline(posts: List<Any>): Set<String>? = emptySet()
    fun match(before: Set<String>, after: List<Any>, user: String, content: String, start: Long, end: Long) = Match()
}
object AutoTaskRunner { fun beijingDay(time: Long) = LocalDate.now().toString() }
fun JSONObject.couiText(vararg keys: String, fallback: String = "—"): String = keys.firstOrNull { has(it) }?.let { optString(it) } ?: fallback
fun homeAccountLabel(account: CouiAccount, state: CouiState, index: Int) = "synthetic-account"

@Composable
fun CouiPage(title: String, onBack: () -> Unit, modifier: Modifier, snackbarHostState: SnackbarHostState,
             listState: LazyListState, actions: @Composable RowScope.() -> Unit, refreshing: Boolean,
             onRefresh: () -> Unit, overlays: @Composable () -> Unit, content: LazyListScope.() -> Unit) {}
@Composable
fun CouiOverlayDialog(show: Boolean, title: String, summary: String, onDismissRequest: () -> Unit,
                      customContent: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {}
@Composable
fun rememberCouiPullRefresh(busy: Boolean, refresh: () -> Unit): Pair<Boolean, () -> Unit> = false to refresh

fun main() = runBlocking {
    val context = Context()
    var repository = TaskProbe.reset()
    val outcome = CouiTaskService(context, repository).signIn()
    expect(TaskProbe.sentWrites() == listOf("signin"), "独立签到只允许签到写请求")
    expect(TaskProbe.sent() == listOf("signin_count", "signin", "signin_count", "integral_tasks", "integral_total"), "签到复用真实服务并回读")
    expect(CouiTaskService.signed(outcome.snapshot.signin.obj()), "签到显示必须来自回读状态")
    expect(outcome.notes == listOf(R.string.cat_task_sign_ok), "签到结果仍为真实结果资源")

    repository = TaskProbe.reset(); TaskProbe.signed = true
    CouiTaskService(context, repository).signIn()
    expect(TaskProbe.sentWrites().isEmpty(), "已签到时不得重复签到")

    repository = TaskProbe.reset(); repository.state.value = CouiState(TaskProbe.a, demo = true)
    expect(runCatching { CouiTaskService(context, repository).signIn() }.isFailure, "演示模式签到拒绝")
    expect(TaskProbe.sent().isEmpty(), "演示模式不得调用真实 API")
    val demoNotes = CouiTaskSingleRunner(context, repository).complete("1023", "synthetic-content")
    expect(demoNotes == listOf(R.string.coui_demo_readonly), "单条任务也必须演示只读")
    expect(TaskProbe.sent().isEmpty(), "演示模式单条任务不能发请求")

    repository = TaskProbe.reset()
    val queuedRepository = repository
    CouiTaskService.singleRun.lock()
    val queued = async(start = CoroutineStart.UNDISPATCHED) { CouiTaskSingleRunner(context, queuedRepository).complete("1026", "") }
    queuedRepository.state.value = CouiState(TaskProbe.b)
    CouiTaskService.singleRun.unlock()
    expect(queued.await() == listOf(R.string.cat_task_stale), "排队等待时切号应中止原任务")
    expect(TaskProbe.sent().isEmpty(), "排队任务不能改用新账号发送")

    repository = TaskProbe.reset()
    val racingRepository = repository
    racingRepository.beforeCapture = { racingRepository.state.value = CouiState(TaskProbe.b) }
    expect(CouiTaskSingleRunner(context, repository).complete("1026", "") == listOf(R.string.cat_task_stale), "仓库捕获账号帧之前仍要校验")
    expect(TaskProbe.sent().isEmpty(), "检查与捕获之间切号也不能发请求")

    repository = TaskProbe.reset()
    val lateRepository = repository
    lateRepository.afterCall = { lateRepository.state.value = CouiState(TaskProbe.b) }
    expect(CouiTaskSingleRunner(context, repository).complete("1026", "") == listOf(R.string.cat_task_stale), "迟到广场结果不能接着写入")
    expect(TaskProbe.sent() == listOf("post_square"), "切号后停止后续点赞请求")

    repository = TaskProbe.reset()
    val cancelledRepository = repository
    cancelledRepository.afterCall = { currentCoroutineContext().cancel() }
    val cancelled = launch { CouiTaskSingleRunner(context, cancelledRepository).complete("1026", "") }
    cancelled.join()
    expect(cancelled.isCancelled, "取消信号必须向上传播")
    expect(TaskProbe.sentWrites().isEmpty(), "收到只读结果后取消不能继续写入")

    repository = TaskProbe.reset()
    val afterWriteRepository = repository
    afterWriteRepository.afterCall = { if (it == "post_like") currentCoroutineContext().cancel() }
    val afterWrite = launch { CouiTaskSingleRunner(context, afterWriteRepository).complete("1026", "") }
    afterWrite.join()
    expect(afterWrite.isCancelled, "已发送写请求后仍保持取消状态")
    expect(TaskProbe.sent() == listOf("post_square", "post_like"), "取消不声称撤回已发送请求，但必须阻止后续步骤")

    repository = TaskProbe.reset(); TaskProbe.authEndpoint = "post_square"
    expect(CouiTaskSingleRunner(context, repository).complete("1026", "") == listOf(R.string.cat_task_auth), "登录态失效需独立报告")
    expect(TaskProbe.sentWrites().isEmpty(), "认证失效之后不再发送写请求")

    repository = TaskProbe.reset(); TaskProbe.task = "1024"
    val share = CouiTaskSingleRunner(context, repository).complete("1024", "")
    expect(TaskProbe.sent() == listOf("post_square", "post_share", "adjust_by_share", "integral_tasks"), "保留真实分享、积分领取与复核顺序")
    expect(share == listOf(R.string.cat_task_share_ok, R.string.cat_task_verified), "完成结果仍以任务表复核")

    repository = TaskProbe.reset()
    val passive = CouiTaskSingleRunner(context, repository).complete("synthetic-passive", "")
    expect(passive == listOf(R.string.cat_task_passive) && TaskProbe.sent().isEmpty(), "被动任务不得伪造完成")

    repository = TaskProbe.reset()
    CouiTaskService(context, repository).runDaily("")
    expect(TaskProbe.sentWrites() == listOf("signin", "post_like"), "一键流程仍包含签到及主动任务")
    expect(TaskProbe.done && TaskProbe.sent().contains("integral_tasks"), "一键流程保留官方任务回读")
    println("PASS: $checks 项生产执行链断言（合成数据；无设备或真实账号请求）")
}
