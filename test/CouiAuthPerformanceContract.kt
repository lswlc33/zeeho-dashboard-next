package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.system.measureTimeMillis

// 所有身份、车辆和时间均为合成数据；网络只调用这里的替身。
private val accountA = CouiAccount("synthetic_a", "synthetic_auth_token_alpha", "synthetic_uid_a")
private val accountB = CouiAccount("synthetic_b", "synthetic_auth_token_bravo", "synthetic_uid_b")
private val added = CouiAccount("synthetic_c", "synthetic_auth_token_charlie", "synthetic_uid_c")
private var checks = 0
private var scenarios = 0
private fun expect(value: Boolean, message: String) { checks++; check(value) { message } }
private suspend fun scenario(name: String, body: suspend () -> Unit) {
    withTimeout(10_000) { body() }; scenarios++; println("PASS $name")
}
private suspend fun eventually(body: () -> Boolean) = withTimeout(2_000) { while (!body()) delay(5) }
private fun uid(value: String) = CouiReply(ok = true,
    data = JSONObject().put("ps0004_01_004_VO", JSONObject().put("id", value)))
private fun profile(value: String, name: String) = CouiReply(ok = true,
    data = JSONObject().put("userId", value).put("nickName", name))
private fun vehicles() = CouiReply(ok = true, data = JSONArray().put(JSONObject()
    .put("vinNo", "SYNTHETIC_VIN_C").put("vehicleName", "合成车辆")))
private class Transport : CouiTransport {
    val requests = CopyOnWriteArrayList<CouiApi.Request>()
    var intercept: (suspend (CouiApi.Request) -> CouiReply?)? = null
    override suspend fun execute(request: CouiApi.Request): CouiReply {
        requests += request
        intercept?.invoke(request)?.let { return it }
        val identity = when (request.token) { accountA.token -> accountA.userid; accountB.token -> accountB.userid; else -> added.userid }
        return when (request.endpoint.id) {
            "vehicle_list" -> vehicles()
            "account_uid_like", "account_uid_favorite", "account_uid_activity" -> uid(identity)
            "user_info" -> {
                expect(request.path.endsWith("/" + identity), "档案必须使用该 token 已核实的 UID")
                profile(identity, "合成用户名")
            }
            else -> CouiReply(ok = true, data = JSONObject())
        }
    }
}
@Suppress("UNCHECKED_CAST")
private fun flow(repo: CouiRepository) = CouiRepository::class.java.getDeclaredField("mutableState")
    .apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>
private fun stop(repo: CouiRepository) {
    (CouiRepository::class.java.getDeclaredField("authHydration").apply { isAccessible = true }.get(repo) as Job?)?.cancel()
}
private class Fixture(root: File, id: String, accounts: List<CouiAccount> = emptyList()) {
    val context = Context(File(root, id))
    val storage = CouiAccountStorage(context)
    val api = Transport()
    val repo = CouiRepository(context, api)
    init {
        storage.save(CouiAccountStorage.Snapshot(accounts, accounts.firstOrNull()?.id.orEmpty(), "",
            proofs = accounts.map { CouiAccountRetention.verified(it, emptyList()) }))
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
        flow(repo).value = CouiState(accounts = accounts, currentAccountId = accounts.firstOrNull()?.id.orEmpty())
    }
}

