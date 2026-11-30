package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

// 所有身份、VIN 和长数字传感器 ID 均为合成值。仅 FakeHost 提供回执，不连接账号/车辆/网络。
private const val SYNTHETIC_VIN = "SYNTHETIC-VIN"
private const val SYNTHETIC_FRONT = "900719925474099312345678901"
private const val SYNTHETIC_REAR = "900719925474099312345678902"
private val front = CouiTirePressurePolicy.Sensor(SYNTHETIC_FRONT, 1)
private val rear = CouiTirePressurePolicy.Sensor(SYNTHETIC_REAR, 2)
private val identity = CouiTireSpeedPolicy.EditIdentity(7, 9,
    CouiTireSpeedPolicy.AccountIdentity("SYNTHETIC-ACCOUNT", "SYNTHETIC-TOKEN", "SYNTHETIC-USER"),
    CouiTireSpeedPolicy.AccountIdentity("SYNTHETIC-OWNER", "SYNTHETIC-OWNER-TOKEN", "SYNTHETIC-OWNER-USER"),
    SYNTHETIC_VIN, false, false)
private fun ok(data: Any?): CouiReply = CouiReply(ok = true, code = "10000", data = data)
private fun copy(row: JSONObject) = JSONObject(row.toString())
private fun row(sensor: CouiTirePressurePolicy.Sensor, low: Double = 1.9, high: Double = 2.8): JSONObject = JSONObject()
    .put("sensorId", sensor.id).put("sensorPosition", sensor.position).put("vinNo", SYNTHETIC_VIN)
    .put("safePressureMin", low).put("safePressureMax", high).put("safePressOptionalRange", JSONArray().put(1.5).put(3.0))
private fun monitoring(): JSONObject = JSONObject().put("vinNo", SYNTHETIC_VIN).put("realTimeData", JSONArray()
    .put(JSONObject().put("sensorId", rear.id).put("sensorPosition", 2))
    .put(JSONObject().put("sensorId", front.id).put("sensorPosition", 1)))
private data class Request(val id: String, val sensorId: String, val body: JSONObject?)
private class FakeHost : CouiTirePressureService.Host {
    var now = identity
    var monitor = monitoring()
    val rows = linkedMapOf(front.id to row(front), rear.id to row(rear))
    val requests = ArrayList<Request>()
    val posts get() = requests.filter { it.id == "set_tire_sensor_setting" }
    var pauses = 0
    var onCall: suspend (Request) -> CouiReply? = { null }
    var onPause: suspend () -> Unit = {}
    var lag = 0
    var neverApply = false
    private val pending = HashMap<String, JSONObject>()
    private val remaining = HashMap<String, Int>()
    override fun identity() = now
    override suspend fun pause() { pauses++; onPause() }
    override suspend fun call(id: String, values: Map<String, String>, body: JSONObject?, isCurrent: () -> Boolean): CouiReply {
        check(isCurrent()) { "service must guard captured identity at dispatch" }
        val sensor = values["sensorId"] ?: body?.optString("sensorId").orEmpty()
        val request = Request(id, sensor, body?.let(::copy))
        requests += request
        onCall(request)?.let { return it }
        return when (id) {
            "tire_monitor" -> ok(copy(monitor))
            "tire_sensor_setting" -> {
                val target = pending[sensor]
                if (target != null && !neverApply) {
                    val left = remaining[sensor] ?: 0
                    if (left == 0) {
                        rows.getValue(sensor).put("safePressureMin", target.getString("safePressureMin").toDouble())
                            .put("safePressureMax", target.getString("safePressureMax").toDouble())
                        pending.remove(sensor)
                    } else remaining[sensor] = left - 1
                }
                rows[sensor]?.let { ok(copy(it)) } ?: CouiReply(code = "SYNTHETIC_MISSING")
            }
            "set_tire_sensor_setting" -> {
                check(body != null && body.length() == 3 && !body.has("vinNo") && !body.has("vin"))
                pending[sensor] = copy(body)
                remaining[sensor] = lag
                ok(true)
            }
            else -> error("unexpected synthetic endpoint $id")
        }
    }
}
private suspend fun FakeHost.draft(): CouiTirePressureService.Draft {
    val result = CouiTirePressureService(this).load(now)
    check(result is CouiTirePressureService.LoadResult.Loaded) { "synthetic draft must load: $result" }
    return result.draft
}
private fun desired(draft: CouiTirePressureService.Draft): Map<String, CouiTirePressurePolicy.Band> =
    draft.settings.associate { it.sensor.id to CouiTirePressurePolicy.Band(1.6, 2.9) }

