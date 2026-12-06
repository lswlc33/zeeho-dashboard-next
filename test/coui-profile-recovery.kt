package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private var scenarios = 0
private val checks = AtomicInteger()
private fun eq(actual: Any?, expected: Any?, reason: String) {
    checks.incrementAndGet(); check(actual == expected) { "$reason: expected=$expected actual=$actual" }
}
private suspend fun scenario(name: String, block: suspend () -> Unit) {
    withTimeout(10_000) { block() }; scenarios++; println("PASS $name")
}
private val viewer = CouiAccount("viewer", "fixture_viewer_token", "uid_viewer")
private val owner = CouiAccount("owner", "fixture_owner_token", "uid_owner")
private val carA = CouiVehicle("VIN_A", "A", owner.id)
private val carB = CouiVehicle("VIN_B", "B", viewer.id)
private fun profile(uid: String, name: Any?): CouiReply = CouiReply(ok = true,
    data = JSONObject().put("data", JSONObject().put("userInfo", JSONObject().put("userId", uid).put("nickName", name))))
@Suppress("UNCHECKED_CAST")
private fun flow(repo: CouiRepository): MutableStateFlow<CouiState> = CouiRepository::class.java
    .getDeclaredField("mutableState").apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>
private class Transport : CouiTransport {
    val identities = mutableMapOf(viewer.token to viewer.userid, owner.token to owner.userid,
        "fixture_new_owner_token" to owner.userid)
    val names = mutableMapOf(viewer.userid to "观察者真名", owner.userid to "属主真名")
    val profiles = mutableMapOf<String, CouiReply>()
    val calls = CopyOnWriteArrayList<CouiApi.Request>()
    var vehicles = emptyList<CouiVehicle>()
    var intercept: (suspend (CouiApi.Request) -> CouiReply?)? = null
    override suspend fun execute(request: CouiApi.Request): CouiReply {
        calls += request
        val uid = identities[request.token]
        if (request.endpoint.id == "user_info") {
            eq(request.path, "/v1.0/mine/cfmotoservermine/setting/other/$uid", "档案路径必须使用该请求 token 的 UID")
            eq(request.query, emptyMap<String, String>(), "UID 填入路径，不泄漏当前账号参数")
        }
        intercept?.invoke(request)?.let { return it }
        return when (request.endpoint.id) {
            "vehicle_list" -> CouiReply(ok = true, data = JSONArray().also { rows ->
                vehicles.filter { if (it.ownerAccountId == viewer.id) uid == viewer.userid else uid == owner.userid }
                    .forEach { rows.put(JSONObject().put("vinNo", it.vin).put("vehicleName", it.name)) }
            })
            "account_uid_like", "account_uid_favorite", "account_uid_activity" -> CouiReply(ok = true,
                data = JSONObject().put("ps0004_01_004_VO", JSONObject().put("id", uid)))
            "user_info" -> profiles[uid] ?: profile(uid.orEmpty(), names[uid])
            else -> CouiReply(ok = true, data = JSONObject().put("receipt", request.endpoint.id))
        }
    }
}
private class Fixture(root: File, id: String, accounts: List<CouiAccount> = listOf(viewer, owner),
    val api: Transport = Transport(), cars: List<CouiVehicle> = emptyList()) {
    val context = Context(File(root, id))
    val storage = CouiAccountStorage(context)
    val repo = CouiRepository(context, api)
    init {
        storage.save(CouiAccountStorage.Snapshot(accounts, accounts.firstOrNull()?.id.orEmpty(), cars.firstOrNull()?.vin.orEmpty()))
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
        api.vehicles = cars
        flow(repo).value = CouiState(accounts = accounts, currentAccountId = accounts.firstOrNull()?.id.orEmpty(),
            vehicles = cars, selectedVin = cars.firstOrNull()?.vin.orEmpty())
    }
    fun saved(id: String) = storage.load().accounts.first { it.id == id }
    // addToken 只保证账号已提交；断言后台档案前显式等待实际 hydrate Job，不假定调用顺序。
    suspend fun awaitHydration() {
        val task = CouiRepository::class.java.getDeclaredField("authHydration")
            .apply { isAccessible = true }.get(repo) as Job?
        withTimeout(5_000) { checkNotNull(task) { "账号保存后应已安排后台补全" }.join() }
    }

}

