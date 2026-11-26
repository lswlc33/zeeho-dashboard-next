package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.*

private val original = CouiAccessIdentity("active", "active-token", "active-uid", "owner", "owner-token", "owner-uid", "VIN-A", 5, 7)
private val shared = CouiPermanentShare("share-record", "13812345678", "recipient", "User", false, true, true, 19.0)
private val shareRows = listOf(mapOf("id" to shared.id, "sharePhone" to shared.phone, "shareUserId" to shared.userId,
    "positioning" to "0", "rideHistory" to "1", "abnormalRideStatus" to "1", "scalingRatio" to 19))
private val card = CouiNfcKey("cloud-record-812", "2", "Key", "2026-11-26")
private val cardRows = listOf(mapOf("id" to card.id, "nfcNo" to card.slot, "nfcName" to card.name))
private fun ok(data: Any? = null) = CouiAccessReply(true, data)
private fun CouiAccessRequest.command() = body?.get("commond")?.let { "$it/" + body["commondParam"] }
private class Fixture {
    var identity: CouiAccessIdentity? = original
    val sent = mutableListOf<CouiAccessRequest>()
    var reply: suspend (CouiAccessRequest) -> CouiAccessReply = { request -> when (request.endpoint) {
        "car_share_list" -> ok(shareRows)
        "nfc_list" -> ok(cardRows)
        "nfc_write_status" -> ok(mapOf("status" to 0, "nfcId" to "new-id", "nfcNo" to "3", "errCode" to 0))
        else -> ok()
    } }
    val session = CouiAccessSession(original, { identity }) { request -> sent += request; reply(request) }
    val shares = CouiVehicleShareAccess(session)
    fun nfc(timeout: Long = 1000, cleanup: Long = 200) = CouiNfcAccess(session, pollMs = 1, timeoutMs = timeout, cleanupTimeoutMs = cleanup)
}
private suspend fun failure(expected: CouiAccessProblem, block: suspend () -> Unit) {
    try { block(); error("Expected $expected") } catch (actual: CouiAccessFailure) {
        check(actual.problem == expected) { actual.problem.toString() + ", expected " + expected }
    }
}