fun main() = runBlocking {
    var assertions = 0
    fun expect(ok: Boolean, message: String) { assertions++; check(ok) { message } }
    fun <T> equal(actual: T, expected: T, message: String) = expect(actual == expected, "$message: $actual != $expected")
    val p = CouiTirePressurePolicy
    equal(p.sensors(monitoring(), SYNTHETIC_VIN), listOf(front, rear), "position resolves reversed array order")
    equal(p.sensorId(SYNTHETIC_FRONT), SYNTHETIC_FRONT, "large numeric string ID is lossless")
    for (bad in listOf(null, true, 12, 12.0, "", "1e3", "-1", " 12", "１２", "id"))
        equal(p.sensorId(bad), null, "sensor ID must remain a decimal string")
    for (bad in listOf(null, JSONObject(), monitoring().put("vinNo", "OTHER-SYNTHETIC-VIN"),
        monitoring().put("realTimeData", JSONArray()), monitoring().put("realTimeData", JSONArray().put(JSONObject().put("sensorId", front.id).put("sensorPosition", 1))),
        monitoring().put("realTimeData", JSONArray().put(JSONObject().put("sensorId", front.id).put("sensorPosition", 1)).put(JSONObject().put("sensorId", front.id).put("sensorPosition", 2))),
        monitoring().put("realTimeData", JSONArray().put(JSONObject().put("sensorId", front.id).put("sensorPosition", 1)).put(JSONObject().put("sensorId", rear.id).put("sensorPosition", 1)))))
        equal(p.sensors(bad, SYNTHETIC_VIN), emptyList(), "missing data, ownership, duplicate ID or position rejects whole list")
    for (badPosition in listOf("1", true, 0, 3, 1.1)) {
        val invalid = monitoring()
        invalid.getJSONArray("realTimeData").getJSONObject(1).put("sensorPosition", badPosition)
        equal(p.sensors(invalid, SYNTHETIC_VIN), emptyList(), "position is strict finite 1/2 integer")
    }
    val setting = p.setting(row(front), front, SYNTHETIC_VIN)!!
    equal(setting.band, CouiTirePressurePolicy.Band(1.9, 2.8), "cloud band parsed without default")
    for ((field, value) in listOf("vinNo" to "OTHER-SYNTHETIC-VIN", "sensorId" to rear.id,
        "sensorId" to 100, "sensorPosition" to 2, "sensorPosition" to "1", "safePressureMin" to "1.9",
        "safePressureMin" to true, "safePressureMin" to 1.4, "safePressureMax" to 3.1,
        "safePressureMin" to 2.8, "safePressureMin" to 2.9, "safePressureMin" to 1.91,
        "safePressOptionalRange" to JSONArray().put(3.0).put(1.5),
        "safePressOptionalRange" to JSONArray().put("1.5").put(3.0),
        "safePressOptionalRange" to JSONArray().put(1.5).put(3.0).put(3.1)))
        equal(p.setting(row(front).put(field, value), front, SYNTHETIC_VIN), null, "config must match sensor, VIN, position and optional range")
    for (missing in listOf("vinNo", "sensorId", "sensorPosition", "safePressureMin", "safePressureMax", "safePressOptionalRange")) {
        val invalid = row(front); invalid.remove(missing)
        equal(p.setting(invalid, front, SYNTHETIC_VIN), null, "missing config cannot use a default")
    }
    for ((low, high) in listOf(1.4 to 2.9, 1.5 to 3.1, 2.5 to 2.5, 2.8 to 1.9, 1.91 to 2.9,
        Double.NaN to 2.9, 1.6 to Double.POSITIVE_INFINITY))
        equal(p.band(setting, low, high), null, "invalid inputs never become writable bands")
    equal(p.band(setting, 1.60000002, 2.89999995), CouiTirePressurePolicy.Band(1.6, 2.9), "only slider floating noise is normalized")
    val narrower = p.setting(row(front).put("safePressOptionalRange", JSONArray().put(1.8).put(2.9)), front, SYNTHETIC_VIN)!!
    equal(p.band(narrower, 1.7, 2.8), null, "cloud optional range controls writes")
    fun post() = JSONObject().put("sensorId", front.id).put("safePressureMin", "1.6").put("safePressureMax", "2.9")
    equal(p.writeBody(setting, post())?.getString("sensorId"), SYNTHETIC_FRONT, "POST preserves long string identity")
    for ((key, value) in listOf("sensorId" to rear.id, "sensorId" to 123, "safePressureMin" to 1.6,
        "safePressureMax" to true, "safePressureMin" to "1e0", "safePressureMin" to "NaN",
        "safePressureMin" to " 1.6", "safePressureMin" to "1.60", "safePressureMin" to "1.4",
        "safePressureMax" to "3.1", "vinNo" to SYNTHETIC_VIN)) {
        val invalid = post().put(key, value)
        equal(p.writeBody(setting, invalid), null, "strict POST fields reject wrong type, arbitrary ID, extras and bounds")
        var rejected = false
        try { TireRepositoryBoundary.validate(invalid, setting) } catch (_: IllegalArgumentException) { rejected = true }
        expect(rejected, "actual repository validateBody rejects invalid sensor payload")
    }
    equal(TireRepositoryBoundary.validate(post(), setting)?.getString("sensorId"), SYNTHETIC_FRONT, "actual repository accepts verified sensor body")
    var unknown = false
    try { TireRepositoryBoundary.validate(post(), null) } catch (_: IllegalArgumentException) { unknown = true }
    expect(unknown, "actual repository fails closed without owned configuration evidence")
    expect(TireRepositoryBoundary.vehicleRoute("tire_sensor_setting") && TireRepositoryBoundary.vehicleRoute("set_tire_sensor_setting"), "both use vehicle-owner credential route")
    expect("set_tire_sensor_setting" in TireRepositoryBoundary.SIDE_EFFECT_ENDPOINTS, "demo and failed-route mutation gates cover POST")
    val endpoint = CouiEndpoints.byId.getValue("tire_sensor_setting")
    equal(endpoint.method, "GET", "captured method")
    equal(endpoint.query, mapOf("id" to "{sensorId}"), "captured GET only takes ID query")
    equal(CouiEndpoints.byId.getValue("set_tire_sensor_setting").method, "POST", "captured POST method")
    equal(CouiEndpoints.byId.getValue("set_tire_sensor_setting").path, endpoint.path, "GET and POST share captured path")
    println("PASS strict sensor ownership, server ranges, 0.1 steps and actual repository body/endpoint contracts")

    run {
        val h = FakeHost(); val draft = h.draft(); equal(draft.settings.map { it.sensor }, listOf(front, rear), "load uses wheel position")
        equal(h.requests.map { it.id }, listOf("tire_monitor", "tire_sensor_setting", "tire_sensor_setting"), "load monitor then both configs")
        expect(h.posts.isEmpty(), "opening editor never POSTs")
        h.requests.clear()
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Saved, "both verified")
        equal(h.requests.take(3).map { it.id }, listOf("tire_monitor", "tire_sensor_setting", "tire_sensor_setting"), "all initial values read before first write")
        equal(h.posts.map { it.sensorId }, listOf(front.id, rear.id), "changed wheels write front then rear")
        equal(h.pauses, 2, "each accepted wheel pauses before verification")
        expect(h.posts.all { it.body?.length() == 3 && it.body.opt("sensorId") is String }, "POST is exactly captured string payload")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        val unchanged = draft.settings.associate { it.sensor.id to it.band }
        equal(CouiTirePressureService(h).save(draft, unchanged), CouiTirePressureService.SaveResult.Saved, "unchanged verified initial values")
        expect(h.posts.isEmpty(), "unchanged wheels have no POST")
        equal(CouiTirePressureService(h).save(draft, desired(draft) + (front.id to draft.settings.first().band)), CouiTirePressureService.SaveResult.Saved, "one changed wheel")
        equal(h.posts.map { it.sensorId }, listOf(rear.id), "only changed rear wheel writes")
    }
    run {
        val h = FakeHost(); h.now = identity.copy(shared = true)
        val draft = h.draft()
        equal(draft.identity.shared, true, "shared vehicle can read cloud configuration")
        expect(h.posts.isEmpty(), "shared load is read only")
        h.requests.clear()
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.ReadOnly, "shared draft cannot save")
        expect(h.requests.isEmpty(), "shared save sends neither preflight nor POST")
    }
    for (incomplete in listOf(JSONObject(), monitoring().put("vinNo", "OTHER-SYNTHETIC-VIN"))) {
        val h = FakeHost(); h.monitor = incomplete
        equal(CouiTirePressureService(h).load(identity), CouiTirePressureService.LoadResult.Failed, "missing monitoring fails without default")
        expect(h.posts.isEmpty(), "failed load never writes")
    }
    run {
        val h = FakeHost(); h.rows.getValue(rear.id).remove("safePressureMin")
        equal(CouiTirePressureService(h).load(identity), CouiTirePressureService.LoadResult.Failed, "one missing config fails whole draft")
    }
    run {
        val h = FakeHost(); h.onCall = { if (it.id == "tire_sensor_setting") { h.now = identity.copy(vehicleEpoch = 10); ok(row(front)) } else null }
        equal(CouiTirePressureService(h).load(identity), CouiTirePressureService.LoadResult.Stale, "late config discarded after vehicle switch")
    }
    for (changed in listOf(identity.copy(accountEpoch = 8), identity.copy(vehicleEpoch = 10),
        identity.copy(account = requireNotNull(identity.account).copy(id = "OTHER-SYNTHETIC-ACCOUNT")),
        identity.copy(account = requireNotNull(identity.account).copy(token = "ROTATED-SYNTHETIC-TOKEN")),
        identity.copy(account = requireNotNull(identity.account).copy(userId = "OTHER-SYNTHETIC-USER")),
        identity.copy(owner = requireNotNull(identity.owner).copy(id = "OTHER-SYNTHETIC-OWNER")),
        identity.copy(owner = requireNotNull(identity.owner).copy(token = "ROTATED-SYNTHETIC-OWNER-TOKEN")),
        identity.copy(owner = requireNotNull(identity.owner).copy(userId = "OTHER-SYNTHETIC-OWNER-USER")),
        identity.copy(vin = "OTHER-SYNTHETIC-VIN"), identity.copy(account = null), identity.copy(owner = null),
        identity.copy(demo = true), identity.copy(shared = true))) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear(); h.now = changed
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Stale, "captured full identity must match")
        expect(h.requests.isEmpty(), "stale identity sends nothing")
    }
    for (readOnly in listOf(identity.copy(demo = true), identity.copy(shared = true), identity.copy(vin = ""),
        identity.copy(account = null), identity.copy(owner = null), identity.copy(owner = requireNotNull(identity.owner).copy(token = "")))) {
        val h = FakeHost(); val base = h.draft(); h.requests.clear(); h.now = readOnly
        equal(CouiTirePressureService(h).save(base.copy(identity = readOnly), desired(base)), CouiTirePressureService.SaveResult.ReadOnly, "demo/shared/missing credentials are read only")
        expect(h.requests.isEmpty(), "read-only sends nothing")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        for (bad in listOf(desired(draft) - rear.id, desired(draft) + ("123456789" to CouiTirePressurePolicy.Band(1.6, 2.9)),
            desired(draft) + (rear.id to CouiTirePressurePolicy.Band(1.4, 2.9))))
            equal(CouiTirePressureService(h).save(draft, bad), CouiTirePressureService.SaveResult.Invalid, "validate every requested band before network")
        expect(h.requests.isEmpty(), "invalid bands send nothing")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear(); h.rows.getValue(rear.id).put("safePressureMax", 2.7)
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Changed, "initial server value changed")
        expect(h.posts.isEmpty(), "both configs checked before any write")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear(); h.rows.getValue(front.id).put("safePressOptionalRange", JSONArray().put(1.8).put(3.0))
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Changed, "initial server range changed")
        expect(h.posts.isEmpty(), "range changes cannot overwrite draft")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear(); h.monitor.getJSONArray("realTimeData").getJSONObject(0).put("sensorId", "123456789")
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Changed, "sensor was replaced")
        expect(h.posts.isEmpty(), "replaced sensor not sent")
    }
    for (failure in listOf(CouiReply(code = "SYNTHETIC_FAILED"), ok(JSONObject()), ok(null), ok(true).copy(auth = true))) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = { if (it.id == "tire_sensor_setting") failure else null }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.ReadFailed, "failed/malformed/auth initial read")
        expect(h.posts.isEmpty(), "unknown initial value sends nothing")
    }
    for (failure in listOf(ok(false), ok(null), ok("true"), CouiReply(code = "SYNTHETIC_REJECTED"))) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = { if (it.id == "set_tire_sensor_setting") failure else null }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Rejected, "POST must explicitly accept true")
        equal(h.posts.size, 1, "reject never retries POST or writes second wheel")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = { if (it.id == "set_tire_sensor_setting") error("synthetic unknown delivery") else null }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Unverified, "POST exception delivery remains unknown")
        equal(h.posts.size, 1, "unknown delivery never retries")
    }
    for (failure in listOf(CouiReply(code = "NETWORK"), CouiReply(http = 200), CouiReply(code = "10000", http = 503))) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = { if (it.id == "set_tire_sensor_setting") failure else null }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Unverified, "transport or malformed server failure keeps delivery unknown")
        equal(h.posts.size, 1, "unknown transport outcome is never resent")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear(); h.lag = 2
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Saved, "delayed readback succeeds on third attempt")
        equal(h.pauses, 6, "each wheel has at most three pause/read attempts")
        equal(h.posts.size, 2, "delayed readback never repeats POST")
    }
    for (badRead in listOf(false, true)) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear(); h.neverApply = true
        if (badRead) h.onCall = { if (it.id == "tire_sensor_setting" && h.posts.isNotEmpty()) CouiReply(code = "SYNTHETIC_READ_FAILED") else null }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Unverified, "ack without matching readback never succeeds")
        equal(h.pauses, 3, "mismatch/failure retries read only, capped at three")
        equal(h.posts.size, 1, "unverified front prevents rear write")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = { if (it.id == "set_tire_sensor_setting" && it.sensorId == rear.id) ok(false) else null }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Partial, "verified front plus rejected rear reports partial")
        equal(h.posts.map { it.sensorId }, listOf(front.id, rear.id), "partial save sends each at most once")
        equal(h.rows.getValue(front.id).getDouble("safePressureMin"), 1.6, "front stays changed; no automatic rollback")
    }
    run {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onPause = { if (h.pauses == 2) h.now = identity.copy(owner = requireNotNull(identity.owner).copy(id = "OTHER-SYNTHETIC-OWNER")) }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Partial, "identity changes after verified front preserve partial status")
        equal(h.posts.size, 2, "already-sent rear never resent")
    }
    for (at in listOf("monitor", "initial-read", "POST", "verification-read")) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = {
            if ((at == "monitor" && it.id == "tire_monitor") ||
                (at == "initial-read" && it.id == "tire_sensor_setting") ||
                (at == "POST" && it.id == "set_tire_sensor_setting") ||
                (at == "verification-read" && it.id == "tire_sensor_setting" && h.posts.isNotEmpty()))
                h.now = identity.copy(accountEpoch = 8)
            null
        }
        equal(CouiTirePressureService(h).save(draft, desired(draft)), CouiTirePressureService.SaveResult.Stale, "identity changes during suspended $at are discarded")
        expect(h.posts.size <= 1, "late $at cannot send next wheel or retry")
    }
    for (at in listOf("initial-read", "POST", "verification-read", "pause")) {
        val h = FakeHost(); val draft = h.draft(); h.requests.clear()
        h.onCall = {
            if ((at == "initial-read" && it.id == "tire_sensor_setting") ||
                (at == "POST" && it.id == "set_tire_sensor_setting") ||
                (at == "verification-read" && it.id == "tire_sensor_setting" && h.posts.isNotEmpty()))
                throw CancellationException("synthetic caller cancellation")
            null
        }
        if (at == "pause") h.onPause = { throw CancellationException("synthetic pause cancellation") }
        var cancelled = false
        try { CouiTirePressureService(h).save(draft, desired(draft)) } catch (_: CancellationException) { cancelled = true }
        expect(cancelled, "caller cancellation propagates at $at")
        expect(h.posts.size <= 1, "cancel never starts second wheel or retries")
    }
    println("PASS transactional load/save, stale identity, read-only gates, preflight changes, delayed verification and partial/cancel paths")
    println("PASS $assertions offline assertions; no account, vehicle or network acceptance claimed")
}