fun main(args: Array<String>) = runBlocking {
    val root = File(args.single()).apply { mkdirs() }
    scenario("验证阶段成功档案立即发布到当前账号 responses") {
        val f = Fixture(root, "verified_profile", accounts = emptyList())
        f.api.profiles[viewer.userid] = profile(viewer.userid, "合成昵称").copy(data = JSONObject()
            .put("data", JSONObject().put("userInfo", JSONObject().put("uid", viewer.userid)
                .put("nickName", "合成昵称").put("avatar", "https://synthetic.invalid/avatar.webp"))))
        f.repo.addToken(viewer.token)
        f.awaitHydration()
        val reply = f.repo.state.value.responses["user_info"]
        eq(reply?.ok, true, "成功验证档案不能被 hydration 和 auth 刷新共同跳过")
        eq(f.api.calls.count { it.endpoint.id == "user_info" }, 1, "不重复获取已验证档案")
    }
    scenario("首次空账号打开设置所用刷新均无网络") {
        val api = Transport()
        val repo = CouiRepository(Context(File(root, "first_install_empty")), api)
        repo.initialize()
        repo.refreshVehicleLists()
        repo.refreshProfileSummary(repo.state.value.accountEpoch, repo.state.value.vehicleEpoch)
        repo.refresh()
        eq(repo.state.value.accounts.size, 0, "不创建演示账号")
        eq(repo.state.value.demo, false, "不开启演示模式")
        eq(api.calls.size, 0, "首装及设置面板刷新不调用业务接口")
    }
    scenario("档案解析与用户名使用相同包装及四种别名") {
        for (key in listOf("nickName", "nickname", "userName", "username")) {
            val info = JSONObject().put("uid", viewer.userid).put(key, "  合成昵称  ")
                .put("avatar", " https://synthetic.invalid/avatar.webp ").put("postsNum", 7)
            for (body in listOf(info, JSONObject().put("userInfo", info), JSONObject().put("data", info),
                JSONObject().put("data", JSONObject().put("userInfo", info)))) {
                val reply = CouiReply(ok = true, data = body)
                val parsed = CouiProfilePolicy.parse(reply, viewer.userid)
                eq(parsed.optString("nickName"), CouiAccountNamePolicy.username(reply, viewer.userid), "统一用户名策略")
                eq(parsed.optString("avatar"), "https://synthetic.invalid/avatar.webp", "头像由已解包字符串读取")
                eq(parsed.optInt("postsNum"), 7, "保留数值统计字段")
            }
        }
        val profileRecord = CouiReply(ok = true, data = JSONObject().put("id", "profile-record")
            .put("data", JSONObject().put("uid", viewer.userid).put("avatar", "https://synthetic.invalid/record-avatar")))
        eq(CouiProfilePolicy.avatarUrl(profileRecord, viewer.userid), "https://synthetic.invalid/record-avatar", "通用资料记录 id 不阻断头像")
        val conflicting = CouiReply(ok = true, data = JSONObject().put("uid", owner.userid)
            .put("data", JSONObject().put("uid", viewer.userid).put("avatar", "https://synthetic.invalid/foreign")))
        eq(CouiProfilePolicy.parse(conflicting, viewer.userid).length(), 0, "任何包装层账号身份冲突均拒绝")
        for (reply in listOf(profile(viewer.userid, "真名").copy(ok = false),
            profile(viewer.userid, "真名").copy(auth = true), profile(owner.userid, "他人"))) {
            eq(CouiProfilePolicy.parse(reply, viewer.userid).length(), 0, "失败或他人档案不展示")
        }
        eq(CouiProfilePolicy.parse(CouiReply(ok = true, data = JSONObject()), viewer.userid).length(), 0,
            "空档案允许现有其他来源兜底")
        for (invalid in listOf<Any>(JSONObject.NULL, "null", " null ", 42, true, JSONObject(), JSONArray(), "坏\n头像")) {
            val parsed = CouiProfilePolicy.parse(CouiReply(ok = true, data = JSONObject().put("avatar", invalid)), viewer.userid)
            eq(parsed.has("avatar"), false, "非有效字符串不转换为头像地址")
        }
        val layered = CouiReply(ok = true, data = JSONObject().put("avatar", "outer")
            .put("data", JSONObject().put("avatar", "inner")))
        eq(CouiProfilePolicy.parse(layered, viewer.userid).optString("avatar"), "inner", "最内层档案优先")
    }
    scenario("无昵称但有头像的成功验证仍发布") {
        val f = Fixture(root, "avatar_only", accounts = emptyList())
        f.api.profiles[viewer.userid] = CouiReply(ok = true, data = JSONObject().put("userInfo",
            JSONObject().put("uid", viewer.userid).put("avatar", "https://synthetic.invalid/avatar-only")))
        f.repo.addToken(viewer.token)
        f.awaitHydration()
        eq(CouiProfilePolicy.parse(f.repo.state.value.responses["user_info"], viewer.userid).optString("avatar"),
            "https://synthetic.invalid/avatar-only", "缺昵称不阻断头像发布")
        eq(f.api.calls.count { it.endpoint.id == "user_info" }, 1, "复用已验证档案")
    }
    scenario("添加非当前账号不把其已验证头像发布为当前人") {
        val f = Fixture(root, "foreign_add")
        f.api.profiles[owner.userid] = profile(owner.userid, "属主昵称").copy(data = JSONObject()
            .put("uid", owner.userid).put("avatar", "https://synthetic.invalid/owner"))
        f.repo.addToken(owner.token)
        f.awaitHydration()
        eq(f.repo.state.value.currentAccountId, viewer.id, "保留当前账号")
        val profile = CouiProfilePolicy.parse(f.repo.state.value.responses["user_info"], viewer.userid)
        eq(profile.optString("avatar"), "", "未选账号头像不能泄漏给当前人")
    }
    scenario("迟到补全不能覆盖较新的主动档案请求") {
        val f = Fixture(root, "newer_profile", accounts = emptyList())
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        f.api.intercept = { request ->
            if (request.endpoint.id != "user_info") null else when (requests.incrementAndGet()) {
                1 -> CouiReply(code = "OFFLINE")
                2 -> withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); profile(viewer.userid, "迟到昵称")
                }
                else -> profile(viewer.userid, "新昵称")
            }
        }
        f.repo.addToken(viewer.token)
        entered.await()
        f.repo.call("user_info")
        release.complete(Unit)
        f.awaitHydration()
        eq(CouiAccountNamePolicy.username(f.repo.state.value.responses.getValue("user_info"), viewer.userid),
            "新昵称", "按票据保护已发布新档案")
        eq(f.saved(f.repo.state.value.currentAccountId).name, "新昵称", "持久名称同样不被迟到结果覆盖")
    }
    println("Profile recovery: $scenarios scenarios, $checks checks passed")
}
