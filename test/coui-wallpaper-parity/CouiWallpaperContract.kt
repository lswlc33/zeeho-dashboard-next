package io.github.lswlc33.zeehowebnext

import kotlinx.coroutines.runBlocking
import org.json.JSONObject

private var checks = 0
private fun verify(value: Boolean, message: String) { check(value) { message }; checks++ }
private fun fixtureState(shared: Boolean = false): CouiState {
    val a = CouiAccount("account", "account-token", "account-uid")
    val o = CouiAccount("owner", "owner-token", "owner-uid")
    return CouiState(accounts = listOf(a, o), currentAccountId = a.id,
        vehicles = listOf(CouiVehicle("TESTVIN", "test", o.id, JSONObject().put("sharedFlag", shared).put("vehicleType", "AE4PRO2"))),
        selectedVin = "TESTVIN", accountEpoch = 7, vehicleEpoch = 11)
}
private fun session(state: CouiState, epoch: Long = 20, vehicleEpoch: Long = 31): NativeStore.Session {
    val a = state.account!!; val o = state.accounts.first { it.id == state.vehicle!!.ownerAccountId }
    return NativeStore.Session(a.id, a.token, a.userid, state.selectedVin, "test", o.id, o.token, o.userid, epoch, vehicleEpoch)
}

