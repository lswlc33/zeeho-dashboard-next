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
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

private var checks = 0
private fun expect(value: Boolean, message: String) { checks++; check(value) { message } }

data class CouiState(
    val account: CouiAccount? = null,
    val demo: Boolean = false,
    val accounts: List<CouiAccount> = listOfNotNull(account),
    val currentAccountId: String? = account?.id,
    val accountEpoch: Long = 0,
    val vehicleEpoch: Long = 0,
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
    var nativeEpoch = 0L
    var beforeSnapshot: (() -> Unit)? = null
    @Volatile var beforePrizeOn: (() -> Unit)? = null
    var postDateWrites = 0
    val calls = mutableListOf<Pair<String, String>>()
    var signed = false
    var task = "1026"
    var done = false
    var authEndpoint = ""
    var days = 3
    var prizeDate = ""
    val prizeWrites = mutableListOf<String>()
    val writes = setOf("signin", "post_like", "post_share", "adjust_by_share", "post_publish", "post_delete", "supplement_prize")
    fun reset(): CouiRepository {
        calls.clear(); nativeAccount = a; nativeEpoch = 0; beforeSnapshot = null; postDateWrites = 0
        signed = false; done = false; task = "1026"; authEndpoint = ""; beforePrizeOn = null
        days = 3; prizeDate = ""; prizeWrites.clear()
        return CouiRepository(CouiState(a))
    }
    fun moveAccount(repository: CouiRepository, account: CouiAccount) = synchronized(NativeStore.LOCK) {
        val state = repository.state.value
        repository.state.value = CouiState(account, accountEpoch = state.accountEpoch + 1, vehicleEpoch = state.vehicleEpoch)
        nativeAccount = account
        nativeEpoch++
    }
    fun reply(token: String, id: String): ApiClient.Result {
        calls += token to id
        if (id == authEndpoint) return ApiClient.Result().apply { ok = false; auth = true }
        if (id == "signin") signed = true
        if (id == "post_like" || id == "adjust_by_share") done = true
        return ApiClient.Result().apply {
            data = when (id) {
                "signin_count" -> JSONObject().put("signStatus", if (signed) 1 else 0).put("count", days)
                "integral_tasks" -> JSONObject().put("ps0003_01_002_VOList", JSONArray().put(
                    JSONObject().put("code", task).put("completeFlag", if (done) "0" else "1")))
                "integral_total" -> JSONObject().put("integralTotal", 42)
                "post_square" -> JSONObject().put("postId", "synthetic-post")
                "signin_info" -> JSONObject().put("signPrizeDate", prizeDate)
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
    data class Session(val account: CouiAccount, val epoch: Long)
    fun snapshot(context: Context): Session = synchronized(LOCK) {
        TaskProbe.beforeSnapshot?.invoke()
        Session(TaskProbe.nativeAccount, TaskProbe.nativeEpoch)
    }
    fun sameAccount(context: Context, session: Session) = synchronized(LOCK) {
        CouiAccountNamePolicy.sameIdentity(TaskProbe.nativeAccount, session.account) && TaskProbe.nativeEpoch == session.epoch
    }
    fun autoPostedOn(context: Context, id: String, day: String) = false
    fun setAutoPostDate(context: Context, id: String, day: String) { TaskProbe.postDateWrites++ }
    fun prizeOn(context: Context, id: String, day: String): Boolean { TaskProbe.beforePrizeOn?.invoke(); return false }
    fun setPrize(context: Context, id: String, name: String, integral: Int, type: String, day: String) { TaskProbe.prizeWrites += id }
    fun setPrizeClaimed(context: Context, id: String, day: String) { TaskProbe.prizeWrites += id }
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

private class TaskQueuedDispatcher : CoroutineDispatcher() {
    private val pending = java.util.concurrent.LinkedBlockingQueue<Runnable>()
    override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { pending.add(block) }
    fun runNext() { checkNotNull(pending.poll(8, java.util.concurrent.TimeUnit.SECONDS)) { "bounded dispatcher wait expired" }.run() }
    fun runAll() {
        repeat(512) { (pending.poll() ?: return).run() }
        error("bounded dispatcher drain exceeded")
    }
}

// Synthetic publication boundaries; generated probe executes unchanged production bodies, not Compose.
internal class TaskPublicationService {
    val outcome = CouiTaskService.Outcome(listOf(R.string.cat_task_verified),
        CouiTaskService.Snapshot(CouiReply(), CouiReply(), CouiReply()), "synthetic-prize")
    val calls = mutableListOf<String>()
    var failPrize = false
    suspend fun runDaily(content: String, target: CouiAccount? = null): CouiTaskService.Outcome {
        calls += "quick"; return outcome
    }
    suspend fun claimPrize(target: CouiAccount? = null): CouiTaskService.Outcome {
        calls += "prize"
        if (failPrize) error("synthetic-prize-failure")
        return outcome
    }
    suspend fun read(target: CouiAccount? = null): CouiTaskService.Snapshot { calls += "read"; return outcome.snapshot }
}
class TaskNoticeProbe {
    val shown = mutableListOf<String>()
    val active = mutableSetOf<String>()
    val cancelled = mutableListOf<String>()
    suspend fun showSnackbar(message: String) {
        shown += message; active += message
        try { awaitCancellation() }
        finally { active -= message; cancelled += message }
    }
}
private class TaskPublicationFixture(context: Context) {
    val repository = TaskProbe.reset()
    val dispatcher = TaskQueuedDispatcher()
    val parent = SupervisorJob()
    val scope = CoroutineScope(parent + dispatcher)
    val service = TaskPublicationService()
    val notice = TaskNoticeProbe()
    val page = TaskPagePublicationProbe(repository, scope, context, service, notice)
    private val entered = java.util.concurrent.CountDownLatch(1)
    private val release = java.util.concurrent.CountDownLatch(1)
    fun start(action: String, pauseIO: Boolean = true) {
        if (pauseIO) TaskProbe.beforePrizeOn = {
            entered.countDown()
            check(release.await(8, java.util.concurrent.TimeUnit.SECONDS)) { "bounded prizeOn latch expired" }
        }
        when (action) {
            "quick" -> page.runQuick()
            "prize" -> page.runPrize()
            "read" -> page.runInitialRead()
            else -> error("unknown publication action")
        }
        dispatcher.runNext()
        if (pauseIO) check(entered.await(8, java.util.concurrent.TimeUnit.SECONDS)) { "prizeOn was not reached" }
    }
    fun resumeIO() { release.countDown(); dispatcher.runNext() }
    fun change(aba: Boolean) {
        TaskProbe.moveAccount(repository, TaskProbe.b)
        if (aba) TaskProbe.moveAccount(repository, TaskProbe.a)
    }
    suspend fun close() {
        release.countDown(); TaskProbe.beforePrizeOn = null
        scope.cancel(); dispatcher.runAll()
        withTimeout(8_000) { parent.join() }
    }
}
private suspend fun publicationContracts(context: Context) {
    val failures = mutableListOf<String>()
    suspend fun scenario(name: String, block: suspend (TaskPublicationFixture) -> Unit) {
        val fixture = TaskPublicationFixture(context)
        try { block(fixture); println("PASS publication: $name") }
        catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            failures += "$name: "+failure.message
            println("FAIL publication: "+failures.last())
        } finally { fixture.close() }
    }
    for (action in listOf("quick", "prize", "read")) for (aba in listOf(false, true)) {
        scenario("$action post-IO "+if (aba) "A-B-A before recomposition" else "A-B before recomposition") { f ->
            f.start(action)
            expect(f.page.runner?.isActive == true && f.service.calls == listOf(action), "真实函数已通过首个身份门并停在 prizeOn IO")
            f.change(aba); f.resumeIO(); f.dispatcher.runAll()
            expect(f.page.logs.isEmpty(), "旧 IO continuation 不得晚写共享日志；actual="+f.page.logs)
            expect(f.notice.shown.isEmpty(), "旧 IO continuation 不得启动奖品提示；actual="+f.notice.shown)
        }
    }
    for (action in listOf("quick", "prize")) {
        scenario("$action current result releases busy and dispose cancels shown notice") { f ->
            f.start(action); f.resumeIO(); f.dispatcher.runAll()
            expect(f.page.logs == listOf(TaskProbe.a.id to f.service.outcome.notes) &&
                f.page.snapshot == f.service.outcome.snapshot && f.page.prizeMessage == "synthetic-prize", "当前结果保持原账号日志与读数")
            expect(f.page.runner?.isCompleted == true && !f.page.running && f.page.runningCode.isEmpty() &&
                f.notice.active == setOf("synthetic-prize"), "Snackbar 等待不延长业务 busy")
            f.page.dispose(); f.dispatcher.runAll()
            expect(f.notice.active.isEmpty() && f.notice.cancelled == listOf("synthetic-prize"), "实际 onDispose 必须取消已显示提示")
        }
        for (aba in listOf(false, true)) {
            scenario("$action queued notice "+if (aba) "A-B-A before recomposition" else "A-B before recomposition") { f ->
                f.start(action); f.resumeIO()
                expect(f.page.runner?.isCompleted == true && f.notice.shown.isEmpty(), "结果已发布但提示协程仍在真实队列中")
                f.change(aba); f.dispatcher.runAll()
                expect(f.notice.shown.isEmpty(), "排队提示开始显示前必须复验 epoch")
            }
        }
        scenario("$action page-scope cancellation owns shown notice") { f ->
            f.start(action); f.resumeIO(); f.dispatcher.runAll()
            f.scope.cancel(); f.dispatcher.runAll()
            expect(f.notice.active.isEmpty() && f.notice.cancelled == listOf("synthetic-prize"), "提示 Job 必须保留页面父 Job")
        }
    }
    for (aba in listOf(false, true)) {
        scenario("prize failure queued notice "+if (aba) "A-B-A" else "A-B") { f ->
            f.service.failPrize = true; f.start("prize", pauseIO = false)
            expect(f.page.logs.isNotEmpty() && f.notice.shown.isEmpty(), "失败提示已排队，尚未显示")
            f.change(aba); f.dispatcher.runAll()
            expect(f.notice.shown.isEmpty(), "失败提示开始显示前也必须复验 epoch")
        }
    }
    for (action in listOf("quick", "prize", "read")) for (field in listOf("name", "confirmedName")) {
        scenario("$action same-credential $field update during IO releases busy") { f ->
            f.start(action)
            val updated = if (field == "name") TaskProbe.a.copy(name = "synthetic-note")
                else TaskProbe.a.copy(confirmedName = "synthetic-profile")
            f.repository.state.value = f.repository.state.value.copy(account = updated, accounts = listOf(updated))
            TaskProbe.nativeAccount = updated
            f.resumeIO(); f.dispatcher.runAll()
            val notes = if (action == "read") listOf(R.string.cat_task_log_read) else f.service.outcome.notes
            expect(f.page.logs == listOf(TaskProbe.a.id to notes), "档案元数据更新不能丢弃当前账号结果")
            expect(f.page.runner?.isCompleted == true && !f.page.reading && !f.page.running && f.page.runningCode.isEmpty(),
                "档案元数据更新不能让 busy 留在运行中")
        }
    }
    expect(failures.isEmpty(), "结果发布生命周期失败："+failures.joinToString(" | "))
    println("PASS: source-extracted publication probes use real coroutines; no Compose/Android Snackbar runtime")
}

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
    val identityFailures = ArrayList<String>()
    suspend fun identityCase(name: String, block: suspend () -> Unit) {
        try { block(); println("PASS identity: $name") }
        catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            identityFailures += "$name: "+failure.message
            println("FAIL identity: "+identityFailures.last())
        }
    }
    suspend fun <T> behindMutex(operation: suspend () -> T, change: () -> Unit): T = coroutineScope {
        CouiTaskService.singleRun.lock()
        var ownLock = true
        try {
            val queued = async(start = CoroutineStart.UNDISPATCHED) { operation() }
            expect(!queued.isCompleted, "任务必须在受控等待点尚未完成")
            change()
            ownLock = false
            CouiTaskService.singleRun.unlock()
            withTimeout(8_000) { queued.await() }
        } finally {
            if (ownLock) CouiTaskService.singleRun.unlock()
        }
    }
    identityCase("single queued account A-B-A") {
        val repo = TaskProbe.reset()
        val result = behindMutex({ CouiTaskSingleRunner(context, repo).complete("1026", "") }) {
            TaskProbe.moveAccount(repo, TaskProbe.b); TaskProbe.moveAccount(repo, TaskProbe.a)
        }
        expect(result == listOf(R.string.cat_task_stale) && TaskProbe.sent().isEmpty(),
            "旧单条任务不能被 A2 重新接纳；actual="+TaskProbe.sent())
    }
    for (action in listOf("signIn", "claimPrize", "runDaily")) for (aba in listOf(false, true)) {
        identityCase("$action queued "+if (aba) "A-B-A" else "A-B") {
            val repo = TaskProbe.reset()
            val service = CouiTaskService(context, repo)
            val result = behindMutex({ runCatching {
                when (action) {
                    "signIn" -> service.signIn()
                    "claimPrize" -> service.claimPrize()
                    else -> service.runDaily("synthetic-confirmed-content")
                }
            } }) {
                TaskProbe.moveAccount(repo, TaskProbe.b)
                if (aba) TaskProbe.moveAccount(repo, TaskProbe.a)
            }
            expect(result.isFailure && TaskProbe.sent().isEmpty(),
                "确认属于锁前账号会话，不能在锁内改绑；actual="+TaskProbe.sent())
        }
    }
    identityCase("single repository capture A-B-A") {
        val repo = TaskProbe.reset()
        repo.beforeCapture = {
            repo.beforeCapture = null
            TaskProbe.moveAccount(repo, TaskProbe.b); TaskProbe.moveAccount(repo, TaskProbe.a)
        }
        val result = CouiTaskSingleRunner(context, repo).complete("1026", "")
        expect(result == listOf(R.string.cat_task_stale) && TaskProbe.sent().isEmpty(),
            "仓库捕获前往返切号也必须中止；actual="+TaskProbe.sent())
    }
    identityCase("single late read A-B-A") {
        val repo = TaskProbe.reset()
        repo.afterCall = { id -> if (id == "post_square") {
            repo.afterCall = null
            TaskProbe.moveAccount(repo, TaskProbe.b); TaskProbe.moveAccount(repo, TaskProbe.a)
        } }
        val result = CouiTaskSingleRunner(context, repo).complete("1026", "")
        expect(result == listOf(R.string.cat_task_stale) && TaskProbe.sent() == listOf("post_square"),
            "旧只读回复不能继续点赞；actual="+TaskProbe.sent())
    }
    identityCase("service native snapshot A-B-A") {
        val repo = TaskProbe.reset()
        TaskProbe.beforeSnapshot = {
            TaskProbe.beforeSnapshot = null
            TaskProbe.moveAccount(repo, TaskProbe.b); TaskProbe.moveAccount(repo, TaskProbe.a)
        }
        val result = runCatching { CouiTaskService(context, repo).signIn() }
        expect(result.isFailure && TaskProbe.sent().isEmpty(),
            "IO 捕获原生会话期间不能重绑 A2；actual="+TaskProbe.sent())
    }
    identityCase("single publish gate native snapshot A-B-A") {
        val repo = TaskProbe.reset()
        TaskProbe.beforeSnapshot = {
            TaskProbe.beforeSnapshot = null
            TaskProbe.moveAccount(repo, TaskProbe.b); TaskProbe.moveAccount(repo, TaskProbe.a)
        }
        CouiTaskSingleRunner(Context(), repo).complete("1023", "synthetic-content")
        expect(TaskProbe.sent().isEmpty() && TaskProbe.postDateWrites == 0,
            "原生快照捕获后切号不能占用发帖日闸门；requests="+TaskProbe.sent()+" gateWrites="+TaskProbe.postDateWrites)
    }
    identityCase("vehicle-only change preserves single account task") {
        val repo = TaskProbe.reset()
        val result = behindMutex({ CouiTaskSingleRunner(context, repo).complete("1026", "") }) {
            repo.state.value = repo.state.value.copy(vehicleEpoch = 1)
        }
        expect(result == listOf(R.string.cat_task_like_ok, R.string.cat_task_verified) &&
            TaskProbe.sentWrites() == listOf("post_like"), "账号任务不因仅换车辆而失效")
    }
    identityCase("vehicle-only change preserves service account task") {
        val repo = TaskProbe.reset()
        val result = behindMutex({ runCatching { CouiTaskService(context, repo).signIn() } }) {
            repo.state.value = repo.state.value.copy(vehicleEpoch = 1)
        }
        expect(result.isSuccess && TaskProbe.sentWrites() == listOf("signin"), "签到不因仅换车辆而失效")
    }
    identityCase("UI account A-B-A coalescing rejects old completion and keeps vehicle-only changes") {
        val repo = TaskProbe.reset()
        val dispatcher = TaskQueuedDispatcher()
        val seen = ArrayList<CouiState>()
        val observer = launch(dispatcher) { repo.state.collect { seen += it } }
        try {
            dispatcher.runAll()
            val captured = repo.state.value
            expect(actualTasksUiCurrent(repo, captured.account, captured.accountEpoch), "当前页面身份可接受")
            TaskProbe.moveAccount(repo, TaskProbe.b); TaskProbe.moveAccount(repo, TaskProbe.a)
            dispatcher.runAll()
            expect(seen.map { it.account } == listOf(TaskProbe.a, TaskProbe.a) && seen.last().accountEpoch == 2L,
                "真实 StateFlow 必须确定性合流掉中间 B，只观察 A1/A2")
            expect(!actualTasksUiCurrent(repo, captured.account, captured.accountEpoch), "旧页面结果不能被 A2 接纳")
            val current = seen.last()
            expect(actualTasksUiCurrent(repo, current.account, current.accountEpoch), "新页面当前会话仍可接受")
            repo.state.value = current.copy(vehicleEpoch = current.vehicleEpoch + 1)
            expect(actualTasksUiCurrent(repo, current.account, current.accountEpoch), "仅换车辆不撤销账号页身份")
        } finally {
            observer.cancel(); dispatcher.runAll(); observer.join()
        }
    }
    for (field in listOf("name", "confirmedName")) {
        identityCase("UI same-credential $field metadata remains current") {
            val repo = TaskProbe.reset()
            val captured = repo.state.value
            val updated = if (field == "name") TaskProbe.a.copy(name = "synthetic-note")
                else TaskProbe.a.copy(confirmedName = "synthetic-profile")
            repo.state.value = captured.copy(account = updated, accounts = listOf(updated))
            TaskProbe.nativeAccount = updated
            expect(actualTasksUiCurrent(repo, captured.account, captured.accountEpoch),
                "同凭据档案补全不推进 epoch，也不能锁死页面")
            expect(!actualTasksUiCurrent(repo, TaskProbe.b, captured.accountEpoch), "元数据兼容不能放宽其他账号")
        }
    }
    // 签到/任务页内的账号胶囊只作用于本页：读写都用目标账号自己的凭据，且不推进全局账号。
    identityCase("page-local target read and sign-in keep the global account") {
        val repo = TaskProbe.reset()
        repo.state.value = CouiState(TaskProbe.a, accounts = listOf(TaskProbe.a, TaskProbe.b))
        val service = CouiTaskService(context, repo)
        val read = service.read(TaskProbe.b)
        expect(read.signin.ok && TaskProbe.sent() == listOf("signin_count", "integral_tasks", "integral_total"),
            "目标账号读数走同一条接口链；actual=" + TaskProbe.sent())
        expect(TaskProbe.calls.all { it.first == TaskProbe.b.token }, "读取其它账号必须带该账号自己的 token")
        TaskProbe.calls.clear()
        service.signIn(TaskProbe.b)
        expect(TaskProbe.sentWrites() == listOf("signin") && TaskProbe.calls.all { it.first == TaskProbe.b.token },
            "签到只能落到本页选中的账号；actual=" + TaskProbe.calls)
        expect(repo.state.value.account == TaskProbe.a && repo.state.value.currentAccountId == TaskProbe.a.id,
            "页面内切换查看目标不得改变全局当前账号")
    }
    identityCase("page-local target removed or credential swapped aborts before requests") {
        val repo = TaskProbe.reset()
        repo.state.value = CouiState(TaskProbe.a, accounts = listOf(TaskProbe.a))
        expect(runCatching { CouiTaskService(context, repo).read(TaskProbe.b) }.isFailure && TaskProbe.calls.isEmpty(),
            "已移除账号不能继续发请求")
        expect(CouiTaskSingleRunner(context, repo).complete("1026", "", TaskProbe.b) == listOf(R.string.cat_task_stale) &&
            TaskProbe.calls.isEmpty(), "单条任务同样先核对账号条目")
        repo.state.value = repo.state.value.copy(accounts = listOf(TaskProbe.a, TaskProbe.b.copy(token = "synthetic-token-b2")))
        expect(runCatching { CouiTaskService(context, repo).signIn(TaskProbe.b) }.isFailure && TaskProbe.calls.isEmpty(),
            "换 token 等于换身份，旧目标不得发送")
        expect(CouiTaskSingleRunner(context, repo).complete("1026", "", TaskProbe.b) == listOf(R.string.cat_task_stale),
            "换 token 后单条任务必须中止")
    }
    identityCase("page-local single task uses the target token and verifies it") {
        val repo = TaskProbe.reset()
        repo.state.value = CouiState(TaskProbe.a, accounts = listOf(TaskProbe.a, TaskProbe.b))
        val result = CouiTaskSingleRunner(context, repo).complete("1026", "", TaskProbe.b)
        expect(result == listOf(R.string.cat_task_like_ok, R.string.cat_task_verified),
            "本页其它账号的单条任务仍按任务表复核；actual=" + result)
        expect(TaskProbe.sentWrites() == listOf("post_like") && TaskProbe.calls.all { it.first == TaskProbe.b.token },
            "单条任务必须用目标账号的凭证；actual=" + TaskProbe.calls)
        expect(repo.state.value.currentAccountId == TaskProbe.a.id, "单条任务不得切换全局账号")
    }
    identityCase("page-local prize claim writes only the target account ledger") {
        val repo = TaskProbe.reset()
        repo.state.value = CouiState(TaskProbe.a, accounts = listOf(TaskProbe.a, TaskProbe.b))
        TaskProbe.signed = true
        TaskProbe.days = 30
        TaskProbe.prizeDate = LocalDate.now().toString()
        val outcome = CouiTaskService(context, repo).claimPrize(TaskProbe.b)
        expect(outcome.prizeMessage != null, "满足三闸门时必须真实领取并回报文案")
        expect(TaskProbe.prizeWrites == listOf(TaskProbe.b.id), "本机奖品记账只能写目标账号的槽；actual=" + TaskProbe.prizeWrites)
        expect(TaskProbe.calls.all { it.first == TaskProbe.b.token }, "领取盲盒必须用目标账号的 token")
        expect(repo.state.value.currentAccountId == TaskProbe.a.id, "领取盲盒不得切换全局账号")
    }
    expect(identityFailures.isEmpty(), "账号会话边界失败："+identityFailures.joinToString(" | "))
    println("PASS: $checks 项原生产执行链断言（合成数据；无设备或真实账号请求）")
    publicationContracts(context)
    println("PASS: $checks 项总断言（包括生产函数体提取的结果发布生命周期探针）")
}