fun main(args: Array<String>) = runBlocking {
    val root = File(args.single()).apply { mkdirs() }
    scenario("只读验证安全并发，实际测量串行与并行合成延迟") {
        suspend fun request(id: String, identity: String?): CouiReply = when (id) {
            "vehicle_list" -> { delay(220); vehicles() }
            "user_info" -> { expect(identity == added.userid, "档案依赖真实 UID"); delay(30); profile(added.userid, "合成用户名") }
            else -> { delay(220); uid(added.userid) }
        }
        // 先加载 JSON/协程类，避免首次类加载污染并发测量。
        CouiAuthVerificationPolicy().verify(null, { id, _ -> if (id == "vehicle_list") vehicles() else uid(added.userid) })
        val serial = measureTimeMillis {
            request("vehicle_list", null); request("account_uid_like", null); request("user_info", added.userid)
        }
        val stages = mutableListOf<CouiAuthProgress>()
        var result: CouiAuthVerificationPolicy.Result? = null
        val concurrent = measureTimeMillis {
            result = CouiAuthVerificationPolicy().verify(null, ::request) { stages += it }
        }
        expect(result?.uid == added.userid, "UID 已核实")
        println("MEASURE synthetic serial_verification_ms=$serial concurrent_verification_ms=$concurrent")
        expect(concurrent < serial, "独立请求应重叠: serial=$serial concurrent=$concurrent")
        expect(CouiAuthProgress.IDENTITY in stages, "有身份核验阶段")
    }
    scenario("首个 UID 超时后有限回退，零 UID 不能被当真") {
        val calls = mutableListOf<String>()
        val policy = CouiAuthVerificationPolicy(500, 40, 300, 30)
        val result = policy.verify(null, { id, _ ->
            calls += id
            when (id) {
                "vehicle_list" -> vehicles()
                "account_uid_like" -> { delay(200); uid("forged") }
                "account_uid_favorite" -> uid("0")
                "account_uid_activity" -> uid(added.userid)
                else -> profile(added.userid, "合成用户名")
            }
        })
        expect(result.uid == added.userid, "仅真实备用回执提供 UID")
        expect(calls.count { it == "account_uid_like" } == 1, "无自动重试")
    }
    scenario("token 过期立即失败，取消并行列表，不能回退绕过") {
        val calls = mutableListOf<String>(); var cancelled = false
        val failure = runCatching {
            CouiAuthVerificationPolicy(500, 100, 300, 30).verify(null, { id, _ ->
                calls += id
                if (id == "vehicle_list") try { delay(250); vehicles() } finally { cancelled = true }
                else { yield(); CouiReply(auth = true) }
            })
        }.exceptionOrNull()
        expect((failure as? CouiAuthValidationException)?.reason == CouiAuthFailure.EXPIRED, "不接受失效 token")
        expect(cancelled, "同轮列表被取消")
        expect("account_uid_favorite" !in calls, "鉴权失败不通过备用接口逃逸")
    }
    scenario("可选档案明确返回鉴权失效时仍拒绝 token") {
        val failure = runCatching {
            CouiAuthVerificationPolicy().verify(null, { id, _ -> when (id) {
                "vehicle_list" -> vehicles()
                "user_info" -> CouiReply(auth = true)
                else -> uid(added.userid)
            } })
        }.exceptionOrNull()
        expect((failure as? CouiAuthValidationException)?.reason == CouiAuthFailure.EXPIRED, "可选档案不能忽略明确鉴权失败")
    }
    scenario("备份 UID 不匹配或车辆响应错误都拒绝") {
        for (badVehicle in listOf(false, true)) {
            val failure = runCatching {
                CouiAuthVerificationPolicy().verify(if (badVehicle) null else "forged_uid", { id, _ ->
                    if (id == "vehicle_list") { if (badVehicle) CouiReply(ok = true, data = JSONObject()) else vehicles() }
                    else uid(added.userid)
                })
            }.exceptionOrNull()
            expect(failure is CouiAuthValidationException, "严格拒绝身份/车辆验证错误")
        }
    }
    scenario("总时限和车辆时限均释放，取消不会变成成功") {
        for (total in listOf(50L, 500L)) {
            val failure = runCatching {
                CouiAuthVerificationPolicy(total, 100, 70, 20).verify(null, { id, _ ->
                    if (id == "vehicle_list") { delay(300); vehicles() } else uid(added.userid)
                })
            }.exceptionOrNull()
            expect(failure is TimeoutCancellationException || (failure as? CouiAuthValidationException)?.reason == CouiAuthFailure.TIMEOUT,
                "超时必须终止")
        }
    }
    scenario("保存成功不等待全车况，不重复取验证列表和已确认用户名") {
        val f = Fixture(root, "save-fast")
        val vehicleEntered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.api.intercept = { request -> if (request.endpoint.id == "vehicle_home") {
            vehicleEntered.complete(Unit); release.await(); CouiReply(ok = true, data = JSONObject())
        } else null }
        val elapsed = measureTimeMillis { f.repo.addToken(added.token) }
        vehicleEntered.await()
        expect(!release.isCompleted, "车况仍等待时添加已返回")
        val saved = f.storage.load().accounts.single()
        expect(saved.userid == added.userid && saved.confirmedName == "合成用户名", "身份及确认名称实际落盘")
        expect(f.api.requests.count { it.endpoint.id == "vehicle_list" } == 1, "本轮不重复获取列表")
        expect(f.api.requests.count { it.endpoint.id == "user_info" } == 1, "成功档案不重复获取")
        expect(!f.repo.state.value.busy, "后台补全不锁页面")
        println("MEASURE synthetic account_save_return_ms=$elapsed vehicle_status=still_pending")
        release.complete(Unit); stop(f.repo)
    }
    scenario("可选用户名延迟有界，保存后补全 confirmedName 并保留用户备注") {
        val previous = added.copy(name = "用户备注", confirmedName = "旧确认名")
        val f = Fixture(root, "slow-name", listOf(previous))
        val background = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var profiles = 0
        f.api.intercept = { request -> if (request.endpoint.id == "user_info") {
            profiles++
            if (profiles == 1) { delay(5_000); profile(added.userid, "不可用") }
            else { background.complete(Unit); release.await(); profile(added.userid, "后续确认名") }
        } else null }
        val elapsed = measureTimeMillis { f.repo.addToken(added.token) }
        expect(elapsed < 2_000, "慢档案不能卡住保存")
        expect(f.storage.load().accounts.single().confirmedName == "旧确认名", "超时不能擦除旧确认名")
        background.await(); release.complete(Unit)
        eventually { f.repo.state.value.accounts.single().confirmedName == "后续确认名" }
        expect(f.storage.load().accounts.single().name == "用户备注", "后台补全保留显式备注")
        expect(f.storage.load().accounts.single().confirmedName == "后续确认名", "confirmedName 后台落盘")
        println("MEASURE synthetic slow_profile_account_save_ms=$elapsed profile_delay_ms=5000")
        stop(f.repo)
    }
    scenario("当前账号之外的新账号使用自己的 token 与 UID 补全名字") {
        val f = Fixture(root, "other-account", listOf(accountA))
        var names = 0
        f.api.intercept = { request -> if (request.endpoint.id == "user_info" && request.token == added.token) {
            if (++names == 1) delay(5_000)
            profile(added.userid, "新增账号真名")
        } else null }
        f.repo.addToken(added.token)
        eventually { f.repo.state.value.accounts.any { it.userid == added.userid && it.confirmedName == "新增账号真名" } }
        expect(f.repo.state.value.currentAccountId == accountA.id, "保存不抢当前账号")
        expect(f.storage.load().accounts.first { it.userid == added.userid }.confirmedName == "新增账号真名", "未选账号名字也持久化")
        stop(f.repo)
    }
    scenario("重复提交不排队，页面 generation 失效后禁止提交") {
        val f = Fixture(root, "duplicate")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var current = true
        f.api.intercept = { request -> if (request.endpoint.id == "vehicle_list") {
            entered.complete(Unit); release.await(); vehicles()
        } else null }
        coroutineScope {
            val first = async { runCatching { f.repo.addToken(added.token, isCurrent = { current }) } }
            entered.await()
            expect(runCatching { f.repo.addToken(added.token) }.isFailure, "第二提交立即拒绝")
            expect(f.api.requests.count { it.endpoint.id == "vehicle_list" } == 1, "无第二轮请求")
            current = false; release.complete(Unit)
            expect(first.await().isFailure, "失效页面不能提交")
        }
        expect(f.storage.load().accounts.isEmpty(), "失效验证没有落库")
    }
    scenario("请求取消后非协作迟到响应也不能落库，随后可重试") {
        val f = Fixture(root, "cancel")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.api.intercept = { request -> if (request.endpoint.id == "vehicle_list") {
            entered.complete(Unit); withContext(NonCancellable) { release.await() }; vehicles()
        } else null }
        coroutineScope {
            val pending = launch { f.repo.addToken(added.token) }
            entered.await(); pending.cancel(); release.complete(Unit); pending.join()
        }
        expect(f.storage.load().accounts.isEmpty(), "取消后的迟到回执无持久化")
        f.api.intercept = null; f.repo.addToken(added.token)
        expect(f.storage.load().accounts.single().userid == added.userid, "取消后互斥锁释放可重试")
        stop(f.repo)
    }
    scenario("提交边界前取消不写入，提交完成后取消保留已保存结果") {
        for (stage in listOf(CouiAuthProgress.SAVING, CouiAuthProgress.SAVED)) {
            val f = Fixture(root, "commit-${stage.name}")
            coroutineScope {
                val pending = launch {
                    val self = currentCoroutineContext().job
                    f.repo.addToken(added.token, onProgress = { if (it == stage) self.cancel() })
                }
                pending.join()
            }
            expect(f.storage.load().accounts.size == if (stage == CouiAuthProgress.SAVING) 0 else 1,
                "提交边界结果不能误报或回滚")
            stop(f.repo)
        }
    }
    scenario("验证不占写锁，切号立即生效并使旧验证失效") {
        val f = Fixture(root, "switch", listOf(accountA, accountB))
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.api.intercept = { request -> if (request.token == added.token && request.endpoint.id == "vehicle_list") {
            entered.complete(Unit); withContext(NonCancellable) { release.await() }; vehicles()
        } else null }
        coroutineScope {
            val pending = async { runCatching { f.repo.addToken(added.token) } }
            entered.await()
            val switch = async { f.repo.selectAccount(accountB.id) }
            eventually { f.repo.state.value.currentAccountId == accountB.id }
            expect(!release.isCompleted, "切号无需等验证网络返回")
            release.complete(Unit); switch.await()
            expect(pending.await().isFailure, "旧账号代次不得提交")
        }
        expect(f.storage.load().accounts.size == 2, "无迟到新增账号")
    }
    scenario("车辆切换后旧验证不能落库，车辆属主凭据不串用") {
        val f = Fixture(root, "switch-vehicle", listOf(accountA, accountB))
        val carA = CouiVehicle("SYNTHETIC_A", "A", accountA.id)
        val carB = CouiVehicle("SYNTHETIC_B", "B", accountB.id)
        flow(f.repo).value = f.repo.state.value.copy(vehicles = listOf(carA, carB), selectedVin = carA.vin)
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.api.intercept = { request -> if (request.endpoint.id == "vehicle_list") {
            if (request.token == added.token) { entered.complete(Unit); release.await(); vehicles() }
            else CouiReply(ok = true, data = JSONArray().put(JSONObject().put("vinNo",
                if (request.token == accountA.token) carA.vin else carB.vin)))
        } else null }
        coroutineScope {
            val pending = async { runCatching { f.repo.addToken(added.token) } }
            entered.await(); f.repo.selectVehicle(carB.vin); release.complete(Unit)
            expect(pending.await().isFailure, "车辆代次改变禁止保存")
        }
        expect(f.storage.load().accounts.size == 2, "车辆切换不迟到落库")
        expect(f.api.requests.filter { it.endpoint.id == "vehicle_home" }.all { it.token == accountB.token }, "车况使用所选车辆属主 token")
    }
    scenario("慢档案补全在切号后迟到，不覆盖已保存确认名") {
        val f = Fixture(root, "late-name", listOf(added.copy(confirmedName = "旧确认名"), accountB))
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        var names = 0
        f.api.intercept = { request -> if (request.token == added.token && request.endpoint.id == "user_info") {
            if (++names == 1) delay(5_000)
            entered.complete(Unit); withContext(NonCancellable) { release.await() }; profile(added.userid, "迟到姓名")
        } else null }
        f.repo.addToken(added.token); entered.await()
        coroutineScope {
            val switch = async { f.repo.selectAccount(accountB.id) }
            eventually { f.repo.state.value.currentAccountId == accountB.id }
            release.complete(Unit); switch.await()
        }
        delay(30)
        expect(f.storage.load().accounts.first { it.userid == added.userid }.confirmedName == "旧确认名", "迟到档案不落盘")
        stop(f.repo)
    }
    scenario("档案 UID 不符不更新 confirmedName；备份冲突保持整批未写") {
        val f = Fixture(root, "profile-mismatch")
        f.api.intercept = { request -> if (request.endpoint.id == "user_info") profile("forged_uid", "冒名") else null }
        f.repo.addToken(added.token)
        expect(f.storage.load().accounts.single().confirmedName.isEmpty(), "不接受不匹配的档案名")
        stop(f.repo)
        val imported = Fixture(root, "backup-mismatch")
        val mismatch = runCatching {
            imported.repo.importAccounts(CouiAccountStorage.encodeBackup(listOf(added.copy(userid = "forged_uid"))))
        }.exceptionOrNull()
        expect((mismatch as? CouiAuthRequestException)?.messageId == R.string.cauth_identity_mismatch,
            "导入校验真实 userid，保留语言资源 ID")
        expect(imported.storage.load().accounts.isEmpty(), "冲突备份未落库")
    }
    scenario("未核实 token 内 UID 及异常列表都不能成为账号") {
        for (mode in listOf("uid", "vehicles", "expired")) {
            val f = Fixture(root, "invalid-$mode")
            f.api.intercept = { request -> when {
                mode == "uid" && request.endpoint.id.startsWith("account_uid") -> CouiReply(ok = true, data = JSONObject())
                mode == "vehicles" && request.endpoint.id == "vehicle_list" -> CouiReply(ok = true, data = JSONObject())
                mode == "expired" -> CouiReply(auth = true)
                else -> null
            } }
            val failure = runCatching { f.repo.addToken("token=synthetic_auth_token_charlie userid=forged_uid") }.exceptionOrNull()
            val expected = when (mode) {
                "uid" -> R.string.cauth_identity_failed
                "vehicles" -> R.string.cauth_vehicle_failed
                else -> R.string.cauth_expired
            }
            expect((failure as? CouiAuthRequestException)?.messageId == expected, "必须验证真实身份与列表，且提供界面语言资源")
            expect(f.storage.load().accounts.isEmpty(), "失败未写入账号")
        }
    }
    println("PASS auth production regressions: $scenarios scenarios / $checks assertions (synthetic delays and identities only)")
}
