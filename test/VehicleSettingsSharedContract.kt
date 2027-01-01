package io.github.lswlc33.zeehocoui.vehicle.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

private var checks = 0
private fun verify(ok: Boolean, label: String) { check(ok) { label }; checks++ }
private fun json(vararg values: Pair<String, Any?>): JsonObject = vehicleSettingsJson(values.toMap())
private object Receipt : VehicleSettingsReceipt
private val identity = VehicleSettingsIdentity("account-A", "owner-A", "offline-vehicle", 17, 29, "account-rev", "owner-rev")
private val state = VehicleSettingsState(identity, model = "AE7", accountsLoaded = true)
private fun pending(spec: VehicleSetting, before: JsonObject, value: String) = PendingVehicleWrite(spec, value,
    CouiVehicleSettingActions.comparisonValue(before, spec), identity, Receipt)
private data class Recorded(val endpoint: String, val body: JsonObject?)
private class Host(val before: JsonObject, val reads: List<JsonObject> = listOf(before)) : CouiVehicleSettingsService.Host {
    var now = state
    var receiptValid = true
    var supported = true
    var allowBeforeWrite = true
    var writeReply = VehicleSettingsReply(true, JsonPrimitive(true))
    val calls = mutableListOf<Recorded>()
    val statuses = mutableListOf<String>()
    val writing = mutableListOf<String?>()
    val updates = mutableListOf<JsonObject>()
    val pauses = mutableListOf<Long>()
    var afterSend: (() -> Unit)? = null
    var cancelOnRead = false
    var readCount = 0
    override fun validIdentity(write: PendingVehicleWrite) = CouiVehicleWriteGuard.validIdentity(write, now, receiptValid)
    override fun supported(spec: VehicleSetting) = supported
    override suspend fun beforeWrite(write: PendingVehicleWrite) = allowBeforeWrite
    override suspend fun call(id: String, body: JsonObject?, isCurrent: (() -> Boolean)?): VehicleSettingsReply {
        calls += Recorded(id, body)
        if (id == "vehicle_set_info") {
            if (readCount++ == 0) return VehicleSettingsReply(true, before)
            if (cancelOnRead) throw CancellationException("offline cancelled after send")
            return VehicleSettingsReply(true, reads.getOrElse(readCount - 2) { reads.last() })
        }
        verify(isCurrent?.invoke() == true, "write carries captured identity predicate")
        afterSend?.invoke()
        return writeReply
    }
    override fun updateValues(values: JsonObject) { updates += values }
    override fun speedReadValid(valid: Boolean) {}
    override fun writing(key: String?) { writing += key }
    override fun status(message: String) { statuses += message }
    override fun text(resource: Int, vararg args: Any) = resource.toString()
    suspend fun execute(write: PendingVehicleWrite) = CouiVehicleSettingsService(this) { pauses += it }.execute(write)
    fun sends() = calls.filter { it.body != null }
}

