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
    scenario("解析实际嵌套档案，仅接受成功且身份相符的字符串用户名") {
        for (key in listOf("nickName", "nickname", "userName", "username")) {
            val info = JSONObject().put("uid", viewer.userid).put(key, "  真实名字  ")
            for (data in listOf(info, JSONObject().put("data", info), JSONObject().put("userInfo", info),
                JSONObject().put("data", JSONObject().put("userInfo", info)))) {
                eq(CouiAccountNamePolicy.username(CouiReply(ok = true, data = data), viewer.userid), "真实名字", "支持已知包装")
            }
        }
        val valid = profile(viewer.userid, "真名")
        eq(CouiAccountNamePolicy.username(valid.copy(ok = false), viewer.userid), "", "业务失败不采信")
        eq(CouiAccountNamePolicy.username(valid.copy(auth = true), viewer.userid), "", "鉴权失败不采信")
        eq(CouiAccountNamePolicy.username(valid, owner.userid), "", "UID 不符拒绝")
        for (value in listOf<Any?>(null, JSONObject.NULL, "", "  ", "null", "NULL", 42, true, JSONObject(), JSONArray(), "坏\n名字")) {
            eq(CouiAccountNamePolicy.username(profile(viewer.userid, value), viewer.userid), "", "无效用户名不变字符串占位")
        }
        eq(CouiAccountNamePolicy.username(CouiReply(ok = true, data = JSONObject().put("id", owner.userid)
            .put("data", JSONObject().put("uid", viewer.userid).put("nickname", "别人的名字"))), viewer.userid), "", "外层身份冲突同样拒绝")
    }
    scenario("显示名按来源更新，明确备注与未知旧备注保留") {
        val auto = CouiAccountNamePolicy.confirm(viewer, "真名一")
        eq(auto.name, "真名一", "首次成功填充")
        eq(CouiAccountNamePolicy.confirm(auto, "真名二").name, "真名二", "已确认自动名跟随修改")
        val note = CouiAccountNamePolicy.confirm(auto, "真名二", "我的备注")
        eq(note.name, "我的备注", "显式备注保留")
        eq(CouiAccountNamePolicy.confirm(note, "真名三").name, "我的备注", "后续刷新不能盲覆盖备注")
        eq(CouiAccountNamePolicy.confirm(note, "真名三").confirmedName, "真名三", "备注之外仍记录真实用户名")
        eq(CouiAccountNamePolicy.confirm(viewer.copy(name = "旧备注"), "真名").name, "旧备注", "未知来源旧名称保留")
        eq(CouiAccountNamePolicy.confirm(auto, ""), auto, "离线或无名保留原值")
        eq(CouiAccountNamePolicy.sameIdentity(auto, viewer), true, "名称不是身份")
        eq(CouiAccountNamePolicy.sameIdentity(auto, viewer.copy(token = "fixture_new_token")), false, "token 属于身份")
        eq(CouiAccountNamePolicy.sameIdentity(auto, viewer.copy(userid = owner.userid)), false, "UID 属于身份")
    }
    scenario("存储往返保留已确认名，旧账号文件无需迁移") {
        val f = Fixture(root, "storage")
        val auto = CouiAccountNamePolicy.confirm(viewer, "真名一")
        f.storage.save(CouiAccountStorage.Snapshot(listOf(auto), auto.id, ""))
        eq(f.saved(auto.id), auto, "名字与来源原子落盘")
        val file = File(f.context.filesDir, "coui_accounts_v1.json")
        val legacy = JSONObject(file.readText())
        legacy.getJSONArray("accounts").getJSONObject(0).remove("confirmedName")
        file.writeText(legacy.toString())
        eq(f.saved(auto.id).name, "真名一", "旧名称保留")
        eq(f.saved(auto.id).confirmedName, "", "旧格式默认无确认来源")
    }
    scenario("重复添加同 UID，未选账号也保存其自身 token 对应用户名") {
        val f = Fixture(root, "same-uid")
        f.repo.addToken("fixture_new_owner_token")
        f.awaitHydration()
        eq(f.repo.state.value.currentAccountId, viewer.id, "不抢当前账号")
        eq(f.saved(owner.id).name, "属主真名", "重加旧账号补齐名字")
        eq(f.saved(owner.id).token, "fixture_new_owner_token", "同 UID 凭据更新")
        eq(f.saved(owner.id).confirmedName, "属主真名", "已确认档案名持久化")
        eq(f.saved(viewer.id).name, "观察者真名", "刷新使用观察账号自己的档案")
    }
    scenario("全新添加与批量导入保存每个已核验账号的名字") {
        val empty = Fixture(root, "new", emptyList())
        empty.repo.addToken(owner.token)
        empty.awaitHydration()
        eq(empty.storage.load().accounts.single().name, "属主真名", "新增账号名字落盘")
        val imported = Fixture(root, "import", listOf(viewer))
        imported.repo.importAccounts(CouiAccountStorage.encodeBackup(listOf(viewer, owner)))
        eq(imported.storage.load().accounts.map { it.name }, listOf("观察者真名", "属主真名"), "批量名字逐个归属")
        eq(imported.storage.load().accounts.map { it.confirmedName }, listOf("观察者真名", "属主真名"), "批量确认来源落盘")
    }
    scenario("选中读取成功即落盘，切离后与离线冷启动仍保留用户名") {
        val f = Fixture(root, "select")
        f.repo.selectAccount(owner.id)
        eq(f.saved(owner.id).name, "属主真名", "切换读取档案后落盘")
        f.api.profiles[owner.userid] = CouiReply(code = "OFFLINE")
        f.repo.selectAccount(viewer.id)
        eq(f.saved(owner.id).name, "属主真名", "未选账号保持真名")
        val offline = CouiRepository(f.context, CouiTransport { CouiReply(code = "OFFLINE") })
        offline.initialize()
        eq(offline.state.value.accounts.first { it.id == owner.id }.name, "属主真名", "离线重启保留未选账号名")
    }
    scenario("刷新已确认名支持后续改名，失败及 UID 冲突不擦除") {
        val f = Fixture(root, "refresh")
        f.repo.refresh()
        f.api.names[viewer.userid] = "修改后的真名"
        f.repo.refresh(silent = true)
        eq(f.saved(viewer.id).name, "修改后的真名", "静默刷新落盘新名")
        for (reply in listOf(CouiReply(code = "OFFLINE"), profile(owner.userid, "冒名"), profile(viewer.userid, JSONObject.NULL))) {
            f.api.profiles[viewer.userid] = reply
            f.repo.call("user_info")
            eq(f.saved(viewer.id).name, "修改后的真名", "不成功或身份错误保留最后成功结果")
        }
    }
    scenario("仓库重复添加保留用户备注，并记录用户名来源") {
        val f = Fixture(root, "note", listOf(viewer, owner.copy(name = "家庭账号")))
        f.repo.addToken(owner.token)
        f.awaitHydration()
        eq(f.saved(owner.id).name, "家庭账号", "已存备注不覆盖")
        eq(f.saved(owner.id).confirmedName, "属主真名", "仍然保存成功读取的真实用户名")
        f.repo.addToken(owner.token, "通勤账号")
        f.awaitHydration()
        eq(f.saved(owner.id).name, "通勤账号", "显式备注参数继续有效")
    }
    scenario("档案名写回不使同批已捕获车辆请求误判为旧身份") {
        val f = Fixture(root, "peer", cars = listOf(carA, carB))
        coroutineScope {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.api.intercept = { request -> if (request.endpoint.id == "vehicle_home") {
                entered.complete(Unit); release.await(); CouiReply(ok = true, data = JSONObject().put("vinNo", carA.vin))
            } else null }
            val vehicle = async { f.repo.call("vehicle_home") }; entered.await()
            eq(f.repo.call("user_info").ok, true, "档案成功")
            eq(f.saved(viewer.id).name, "观察者真名", "档案已落盘")
            release.complete(Unit)
            eq(vehicle.await().ok, true, "元数据变更不会丢同批车辆回执")
            eq(f.repo.state.value.responses["vehicle_home"]?.ok, true, "车辆回执实际入库")
        }
    }
    scenario("切换账号后的迟到响应不会写入任何账号") {
        val f = Fixture(root, "late-account")
        coroutineScope {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            f.api.intercept = { request -> if (request.endpoint.id == "user_info" && request.token == viewer.token) {
                entered.complete(Unit); withContext(NonCancellable) { release.await() }; profile(viewer.userid, "迟到的观察者")
            } else null }
            val pending = async { f.repo.call("user_info") }; entered.await()
            f.repo.selectAccount(owner.id); release.complete(Unit)
            eq(pending.await().code, "STALE", "切号回执丢弃")
            eq(f.saved(viewer.id).name, "", "未回写旧账号")
            eq(f.saved(owner.id).name, "属主真名", "当前账号仍是自己的名字")
        }
    }
    scenario("车辆代次变化后的账号档案迟到响应同样丢弃") {
        val f = Fixture(root, "late-vehicle", cars = listOf(carA, carB))
        coroutineScope {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var first = true
            f.api.intercept = { request -> if (request.endpoint.id == "user_info" && first) {
                first = false; entered.complete(Unit); withContext(NonCancellable) { release.await() }; profile(viewer.userid, "旧车辆代次")
            } else null }
            val pending = async { f.repo.call("user_info") }; entered.await()
            f.repo.selectVehicle(carB.vin); release.complete(Unit)
            eq(pending.await().code, "STALE", "切车后账号档案丢弃")
            eq(f.saved(viewer.id).name, "观察者真名", "只保留新代次读取结果")
        }
    }
    scenario("新增或导入验证期间车辆代次改变，整笔旧结果拒绝保存") {
        for (importing in listOf(false, true)) {
            val f = Fixture(root, "verify-vehicle-$importing", listOf(viewer))
            coroutineScope {
                val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                f.api.intercept = { request -> if (request.endpoint.id == "vehicle_list" && request.token == owner.token) {
                    // 阻塞必需的车辆归属验证；用户名现在可超时后转后台，不能再作为事务屏障。
                    entered.complete(Unit); release.await(); CouiReply(ok = true, data = JSONArray())
                } else null }
                val pending = async { runCatching {
                    if (importing) f.repo.importAccounts(CouiAccountStorage.encodeBackup(listOf(owner)))
                    else f.repo.addToken(owner.token)
                } }
                entered.await()
                // 后台列表刷新不走账号 mutation 锁，可在验证中解析出另一车辆选择并推进代次。
                f.api.vehicles = listOf(carB)
                f.repo.refresh(silent = true)
                release.complete(Unit)
                eq(pending.await().isFailure, true, "旧车辆代次验证事务必须拒绝")
                eq(f.storage.load().accounts.map { it.id }, listOf(viewer.id), "不得部分保存旧验证账号")
                eq(f.saved(viewer.id).name, "观察者真名", "新代次自身档案已持久化")
            }
        }
    }
    scenario("同 ID 凭据被换后，旧 token 或 UID 的迟到响应不能入库") {
        for (changed in listOf(viewer.copy(token = "fixture_changed_token"), viewer.copy(userid = "changed_uid"))) {
            val f = Fixture(root, "late-credential-${changed.userid}-${changed.token}")
            coroutineScope {
                val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                f.api.intercept = { request -> if (request.endpoint.id == "user_info") {
                    entered.complete(Unit); release.await(); profile(viewer.userid, "旧凭据响应")
                } else null }
                val pending = async { f.repo.call("user_info") }; entered.await()
                flow(f.repo).value = f.repo.state.value.copy(accounts = listOf(changed, owner))
                release.complete(Unit)
                eq(pending.await().code, "STALE", "凭据改变后必须拒绝")
                eq(f.saved(viewer.id).name, "", "不写旧响应")
            }
        }
    }
    scenario("同端点后发请求优先，较旧成功档案不能覆盖新名字") {
        val f = Fixture(root, "ticket")
        coroutineScope {
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var first = true
            f.api.intercept = { request -> if (request.endpoint.id == "user_info" && first) {
                first = false; entered.complete(Unit); release.await(); profile(viewer.userid, "较旧名字")
            } else null }
            val pending = async { f.repo.call("user_info") }; entered.await()
            f.repo.call("user_info"); release.complete(Unit); pending.await()
            eq(f.saved(viewer.id).name, "观察者真名", "较晚发起档案保留")
        }
    }
    println("PASS COUI account name: $scenarios production scenarios, $checks assertions; offline fixtures, no Gradle/network/vehicle")
}
