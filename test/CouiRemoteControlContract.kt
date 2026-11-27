package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

// 合成账号与车辆；不访问网络、账号存储或实车。
private val active = CouiAccount("active_fixture", "synthetic_active", "active_uid")
private val shared = CouiAccount("shared_fixture", "synthetic_shared", "shared_uid")
private fun home() = JSONObject().put("onlineStatus", "ONLINE").put("supportNetworkUnlock", 1).put("supportUnlock", 0)
private fun capability(code: String, supported: Any = true) = JSONObject().put("functionCode", code)
    .put("isSupport", supported).put("isSupportSetting", false)
private fun capabilities() = JSONArray().put(capability("LOUDLY_SEARCH_CAR", "1"))
    .put(capability("OPEN_CUSHION", 1)).put(capability("ON_AND_OFF"))
private fun state(sharedVehicle: Boolean = true, home: JSONObject = home(), items: Any = capabilities()): CouiState {
    val route = if (sharedVehicle) shared else active
    val vehicle = CouiVehicle("SYNTHETIC_CONTROL_VIN", "synthetic", route.id, JSONObject().put("sharedFlag", if (sharedVehicle) "1" else "0"))
    return CouiState(accounts = listOf(active, shared), currentAccountId = active.id,
        vehicles = listOf(vehicle), selectedVin = vehicle.vin,
        responses = mapOf("vehicle_home" to CouiReply(ok = true, data = home), "vehicle_set_items" to CouiReply(ok = true, data = items)))
}
private val actions = listOf("horn", "loud", "lock", "unlock", "seat")
private fun noControls(state: CouiState) = check(actions.none { CouiRemoteControlPolicy.evaluate(state).allows(it) })
private fun policies() {
    for (isShared in listOf(false, true)) {
        val controls = CouiRemoteControlPolicy.evaluate(state(isShared))
        check(actions.all { controls.allows(it) }) { "Owner/shared supported controls must be identical" }
        check(!controls.allows("unregistered"))
    }
    println("PASS owner/shared numeric/string capabilities work despite isSupportSetting=false")
    for (value in listOf(false, 0, "0", "false", "unexpected")) {
        val disabled = home().put("openCushionFlag", value).put("loudlySearchCar", value)
        val controls = CouiRemoteControlPolicy.evaluate(state(home = disabled))
        check(!controls.seat && !controls.horn && controls.lock)
    }
    for (value in listOf(true, 1, "1", "TRUE")) {
        check(CouiRemoteControlPolicy.evaluate(state(home = home().put("openCushionFlag", value))).seat)
    }
    check(!CouiRemoteControlPolicy.evaluate(state(home = home().put("supportNetworkUnlock", false).put("supportUnlock", false))).lock)
    check(CouiRemoteControlPolicy.evaluate(state(home = home().put("supportNetworkUnlock", false).apply { remove("supportUnlock") })).lock)
    check(!CouiRemoteControlPolicy.evaluate(state(home = home().put("supportNetworkUnlock", false).put("supportUnlock", false), items = JSONArray().put(capability("ON_AND_OFF", false)))).lock)
    val advertised = home().put("homePagePermanentFunctionList", JSONArray().put(JSONObject().put("functionCode", "OPEN_CUSHION")))
    check(CouiRemoteControlPolicy.evaluate(state(home = advertised, items = JSONArray())).seat)
    check(!CouiRemoteControlPolicy.evaluate(state(home = advertised.put("openCushionFlag", false), items = JSONArray())).seat)
    val unsupported = JSONArray().put(capability("OPEN_CUSHION", false)).put(capability("LOUDLY_SEARCH_CAR", "0"))
    val rejected = CouiRemoteControlPolicy.evaluate(state(home = home().put("openCushionFlag", true).put("loudlySearchCar", true), items = unsupported))
    check(!rejected.seat && !rejected.horn)
    noControls(state(home = JSONObject(), items = JSONArray()))
    val failedItems = state().copy(responses = state().responses + ("vehicle_set_items" to CouiReply(ok = false, data = capabilities())))
    check(!CouiRemoteControlPolicy.evaluate(failedItems).seat && !CouiRemoteControlPolicy.evaluate(failedItems).horn)
    println("PASS missing fields use confirmed capabilities; explicit unavailable and unsupported stay disabled")
    for (offline in listOf("OFFLINE", "0", "false")) noControls(state(home = home().put("onlineStatus", offline)))
    noControls(state().copy(busy = true)); noControls(state().copy(demo = true))
    noControls(state().copy(accounts = listOf(active))); noControls(state().copy(currentAccountId = "missing"))
    noControls(state().copy(accounts = listOf(active, shared.copy(token = ""))))
    noControls(state().copy(responses = emptyMap()))
    check(actions.none { CouiRemoteControlPolicy.evaluate(state(), busy = true).allows(it) })
    val hidden = CouiRemoteControlPolicy.evaluate(state(), seatHidden = true)
    check(!hidden.seat && hidden.horn && hidden.lock)
    println("PASS offline/busy/demo/missing identity/no home stay disabled; seat visibility affects seat only")
}