fun main() = runBlocking {
    val home = VehicleSettingsSnapshot(values = json("comeHomeWithYou" to 1, "comeHomeWithYouTime" to 30),
        itemsFreshness = VehicleSettingsFreshness.Live, infoFreshness = VehicleSettingsFreshness.Live)
    for (showUnavailable in listOf(false, true)) {
        fun rows(writing: Set<String>) = CouiVehicleSettingResolver.resolvePage(
            VehicleSettingsContext(model = "AE7", showUnavailable = showUnavailable, writingKeys = writing), home,
            { key, _ -> key.toString() }).groups.values.flatten()
        val idle = rows(emptySet())
        val busy = rows(setOf("comeHomeWithYou"))
        verify(idle.map { it.definition.id } == busy.map { it.definition.id }, "writing preserves visible row keys and order")
        verify(idle.single { it.setting?.spec?.rowKey == "comeHomeWithYou" }.canEdit, "live switch starts editable")
        verify(busy.single { it.setting?.spec?.rowKey == "comeHomeWithYou" }.let { !it.canOpen && !it.canEdit },
            "writing disables the switch in place")
        verify(busy.single { it.setting?.spec?.rowKey == "comeHomeWithYouTime" }.canEdit, "unrelated row stays editable")
    }
    for (failureFirst in listOf(false, true)) {
        val feedback = VehicleSettingsFeedback()
        val release = CompletableDeferred<Unit>()
        val outcomes = listOf("switch" to "rejected", "duration" to "verified").let { if (failureFirst) it else it.reversed() }
        val second = launch {
            feedback.reportWrite(outcomes.last().first) { report ->
                report("accepted")
                release.await()
                report(outcomes.last().second)
            }
        }
        launch {
            feedback.reportWrite(outcomes.first().first) { report -> report(outcomes.first().second) }
            release.complete(Unit)
        }
        second.join()
        val messages = withTimeout(2000) { feedback.messages.take(2).toList() }
        verify(messages == outcomes.map { "${it.first} · ${it.second}" }, "each write queues its own final status in completion order")
    }
    val max = CouiVehicleSettingCatalog.settings.first { it.bodyKind == "maxspeed" }
    val initial = json("maximumSpeed" to 1, "maximumSpeedLimit" to 10)
    val reached = json("maximumSpeed" to 1, "maximumSpeedLimit" to 20)
    val write = pending(max, initial, "20")
    val prepared = CouiVehicleWriteGuard.prepare(max, "20", initial, "10", true, state, false, false)
    verify(prepared?.identity == identity, "prepare captures account owner VIN and epochs")
    verify(prepared?.capture(Receipt) == write, "receipt attaches to frozen preparation")
    for (changed in listOf(identity.copy(accountId="other"), identity.copy(ownerId="other"), identity.copy(vin="other"),
        identity.copy(accountEpoch=18), identity.copy(vehicleEpoch=30), identity.copy(accountRevision="new"), identity.copy(ownerRevision="new"))) {
        verify(!CouiVehicleWriteGuard.validIdentity(write, state.copy(identity=changed), true), "each identity component rejects late write")
    }
    verify(!CouiVehicleWriteGuard.validIdentity(write, state, false), "invalid receipt rejects")
    for (blocked in listOf(state.copy(demo=true), state.copy(preview=true))) {
        verify(CouiVehicleWriteGuard.prepare(max, "20", initial, "10", true, blocked, false, false) == null, "preview cannot prepare")
    }
    val regular = CouiVehicleSettingCatalog.settings.first { it.key == "mileageUnit" }
    val sharedState = state.copy(shared = true)
    val regularValues = json("mileageUnit" to 1)
    val sharedContext = VehicleSettingsContext(model = "AE7", shared = true)
    val regularSupported = CouiVehicleSettingResolver.supported(regular, sharedContext, VehicleSettingsSnapshot(values = regularValues))
    verify(regularSupported && CouiVehicleWriteGuard.prepare(regular, "2", regularValues, "1", regularSupported, sharedState, false, false) != null,
        "ordinary shared-vehicle setting retains Android edit permission")
    // 三档模式极速不在 Catalog 里（由自定义驾驶模式页单独实现），这里按同一协议构造 speed: 设置项。
    val ecoSpeed = regular.copy(key = "ecoMaxSpeed", dedupeKey = "", bodyKind = "speed:eco",
        capabilities = setOf("CUSTOMIZE_MAX_SPEED"), command = "63", noWrite = false)
    val speedValues = json(ecoSpeed.key to 45)
    val speedCaps = listOf(json("functionCode" to "CUSTOMIZE_MAX_SPEED", "isSupport" to true, "isSupportSetting" to true))
    val sharedSpeedSupported = CouiVehicleSettingResolver.supported(ecoSpeed, sharedContext,
        VehicleSettingsSnapshot(values = speedValues, capabilities = speedCaps, speedReadValid = true))
    verify(sharedSpeedSupported && CouiVehicleWriteGuard.prepare(ecoSpeed, "48", speedValues, "45", sharedSpeedSupported, sharedState, false, false) != null,
        "shared vehicle retains mode top-speed edit permission")
    verify(CouiVehicleWriteGuard.validIdentity(write, sharedState, true), "shared role retains frozen identity validation")
    // 坐垫感知显隐只是本机显示偏好：共享车辆仍应出现该入口且可点击，仅由 seatEditable 决定。
    val seatContext = VehicleSettingsContext(model = "AE7", shared = true, seatLoaded = true, seatEditable = true)
    fun seatRows(context: VehicleSettingsContext) = CouiVehicleSettingResolver.resolvePage(context,
        VehicleSettingsSnapshot(values = regularValues)) { _, _ -> "" }
        .let { page -> page.groups.values.flatten() + page.independent }
    verify(seatRows(seatContext).any { it.definition.id == "local-seat-visibility" && it.enabled && it.canOpen },
        "shared vehicle keeps local seat visibility entry openable")
    verify(seatRows(seatContext.copy(seatEditable = false)).any { it.definition.id == "local-seat-visibility" && it.enabled && it.canOpen },
        "seat entry stays visible and enabled independent of transient events")
    verify(seatRows(seatContext.copy(seatSaving = true)).any { it.definition.id == "local-seat-visibility" && it.enabled && it.canOpen },
        "saving does not grey out or hide the seat entry")
    verify(CouiVehicleWriteGuard.prepare(max, "20", initial, "10", true, state, true, false) == null, "loading cannot prepare")
    verify(CouiVehicleWriteGuard.prepare(max, "20", initial, "10", true, state, false, true) == null, "writing cannot prepare")
    verify(CouiVehicleWriteGuard.prepare(max, "20", initial, "10", false, state, false, false) == null, "unsupported cannot prepare")
    verify(CouiVehicleWriteGuard.prepare(max, "20", initial, "", true, state, false, false) == null, "unknown cannot become off")

    val success = Host(initial, listOf(reached)); success.execute(write)
    verify(success.sends().map { it.body?.optString("commond") } == listOf("71", "69"), "speed writes are sequential gate then value: " + success.calls + " / " + success.statuses)
    verify(success.calls.first().endpoint == "vehicle_set_info", "confirmation always rereads before send")
    verify(success.statuses.contains(VehicleSettingsText.cv_accepted.toString()), "accepted is reported")
    verify(success.statuses.last() == VehicleSettingsText.cv_verified.toString(), "all targets verified")
    verify(success.pauses == listOf(650L), "first successful read waits 650ms")
    verify(success.writing == listOf(max.rowKey, null), "busy indicator ends after verification")

    val changed = Host(reached); changed.execute(write)
    verify(changed.sends().isEmpty(), "changed value after confirmation never sends")
    verify(changed.statuses.last() == VehicleSettingsText.cv_current_changed.toString(), "changed value is explicit")
    val stopped = Host(initial, listOf(reached)); stopped.afterSend = { stopped.now = state.copy(identity=identity.copy(ownerId="next-owner")) }; stopped.execute(write)
    verify(stopped.sends().size == 1, "owner change during first send blocks second step")
    verify(stopped.statuses.last() == VehicleSettingsText.cv_stale.toString(), "stale multi-step result discarded")
    val rejected = Host(initial); rejected.writeReply = VehicleSettingsReply(true, JsonPrimitive(false)); rejected.execute(write)
    verify(rejected.sends().size == 1, "boolean false does not continue plan")
    verify(rejected.pauses.isEmpty(), "rejected request has no readback or resend")
    verify(rejected.statuses.last() == VehicleSettingsText.cv_toast_failed.toString(), "false is rejected not accepted")
    val nativeRejected = Host(initial); nativeRejected.allowBeforeWrite=false; nativeRejected.execute(write)
    verify(nativeRejected.sends().isEmpty(), "platform beforeWrite guard remains effective")
    val staleReceipt = Host(initial); staleReceipt.receiptValid=false; staleReceipt.execute(write)
    verify(staleReceipt.calls.isEmpty(), "expired native receipt prevents even reread")

    val mismatch = Host(initial, listOf(json("maximumSpeed" to 0, "maximumSpeedLimit" to 20))); mismatch.execute(write)
    verify(mismatch.pauses == listOf(650L, 650L, 650L), "three reads each wait 650ms")
    verify(mismatch.sends().size == 2, "unverified readback never retries writes")
    verify(mismatch.statuses.last() == VehicleSettingsText.cv_toast_not_applied.toString(), "accepted is not verified when gate differs")
    val cancelled = Host(initial); cancelled.cancelOnRead=true
    var cancellationSeen = false
    try { cancelled.execute(write) } catch (_: CancellationException) { cancellationSeen = true }
    verify(cancellationSeen, "cancellation propagates")
    verify(cancelled.sends().size == 2 && cancelled.pauses.size == 1, "cancelled readback never resends or retries")
    verify(cancelled.writing.last() == null, "cancellation clears busy state")

    val phone = CouiVehicleSettingCatalog.settings.first { it.bodyKind == "phoneReminder" }
    val hours = json("withdrawalStartTime" to "08:00", "withdrawalEndTime" to "20:00")
    val phoneHost=Host(hours); phoneHost.execute(pending(phone,hours,"1"))
    verify(phoneHost.sends().size == 1, "phone writes once")
    verify(phoneHost.sends().single().body?.optString("lowPowerPhoneReminderStartTime") == "08:00", "phone preserves freshly reread start time")
    verify(phoneHost.statuses.last() == VehicleSettingsText.cvp_phone_accepted.toString(), "phone never claims verified state")
    verify(phoneHost.pauses == listOf(650L), "phone one refresh only")
    val phoneChanged=Host(json("withdrawalStartTime" to "09:00", "withdrawalEndTime" to "20:00")); phoneChanged.execute(pending(phone,hours,"1"))
    verify(phoneChanged.sends().isEmpty(), "phone hours changing during confirmation cannot be overwritten")

    val linked = CouiVehicleSettingCatalog.settings.first { it.command == "136" }
    val linkedBefore=json("customButtonLeft" to 1, "customButtonSingle" to 1,"customButtonLongPress" to 1)
    val linkedHost=Host(linkedBefore, listOf(json("customButtonLeft" to 2,"customButtonSingle" to 2,"customButtonLongPress" to 1)))
    linkedHost.execute(pending(linked,linkedBefore,"2"))
    verify(linkedHost.statuses.last() == VehicleSettingsText.cv_toast_not_applied.toString(), "command 136 requires all three linked fields")
    val easy=CouiVehicleSettingCatalog.settings.first { it.bodyKind=="easy" }
    val easyHost=Host(json("easyReadyGo" to 0,"kineticEnergyRecovery" to 0),listOf(json("easyReadyGo" to 0,"kineticEnergyRecovery" to 1)))
    easyHost.execute(pending(easy,easyHost.before,"1"))
    verify(easyHost.statuses.last().startsWith(VehicleSettingsText.cv_toast_not_applied.toString()), "side effects alone do not verify write")

    val started=mutableSetOf<String>(); val gate=CompletableDeferred<Unit>()
    val read=withTimeout(2000) { CouiVehicleSettingsLoader.load { action, values ->
        started += action; if(started.size==4) gate.complete(Unit); gate.await()
        if(action=="charge_power_options") verify(values==mapOf("flag" to "0"),"power options carries flag0")
        VehicleSettingsReply(true, JsonPrimitive(action))
    } }
    verify(started==setOf("vehicle_set_items","vehicle_set_info","vehicle_home","charge_power_options"),"all four independent reads start together")
    verify(read.info.data==JsonPrimitive("vehicle_set_info"),"loader keeps raw reply identity")
    verify(vehicleSettingsFormat("%2"+'$'+"s/%1"+'$'+"d/%%/%.1f",listOf(7,"item",1.25))=="item/7/%/7.0","common positional and sequential resource formatting")
    verify(vehicleSettingsFormat("%.1f",listOf(1.25))=="1.3","decimal format retains precision")
    verify(vehicleSettingsInductiveGeneration(json("inductiveUnlocking" to "TrUe"),null)==1,"inductive flags preserve case-insensitive wire strings")
    verify(vehicleSettingsInductiveGeneration(json("inductiveUnlocking3Flag" to 1,"bleStatusVO" to json("hmiBleMacEnable" to false)),null)==3,"third generation uses the inductiveUnlocking3Flag alone")
    verify(vehicleSettingsInductiveGeneration(null,null)==-1,"missing inductive flag stays unknown")
    val preview = CouiVehicleSettingPreview.resolve { key,_ -> key.toString() }
    val previewIds = (preview.groups.values.flatten() + preview.independent).map { it.definition.id }.toSet()
    verify(previewIds == CouiVehicleSettingCatalog.visibleEntries.map { it.id }.toSet() - setOf("local-meter-battery", "action-app-center"),
        "preview excludes meter battery settings and WS App Center")
    // 仪表主题入口只服务感应解锁 3.0 的新仪表；旧仪表保留行但不可用，默认眼睛关闭时不出现在页面。
    val themeEntry = CouiVehicleSettingCatalog.entries.single { it.id == "action-theme" }
    verify(themeEntry.group == VehicleGroup.Meter && themeEntry.destination == "themes",
        "dashboard theme entry follows the dash wallpaper entry in Meter")
    fun themeRows(generation: Int, showUnavailable: Boolean) = CouiVehicleSettingResolver.resolvePage(
        VehicleSettingsContext(model = "AE7", showUnavailable = showUnavailable),
        VehicleSettingsSnapshot(inductiveGeneration = generation), { key, _ -> key.toString() })
        .groups[VehicleGroup.Meter].orEmpty().filter { it.definition.id == "action-theme" }
    verify(themeRows(3, false).single().let { it.enabled && it.canOpen },
        "third generation inductive dash can open the dashboard theme shop")
    verify(themeRows(2, false).isEmpty(), "older dash hides the theme entry when unavailable rows stay hidden")
    verify(themeRows(2, true).single().let { !it.enabled && !it.canOpen },
        "showing unavailable rows keeps the old dash theme entry disabled")
    verify(themeRows(0, true).single().let { !it.enabled }, "unknown inductive generation does not enable themes")
    println("Shared vehicle settings behavior: "+checks+" assertions passed")
}
