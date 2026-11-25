package io.github.lswlc33.zeehowebnext

import android.app.Instrumentation
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** 隔离包内执行生产仓库层；合成身份仅写隔离测试包私有目录；传输替身不联网、不写车辆数据。 */
class CouiFeatureParityInstrumentation : Instrumentation() {
    private var checks = 0
    private fun verify(ok: Boolean, reason: String) { checks++; check(ok) { reason } }
    private val viewer = CouiAccount("fixture_viewer", "fixture_viewer_token", "fixture_viewer_uid")
    private val owner = CouiAccount("fixture_owner", "fixture_owner_token", "fixture_owner_uid")
    private val a = CouiVehicle("FIXTURE_A", "fixture", owner.id)
    private val b = CouiVehicle("FIXTURE_B", "fixture", viewer.id)
    private fun state() = CouiState(accounts = listOf(viewer, owner), currentAccountId = viewer.id,
        vehicles = listOf(a, b), selectedVin = a.vin)
    @Suppress("UNCHECKED_CAST")
    private fun flow(repository: CouiRepository): MutableStateFlow<CouiState> {
        val field = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }
        return field.get(repository) as MutableStateFlow<CouiState>
    }
    private fun repository(transport: CouiTransport): CouiRepository {
        val repository = CouiRepository(targetContext, transport)
        CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repository, true)
        flow(repository).value = state()
        return repository
    }
    private fun reminder(vin: String = a.vin) = JSONObject().put("vinNo", vin).put("lowPowerPhoneReminder", 1)
        .put("lowPowerPhoneReminderStartTime", "07:00:00").put("lowPowerPhoneReminderEndTime", "21:00:00")
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        try {
            check(targetContext.packageName.endsWith(".parityprobe")) { "仅允许隔离测试包" }
            runBlocking { runChecks() }
            result.putString("stream", "PASS COUI feature parity: $checks production repository checks; isolated fixtures, no network/vehicle")
            finish(0, result)
        } catch (failure: Throwable) {
            result.putString("stream", "FAIL COUI feature parity: $failure")
            finish(1, result)
        }
    }
    private suspend fun runChecks() {
        NativeStore.setBackgroundEnabled(targetContext, false)
        MonitorService.stop(targetContext)
        MonitorScheduler.cancel(targetContext)
        // 只在隔离包私有目录构造本机账号，验证离线重建不会清掉已验证的原生路由。
        val storage = CouiAccountStorage(targetContext)
        storage.save(CouiAccountStorage.Snapshot(listOf(viewer, owner), viewer.id, a.vin))
        NativeStore.updateSessionV2(targetContext, JSONObject().put("accountId", viewer.id).put("token", viewer.token)
            .put("uid", viewer.userid).put("vin", a.vin).put("name", a.name).put("vehicles", JSONArray()
                .put(JSONObject().put("vin", a.vin).put("name", a.name).put("accountId", owner.id).put("token", owner.token).put("uid", owner.userid))))
        val nativeBefore = NativeStore.snapshot(targetContext)
        val offline = CouiRepository(targetContext, CouiTransport { CouiReply(code = "OFFLINE") })
        offline.initialize()
        verify(offline.state.value.vehicle?.vin == a.vin, "离线冷启动恢复已验证车辆")
        verify(storage.load().selectedVin == a.vin, "离线列表失败不得把持久选车写成空值")
        verify(NativeStore.snapshot(targetContext).vehicleReady() && NativeStore.snapshot(targetContext).vehicleEpoch == nativeBefore.vehicleEpoch,
            "离线初始化不能撤销原生路由或推进车辆代次")
        verify(offline.call("set_low_power_phone_remind", body = reminder()).code == "ROUTE_UNAVAILABLE", "缓存路由未重新核验前禁止云写")
        verify(restoreCouiRoutes(targetContext, listOf(viewer, owner.copy(token = "fixture_new_owner_token"))).isEmpty(), "旧token路由不能借同ID复活")
        offline.importMigration(CouiMigrationPlan(listOf(viewer, owner), viewer.id, a.vin,
            emptyList(), JSONObject(), JSONObject(), null, true))
        verify(offline.state.value.vehicle?.vin == a.vin && NativeStore.snapshot(targetContext).vehicleReady() && storage.load().selectedVin == a.vin,
            "离线重复导入账号保留匹配凭据的既有车辆路由与持久选车")
        offline.removeAccount(owner.id)
        verify(!NativeStore.snapshot(targetContext).vehicleReady(), "显式删除属主仍须撤销缓存路由")
        coroutineScope {
            var completed = false
            val task = launch {
                val caller = currentCoroutineContext()[Job]!!
                try {
                    commitCouiState {
                        storage.save(CouiAccountStorage.Snapshot(listOf(viewer), viewer.id, b.vin))
                        caller.cancel()
                        withContext(Dispatchers.IO) { check(storage.load().selectedVin == b.vin) }
                        completed = true
                    }
                } catch (_: CancellationException) { }
            }
            task.join()
            verify(completed && storage.load().selectedVin == b.vin, "落盘后调用方取消仍完成有限内存/原生提交阶段")
            var entered = false
            val cancelled = launch {
                currentCoroutineContext()[Job]!!.cancel()
                try { commitCouiState { entered = true } } catch (_: CancellationException) { }
            }
            cancelled.join()
            verify(!entered, "提交开始前的取消不能落盘")
        }
        verify(NearbyVehicle.address("ab-cd-ef-12-34-56") == "AB:CD:EF:12:34:56", "附近扫描MAC规范化")
        verify(NearbyVehicle.address("00:00:00:00:00:00").isEmpty() && NearbyVehicle.address("FF:FF:FF:FF:FF:FF").isEmpty(), "无效广播地址不得扫描")
        verify(NearbyVehicle.broadcastName("ZEEHO-AB1234") == "ZEEHO-AB1234" && NearbyVehicle.broadcastName("other-device").isEmpty(), "附近扫描只匹配本车已知广播名")
        NativeStore.updateSessionV2(targetContext, JSONObject().put("accountId", viewer.id).put("token", viewer.token)
            .put("uid", viewer.userid).put("vin", a.vin).put("name", a.name).put("vehicles", JSONArray()
                .put(JSONObject().put("vin", a.vin).put("name", a.name).put("accountId", owner.id).put("token", owner.token).put("uid", owner.userid))))
        val source = java.io.File(targetContext.cacheDir, "widget-fixture.png")
        val bitmap = android.graphics.Bitmap.createBitmap(840, 560, android.graphics.Bitmap.Config.ARGB_8888)
        source.outputStream().use { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        try {
            verify(CouiVehicleArtStore.save(targetContext, a.vin, false, android.net.Uri.fromFile(source), "fixture.png") != null, "小组件投影使用实际本机图片保存链")
            CouiVehicleStyle.write(targetContext, a.vin, CouiVehicleStyle.Choice(channel = CouiVehicleStyle.Channel.Pic, kind = CouiVehicleStyle.Kind.Custom))
            syncCouiWidgetCar(targetContext, state())
            val thumbnail = WidgetCar.load(targetContext, a.vin)
            verify(thumbnail != null && thumbnail.width <= 420 && thumbnail.height <= 280, "实际WidgetCar链得到有界缩略图")
            CouiVehicleStyle.clear(targetContext, a.vin)
            syncCouiWidgetCar(targetContext, state())
            verify(WidgetCar.load(targetContext, a.vin) == null, "恢复官方立绘时清除小组件自定义投影")
        } finally { source.delete(); CouiVehicleArtStore.clear(targetContext, a.vin, false); CouiVehicleStyle.clear(targetContext, a.vin) }
        val sent = mutableListOf<CouiApi.Request>()
        val transport = CouiTransport { request -> sent += request; CouiReply(ok = true, code = "10000", data = JSONObject()) }
        val repository = repository(transport)
        val phone = CouiEndpoints.byId.getValue("set_low_power_phone_remind")
        verify(phone.method == "POST" && phone.path.endsWith("/vehicleSet/lowPowerPhoneReminder"), "电话提醒必须走抓包确认的 POST")
        verify(phone.id in CouiRepository.SIDE_EFFECT_ENDPOINTS, "电话提醒必须登记为副作用")
        repository.call("charge_power_options")
        verify(sent.last().query == mapOf("flag" to "0", "vinNo" to a.vin), "功率选项必须按当前 VIN 查询")
        verify(sent.last().token == owner.token, "共享车辆必须使用属主而非当前账号凭据")
        for (id in listOf("car_share_save", "car_share_cancel", "nfc_rename", "wallpaper_bt_report")) {
            verify(id in CouiRepository.SIDE_EFFECT_ENDPOINTS, "新增副作用端点完整登记：$id")
        }
        repository.call("car_share_cancel", mapOf("sharePhone" to "13800138000", "sharedUserId" to "fixture_recipient"))
        verify(sent.last().endpoint.method == "DELETE" && sent.last().path.endsWith("/carShare/" + a.vin) &&
            sent.last().query == mapOf("sharePhone" to "13800138000", "sharedUserId" to "fixture_recipient") && sent.last().token == owner.token,
            "永久分享取消同时发送两个标识并使用属主凭据")
        val beforeMissingShare = sent.size
        verify(!repository.call("car_share_cancel", mapOf("sharePhone" to "13800138000")).ok && sent.size == beforeMissingShare, "缺失分享标识不得发请求")
        repository.call("nfc_write_status")
        verify(sent.last().endpoint.method == "GET" && sent.last().query == mapOf("vinNo" to a.vin) && sent.last().token == owner.token,
            "NFC状态轮询按VIN与属主路由")
        repository.call("nfc_rename", body = JSONObject().put("vinNo", a.vin).put("nfcId", "fixture_card").put("nfcName", "卡片1"))
        verify(sent.last().endpoint.method == "POST" && sent.last().path.endsWith("/nfc/rename"), "NFC命名使用最终确认接口")
        repository.call("wallpaper_bt_report", body = JSONObject().put("jobId", "fixture_job").put("success", true))
        verify(sent.last().endpoint.method == "POST" && sent.last().path.endsWith("/wallpaper/bluetooth/report") && sent.last().token == owner.token,
            "壁纸回执按属主发送真实POST")
        val accepted = repository.call(phone.id, body = reminder())
        verify(accepted.ok && sent.last().token == owner.token && sent.last().body!!.getInt("lowPowerPhoneReminder") == 1, "电话提醒通过真实仓库发送")
        var before = sent.size
        verify(!repository.call(phone.id, body = reminder(b.vin)).ok && sent.size == before, "错误 VIN 不能到网络层")
        verify(!repository.call(phone.id, body = reminder().put("lowPowerPhoneReminder", 1.5)).ok && sent.size == before, "提醒开关不得把小数截成整数")
        verify(!repository.call(phone.id, body = reminder().put("lowPowerPhoneReminderStartTime", "25:60:00")).ok && sent.size == before, "无效时间在发送前拒绝")
        verify(!repository.call(phone.id, body = reminder().apply { remove("vinNo") }).ok && sent.size == before, "缺失 VIN 不得发送")
        verify(repository.call(phone.id).code == "BODY_REQUIRED" && sent.size == before, "缺失请求体不得发送")
        verify(repository.call("set_charge_power", body = JSONObject().put("vcu", a.vin)).code == "UNVERIFIED_WRITE" && sent.size == before, "旧猜测充电路径继续禁用")
        repository.call("set_property", body = JSONObject().put("commond", "45").put("commondParam", "1200")
            .put("relatedFunctions", JSONObject.NULL).put("vcu", a.vin).put("version", ""))
        verify(sent.last().endpoint.method == "PUT" && sent.last().body!!.optString("commondParam") == "1200" && sent.last().body!!.optString("version") == "", "充电瓦数写入保留 PUT 与空 version")
        for (command in listOf("38", "109", "161", "180", "181")) {
            val response = repository.saveSetting(command, "1")
            verify(response.ok && sent.last().body?.optString("commond") == command, "新增抓包开关指令可通过仓库：$command")
        }
        before = sent.size
        verify(!repository.saveSetting("161", "2").ok && sent.size == before, "氮气开关范围外不得发送")
        verify(!repository.saveSetting("999999", "1").ok && sent.size == before, "未登记指令不得发送")
        fun property(command: String, parameter: String) = JSONObject().put("commond", command).put("commondParam", parameter)
            .put("relatedFunctions", JSONObject.NULL).put("vcu", a.vin).put("version", "v2")
        for ((command, parameter) in listOf("91" to "2", "92" to "0", "69" to "30", "999999" to "1")) {
            val count = sent.size
            verify(!repository.call("set_property", body = property(command, parameter)).ok && sent.size == count,
                "真实call路径拒绝错误指令或参数：$command/$parameter")
        }
        val shared = repository(transport)
        flow(shared).value = state().copy(vehicles = listOf(a.copy(raw = JSONObject().put("sharedFlag", "1")), b))
        var count = sent.size
        verify(shared.call("car_share_cancel", mapOf("sharePhone" to "13800138000", "sharedUserId" to "fixture_recipient")).code == "SHARED_READONLY" && sent.size == count,
            "目录入口不能绕过共享车分享管理只读限制")
        verify(shared.call("set_property", body = property("91", "0")).code == "SHARED_READONLY" && sent.size == count,
            "共享车不得进入NFC学习")
        verify(shared.call("set_property", body = property("92", "1")).code == "SHARED_READONLY" && sent.size == count,
            "共享车不得删除NFC卡")
        verify(shared.call("set_property", body = property("91", "1")).ok && sent.size == count + 1,
            "共享标记改变后仍允许同身份退出NFC学习")
        count = sent.size
        verify(repository.saveSetting("32", "1", isCurrent = { false }).code == "STALE" && sent.size == count,
            "通用设置入口同样在捕获锁内复核确认身份")
        val rejected = repository(CouiTransport { CouiReply(ok = true, data = false) })
        verify(!rejected.call(phone.id, body = reminder()).ok, "data=false不能冒充电话提醒受理成功")
        before = sent.size
        val empty = repository(transport)
        flow(empty).value = CouiState()
        verify(empty.call(phone.id, body = reminder()).code == "NO_ACCOUNT" && sent.size == before, "空账号不能发送电话提醒")
        val denied = repository(transport)
        @Suppress("UNCHECKED_CAST")
        val routes = CouiRepository::class.java.getDeclaredField("unavailableRoutes").apply { isAccessible = true }.get(denied) as MutableSet<String>
        routes += owner.id
        val countBeforeCleanup = sent.size
        verify(denied.call("set_property", body = property("91", "1")).ok && sent.size == countBeforeCleanup + 1,
            "列表暂不可达时同身份仍可执行幂等退出学习收尾")
        before = sent.size
        verify(denied.call(phone.id, body = reminder()).code == "ROUTE_UNAVAILABLE" && sent.size == before, "属主路由失效时新写接口同样拒绝")
        val invalid = repository(CouiTransport { CouiReply(auth = true, code = "401") })
        invalid.call("charge_power_options")
        verify(invalid.call(phone.id, body = reminder()).code == "AUTH_REQUIRED", "凭据失效后不得发新写接口")
        coroutineScope {
            val queued = repository(transport)
            val mutex = CouiRepository::class.java.getDeclaredField("mutex").apply { isAccessible = true }.get(queued) as kotlinx.coroutines.sync.Mutex
            mutex.lock()
            val count = sent.size
            val pending = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                queued.call(phone.id, body = reminder(), isCurrent = { queued.state.value.vehicle?.ownerAccountId == owner.id })
            }
            flow(queued).value = state().copy(vehicles = listOf(a.copy(ownerAccountId = viewer.id), b))
            mutex.unlock()
            verify(pending.await().code == "STALE" && sent.size == count, "等待仓库锁时同VIN换属主，确认不能借新属主token发出")
        }
        coroutineScope {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val delayed = repository(CouiTransport { entered.complete(Unit); release.await(); CouiReply(ok = true, code = "10000", data = JSONArray().put(JSONObject().put("key", "900").put("value", "3"))) })
            val pending = async { delayed.call("charge_power_options") }
            entered.await()
            flow(delayed).value = state().copy(selectedVin = b.vin)
            release.complete(Unit)
            verify(pending.await().code == "STALE", "换车后丢弃迟到档位响应")
            verify("charge_power_options" !in delayed.state.value.responses, "旧车选项不能写入新车快照")
        }
        coroutineScope {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val delayed = repository(CouiTransport { entered.complete(Unit); release.await(); CouiReply(ok = true, code = "10000") })
            val pending = async { delayed.call(phone.id, body = reminder()) }
            entered.await()
            flow(delayed).value = state().copy(vehicles = listOf(a.copy(ownerAccountId = viewer.id), b))
            release.complete(Unit)
            verify(pending.await().code == "STALE", "同 VIN 变更属主也必须丢弃旧写回执")
        }
    }
}