fun main() = runBlocking {
    var count = 0
    suspend fun test(name: String, block: suspend () -> Unit) { block(); count++; println("PASS $name") }
    test("手机号只脱敏 11 位数字") {
        check(couiMaskSharePhone(" 13812345678 ") == "138****5678"); check(couiMaskSharePhone("1234") == "1234")
    }
    test("分享头像取各自记录的userAvatar且不混用当前账号") {
        val f = Fixture()
        f.reply = { ok(listOf(shareRows.single() + mapOf("userAvatar" to "https://example.test/a.png"),
            shareRows.single() + mapOf("id" to "other", "userAvatar" to ""))) }
        val rows = f.shares.load()
        check(rows[0].avatar == "https://example.test/a.png" && rows[1].avatar.isEmpty())
    }
    test("分享保存完整永久 payload 并以回读权限为准") {
        val f = Fixture(); val result = f.shares.save(shared.copy(positioning = true))
        check(!result.single().positioning && result.single().rideHistory)
        check(f.sent.map { it.endpoint } == listOf("car_share_save", "car_share_list"))
        val body = f.sent.first().body!!
        check(body["shareType"] == "permanent" && body["positioning"] == "1" && body["vinNo"] == original.vin)
        check(body["abnormalRideStatus"] == "1" && body["scalingRatio"] == 19.0 && body["qrCodeInfo"] == null)
        check(body["allowUnregistered"] == true && body["id"] == shared.id && body.keys == setOf("abnormalRideRule", "abnormalRideStatus", "addrPosition", "allowUnregistered", "beforeSetUserFlag", "carUserId", "eco", "endTime", "endTimestamp", "firstClaimType", "id", "isOrNotContinue", "naturalMode", "nickName", "phone", "positioning", "qrCodeInfo", "radius", "recordExpireTime", "registerStatus", "registered", "remainingTime", "residualSeconds", "rideHistory", "rideRangeName", "rideRangeRule", "rideRangeStatus", "rideTimeFrom", "rideTimeTo", "scalingRatio", "shareEndDate", "shareHours", "shareMode", "shareName", "sharePhone", "shareStartDate", "shareType", "shareUserId", "shareUserNickName", "sport", "status", "useDays", "userAvatar", "userName", "userPhone", "vehicleName", "vinNo"))
    }
    test("取消分享同时发送电话和接收用户标识") {
        val f = Fixture(); f.shares.cancel(shared)
        check(f.sent.first().query == mapOf("sharePhone" to shared.phone, "sharedUserId" to shared.userId, "vin" to original.vin))
        check(f.sent.last().endpoint == "car_share_list")
    }
    test("无分享标识和无效手机号不发送") {
        val f = Fixture()
        failure(CouiAccessProblem.MissingShareIdentity) { f.shares.cancel(shared.copy(userId = "")) }
        failure(CouiAccessProblem.InvalidPhone) { f.shares.save(shared.copy(phone = "123")) }; check(f.sent.isEmpty())
    }
    test("列表异常不冒充空列表") {
        val f = Fixture(); f.reply = { ok(mapOf("unexpected" to emptyList<Any>())) }
        failure(CouiAccessProblem.InvalidData) { f.shares.load() }; failure(CouiAccessProblem.InvalidData) { f.nfc().load() }
    }
    test("分享保存后回读失败不报告成功") {
        val f = Fixture(); f.reply = { if (it.endpoint == "car_share_list") CouiAccessReply(false) else ok() }
        failure(CouiAccessProblem.Request) { f.shares.save(shared) }
    }
    test("每个身份维度与代次变更都阻止副作用") {
        val identities = listOf(original.copy(accountId = "x"), original.copy(accountToken = "x"), original.copy(accountUserId = "x"),
            original.copy(ownerId = "x"), original.copy(ownerToken = "x"), original.copy(ownerUserId = "x"), original.copy(vin = "x"),
            original.copy(accountEpoch = 6), original.copy(vehicleEpoch = 8), null)
        for (identity in identities) {
            val f = Fixture(); f.identity = identity
            failure(CouiAccessProblem.Stale) { f.shares.save(shared) }; check(f.sent.isEmpty())
        }
    }
    test("保存迟到回执阻止回读") {
        val f = Fixture(); f.reply = { f.identity = original.copy(vehicleEpoch = 9); ok() }
        failure(CouiAccessProblem.Stale) { f.shares.save(shared) }; check(f.sent.size == 1)
    }
    test("页面退休后普通请求被拒绝") {
        val f = Fixture(); f.session.retire()
        failure(CouiAccessProblem.Stale) { f.shares.load() }; check(f.sent.isEmpty())
    }
    test("学习成功严格先退出再命名且允许数值零错误码") {
        val f = Fixture(); val stages = mutableListOf<CouiNfcStage>(); var polls = 0
        val previous = f.reply; f.reply = { if (it.endpoint == "nfc_write_status" && polls++ == 0) ok(mapOf("status" to 2)) else previous(it) }
        val nfc = f.nfc(); check(nfc.learn({ "NFC$it" }, { stages += it }).named)
        check(f.sent.map { it.command() ?: it.endpoint } == listOf("91/0", "nfc_write_status", "nfc_write_status", "91/1", "nfc_rename"))
        check(f.sent.last().body == mapOf("nfcId" to "new-id", "nfcName" to "NFC3", "vinNo" to original.vin))
        check(stages == listOf(CouiNfcStage.Starting, CouiNfcStage.Waiting, CouiNfcStage.Stopping, CouiNfcStage.Naming, CouiNfcStage.Idle))
        check(!nfc.needsCleanup)
    }
    test("删除用 nfcNo 而非云端记录 id") {
        val f = Fixture(); f.nfc().remove(card)
        check(f.sent.first().command() == "92/2" && f.sent.last().endpoint == "nfc_list")
        failure(CouiAccessProblem.MissingSlot) { f.nfc().remove(card.copy(slot = "")) }
    }
    test("改名使用云端 id 并回读") {
        val f = Fixture(); f.nfc().rename(card, " New name ")
        check(f.sent.first().body?.get("nfcId") == card.id && f.sent.first().body?.get("nfcName") == "New name")
        check(f.sent.last().endpoint == "nfc_list"); failure(CouiAccessProblem.InvalidName) { f.nfc().rename(card, " ") }
    }
    test("车机明确失败退出且不命名") {
        val f = Fixture(); f.reply = { if (it.endpoint == "nfc_write_status") ok(mapOf("status" to 1, "errCode" to 11, "errMsg" to "exists")) else ok() }
        failure(CouiAccessProblem.LearnFailed) { f.nfc().learn({ "name" }, {}) }
        check(f.sent.last().command() == "91/1" && f.sent.none { it.endpoint == "nfc_rename" })
    }
    test("成功状态缺 id 拒绝并退出") {
        val f = Fixture(); f.reply = { if (it.endpoint == "nfc_write_status") ok(mapOf("status" to 0)) else ok() }
        failure(CouiAccessProblem.InvalidData) { f.nfc().learn({ "name" }, {}) }; check(f.sent.last().command() == "91/1")
    }
    test("进入学习失败仍安排退出") {
        val f = Fixture(); f.reply = { if (it.command() == "91/0") CouiAccessReply(false) else ok() }
        failure(CouiAccessProblem.Request) { f.nfc().learn({ "name" }, {}) }
        check(f.sent.map { it.command() } == listOf("91/0", "91/1"))
    }
    test("超时必须退出") {
        val f = Fixture(); f.reply = { if (it.endpoint == "nfc_write_status") ok(mapOf("status" to 2)) else ok() }
        val nfc = f.nfc(timeout = 25); failure(CouiAccessProblem.LearnTimeout) { nfc.learn({ "name" }, {}) }
        check(f.sent.last().command() == "91/1" && !nfc.needsCleanup)
    }
    test("取消等待时 NonCancellable 收尾") {
        val f = Fixture(); val waiting = CompletableDeferred<Unit>()
        f.reply = { if (it.endpoint == "nfc_write_status") { waiting.complete(Unit); delay(10_000); ok() } else ok() }
        val nfc = f.nfc(); val job = launch { nfc.learn({ "name" }, {}) }; waiting.await(); job.cancelAndJoin()
        check(f.sent.last().command() == "91/1" && !nfc.needsCleanup)
    }
    test("进入请求回执丢失及离页仍用原身份退出") {
        val f = Fixture(); val entering = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        f.reply = { if (it.command() == "91/0") withContext(NonCancellable) { entering.complete(Unit); release.await(); ok() } else ok() }
        val nfc = f.nfc(); val job = launch { nfc.learn({ "name" }, {}) }
        entering.await(); f.session.retire(); job.cancel(); release.complete(Unit); job.join()
        check(f.sent.map { it.command() } == listOf("91/0", "91/1"))
    }
    test("中途切车不以新身份发送退出或命名") {
        val f = Fixture(); f.reply = { if (it.endpoint == "nfc_write_status") f.identity = original.copy(vin = "VIN-B"); ok(mapOf("status" to 0,"nfcId" to "new")) }
        val nfc = f.nfc(); failure(CouiAccessProblem.Stale) { nfc.learn({ "name" }, {}) }
        check(f.sent.map { it.command() ?: it.endpoint } == listOf("91/0", "nfc_write_status")); check(nfc.needsCleanup)
    }
    test("退出失败重试并阻止命名") {
        val f = Fixture(); val previous = f.reply; var reject = true
        f.reply = { if (it.command() == "91/1" && reject) CouiAccessReply(false) else previous(it) }
        val nfc = f.nfc(); failure(CouiAccessProblem.ExitFailed) { nfc.learn({ "name" }, {}) }
        check(f.sent.count { it.command() == "91/1" } == 2 && f.sent.none { it.endpoint == "nfc_rename" })
        check(nfc.needsCleanup); reject = false; check(nfc.stopLearning() && !nfc.needsCleanup)
    }
    test("退出超时有界并保留清理责任") {
        val f = Fixture(); val previous = f.reply
        f.reply = { if (it.command() == "91/1") { delay(10_000); ok() } else previous(it) }
        val nfc = f.nfc(cleanup = 20); failure(CouiAccessProblem.ExitFailed) { nfc.learn({ "name" }, {}) }; check(nfc.needsCleanup)
    }
    test("命名失败不假报卡片写入失败") {
        val f = Fixture(); val previous = f.reply; f.reply = { if (it.endpoint == "nfc_rename") CouiAccessReply(false) else previous(it) }
        check(!f.nfc().learn({ "name" }, {}).named)
    }
    test("退出时并发清理只发送一次已确认退出") {
        val f = Fixture(); val waiting = CompletableDeferred<Unit>(); val previous = f.reply
        f.reply = { if (it.endpoint == "nfc_write_status") { waiting.complete(Unit); delay(10_000); ok() }
            else { if (it.command() == "91/1") delay(5); previous(it) } }
        val nfc = f.nfc(); val job = launch { nfc.learn({ "name" }, {}) }; waiting.await(); f.session.retire(); job.cancel()
        val cleanup = async { nfc.stopLearning() }; job.join(); check(cleanup.await()); check(f.sent.count { it.command() == "91/1" } == 1)
    }
    test("cleanup 旁路只能执行同 VIN 的 91/1") {
        val f = Fixture(); f.session.retire()
        failure(CouiAccessProblem.Stale) { f.session.call(CouiAccessRequest("nfc_rename"), cleanup = true) }
        failure(CouiAccessProblem.Stale) { f.session.call(CouiAccessRequest("set_property", body = mapOf("commond" to "91", "commondParam" to "1", "vcu" to "VIN-B")), cleanup = true) }
        check(f.sent.isEmpty())
    }
    test("分享与 NFC 列表迟到回执均丢弃") {
        val f = Fixture(); val previous = f.reply
        f.reply = { val result = previous(it); f.identity = original.copy(accountEpoch = 99); result }
        failure(CouiAccessProblem.Stale) { f.shares.load() }
        f.identity = original
        failure(CouiAccessProblem.Stale) { f.nfc().load() }
    }
    test("同 VIN 属主切换后的改名与删除回执均不能触发回读") {
        for (rename in listOf(true, false)) {
            val f = Fixture(); f.reply = { f.identity = original.copy(ownerId = "other-owner"); ok() }
            failure(CouiAccessProblem.Stale) {
                if (rename) f.nfc().rename(card, "next") else f.nfc().remove(card)
            }
            check(f.sent.size == 1)
        }
    }
    test("退出学习回执期间切身份不会继续命名") {
        val f = Fixture(); val previous = f.reply
        f.reply = { val result = previous(it); if (it.command() == "91/1") f.identity = original.copy(accountEpoch = 99); result }
        failure(CouiAccessProblem.Stale) { f.nfc().learn({ "name" }, {}) }
        check(f.sent.none { it.endpoint == "nfc_rename" })
    }
    test("命名回执期间切身份不报告成功") {
        val f = Fixture(); val previous = f.reply
        f.reply = { val result = previous(it); if (it.endpoint == "nfc_rename") f.identity = original.copy(ownerToken = "refreshed"); result }
        failure(CouiAccessProblem.Stale) { f.nfc().learn({ "name" }, {}) }
    }
    test("分享保存data=false不触发回读") {
        val f = Fixture(); f.reply = { ok(false) }
        failure(CouiAccessProblem.Request) { f.shares.save(shared) }
        check(f.sent.map { it.endpoint } == listOf("car_share_save"))
    }
    test("取消分享data=false不报告成功或继续回读") {
        val f = Fixture(); f.reply = { ok(false) }
        failure(CouiAccessProblem.Request) { f.shares.cancel(shared) }
        check(f.sent.map { it.endpoint } == listOf("car_share_cancel"))
    }
    test("改名和删除data=false各自中止流程") {
        for (rename in listOf(true, false)) {
            val f = Fixture(); f.reply = { ok(false) }
            failure(CouiAccessProblem.Request) {
                if (rename) f.nfc().rename(card, "next") else f.nfc().remove(card)
            }
            check(f.sent.size == 1 && f.sent.none { it.endpoint == "nfc_list" })
        }
    }
    test("列表data=false按明确拒绝处理") {
        val f = Fixture(); f.reply = { ok(false) }
        failure(CouiAccessProblem.Request) { f.shares.load() }
        failure(CouiAccessProblem.Request) { f.nfc().load() }
    }
    test("进入学习data=false必须中止轮询并收尾") {
        val f = Fixture(); f.reply = { if (it.command() == "91/0") ok(false) else ok(true) }
        val nfc = f.nfc()
        failure(CouiAccessProblem.Request) { nfc.learn({ "name" }, {}) }
        check(f.sent.map { it.command() } == listOf("91/0", "91/1") && !nfc.needsCleanup)
    }
    test("轮询data=false中止学习并退出") {
        val f = Fixture(); f.reply = { if (it.endpoint == "nfc_write_status") ok(false) else ok() }
        failure(CouiAccessProblem.Request) { f.nfc().learn({ "name" }, {}) }
        check(f.sent.map { it.command() ?: it.endpoint } == listOf("91/0", "nfc_write_status", "91/1"))
    }
    test("退出学习data=false不可清掉清理责任或继续命名") {
        val f = Fixture(); val previous = f.reply; var rejected = true
        f.reply = { if (it.command() == "91/1" && rejected) ok(false) else previous(it) }
        val nfc = f.nfc()
        failure(CouiAccessProblem.ExitFailed) { nfc.learn({ "name" }, {}) }
        check(nfc.needsCleanup && f.sent.count { it.command() == "91/1" } == 2)
        check(f.sent.none { it.endpoint == "nfc_rename" })
        rejected = false
        check(nfc.stopLearning() && !nfc.needsCleanup)
    }
    test("退出首次data=false第二次确认后才允许命名") {
        val f = Fixture(); val previous = f.reply; var exits = 0
        f.reply = { if (it.command() == "91/1" && exits++ == 0) ok(false) else previous(it) }
        val nfc = f.nfc(); check(nfc.learn({ "name" }, {}).named)
        check(f.sent.map { it.command() ?: it.endpoint } == listOf("91/0", "nfc_write_status", "91/1", "91/1", "nfc_rename"))
        check(!nfc.needsCleanup)
    }
    test("写入后命名data=false必须返回未命名") {
        val f = Fixture(); val previous = f.reply
        f.reply = { if (it.endpoint == "nfc_rename") ok(false) else previous(it) }
        val nfc = f.nfc(); check(!nfc.learn({ "name" }, {}).named && !nfc.needsCleanup)
    }
    test("取消时退出data=false仍保留清理责任") {
        val f = Fixture(); val waiting = CompletableDeferred<Unit>()
        f.reply = { when {
            it.endpoint == "nfc_write_status" -> { waiting.complete(Unit); delay(10_000); ok() }
            it.command() == "91/1" -> ok(false)
            else -> ok()
        } }
        val nfc = f.nfc(); val job = launch { nfc.learn({ "name" }, {}) }
        waiting.await(); job.cancelAndJoin()
        check(nfc.needsCleanup && f.sent.count { it.command() == "91/1" } == 2)
    }
    test("超时时退出data=false仍保留清理责任") {
        val f = Fixture(); f.reply = { when {
            it.endpoint == "nfc_write_status" -> ok(mapOf("status" to 2))
            it.command() == "91/1" -> ok(false)
            else -> ok()
        } }
        val nfc = f.nfc(timeout = 25)
        failure(CouiAccessProblem.LearnTimeout) { nfc.learn({ "name" }, {}) }
        check(nfc.needsCleanup && f.sent.count { it.command() == "91/1" } == 2)
    }
    test("HTTP取消发生在连接登记前也不能继续发送写请求") {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val finished = java.util.concurrent.CountDownLatch(1)
        val pause = java.util.concurrent.atomic.AtomicBoolean(false)
        val sent = java.util.concurrent.atomic.AtomicInteger()
        java.net.URL.setURLStreamHandlerFactory { protocol ->
            if (protocol != "https") null else object : java.net.URLStreamHandler() {
                override fun openConnection(url: java.net.URL): java.net.URLConnection {
                    val waiting = pause.get()
                    if (waiting) {
                        entered.countDown()
                        // 模拟不响应中断的连接创建；取消必须独立于 Future.interrupt 生效。
                        var released = false
                        while (!released) try { released = release.await(5, java.util.concurrent.TimeUnit.SECONDS); check(released) }
                        catch (_: InterruptedException) { }
                    }
                    return object : java.net.HttpURLConnection(url) {
                        override fun connect() { }
                        override fun disconnect() { if (waiting) finished.countDown() }
                        override fun usingProxy() = false
                        override fun getOutputStream(): java.io.OutputStream { sent.incrementAndGet(); return java.io.ByteArrayOutputStream() }
                        override fun getResponseCode() = 200
                        override fun getInputStream(): java.io.InputStream = java.io.ByteArrayInputStream("{\"code\":10000,\"data\":true}".toByteArray())
                    }
                }
            }
        }
        val endpoint = CouiEndpoints.byId.getValue("set_property")
        val request = CouiApi.Request(endpoint, endpoint.path, emptyMap(), "fixture-access-token", org.json.JSONObject().put("vcu", "VIN-A"))
        val api = CouiApi()
        val reply = api.execute(request)
        check(reply.ok && reply.data == true && reply.requestAt > 0 && reply.receivedAt >= reply.requestAt)
        check(sent.get() == 1)
        pause.set(true)
        val job = launch(Dispatchers.Default) { api.execute(request) }
        try {
            check(withContext(Dispatchers.IO) { entered.await(5, java.util.concurrent.TimeUnit.SECONDS) })
            job.cancelAndJoin()
        } finally { release.countDown() }
        check(withContext(Dispatchers.IO) { finished.await(5, java.util.concurrent.TimeUnit.SECONDS) })
        check(sent.get() == 1) { "取消后仍新发起了HTTP写请求" }
    }
    println("$count access parity contracts passed")
}