private data class Fixture(val repository: CouiRepository, val state: MutableStateFlow<CouiState>, val calls: MutableList<CouiApi.Request>)
private fun fixture(root: File, name: String, sharedVehicle: Boolean = true,
    response: suspend (CouiApi.Request) -> CouiReply = { CouiReply(ok = true, data = true) }): Fixture {
    val calls = mutableListOf<CouiApi.Request>()
    val repo = CouiRepository(Context(File(root, name)), CouiTransport { request -> calls += request; response(request) })
    CouiRepository::class.java.getDeclaredField("initialized").apply { isAccessible = true }.setBoolean(repo, true)
    @Suppress("UNCHECKED_CAST")
    val mutable = CouiRepository::class.java.getDeclaredField("mutableState").apply { isAccessible = true }.get(repo) as MutableStateFlow<CouiState>
    mutable.value = state(sharedVehicle)
    return Fixture(repo, mutable, calls)
}
private fun mark(repo: CouiRepository, field: String) {
    @Suppress("UNCHECKED_CAST")
    val set = CouiRepository::class.java.getDeclaredField(field).apply { isAccessible = true }.get(repo) as MutableSet<String>
    set += shared.id
}
fun main(args: Array<String>) = runBlocking {
    policies()
    val root = File(args.single())
    val expected = mapOf("horn" to listOf("car_cmd", "car_horn"), "loud" to listOf("car_ctrl_v2"),
        "lock" to listOf("car_cmd", "net_unlock"), "unlock" to listOf("car_cmd", "net_unlock"), "seat" to listOf("set_property2"))
    for (isShared in listOf(false, true)) for (action in actions) {
        val f = fixture(root, "success-$isShared-$action", isShared)
        check(f.repository.control(action).ok)
        check(f.calls.map { it.endpoint.id } == expected.getValue(action))
        check(f.calls.all { it.token == if (isShared) shared.token else active.token })
        if (action == "seat") check(f.calls.single().body?.let { it.optString("commond") == "28" && it.optString("commondParam") == "1" && it.optString("vcu") == f.state.value.selectedVin } == true)
        if (action == "loud") check(f.calls.single().body?.optString("param") == "4")
    }
    println("PASS all five remote actions use captured owner/shared route token and unchanged endpoint sequence")
    for (action in actions) for (failedStep in expected.getValue(action).indices) {
        var step = 0
        val f = fixture(root, "denied-$action-$failedStep") { if (step++ == failedStep) CouiReply(ok = true, data = false) else CouiReply(ok = true) }
        val reply = f.repository.control(action)
        check(!reply.ok && reply.data == false)
        check(f.calls.size == failedStep + 1)
    }
    for (action in actions) {
        val f = fixture(root, "forbidden-$action") { CouiReply(ok = false, code = "FORBIDDEN", message = "synthetic denial") }
        check(f.repository.control(action).code == "FORBIDDEN" && f.calls.size == 1)
        val auth = fixture(root, "auth-$action")
        mark(auth.repository, "failedCredentials")
        check(auth.repository.control(action).code == "AUTH_REQUIRED" && auth.calls.isEmpty())
        val unavailable = fixture(root, "unavailable-$action")
        mark(unavailable.repository, "unavailableRoutes")
        check(unavailable.repository.control(action).code == "ROUTE_UNAVAILABLE" && unavailable.calls.isEmpty())
        val stale = fixture(root, "cancelled-$action")
        check(!stale.repository.control(action, isCurrent = { false }).ok && stale.calls.isEmpty())
    }
    println("PASS each action preserves data=false/forbidden/auth/unavailable results and prevents cancelled sends")
    for (switch in listOf("account", "vehicle", "credentials")) {
        lateinit var f: Fixture
        f = fixture(root, "switch-$switch") {
            f.state.value = when (switch) {
                "account" -> f.state.value.copy(currentAccountId = shared.id, accountEpoch = 1)
                "vehicle" -> f.state.value.copy(selectedVin = "OTHER_SYNTHETIC_VIN", vehicleEpoch = 1)
                else -> f.state.value.copy(accounts = listOf(active, shared.copy(token = "replacement_synthetic")))
            }
            CouiReply(ok = true, data = true)
        }
        check(!f.repository.control("horn").ok && f.calls.size == 1)
    }
    println("PASS account/vehicle/credential switch rejects late results and stops the remaining horn step")
}