fun main() = runBlocking {
    fun canvas(model: String, w: Any? = null, h: Any? = null) = CouiWallpaperCanvasPolicy.resolve(model, w, h)
    verify(canvas("AE7") == WallpaperCanvas(1024, 600, "AE7"), "AE7 clear model fallback")
    verify(canvas("AE4 Pro2")?.let { it.width == 800 && it.height == 480 } == true, "800×480 fallback")
    for (model in listOf("AE4PRO2", "AE2PRO", "AE3PRO", "AEONE", "MO3PRO", "AE8S+MY24", "AE4SE+升级版"))
        verify(canvas(model)?.width == 800, "compact: " + model)
    for (model in listOf("AE7", "AE626款", "AE62026", "AE4PROMY25", "AE4MAXMY25", "AE4PRO2+", "AE4MAX2+", "AE5I", "AE5I26", "AE5i 26", "AE5IPRO26", "AE5MY25", "EZ4MAXLI"))
        verify(canvas(model)?.width == 1024, "wide: " + model)
    for (model in listOf("unknown", "AE6", "AE8S+", "AE8S+MY25", "AE4SE+", "AE4", "AE3LR", "MO2I"))
        verify(canvas(model) == null, "unknown or ambiguous: " + model)
    verify(canvas("AE7", "800", "480")?.width == 800, "API dimensions beat model")
    verify(canvas("unknown", 1280, 800)?.height == 800, "explicit unfamiliar canvas")
    verify(canvas("AE7", 800, null) == null, "no partial fallback")
    verify(canvas("AE7", 0, 480) == null, "no partial zero fallback")
    verify(canvas("AE7", 800.5, 480) == null, "reject fractional canvas")
    verify(canvas("AE7", -1, -1) == null, "reject invalid rather than fallback")
    verify(canvas("AE7", 4097, 600) == null, "bounded dimensions")
    verify(CouiWallpaperCanvasPolicy.resolve("AE7", 1024, 600, false) == null, "explicit unsupported")
    val box = canvas("AE4PRO2")!!.speed
    verify(box.width == 239.84375 && box.height == 359.375, "compact geometry preserves fractions")
    verify(box.pixelWidth == 240 && box.pixelHeight == 359, "PNG dimensions round separately")
    verify(canvas("AE626款")!!.speed.pixelWidth == 354, "AE6 speed layout")
    verify(canvas("AE4MAXMY25")!!.speed.top == 56.0, "AE4 Max top")
    val exotic = WallpaperCanvas(1200, 400).speed
    verify(exotic.height <= 400 && exotic.top == (400 - exotic.height) / 2, "unknown layout stays in bounds")

    var state = fixtureState()
    verify(couiExperimentalWallpaperCanvas(state) == WallpaperCanvas(800, 480, "AE4PRO2"), "experimental canvas works from the selected vehicle list before home loads")
    val home = JSONObject().put("vinNo", state.selectedVin).put("vehicleType", "AE7 Pro")
        .put("supportCustomWallpaper", false).put("wallpaperResolutionWidth", 800)
    val withHome = state.copy(responses = mapOf("vehicle_home" to CouiReply(ok = true, data = home)))
    verify(couiExperimentalWallpaperCanvas(withHome) == WallpaperCanvas(1024, 600, "AE7PRO"), "local canvas uses the model despite a false cloud flag and a partial cloud size")
    verify(couiWallpaperCanvas(withHome) == null, "cloud still honors the explicit unsupported flag")
    home.put("vinNo", "OTHER")
    verify(couiExperimentalWallpaperCanvas(withHome) == WallpaperCanvas(800, 480, "AE4PRO2"), "experimental canvas ignores another vehicle's home model")
    home.put("vinNo", state.selectedVin).put("vehicleType", JSONObject.NULL)
    verify(couiExperimentalWallpaperCanvas(withHome) == WallpaperCanvas(800, 480, "AE4PRO2"), "null home model falls back to the vehicle list")
    home.put("vehicleType", "AE6")
    verify(couiExperimentalWallpaperCanvas(withHome) == null, "ambiguous model stays unknown")
    val first = session(state); NativeStore.current = first
    val frame = captureWallpaperIdentity(state, first)!!
    verify(wallpaperIdentityCurrent(state, frame), "fresh exact identity")
    verify(!wallpaperIdentityCurrent(state.copy(accountEpoch = 8), frame), "account A→B→A epoch")
    verify(!wallpaperIdentityCurrent(state.copy(vehicleEpoch = 12), frame), "same VIN owner route epoch")
    verify(!wallpaperIdentityCurrent(state.copy(selectedVin = "OTHER"), frame), "VIN switch")
    verify(!wallpaperIdentityCurrent(state.copy(demo = true), frame), "demo readonly")
    val next = session(state, vehicleEpoch = 32); NativeStore.current = next
    verify(!wallpaperIdentityCurrent(state, frame), "native list sync invalidates old frame")
    verify(wallpaperIdentityCurrent(state, captureWallpaperIdentity(state, next)!!), "new generation recaptures without weakening guard")
    NativeStore.changing = true
    verify(captureWallpaperIdentity(state, next) == null, "no capture during native commit")
    NativeStore.changing = false; NativeStore.current = first
    verify(!wallpaperMutationAccepted(CouiReply(ok = true, data = false)), "business false is refused")
    verify(!wallpaperMutationAccepted(CouiReply(ok = false, data = true)), "HTTP/semantic failure refused")
    verify(wallpaperMutationAccepted(CouiReply(ok = true, data = null)), "legacy empty accepted response")

    verify(wallpaperIdentityCurrent(fixtureState(shared = true), frame), "shared retains local identity permission")
    verify(!wallpaperCloudWritable(fixtureState(shared = true), frame), "shared never grants official cloud write")
    val repo = CouiRepository(state)
    suspend fun sync(): Boolean = syncVerifiedWallpaper(repo, first, "123") { wallpaperIdentityCurrent(repo.state.value, frame) }
    fun reset() { repo.reset(state); NativeStore.current = first }
    reset(); repo.replies += CouiReply(ok = true, data = JSONObject().put("jobId", "job-1")); repo.replies += CouiReply(ok = true, data = true)
    verify(sync(), "serial report succeeds")
    verify(repo.writes.map { it.first } == listOf("wallpaper_use", "wallpaper_bt_report"), "use then report only")
    verify(repo.writes[0].second.optString("vinNo") == "TESTVIN", "captured VIN")
    verify(repo.writes[0].second.opt("wallpaperId") is Number && repo.writes[0].second.optLong("wallpaperId") == 123L, "numeric use id")
    verify(repo.writes[1].second.optString("jobId") == "job-1" && repo.writes[1].second.opt("success") == true, "report body exact")
    for (data in listOf<Any?>(false, JSONObject(), JSONObject().put("jobId", "../bad"))) {
        reset(); repo.replies += CouiReply(ok = true, data = data)
        verify(!sync() && repo.writes.size == 1, "rejected/missing/invalid job never reported")
    }
    for (key in listOf("recordId", "id")) {
        reset(); repo.replies += CouiReply(ok = true, data = JSONObject().put(key, "compat-job")); repo.replies += CouiReply(ok = true)
        verify(sync(), "legacy ID alias: " + key)
    }
    reset(); verify(CouiWallpaperReceipt.verified(android.content.Context(), first, "123") != null, "real verified receipt retained before cloud sync")
    repo.replies += CouiReply(ok = true, data = "job-2"); repo.replies += CouiReply(ok = true, data = false)
    verify(!sync() && repo.writes.size == 2, "report data=false refused")
    verify(CouiWallpaperReceipt.using(first) == "123", "cloud rejection never revokes real VERIFIED")
    reset(); repo.beforeCapture = { id -> if (id == "wallpaper_use") repo.state.value = state.copy(vehicleEpoch = 12) }
    verify(!sync() && repo.writes.isEmpty(), "queued first write guard rejects new route")
    reset(); repo.replies += CouiReply(ok = true, data = "job-3")
    repo.beforeCapture = { id -> if (id == "wallpaper_bt_report") repo.state.value = state.copy(accountEpoch = 8) }
    verify(!sync() && repo.writes.size == 1, "queued second write guard rejects new account")
    reset(); repo.state.value = fixtureState(shared = true)
    verify(!sync() && repo.writes.isEmpty(), "shared local permission does not expand cloud write")
    println("Wallpaper Kotlin contracts: " + checks + " passed")
}
