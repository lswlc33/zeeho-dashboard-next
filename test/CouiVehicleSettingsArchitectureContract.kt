package io.github.lswlc33.zeehowebnext

import java.lang.reflect.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.serialization.json.Json

// Every identity and response in this contract is synthetic. No Android storage or network is used.
private var checks = 0
private fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
private fun <T> eq(actual: T, expected: T, label: String) = expect(actual == expected, label + ": actual=" + actual + ", expected=" + expected)
private fun json(vararg fields: Pair<String, Any?>) = JSONObject().apply { fields.forEach { put(it.first, it.second ?: JSONObject.NULL) } }
private fun field(root: JSONObject, path: String, value: Any?): JSONObject {
    val parts = path.split('.'); var node = root
    for (part in parts.dropLast(1)) { val next = node.optJSONObject(part) ?: JSONObject().also { node.put(part, it) }; node = next }
    node.put(parts.last(), value ?: JSONObject.NULL); return root
}
private fun spec(id: String) = CouiVehicleSettingCatalog.settings.single { it.rowKey == id }
private fun directlySelectable(row: ResolvedVehicleEntry): Boolean {
    val setting = row.setting?.spec ?: return false
    return setting.bodyKind == "ck_mode" || (!setting.noWrite && !setting.noState && setting.bodyKind !in
        setOf("nfc", "share", "tire_band", "button_test", "phoneReminder") &&
        !setting.bodyKind.startsWith("speed:") && setting.control in
        setOf(VehicleControl.Switch, VehicleControl.Choice, VehicleControl.Slider))
}
private fun requiresSecondaryPage(row: ResolvedVehicleEntry): Boolean {
    val setting = row.setting?.spec ?: return true
    return setting.control == VehicleControl.Palette ||
        setting.bodyKind in setOf("nfc", "share", "tire_band", "button_test", "phoneReminder") ||
        setting.bodyKind.startsWith("speed:") || setting.noState ||
        setting.rowKey == "batteryInfo" && row.canOpen
}
// Independent expected row-to-mode wiring; never derive these pairs from production metadata.
private val speedModes = listOf("ecoMaxSpeed" to "eco", "streetMaxSpeed" to "street", "sportMaxSpeed" to "sport")
private val text: (Int, List<Any>) -> String = { id, args -> OfflineResources.name(id) + if (args.isEmpty()) "" else ":" + args.joinToString("|") }
private fun resolve(id: String, context: VehicleSettingsContext = VehicleSettingsContext(model = "AE7"),
    snapshot: VehicleSettingsSnapshot = VehicleSettingsSnapshot()) = CouiVehicleSettingResolver.resolve(spec(id), context, snapshot, text)
private fun capability(code: String, support: Any? = true, setting: Any? = true) =
    json("functionCode" to code, "isSupport" to support, "isSupportSetting" to setting)
private fun electronicSeatValues(legacy: Int, electronic: Int? = null): JSONObject =
    json("cushionSensor" to legacy, "ecushionSensor" to electronic, "rideFunctionVOList" to
        JSONArray().put(json("parentCode" to "E_CUSHION_SENSOR", "functionCode" to "2.0")))

private fun catalogContract() {
    val catalog = CouiVehicleSettingCatalog
    eq(catalog.settings.size, 60, "exact protocol setting count")
    eq(catalog.entries.size, 72, "exact full entry count")
    eq(catalog.entries.map { it.id }.toSet().size, 72, "unique static entry IDs")
    eq(catalog.settings.map { it.rowKey }.toSet().size, 60, "unique protocol row IDs")
    eq(catalog.visibleEntries.size, 67, "exact visible layout count")
    eq(catalog.visibleEntries, catalog.entries.filter { it.visibleInLayout }, "visible inventory projects layout flag")
    eq(catalog.orderedGroups.map { it.name }, listOf("Key", "Ride", "Assist", "Meter", "Battery", "Shortcut", "Sound", "Light", "Safety", "Smart"), "stable ten-group order")
    val groupCounts = linkedMapOf(VehicleGroup.Key to 10, VehicleGroup.Ride to 8, VehicleGroup.Assist to 7,
        VehicleGroup.Meter to 7, VehicleGroup.Battery to 8, VehicleGroup.Shortcut to 5, VehicleGroup.Sound to 4,
        VehicleGroup.Light to 10, VehicleGroup.Safety to 5, VehicleGroup.Smart to 2)
    for ((group, count) in groupCounts) eq(catalog.visibleEntries.count { it.group == group }, count, "visible entry count " + group)
    eq(catalog.entries.count { it.slot == VehicleEntrySlot.Independent }, 1, "one retained independent widget entry")
    eq(catalog.visibleEntries.last().id, "widget_entry", "widget stable visible position")
    eq(catalog.entries.last().id, "drivingRecorderSetting.privacyMode", "hidden recorder follows visible layout")
    // Freeze the user-reviewed display sequence independently of Catalog/DisplayPolicy.
    val expectedOrder = linkedMapOf(
        VehicleGroup.Key to listOf("inductive-unlock", "inductiveDistance", "passwordUnlocking", "originNfc", "vehicleShare", "easyReadyGo", "easyReadyGoV2", "cushionSensor", "edgeSupportSensing", "local-seat-visibility"),
        VehicleGroup.Ride to listOf("custom-drive-mode", "etcsTractionControl", "barkePower", "kineticEnergyRecovery", "maximumSpeed", "dualPower", "nitro", "local-controller"),
        VehicleGroup.Assist to listOf("radarBsd", "radarRcw", "cruiseControlHold", "automaticParking", "steepSlopeDescent", "driverAssistSetting.laneAssist", "driverAssistSetting.reverseImage"),
        VehicleGroup.Meter to listOf("action-cast", "action-carlife", "action-wallpaper", "mileageUnit", "temperatureUnit", "timeFormat", "action-firmware"),
        VehicleGroup.Battery to listOf("precisionEndurance", "batteryInfo", "chargePower", "current", "lowPower", "extendedRange", "lowPowerPhoneReminder", "local-meter-battery"),
        VehicleGroup.Shortcut to listOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight", "customButtonCombination"),
        VehicleGroup.Sound to listOf("soundEffectSetting.soundSize", "action-audio", "mediaBluetoothMusicChannel", "easterEggSwitch"),
        VehicleGroup.Light to listOf("lightEffectSetting.lowBeamLight", "emergencyBrakeFlash", "comeHomeWithYou", "comeHomeWithYouTime", "lightEffectSetting.parkingDynamicEffect", "lightEffectSetting.cyclingDynamicEffect", "lightEffectSetting.chargingDynamicEffect", "lightEffectSetting.ecoColor", "lightEffectSetting.streetColor", "lightEffectSetting.sportColor"),
        VehicleGroup.Safety to listOf("inducedVibration", "automaticShutdown", "leaveOffTime", "automaticShutdownSwitch", "automaticShutdownTimeout"),
        VehicleGroup.Smart to listOf("tireBand", "local-external-device"),
    )
    val visibleIds = expectedOrder.values.flatten() + "widget_entry"
    val retainedIds = visibleIds + listOf("ecoMaxSpeed", "streetMaxSpeed", "sportMaxSpeed", "buttonTest", "drivingRecorderSetting.privacyMode")
    val movedGroups = mapOf(
        "easyReadyGo" to (VehicleGroup.Sensor to VehicleGroup.Key),
        "easyReadyGoV2" to (VehicleGroup.Sensor to VehicleGroup.Key),
        "cushionSensor" to (VehicleGroup.Sensor to VehicleGroup.Key),
        "edgeSupportSensing" to (VehicleGroup.Sensor to VehicleGroup.Key),
        "cruiseControlHold" to (VehicleGroup.Ride to VehicleGroup.Assist),
        "steepSlopeDescent" to (VehicleGroup.Ride to VehicleGroup.Assist),
        "extendedRange" to (VehicleGroup.Ride to VehicleGroup.Battery),
        "precisionEndurance" to (VehicleGroup.Ride to VehicleGroup.Battery),
    )
    val batteryEntry = catalog.visibleEntries.single { it.id == "local-meter-battery" }
    eq(batteryEntry.group, VehicleGroup.Battery, "custom meter range is in Battery")
    for (showUnavailable in listOf(false, true)) {
        fun rows(context: VehicleSettingsContext, confirmed: Boolean) = CouiVehicleSettingResolver.resolvePage(
            context, VehicleSettingsSnapshot(meterBatteryConfirmed = confirmed), text).groups.values.flatten()
        for (model in listOf("AE5I", "AE3", "AE3PRO", "AE3 Pro", "AE3I", "AE3IPRO")) {
            val owner = VehicleSettingsContext(model = model, showUnavailable = showUnavailable)
            expect(rows(owner, false).none { it.definition == batteryEntry }, "battery entry requires matching firmware reply")
            expect(rows(owner, true).single { it.definition == batteryEntry }.canEdit,
                "confirmed $model owner can edit battery range")
            for (unavailable in listOf(owner.copy(model = "AE5"), owner.copy(shared = true), owner.copy(demo = true))) {
                expect(rows(unavailable, true).none { it.definition == batteryEntry }, "reply does not enable another vehicle context")
            }
        }
    }
    val fullPage = CouiVehicleSettingResolver.resolvePage(VehicleSettingsContext(model = "AE7", demo = true, showUnavailable = true), VehicleSettingsSnapshot(), text)
    eq(catalog.orderedGroups, expectedOrder.keys.toList(), "independent complete group sequence")
    eq(catalog.visibleEntries.map { it.id }, visibleIds, "independent visible 69-entry sequence")
    eq(catalog.entries.map { it.id }, retainedIds, "independent full 71-entry sequence")
    eq(catalog.entries.map { it.id }.toSet(), retainedIds.toSet(), "independent full 70-entry set")
    eq(fullPage.visibleCount, 68, "demo renders visible layout only")
    eq(fullPage.groups.keys.toList(), expectedOrder.keys.toList(), "resolved active groups match independent baseline")
    for (group in listOf(VehicleGroup.Sensor, VehicleGroup.Recorder)) {
        expect(catalog.rows(group, true, false, true).isEmpty(), "retained business group is absent from display layout " + group)
        expect(group !in fullPage.groups, "inactive display group not rendered " + group)
    }
    for ((group, ids) in expectedOrder) {
        eq(catalog.rows(group, joystick = true, combo = false, demo = true).map { it.id }, ids, "independent catalog order " + group)
        val resolvedIds = fullPage.groups[group]!!.map { it.definition.id }
        val directIds = fullPage.groups[group]!!.filter(::directlySelectable).map { it.definition.id }.toSet()
        val secondaryIds = fullPage.groups[group]!!.filter(::requiresSecondaryPage).map { it.definition.id }.toSet()
        val selectableEnd = resolvedIds.indexOfLast { it in directIds }
        val secondaryStart = resolvedIds.indexOfFirst { it in secondaryIds }
        expect(selectableEnd < 0 || secondaryStart < 0 || selectableEnd < secondaryStart,
            "direct controls precede secondary pages " + group)
        eq(resolvedIds.filter { it in directIds }, ids.filter { it in directIds },
            "direct control catalog order is stable " + group)
        eq(resolvedIds.filter { it in secondaryIds }, ids.filter { it in secondaryIds },
            "secondary page catalog order is stable " + group)
    }
    eq(catalog.rows(VehicleGroup.Battery, joystick = true, combo = false, demo = true).first().id, "precisionEndurance", "precision endurance is first battery catalog row")
    eq(fullPage.groups[VehicleGroup.Battery]!!.first().definition.id, "precisionEndurance", "precision endurance is first resolved battery row")
    eq(fullPage.independent.map { it.definition.id }, listOf("widget_entry"), "independent standalone order")
    fun entry(id: String) = catalog.entries.single { it.id == id }
    eq(catalog.entries.filterNot { it.visibleInLayout }.map { it.id }, listOf("buttonTest", "drivingRecorderSetting.privacyMode"), "two explicitly hidden retained definitions")
    val buttonTest = entry("buttonTest")
    eq(buttonTest.group, VehicleGroup.Shortcut, "hidden button test retains display group metadata")
    eq(buttonTest.setting, spec("buttonTest"), "hidden button test remains in setting API inventory")
    eq(buttonTest.setting!!.group, VehicleGroup.Shortcut, "hidden button test retains business group")
    eq(buttonTest.setting.command, "142", "hidden button test retains original protocol command")
    eq(buttonTest.setting.bodyKind, "button_test", "hidden button test retains original body kind")
    eq(buttonTest.naming.value, VehicleValueNaming.RawTestValue, "hidden button test retains raw-value naming")
    eq(buttonTest.actionRef.kind, VehicleActionKind.PropertyWrite, "hidden button test retains original action")
    val recorder = entry("drivingRecorderSetting.privacyMode")
    eq(recorder.group, VehicleGroup.Recorder, "hidden recorder retains display group metadata")
    eq(recorder.setting, spec("drivingRecorderSetting.privacyMode"), "hidden recorder remains in setting API inventory")
    eq(recorder.setting!!.group, VehicleGroup.Recorder, "hidden recorder retains business group")
    expect(recorder.setting.noWrite, "hidden recorder still has no cloud write channel")
    for ((id, groups) in movedGroups) {
        val definition = entry(id)
        eq(definition.group, groups.second, "moved definition uses display group " + id)
        eq(definition.setting!!.group, groups.first, "moved setting retains original business group " + id)
        eq(definition.visibilityRule, VehicleVisibilityRule.VehicleSelected, "moved visibility rule unchanged " + id)
        eq(definition.eligibilityRule, VehicleEligibilityRule.Capability, "moved eligibility rule unchanged " + id)
        eq(definition.optionsRule, VehicleOptionsRule.Declared, "moved option rule unchanged " + id)
        eq(definition.actionRef.kind, VehicleActionKind.PropertyWrite, "moved cloud action remains property write " + id)
    }
    eq(entry("widget_entry").visibilityRule, VehicleVisibilityRule.Independent, "independent metadata maps real widget")
    eq(entry("local-external-device").visibilityRule, VehicleVisibilityRule.ExternalDeviceFallback, "external device fallback metadata")
    eq(entry("customButtonLeft").visibilityRule, VehicleVisibilityRule.CustomKey, "custom button metadata uses shortcut rule")
    eq(entry("ecoMaxSpeed").eligibilityRule, VehicleEligibilityRule.Speed, "speed eligibility metadata")
    eq(entry("vehicleShare").eligibilityRule, VehicleEligibilityRule.Management, "management eligibility metadata")
    eq(entry("radarRcw").eligibilityRule, VehicleEligibilityRule.RearCollision, "rear collision metadata")
    eq(entry("batteryInfo").eligibilityRule, VehicleEligibilityRule.ReadOnly, "read-only metadata")
    eq(entry("chargePower").optionsRule, VehicleOptionsRule.ChargePowers, "real charge options metadata")
    eq(entry("customButtonSingle").optionsRule, VehicleOptionsRule.CustomButtons, "real custom button options metadata")
    eq(entry("ecoMaxSpeed").optionsRule, VehicleOptionsRule.SpeedPresets, "real speed presets metadata")
    eq(entry("local-seat-visibility").naming.value, VehicleValueNaming.LocalChoice, "local row naming metadata")
    eq(entry("tireBand").kind, VehicleEntryKind.CloudSetting, "tire thresholds are cloud settings")
    eq(entry("tireBand").naming.value, VehicleValueNaming.CloudRange, "cloud range naming metadata")
    eq(entry("tireBand").eligibilityRule, VehicleEligibilityRule.TirePressure, "tire cloud evidence gate")
    eq(entry("tireBand").actionRef.kind, VehicleActionKind.TirePressureWrite, "dedicated tire action")
    eq(entry("tireBand").actionRef.endpoint, "set_tire_sensor_setting", "dedicated tire cloud endpoint")
    eq(entry("lightEffectSetting.ecoColor").naming.options, VehicleOptionNaming.PaletteNumber, "palette naming metadata")
    for (definition in catalog.entries) {
        val action = definition.actionRef
        when (definition.kind) {
            VehicleEntryKind.Navigation -> { eq(action.kind, VehicleActionKind.Navigation, "navigation action metadata"); eq(action.destination, definition.destination, "navigation destination metadata") }
            VehicleEntryKind.LocalSetting -> eq(action.kind, VehicleActionKind.LocalSetting, "local action metadata")
            VehicleEntryKind.ReadOnly -> eq(action.kind, VehicleActionKind.ReadOnly, "read-only action metadata")
            VehicleEntryKind.CloudSetting -> {
                val actual = definition.setting!!
                eq(action.settingKey, actual.key, "action setting key delegates production spec")
                eq(action.endpoint, actual.endpoint, "action endpoint delegates production spec")
                eq(action.command, actual.command, "action command delegates production spec")
                eq(action.version, actual.version, "action version delegates production spec")
                eq(action.valueCommand, actual.valueCommand, "action second command delegates production spec")
            }
        }
    }

    eq(catalog.rows(VehicleGroup.Key, false, false, false).first().id, "inductive-unlock", "inductive navigation precedes distance")
    val sound = catalog.rows(VehicleGroup.Sound, false, false, false).map { it.id }
    eq(sound.indexOf("action-audio"), sound.indexOf("soundEffectSetting.soundSize") + 1, "audio follows volume")
    eq(catalog.entries.filter { it.setting == null }.map { it.id }.toSet(), setOf("inductive-unlock", "local-seat-visibility", "local-controller", "action-cast", "action-carlife", "action-wallpaper", "action-firmware", "local-meter-battery", "action-audio", "local-external-device", "widget_entry"), "all extra rows retained")
    for (joystick in listOf(false, true)) for (combo in listOf(false, true)) for (demo in listOf(false, true)) {
        val rows = catalog.rows(VehicleGroup.Shortcut, joystick, combo, demo).map { it.id }.toSet()
        val expected = if (demo) setOf("ckMode", "customButtonSingle", "customButtonLeft", "customButtonRight", "customButtonCombination")
            else if (!joystick) setOf("customButtonSingle")
            else if (combo) setOf("ckMode", "customButtonCombination")
            else setOf("ckMode", "customButtonLeft", "customButtonRight")
        eq(rows, expected, "shortcut visibility joystick=" + joystick + " combo=" + combo + " demo=" + demo)
    }
    for (entry in catalog.entries) {
        expect(OfflineResources.name(entry.title).isNotBlank(), "entry has actual resource symbol " + entry.id)
        if (entry.setting != null) {
            eq(entry.id, entry.setting.rowKey, "row identity projects setting")
            eq(entry.setting.group, movedGroups[entry.id]?.first ?: entry.group, "business group unchanged " + entry.id)
        }
        eq(entry.visibleInLayout, entry.id !in setOf("buttonTest", "drivingRecorderSetting.privacyMode"), "every layout flag explicitly checked " + entry.id)
        if (entry.kind == VehicleEntryKind.Navigation) expect(!entry.destination.isNullOrBlank(), "navigation destination " + entry.id)
    }
}

private fun previewContract() {
    // A missing vehicle is unknown; the two-argument API defaults to no confirmed empty-list proof.
    for ((preview, accountsLoaded, expected) in listOf(
        Triple(false, false, false), Triple(false, true, false),
        Triple(true, false, false), Triple(true, true, true),
    )) eq(CouiVehicleSettingPreview.required(preview = preview, accountsLoaded = accountsLoaded), expected,
        "default proof route preview=" + preview + " accountsLoaded=" + accountsLoaded)

    data class GateCase(val preview: Boolean, val accountsLoaded: Boolean,
        val noVehicleConfirmed: Boolean, val expected: Boolean)
    val gateCases = listOf(
        GateCase(false, false, false, false),
        GateCase(false, false, true, false),
        GateCase(false, true, false, false),
        GateCase(false, true, true, true),
        GateCase(true, false, false, false),
        GateCase(true, false, true, false),
        GateCase(true, true, false, true),
        GateCase(true, true, true, true),
    )
    for (case in gateCases) {
        eq(CouiVehicleSettingPreview.required(preview = case.preview, accountsLoaded = case.accountsLoaded,
            noVehicleConfirmed = case.noVehicleConfirmed), case.expected,
            "proof gate preview=" + case.preview + " accountsLoaded=" + case.accountsLoaded +
                " noVehicleConfirmed=" + case.noVehicleConfirmed)
    }

    data class RouteCase(val label: String, val accountsLoaded: Boolean, val accountCount: Int,
        val selectedVin: String, val noVehicleConfirmed: Boolean,
        val expectedMode: CouiPreviewMode, val expectedPreview: Boolean)
    val routeCases = listOf(
        RouteCase("startup with null vehicle", false, 0, "", false, CouiPreviewMode.None, false),
        RouteCase("storage load failed with null vehicle", false, 1, "", false, CouiPreviewMode.None, false),
        RouteCase("real vehicle list pending with null vehicle", true, 1, "SYNTHETIC-CAR", false, CouiPreviewMode.None, false),
        RouteCase("loaded None with null vehicle", true, 1, "", false, CouiPreviewMode.None, false),
        RouteCase("ordinary account confirmed raw empty list", true, 1, "", true, CouiPreviewMode.None, true),
        RouteCase("confirmed empty list with stale selected VIN", true, 1, "SYNTHETIC-CAR", true, CouiPreviewMode.None, true),
        RouteCase("confirmed FirstRun", true, 0, "", false, CouiPreviewMode.FirstRun, true),
        RouteCase("confirmed OfficialVehicle", true, 1, "MNC00000", false, CouiPreviewMode.OfficialVehicle, true),
        RouteCase("real vehicle state", true, 1, "SYNTHETIC-CAR", false, CouiPreviewMode.None, false),
    )
    for (case in routeCases) {
        val mode = couiPreviewMode(case.accountsLoaded, case.accountCount, case.selectedVin)
        eq(mode, case.expectedMode, "production preview classification: " + case.label)
        eq(CouiVehicleSettingPreview.required(preview = mode != CouiPreviewMode.None,
            accountsLoaded = case.accountsLoaded, noVehicleConfirmed = case.noVehicleConfirmed),
            case.expectedPreview, "settings route: " + case.label)
    }

    val page = CouiVehicleSettingPreview.resolve()
    val groupCounts = linkedMapOf(VehicleGroup.Key to 10, VehicleGroup.Ride to 10, VehicleGroup.Assist to 7,
        VehicleGroup.Meter to 7, VehicleGroup.Battery to 7, VehicleGroup.Shortcut to 5, VehicleGroup.Sound to 4,
        VehicleGroup.Light to 10, VehicleGroup.Safety to 5, VehicleGroup.Smart to 2)
    eq(page.groups.keys.toList(), groupCounts.keys.toList(), "preview independently retains ten active groups in order")
    for ((group, count) in groupCounts) {
        eq(page.groups[group]!!.size, count, "preview independent visible group count " + group)
        expect(page.groups[group]!!.all { it.definition.group == group }, "preview keeps rows in display group " + group)
    }
    val rows = page.groups.values.flatten() + page.independent
    eq(page.visibleCount, 68, "preview includes 68 rows without the instrument-only entry")
    eq(page.openableCount, 0, "preview has no openable rows")
    eq(page.editableCount, 0, "preview has no editable rows")
    eq(rows.map { it.definition }.toSet(), CouiVehicleSettingCatalog.visibleEntries.filterNot { it.id == "local-meter-battery" }.toSet(), "preview excludes instrument-only entry")
    for ((group, groupRows) in page.groups) {
        val groupIds = groupRows.map { it.definition.id }
        val lastDirect = groupRows.indexOfLast(::directlySelectable)
        val firstSecondary = groupRows.indexOfFirst(::requiresSecondaryPage)
        expect(lastDirect < 0 || firstSecondary < 0 || lastDirect < firstSecondary,
            "preview direct controls precede secondary pages " + group)
    }
    eq(rows.map { it.definition.id }.toSet().size, 68, "preview has no duplicate row identities")
    eq(page.independent.map { it.definition.id }, listOf("widget_entry"), "preview retains standalone widget")
    expect(rows.none { it.definition.id in setOf("buttonTest", "drivingRecorderSetting.privacyMode") },
        "preview never restores the two hidden retained definitions")
    eq(rows.filter { it.setting == null }.map { it.definition.id }.toSet(), setOf("inductive-unlock",
        "local-seat-visibility", "local-controller", "action-cast", "action-carlife", "action-wallpaper", "action-firmware",
        "action-audio", "local-external-device", "widget_entry"), "preview retains every local and navigation row")

    val stableSamples = mapOf("ecoMaxSpeed" to "42", "streetMaxSpeed" to "58", "sportMaxSpeed" to "78",
        "chargePower" to "350", "current" to "9.8", "batteryInfo" to "702", "lowPower" to "40",
        "soundEffectSetting.soundSize" to "70", "ckMode" to "independent", "tireBand" to "1.9–2.8",
        "originNfc" to "", "vehicleShare" to "")
    for ((id, expected) in stableSamples) {
        eq(CouiVehicleSettingPreview.rawValue(spec(id)), expected, "independent stable synthetic sample " + id)
        eq(rows.single { it.definition.id == id }.setting!!.raw, expected, "resolved synthetic sample " + id)
    }
    for (row in rows) {
        val id = row.definition.id
        expect(!row.enabled && !row.canOpen && !row.canEdit, "preview row is fully disabled " + id)
        val setting = row.setting ?: continue
        val sample = setting.spec
        val raw = setting.raw
        expect(setting.visible && !setting.supported && !setting.canOpen && !setting.canEdit,
            "preview setting never claims real support or grants access " + id)
        eq(setting.issue, null, "preview does not invent a live-state issue " + id)
        eq(setting.explanation, null, "preview does not invent live-state diagnostics " + id)
        eq(raw, CouiVehicleSettingPreview.rawValue(sample), "resolved raw is produced by preview policy " + id)
        repeat(3) { eq(CouiVehicleSettingPreview.rawValue(sample), raw, "preview raw is deterministic " + id) }
        when {
            sample.bodyKind in setOf("nfc", "share") -> eq(raw, "", "management navigation has no fabricated state " + id)
            sample.bodyKind == "tire_band" -> eq(raw, "1.9–2.8", "synthetic tire interval is stable")
            sample.bodyKind == "ck_mode" -> expect(raw in setOf("independent", "combo"), "preview shortcut mode is legal")
            sample.control == VehicleControl.Switch -> expect(raw in setOf("0", "1"), "preview switch is legal " + id)
            sample.control == VehicleControl.Palette -> expect(raw.toIntOrNull() in 1..24, "preview palette is legal " + id)
            sample.control == VehicleControl.Slider -> {
                val number = raw.toFloatOrNull()
                expect(number != null && number.isFinite() && number in sample.range, "preview slider range is legal " + id)
                if (number != null && sample.steps > 0) {
                    val unit = (sample.range.endInclusive - sample.range.start) / (sample.steps + 1)
                    val tick = (number - sample.range.start) / unit
                    expect(kotlin.math.abs(tick - kotlin.math.round(tick)) < 0.0001f, "preview slider uses an actual tick " + id)
                }
            }
            sample.control == VehicleControl.Value -> expect(raw.toDoubleOrNull()?.isFinite() == true, "preview numeric read-only value is finite " + id)
            else -> expect(raw.isNotBlank(), "preview choice has a sample " + id)
        }
        if (sample.options.isNotEmpty()) expect(sample.options.any { it.first == raw }, "preview sample belongs to displayed options " + id)
        if (sample.bodyKind.startsWith("speed:")) expect(raw.toIntOrNull() in 0..999, "preview speed is a legal integer " + id)
        if (sample.bodyKind == "chargePower") expect(raw.toIntOrNull()?.let { it > 0 } == true, "preview charge power uses positive watts")
    }
    repeat(3) { eq(CouiVehicleSettingPreview.resolve(), page, "preview page is deterministic") }
    val localized = CouiVehicleSettingPreview.resolve(text)
    val localizedRows = localized.groups.values.flatten() + localized.independent
    eq(localizedRows.map { it.definition.id to it.setting?.raw }, rows.map { it.definition.id to it.setting?.raw },
        "localizing labels cannot change synthetic values or visible inventory")
    expect(localizedRows.all { !it.enabled && !it.canOpen && !it.canEdit && it.setting?.canOpen != true && it.setting?.canEdit != true },
        "localized preview remains fully disabled")
}

private fun resolverContract() {
    val ae7 = VehicleSettingsContext(model = "AE7")
    val values = json("mileageUnit" to 1, "powerMode" to 1, "ecoMaxSpeed" to 49, "streetMaxSpeed" to 49, "sportMaxSpeed" to 49, "customButtonLeft" to 5,
        "chargingPower" to 750, "maximumSpeed" to 1, "maximumSpeedLimit" to 20)
    val snapshot = VehicleSettingsSnapshot(values = values)
    for (shared in listOf(false, true)) {
        val context = ae7.copy(shared = shared)
        expect(resolve("mileageUnit", context, snapshot).canEdit, "ordinary setting open to both roles with readback")
        expect(!resolve("tireBand", context, snapshot).canOpen, "missing cloud tire config is unavailable")
        val tire = snapshot.copy(tireSettingsLoaded = true)
        expect(resolve("tireBand", context, tire).canOpen, "valid cloud config can be inspected by both roles")
        eq(resolve("tireBand", context, tire).canEdit, !shared, "shared tire thresholds remain read only")
        expect(!resolve("tireBand", context.copy(loading = true), tire).canEdit, "cloud tire read blocks editing")
        expect(!resolve("tireBand", context.copy(demo = true), tire).supported, "demo never invents cloud tire config")
        for (flag in listOf("isSupport", "isSupportSetting")) {
            val cap = json("functionCode" to "MILEAGE_UNIT").put(flag, false)
            expect(!resolve("mileageUnit", context, snapshot.copy(capabilities = listOf(cap))).supported, "explicit capability false disables " + flag)
        }
        expect(resolve("mileageUnit", context, snapshot.copy(capabilities = emptyList())).supported, "missing capability is distinct from false")
        expect(!resolve("mileageUnit", context, snapshot.copy(values = JSONObject())).supported, "missing state never fabricated")
        expect(!resolve("dualPower", context.copy(model = "AE4"), snapshot).modelAllowed, "AE7 model restriction retained")
        for (id in listOf("originNfc", "vehicleShare")) eq(resolve(id, context, snapshot).canOpen, !shared, "management restriction " + id)
        val charge = snapshot.copy(capabilities = listOf(capability("CHARGING_POWER_STANDARD")))
        expect(resolve("chargePower", context, charge).canEdit, "charge available to both roles")
        val speed = snapshot.copy(capabilities = listOf(capability("CUSTOMIZE_MAX_SPEED")), speedReadValid = true)
        for ((id, _) in speedModes) eq(resolve(id, context, speed).canEdit, !shared, "speed special role restriction " + id)
    }
    expect(!resolve("mileageUnit", ae7.copy(loading = true), snapshot).canEdit, "loading disables cloud editing")
    expect(!resolve("mileageUnit", ae7.copy(writing = true), snapshot).canEdit, "writing disables cloud editing")
    eq(resolve("mileageUnit", ae7, snapshot.copy(values = json("mileageUnit" to 999))).issue, CouiSettingDisplayPolicy.Issue.UnknownOption, "unknown choice stays diagnosed")
    val readonly = resolve("easterEggSwitch", ae7, snapshot.copy(values = json("easterEggSwitch" to 1)))
    expect(readonly.supported && !readonly.canEdit, "read-only value has no write affordance")
    eq(readonly.issue, CouiSettingDisplayPolicy.Issue.ReadOnly, "read-only explanation retained")
    eq(resolve("mileageUnit", ae7, VehicleSettingsSnapshot()).issue, CouiSettingDisplayPolicy.Issue.NotLoaded, "unloaded data diagnosed")
    val invalidSwitch = resolve("cruiseControlHold", ae7, snapshot.copy(values = json("cruiseControlHold" to "unknown")))
    expect(!invalidSwitch.canEdit, "unknown switch cannot write")
    eq(invalidSwitch.issue, CouiSettingDisplayPolicy.Issue.InvalidValue, "invalid switch diagnosed")
    val speedSnapshot = snapshot.copy(capabilities = listOf(capability("CUSTOMIZE_MAX_SPEED")), speedReadValid = true)
    for ((id, mode) in speedModes) {
        eq(spec(id).key, id, "speed catalog field " + mode)
        eq(spec(id).bodyKind, "speed:" + mode, "speed catalog mode " + mode)
        eq(spec(id).command, "63", "speed catalog command " + mode)
        expect(resolve(id, ae7, speedSnapshot.copy(values = json(id to 49))).canEdit, "own valid speed enables only its row " + mode)
        expect(!resolve(id, ae7, speedSnapshot.copy(speedReadValid = false)).canEdit, "speed requires current read evidence " + mode)
        expect(!resolve(id, ae7, speedSnapshot.copy(values = json(id to true))).canEdit, "Boolean speed is not a valid speed " + mode)
        val perMode = speedSnapshot.copy(values = json(id to 49))
        for (model in listOf("AE4", "AE4 SE+", "AE4 MY25", "AE5", "AE6 昔涟", " ae7 PRO ")) {
            val allowed = resolve(id, ae7.copy(model = model), perMode)
            expect(allowed.visible && allowed.supported && allowed.canOpen && allowed.canEdit, "non-i model shows and enables its valid mode $model $mode")
        }
        for (model in listOf("AE5i Pro", "AE5I Pro", "ae5i pro", "AE7i", "i-AE4", "", " ", "\t\n")) {
            val blocked = resolve(id, ae7.copy(model = model), perMode)
            expect(!blocked.supported && !blocked.canOpen && !blocked.canEdit, "i or blank model disables mode $model $mode")
            if (CouiVehicleSettingPolicy.isAe5Family(model)) expect(!blocked.visible, "AE5i hides unsupported speed mode $mode")
        }
        val nonI = ae7.copy(model = "AE4 SE+")
        for (context in listOf(nonI.copy(shared = true), nonI.copy(demo = true), nonI.copy(loading = true), nonI.copy(writing = true))) {
            expect(!resolve(id, context, perMode).canEdit, "newly allowed model retains session/role guards $mode $context")
        }
        for (caps in listOf(emptyList(), listOf(capability("CUSTOMIZE_MAX_SPEED", false)), listOf(capability("CUSTOMIZE_MAX_SPEED").put("isSupportSetting", false)))) {
            expect(!resolve(id, nonI, perMode.copy(capabilities = caps)).canEdit, "non-i model still requires explicit capability $mode")
        }
        expect(!resolve(id, nonI, perMode.copy(speedReadValid = false)).canEdit, "non-i model still needs a successful current read $mode")
        expect(!resolve(id, nonI, perMode.copy(values = json(id to true))).canEdit, "non-i model still needs its own valid speed $mode")
        expect(!resolve(id, ae7.copy(demo = true), speedSnapshot).canEdit, "demo does not enable speed write " + mode)
        val adjacent = JSONObject().apply { speedModes.filter { it.first != id }.forEach { put(it.first, 49) } }
        val missing = resolve(id, ae7, speedSnapshot.copy(values = adjacent))
        expect(!missing.supported && !missing.canEdit && missing.raw.isEmpty(), "adjacent valid modes cannot supply missing speed " + mode)
    }
    eq(CouiVehicleSettingResolver.valueOf(spec("maximumSpeed"), snapshot), "20", "maximum speed gate resolves display value")
    eq(CouiVehicleSettingResolver.valueOf(spec("maximumSpeed"), snapshot.copy(values = json("maximumSpeed" to 0, "maximumSpeedLimit" to 20))), "0", "closed speed gate resolves off")
    for (missing in listOf(json("maximumSpeedLimit" to 20), json("maximumSpeed" to "unknown", "maximumSpeedLimit" to 20))) {
        val resolved = resolve("maximumSpeed", ae7, snapshot.copy(values = missing))
        eq(resolved.raw, "", "missing or malformed maximum-speed gate remains unknown")
        expect(!resolved.canEdit && !resolved.canOpen, "unknown maximum-speed gate cannot open a write affordance")
        eq(CouiVehicleSettingActions.comparisonValue(missing, spec("maximumSpeed")), "", "write comparison preserves unknown gate")
    }
    val enabledWithoutLimit = json("maximumSpeed" to 1)
    eq(resolve("maximumSpeed", ae7, snapshot.copy(values = enabledWithoutLimit)).raw, "", "enabled gate without limit remains unknown")
    eq(CouiVehicleSettingResolver.valueOf(spec("current"), snapshot.copy(battery = json("current" to 3.5))), "3.5", "charge current reads battery boundary")
    val movedCapabilities = listOf("easyReadyGo" to "EASY_RIDE", "easyReadyGoV2" to "EASY_RIDE",
        "cushionSensor" to "E_CUSHION_SENSOR", "edgeSupportSensing" to "EDGE_SUPPORT_SENSING",
        "cruiseControlHold" to "CRUISE_CONTROL_HOLD", "steepSlopeDescent" to "STEEP_SLOPE_DESCENT", "extendedRange" to "EXTENDED_RANGE")
    for ((id, code) in movedCapabilities) for (shared in listOf(false, true)) {
        val evidence = snapshot.copy(values = json(spec(id).key to 1), capabilities = listOf(capability(code)))
        val context = ae7.copy(shared = shared)
        val resolved = resolve(id, context, evidence)
        expect(resolved.supported && resolved.canEdit && resolved.visible, "moved setting retains both-role resolver behavior " + id)
        expect(!resolve(id, context, evidence.copy(capabilities = listOf(capability(code, false)))).canEdit, "moved setting honors explicit capability denial " + id)
        expect(!resolve(id, context, evidence.copy(values = JSONObject())).canEdit, "moved setting requires its own readback " + id)
        expect(!resolve(id, context.copy(loading = true), evidence).canEdit, "moved setting honors loading guard " + id)
        expect(!resolve(id, context.copy(writing = true), evidence).canEdit, "moved setting honors writing guard " + id)
        val actualPage = CouiVehicleSettingResolver.resolvePage(context, evidence, text)
        val actualRow = actualPage.groups.values.flatten().single { it.definition.id == id }
        eq(actualRow.setting, resolved, "page delegates moved setting to unchanged resolver " + id)
    }
    val recorderSnapshot = snapshot.copy(values = field(JSONObject(), "drivingRecorderSetting.privacyMode", 1))
    val recorderSetting = resolve("drivingRecorderSetting.privacyMode", ae7, recorderSnapshot)
    expect(recorderSetting.supported && !recorderSetting.canEdit, "hidden recorder remains directly resolvable read-only setting API spec")
    eq(recorderSetting.issue, CouiSettingDisplayPolicy.Issue.ReadOnly, "hidden recorder read-only diagnosis retained")
    val actualPage = CouiVehicleSettingResolver.resolvePage(ae7, recorderSnapshot, text)
    expect((actualPage.groups.values.flatten() + actualPage.independent).none { it.definition.id == "drivingRecorderSetting.privacyMode" }, "hidden recorder absent from actualPage with valid readback")
    val noVehicle = CouiVehicleSettingResolver.resolvePage(ae7.copy(hasVehicle = false), snapshot, text)
    expect(noVehicle.groups.isEmpty() && noVehicle.independent.isEmpty(), "no-vehicle page contains no vehicle rows")
    eq(noVehicle.visibleCount, 0, "no-vehicle count zero")
    for (model in listOf("AE4 MY25", "AE7", "unknown")) for (combo in listOf(false, true)) for (demo in listOf(false, true)) {
        val context = ae7.copy(model = model, combo = combo, demo = demo, seatLoaded = true, seatEditable = true, showUnavailable = true)
        val page = CouiVehicleSettingResolver.resolvePage(context, snapshot, text)
        val rows = page.groups.values.flatten() + page.independent
        eq(page.groups.keys.toList(), CouiVehicleSettingCatalog.orderedGroups, "page group order " + model)
        eq(page.visibleCount, rows.size, "visible count derives from actual rows")
        eq(page.openableCount, rows.count { it.canOpen }, "openable count derives from actual rows")
        eq(page.editableCount, rows.count { it.canEdit }, "editable count derives from actual rows")
        eq(rows.map { it.definition.id }.toSet().size, rows.size, "resolved rows remain unique")
        expect(rows.all { it.definition.visibleInLayout }, "page only renders layout-visible definitions")
        expect(rows.none { it.definition.id in setOf("buttonTest", "drivingRecorderSetting.privacyMode") }, "hidden button test and recorder absent for every model/mode/demo")
        if (demo) eq(page.visibleCount, 68, "demo shows complete visible layout")
        else {
            // 眼睛开启时恢复灰显条目。自定义电池续航须收到当前仪表回执。
            val catalogIds = CouiVehicleSettingCatalog.orderedGroups.flatMap { group ->
                CouiVehicleSettingCatalog.rows(group, CouiVehicleSettingPolicy.isJoystick(model), combo, false).map { it.id }
            } + CouiVehicleSettingCatalog.visibleEntries.filter { it.slot == VehicleEntrySlot.Independent }.map { it.id }
            eq(rows.map { it.definition.id }.toSet(), catalogIds.toSet() - "local-meter-battery", "eye-on page lists every layout row " + model)
        }
        expect(rows.all { it.setting?.visible != false || (!it.enabled && !it.canOpen) },
            "inapplicable rows are grey instead of removed")
    }
    // 默认只过滤实际灰显行；开关只影响展示，不能改变权限或既有协议目录。
    fun pageRows(context: VehicleSettingsContext, evidence: VehicleSettingsSnapshot = snapshot) =
        CouiVehicleSettingResolver.resolvePage(context, evidence, text).let { it.groups.values.flatten() + it.independent }
    val ae5 = VehicleSettingsContext(model = " ae5 ", showUnavailable = true)
    val ae5i = ae5.copy(model = "AE5i Pro")
    val assistValues = field(field(json("radarRcw" to 1, "radarBsd" to 0), "driverAssistSetting.laneAssist", 0),
        "driverAssistSetting.reverseImage", 0)
    val withoutHardware = snapshot.copy(values = assistValues, capabilities = emptyList())
    val hardwareIds = setOf("radarBsd", "radarRcw", "driverAssistSetting.laneAssist", "driverAssistSetting.reverseImage")
    val unsupportedIds = hardwareIds + setOf("dualPower", "ecoMaxSpeed", "streetMaxSpeed", "sportMaxSpeed",
        "local-controller", "ckMode", "customButtonLeft", "customButtonRight", "customButtonCombination",
        "lightEffectSetting.ecoColor")
    for (context in listOf(ae5, ae5i)) {
        val revealed = pageRows(context, withoutHardware)
        val greyed = revealed.filter { it.definition.id in unsupportedIds }
        expect(greyed.isNotEmpty(), "unsupported AE5 hardware and other model rows stay listed with eye enabled")
        // local-controller 这类灰显但仍可打开说明的入口保持 canOpen，视觉灰显由 enabled 决定。
        expect(greyed.all { !it.enabled && !it.canEdit },
            "unsupported rows are grey (disabled) instead of being removed")
        expect(pageRows(context.copy(showUnavailable = false), withoutHardware).none { it.definition.id in unsupportedIds },
            "eye off still hides every grey row")
        expect(revealed.any { it.definition.id == "mileageUnit" },
            "applicable unavailable row can still be revealed")
        expect(!resolve("radarBsd", context, withoutHardware).canEdit, "default radar value cannot grant write access")
        expect(!resolve("driverAssistSetting.reverseImage", context, withoutHardware).canEdit, "default camera value cannot grant write access")
    }
    val radar = capability("RADAR_BLIND_MONITOR").put("blueToothServiceCodeList", JSONArray().put(json("functionName" to "RADAR_RCW")))
    val withHardware = withoutHardware.copy(capabilities = listOf(radar, capability("VISUAL_ASSIST_DRIVING"), capability("REVERSE_IMAGING", setting = false)))
    val plainRcw = pageRows(ae5, withHardware).single { it.definition.id == "radarRcw" }
    expect(!plainRcw.enabled && !plainRcw.canOpen, "plain AE5 keeps RCW listed as a grey row")
    expect(!resolve("radarRcw", ae5, withHardware).canEdit, "plain AE5 cannot send RCW commands")
    val equippedIds = pageRows(ae5i, withHardware).map { it.definition.id }
    expect(equippedIds.containsAll(listOf("radarRcw", "radarBsd", "driverAssistSetting.laneAssist")), "AE5i variant retains explicitly supported hardware")
    val reverseRow = pageRows(ae5i, withHardware).single { it.definition.id == "driverAssistSetting.reverseImage" }
    expect(!reverseRow.enabled && !reverseRow.canEdit, "explicit no-setting hardware stays grey instead of disappearing")
    for (context in listOf(ae5, ae5i)) for (showUnavailable in listOf(false, true)) {
        val filtered = CouiVehicleSettingResolver.resolvePage(context.copy(showUnavailable = showUnavailable), withHardware, text)
        val catalog = CouiVehicleSettingCatalog
        eq(filtered.groups.keys.toList(), catalog.orderedGroups.filter { it in filtered.groups }, "AE5 filtering preserves group order")
        for ((group, rows) in filtered.groups) {
            val ids = rows.map { it.definition.id }
            val expected = catalog.visibleEntries.filter { it.group == group && it.id in ids }.map { it.id }
                .sortedBy { id ->
                    val row = rows.single { it.definition.id == id }
                    when { directlySelectable(row) -> 0; requiresSecondaryPage(row) -> 2; else -> 1 }
                }
            eq(ids, expected, "AE5 filtering preserves row order in " + group)
        }
    }
    val deniedRcw = pageRows(ae5i, withHardware.copy(capabilities = withHardware.capabilities + capability("RADAR_RCW", setting = false)))
        .single { it.definition.id == "radarRcw" }
    expect(!deniedRcw.enabled && !deniedRcw.canEdit, "direct RCW denial greys the row instead of hiding it")
    expect(pageRows(ae7.copy(showUnavailable = true), withoutHardware).any { it.definition.id == "dualPower" }, "AE7 inventory remains available")

    val cushionCap = listOf(capability("E_CUSHION_SENSOR"))
    val legacySeat = snapshot.copy(capabilities = cushionCap, values = json("cushionSensor" to 1))
    val electronicSeat = snapshot.copy(capabilities = cushionCap, values = electronicSeatValues(1, 0))
    eq(resolve("cushionSensor", ae5i, legacySeat).raw, "1", "legacy seat uses mechanical readback")
    val electronicRow = resolve("cushionSensor", ae5i, electronicSeat)
    eq(electronicRow.spec.rowKey, "cushionSensor", "electronic seat preserves row ID")
    eq(pageRows(ae5i, electronicSeat).map { it.definition.id }, pageRows(ae5i, legacySeat).map { it.definition.id },
        "electronic seat preserves the visible row position")
    eq(electronicRow.spec.key, "ecushionSensor", "electronic seat uses distinct property")
    eq(electronicRow.raw, "0", "mechanical readback cannot override electronic seat")
    expect(electronicRow.canEdit, "explicit electronic seat off enables edit")
    expect(!resolve("cushionSensor", ae5i, electronicSeat.copy(values = electronicSeatValues(1))).canEdit,
        "missing electronic value cannot borrow mechanical readback")
    val notes = JSONArray().put(json("functionName" to "ecushionSensor_01", "content" to "车辆当前不可修改"))
        .put(json("functionName" to "cushionSensor_01", "content" to "其他设置"))
        .put(json("functionName" to "ecushionSensor_02", "content" to "车辆当前不可修改"))
        .put(json("functionName" to "ecushionSensor_03", "content" to ""))
    eq(CouiVehicleSettingResolver.vehicleNotes(electronicRow.spec, electronicSeatValues(1, 0).put("disabledContent", notes)),
        listOf("车辆当前不可修改"), "setting notes are matched to the actual field and deduplicated")

    val availableRows = pageRows(ae7)
    val completeRows = pageRows(ae7.copy(showUnavailable = true))
    expect(availableRows.size < completeRows.size, "default hides unavailable rows")
    expect(availableRows.any { it.definition.id == "mileageUnit" }, "valid cloud choice remains visible")
    expect(availableRows.none { it.definition.id in setOf("cruiseControlHold", "local-controller") }, "missing state and grey clickable entries hidden")
    expect(availableRows.any { it.definition.id == "local-seat-visibility" && it.enabled && it.canOpen }, "local seat visibility stays visible and enabled")
    expect(completeRows.any { it.definition.id == "cruiseControlHold" }, "eye restores unavailable row")
    for (row in availableRows) eq(row, completeRows.single { it.definition.id == row.definition.id }, "eye never grants permission " + row.definition.id)
    val readOnlyRows = pageRows(ae7, snapshot.copy(values = json("easterEggSwitch" to 1)))
    expect(readOnlyRows.any { it.definition.id == "easterEggSwitch" && !it.canEdit }, "valid read-only information is not grey")
    for (busy in listOf(ae7.copy(loading = true), ae7.copy(writing = true), ae7.copy(seatSaving = true)))
        eq(pageRows(busy).map { it.definition.id }, availableRows.map { it.definition.id }, "temporary busy state does not hide rows")
    val filteredPage = CouiVehicleSettingResolver.resolvePage(ae7, snapshot, text)
    expect(filteredPage.groups.values.all { it.isNotEmpty() }, "no empty group after filtering")
    eq(filteredPage.groups.keys.toList(), CouiVehicleSettingCatalog.orderedGroups.filter { it in filteredPage.groups }, "filter preserves catalog order")
    eq(filteredPage.visibleCount, availableRows.size, "counts match filtered rows")
    val allLayoutIds = CouiVehicleSettingCatalog.visibleEntries.map { it.id }
    expect(completeRows.all { it.definition.id in allLayoutIds }, "eye cannot restore layout-removed entries")
    val single = spec("customButtonSingle")
    val oldOptions = CouiVehicleSettingResolver.options(single, snapshot.copy(inductiveGeneration = 2), text)
    val newOptions = CouiVehicleSettingResolver.options(single, snapshot.copy(inductiveGeneration = 3), text)
    eq(oldOptions.options.size, 23, "legacy button option generation")
    eq(newOptions.options.map { it.first }, listOf("0", "1", "7", "11", "12", "13", "18", "19"), "generation three exact option codes")
    expect(oldOptions.optionLabels["7"] != newOptions.optionLabels["7"], "same numeric button code retains generation-specific naming")
    val cloud = capability("CUSTOM_BUTTON_LOW").put("customButtonCodeList", json("customButtonSingle" to JSONArray().put(json("commandCode" to 6, "functionName" to "synthetic-cloud-action"))))
    val cloudOptions = CouiVehicleSettingResolver.options(single, snapshot.copy(capabilities = listOf(cloud)), text)
    eq(cloudOptions.options.first().first, "6", "cloud button option order preserved")
    eq(cloudOptions.optionLabels["6"], "synthetic-cloud-action", "cloud option name retained")
    val rawPower = JSONArray().put(json("key" to "1900", "value" to "0")).put(json("key" to "350", "value" to "9")).put(json("key" to "invalid", "value" to "7"))
    val powers = CouiVehicleSettingResolver.parseChargePowerOptions(rawPower)
    eq(powers.map { it.watts to it.gear }, listOf(350 to "9", 1900 to "0"), "real charge gear zero and non-contiguous values preserved")
    val powerSpec = CouiVehicleSettingResolver.options(spec("chargePower"), snapshot.copy(powers = powers), text)
    eq(powerSpec.options.map { it.first }, listOf("350", "1900"), "power choices use watts not gear ordinal")
    eq(powerSpec.optionLabels["1900"], "cvp_watts:1900", "power label describes watts")
    val lithium = snapshot.copy(values = json("chargingPower" to 200), powers = powers,
        battery = json("batteryInfoList" to JSONArray().put(json("batteryTemp" to 24, "current" to 3.5))))
    val slider = resolve("chargePower", snapshot = lithium)
    expect(slider.canEdit && slider.spec.control == VehicleControl.Slider, "nested lithium evidence opens watt slider")
    eq(slider.spec.options.first().first, "200", "out-of-range real watt reading stays selectable as current")
    eq(slider.spec.steps, slider.spec.options.size - 2, "Compose slider has exactly one grid point per watt option")
    eq(slider.spec.optionLabels["1900"], "cv_unlimited", "lithium last option has localized unlimited label")
    expect(!resolve("chargePower", snapshot = lithium.copy(capabilities = listOf(capability("CHARGING_POWER_STANDARD", true, false)))).canEdit,
        "explicit write denial defeats valid watt evidence")
    eq(resolve("chargePower", snapshot = lithium.copy(values = json())).spec.control, VehicleControl.Choice,
        "unknown current preserves the non-slider option path")
    expect(resolve("batteryInfo", snapshot = lithium).canOpen && !resolve("batteryInfo", snapshot = lithium).canEdit,
        "live battery information opens its read-only sheet")
    eq(resolve("current", VehicleSettingsContext(model = "AE5"), lithium).raw, "3.5", "nested current is real data, independent of model")
}

private fun activityProjectionContract() {
    val values = json("mileageUnit" to 1, "chargingPower" to 350, "current" to 3.5,
        "customButtonSingle" to 7, "customButtonLeft" to 7, "customButtonRight" to 11,
        "ecoMaxSpeed" to 49, "streetMaxSpeed" to 59, "sportMaxSpeed" to 69)
    val powers = CouiVehicleSettingResolver.parseChargePowerOptions(JSONArray()
        .put(json("key" to "350", "value" to "9")).put(json("key" to "1900", "value" to "0")))
    val evidence = VehicleSettingsSnapshot(values = values, powers = powers, inductiveGeneration = 3,
        speedReadValid = true, tireSettingsLoaded = true, meterBatteryConfirmed = true,
        capabilities = listOf(capability("CUSTOMIZE_MAX_SPEED")),
        battery = json("batteryInfoList" to JSONArray().put(json("batteryTemp" to 24, "current" to 3.5))))
    for (model in listOf("AE7", "AE4 MY25", "AE5i Pro", "AE3"))
        for (demo in listOf(false, true)) for (shared in listOf(false, true))
            for (show in listOf(false, true)) for (combo in listOf(false, true)) {
                val idle = VehicleSettingsContext(model = model, demo = demo, shared = shared,
                    showUnavailable = show, combo = combo, seatLoaded = true, seatEditable = true)
                var idleLabels = 0
                val idlePage = CouiVehicleSettingResolver.resolvePage(idle, evidence) { id, args ->
                    idleLabels++; text(id, args)
                }
                for (loading in listOf(false, true)) for (writing in listOf(false, true))
                    for (seatSaving in listOf(false, true)) {
                        val busy = idle.copy(loading = loading, writing = writing, seatSaving = seatSaving)
                        var actualLabels = 0
                        val actual = CouiVehicleSettingResolver.resolvePage(busy, evidence) { id, args ->
                            actualLabels++; text(id, args)
                        }
                        fun expected(row: ResolvedVehicleEntry): ResolvedVehicleEntry {
                            val setting = row.definition.setting?.let {
                                CouiVehicleSettingResolver.resolve(it, busy, evidence, text)
                            }
                            val result = when {
                                setting != null -> row.copy(setting = setting, enabled = setting.supported,
                                    canOpen = setting.canOpen, canEdit = setting.canEdit)
                                row.definition.id == "local-seat-visibility" -> row.copy(
                                    enabled = !seatSaving, canOpen = !seatSaving, canEdit = !seatSaving)
                                else -> row
                            }
                            return if (setting?.visible != false) result
                                else result.copy(enabled = false, canOpen = false, canEdit = false)
                        }
                        val expectedGroups = idlePage.groups.mapValues { (_, rows) -> rows.map(::expected)
                            .sortedBy { row -> CouiVehicleSettingCatalog.visibleEntries.indexOf(row.definition) }
                            .sortedBy { row -> when { directlySelectable(row) -> 0; requiresSecondaryPage(row) -> 2; else -> 1 } } }
                        eq(actual.groups, expectedGroups, "single-pass projection preserves all fields/order: $busy")
                        eq(actual.independent, idlePage.independent.map(::expected), "independent activity contract: $busy")
                        eq(actualLabels, idleLabels, "activity does not decode option labels twice: $busy")
                    }
            }
    // Shared JSON is mutable: real pages must continue observing updates, not cache by object identity.
    val context = VehicleSettingsContext(model = "AE7", showUnavailable = true)
    fun mileage() = CouiVehicleSettingResolver.resolvePage(context, evidence, text).groups.values.flatten()
        .single { it.definition.id == "mileageUnit" }.setting!!.raw
    eq(mileage(), "1", "live JSON initial read")
    values.put("mileageUnit", 2)
    eq(mileage(), "2", "same JSON reference is re-read after mutation")
}

private fun actionContract() {
    val vin = "SYNTHETIC-VIN-ARCHITECTURE"
    val before = json("withdrawalStartTime" to "08:12:00", "withdrawalEndTime" to "20:45:00")
    fun requests(id: String, value: String) = CouiVehicleSettingActions.requests(spec(id), value, vin, before)
    val ordinary = requests("mileageUnit", "2").single()
    eq(ordinary.endpoint, "set_property", "ordinary endpoint")
    eq(ordinary.body.keys().asSequence().toSet(), setOf("commond", "commondParam", "relatedFunctions", "vcu", "version"), "property body exact shape")
    for (key in listOf("commond", "commondParam", "vcu", "version")) expect(ordinary.body.opt(key) is String, "property string type " + key)
    expect(ordinary.body.isNull("relatedFunctions"), "relatedFunctions wire null")
    eq(ordinary.body.optString("commond"), "2", "ordinary command")
    eq(ordinary.body.optString("vcu"), vin, "synthetic VIN passed through")
    val movedPlans = listOf(Triple("easyReadyGo", "63", "v2"), Triple("easyReadyGoV2", "38", "v2"),
        Triple("cushionSensor", "66", "v2"), Triple("edgeSupportSensing", "73", "v2"),
        Triple("cruiseControlHold", "64", "v2"), Triple("steepSlopeDescent", "109", "v2"), Triple("extendedRange", "72", ""))
    for ((id, command, version) in movedPlans) {
        val request = requests(id, "1").single()
        eq(request.endpoint, "set_property", "moved setting request endpoint unchanged " + id)
        eq(request.body.optString("commond"), command, "moved setting command unchanged " + id)
        eq(request.body.optString("commondParam"), "1", "moved setting parameter unchanged " + id)
        eq(request.body.optString("version"), version, "moved setting version unchanged " + id)
        eq(request.body.optString("vcu"), vin, "moved setting uses captured synthetic VIN " + id)
        eq(request.body.keys().asSequence().toSet(), setOf("commond", "commondParam", "relatedFunctions", "vcu", "version"), "moved property body exact shape " + id)
        for (key in listOf("commond", "commondParam", "vcu", "version")) expect(request.body.opt(key) is String, "moved wire string type " + id + ":" + key)
        expect(request.body.isNull("relatedFunctions"), "moved relatedFunctions remains wire null " + id)
        eq(CouiVehicleSettingActions.verifyTargets(spec(id), "1"), listOf((if (id == "easyReadyGoV2") "easyReadyGo" else id) to "1"), "moved readback target unchanged " + id)
    }
    eq(requests("easyReadyGo", "0").single().body.optString("commond"), "62", "moved easy preset off retains alternate command")
    eq(requests("easyReadyGo", "0").single().body.optString("commondParam"), "1", "moved easy preset off retains parameter one")
    val maximum = requests("maximumSpeed", "25")
    eq(maximum.map { it.body.optString("commond") to it.body.optString("commondParam") }, listOf("71" to "1", "69" to "25"), "maximum speed two-step order")
    eq(requests("maximumSpeed", "0").map { it.body.optString("commond") }, listOf("71"), "off skips second maximum speed step")
    expect(requests("maximumSpeed", "26").isEmpty(), "invalid maximum speed produces no write")
    eq(CouiVehicleSettingActions.verifyTargets(spec("maximumSpeed"), "25"), listOf("maximumSpeed" to "1", "maximumSpeedLimit" to "25"), "two-field maximum speed verification")
    eq(CouiVehicleSettingActions.verifyTargets(spec("maximumSpeed"), "0"), listOf("maximumSpeed" to "0"), "off verifies gate only")
    for ((id, mode) in speedModes) {
        val request = requests(id, "049").single()
        eq(request.endpoint, "set_property", "speed endpoint " + mode)
        eq(request.body.optString("commond"), "63", "speed wire command " + mode)
        val speedParam = JSONObject(request.body.optString("commondParam"))
        eq(speedParam.optString("rideModel"), mode, "speed ride model " + mode)
        expect(speedParam.opt("speed") is Number, "speed inner value is numeric " + mode)
        eq(speedParam.optInt("speed"), 49, "speed leading zeros normalized " + mode)
        eq(CouiVehicleSettingActions.verifyTargets(spec(id), "49"), listOf(id to "49"), "speed reads back its own field " + mode)
    }
    val power = requests("chargePower", "1900").single().body
    eq(power.optString("commondParam"), "1900", "charge sends watts not gear")
    eq(power.optString("version"), "", "charge version empty")
    val volume = requests("soundEffectSetting.soundSize", "50").single()
    eq(volume.endpoint, "set_sound_size", "volume dedicated endpoint")
    expect(volume.body.opt("size") is Number, "volume wire numeric")
    val low = requests("lowPower", "20").single()
    eq(low.endpoint, "set_lowpower", "low power endpoint")
    expect(low.body.opt("value") is String, "low power wire string")
    eq(low.body.optString("ruleId"), "", "low power empty rule ID")
    val phone = requests("lowPowerPhoneReminder", "1").single()
    eq(phone.endpoint, "set_low_power_phone_remind", "phone dedicated endpoint")
    expect(phone.body.opt("lowPowerPhoneReminder") is Number, "phone wire switch numeric")
    eq(phone.body.optString("lowPowerPhoneReminderStartTime"), "08:12:00", "phone preserves start")
    eq(phone.body.optString("lowPowerPhoneReminderEndTime"), "20:45:00", "phone preserves end")
    for (id in listOf("tireBand", "ckMode", "originNfc", "vehicleShare", "easterEggSwitch", "batteryInfo", "current", "drivingRecorderSetting.privacyMode")) expect(requests(id, "1").isEmpty(), "dedicated/local/navigation/read-only avoids generic property plan " + id)
    eq(CouiVehicleSettingActions.verifyTargets(spec("customButtonLeft"), "5"), listOf("customButtonLeft" to "5", "customButtonSingle" to "5", "customButtonLongPress" to "5"), "136 verifies all three affected keys")
    eq(CouiVehicleSettingActions.observedFields(spec("customButtonCombination")), listOf("passwordUnlockSwitch", "lightEffectSetting.pixelLight"), "149 observes side effects")
    eq(CouiVehicleSettingActions.verifyTargets(spec("customButtonCombination"), "5"), listOf("customButtonCombination" to "5"), "observed fields do not become required targets")
    eq(CouiVehicleSettingActions.observedFields(spec("easyReadyGo")).size, 4, "easy preset observes four side effect fields")
    eq(CouiVehicleSettingActions.confirmationFields(spec("easyReadyGo")).size, 4, "easy confirmation names four side effect fields")
    eq(CouiVehicleSettingActions.confirmationFields(spec("customButtonLeft")).size, 2, "136 confirmation fields")
    eq(CouiVehicleSettingActions.confirmationFields(spec("customButtonCombination")).size, 2, "149 confirmation fields")
    val nested = json("nested" to json("boolean" to false, "number" to 2.0, "null" to JSONObject.NULL))
    eq(nested.vehicleSettingValue("nested.boolean"), "0", "JSON false normalized")
    eq(nested.vehicleSettingValue("nested.number"), "2", "JSON number normalized")
    eq(nested.vehicleSettingValue("nested.null"), "", "JSON null stays unknown")
    eq(nested.vehicleSettingValue("absent"), "", "missing stays unknown")
}

private val syntheticActive = CouiAccount("synthetic-active", "synthetic-active-token", "synthetic-active-user")
private val syntheticOwner = CouiAccount("synthetic-owner", "synthetic-owner-token", "synthetic-owner-user")
private fun syntheticState(shared: Boolean = false): CouiState {
    val owner = if (shared) syntheticOwner else syntheticActive
    return CouiState(accounts = listOf(syntheticActive, syntheticOwner), currentAccountId = syntheticActive.id,
        vehicles = listOf(CouiVehicle("SYNTHETIC-VIN-ARCHITECTURE", "synthetic vehicle", owner.id)),
        selectedVin = "SYNTHETIC-VIN-ARCHITECTURE", selectedVehicleAccountId = owner.id, accountEpoch = 11, vehicleEpoch = 22)
}
private fun native(state: CouiState): NativeStore.Session {
    val account = state.account!!; val owner = state.accounts.single { it.id == state.vehicle!!.ownerAccountId }
    return NativeStore.Session(account.id, account.token, account.userid, state.selectedVin, "synthetic vehicle", owner.id, owner.token, owner.userid, state.accountEpoch, state.vehicleEpoch)
}
private fun pending(setting: VehicleSetting = spec("mileageUnit"), value: String = "2", before: JSONObject = json("mileageUnit" to 1), state: CouiState = syntheticState()): PendingVehicleWrite =
    PendingVehicleWrite(setting, value, CouiVehicleSettingActions.comparisonValue(before, setting), state.account!!,
        state.accounts.single { it.id == state.vehicle!!.ownerAccountId }, state.selectedVin, native(state), state.accountEpoch, state.vehicleEpoch)
private fun identityChanges(state: CouiState): List<Pair<String, CouiState>> {
    val active = state.account!!; val owner = state.accounts.single { it.id == state.vehicle!!.ownerAccountId }
    fun replace(account: CouiAccount) = state.copy(accounts = state.accounts.map { if (it.id == account.id) account else it })
    return listOf("account epoch" to state.copy(accountEpoch = 99), "vehicle epoch" to state.copy(vehicleEpoch = 99),
        "active account" to state.copy(currentAccountId = "synthetic-missing"), "active token" to replace(active.copy(token = "synthetic-rotated-token")),
        "active userid" to replace(active.copy(userid = "synthetic-rotated-user")), "owner token" to replace(owner.copy(token = "synthetic-owner-rotated-token")),
        "owner userid" to replace(owner.copy(userid = "synthetic-owner-rotated-user")),
        "owner binding" to state.copy(vehicles = state.vehicles.map { it.copy(ownerAccountId = "synthetic-other-owner") }),
        "VIN" to state.copy(selectedVin = "SYNTHETIC-OTHER-VIN"), "no vehicle" to state.copy(vehicles = emptyList()),
        "owner removed" to state.copy(accounts = state.accounts.filter { it.id != owner.id }))
}
private fun guardContract() {
    for (shared in listOf(false, true)) {
        val state = syntheticState(shared); val write = pending(state = state)
        expect(CouiVehicleWriteGuard.validIdentity(write, state, 1), "current identity accepted for both roles")
        for ((reason, changed) in identityChanges(state)) expect(!CouiVehicleWriteGuard.validIdentity(write, changed, 1), "stale confirmation rejects " + reason)
        for (receipt in listOf(0, -1, 2)) expect(!CouiVehicleWriteGuard.validIdentity(write, state, receipt), "revoked/unknown native receipt rejects confirmation")
    }
    val state = syntheticState(true); val regular = spec("mileageUnit"); val values = json("mileageUnit" to 1)
    fun prepare(setting: VehicleSetting = regular, value: String = "2", current: String = "1", supported: Boolean = true,
        frozen: CouiState = state, vin: String = state.selectedVin, accountEpoch: Long = state.accountEpoch,
        vehicleEpoch: Long = state.vehicleEpoch, loading: Boolean = false, writing: Boolean = false) =
        CouiVehicleWriteGuard.prepare(setting, value, values, current, supported, frozen, vin, accountEpoch, vehicleEpoch, loading, writing)
    val prepared = prepare()!!
    eq(prepared.capture(native(state)).before, "1", "confirmation freezes production comparison value")
    expect(!CouiVehicleWriteGuard.validIdentity(prepared.capture(native(state)), state.copy(accountEpoch = 12), 1), "identity changed while acquiring native snapshot rejects captured draft")
    expect(prepare(supported = false) == null, "unsupported cannot prepare")
    expect(prepare(setting = spec("easterEggSwitch")) == null, "read-only cannot prepare")
    expect(prepare(current = "") == null, "missing current cannot prepare")
    expect(prepare(loading = true) == null && prepare(writing = true) == null, "busy cannot prepare")
    expect(prepare(value = "999") == null, "unknown undeclared choice cannot prepare")
    expect(prepare(vin = "SYNTHETIC-OTHER-VIN") == null, "changed VIN before confirmation rejects prepare")
    expect(prepare(accountEpoch = 99) == null && prepare(vehicleEpoch = 99) == null, "changed epochs before confirmation reject prepare")
    expect(prepare(frozen = state.copy(currentAccountId = "synthetic-missing")) == null, "missing active identity rejects prepare")
    expect(prepare(frozen = state.copy(vehicles = emptyList())) == null, "missing owner identity rejects prepare")
    expect(prepare(setting = spec("buttonTest"), value = "9999", current = "") != null, "button test valid synthetic value prepares")
    expect(prepare(setting = spec("buttonTest"), value = "10000", current = "") == null, "button test invalid value rejected")
    expect(prepare(setting = spec("ecoMaxSpeed"), value = "49", current = "48") != null, "speed valid custom value prepares")
    expect(prepare(setting = spec("ecoMaxSpeed"), value = "49.5", current = "48") == null, "speed decimal rejected")
}

private data class Step(val id: String, val reply: CouiReply = CouiReply(ok = true, data = true), val effect: () -> Unit = {},
    val fail: Exception? = null, val inspectBody: (JSONObject?) -> Unit = {})
private class SyntheticHost(var now: CouiState = syntheticState()) : CouiVehicleSettingsService.Host {
    var receipt = 1; var supported = true
    val steps = ArrayDeque<Step>(); val calls = mutableListOf<String>(); val writes = mutableListOf<JSONObject>()
    val statuses = mutableListOf<String>(); val writingKeys = mutableListOf<String?>(); val updates = mutableListOf<JSONObject>()
    val speedValidity = mutableListOf<Boolean>(); val pauses = mutableListOf<Long>()
    var pauseEffect: (Int) -> Unit = {}
    override fun validIdentity(write: PendingVehicleWrite) = CouiVehicleWriteGuard.validIdentity(write, now, receipt)
    override fun supported(spec: VehicleSetting) = supported
    override suspend fun call(id: String, body: JSONObject?, isCurrent: (() -> Boolean)?): CouiReply {
        expect(steps.isNotEmpty(), "unexpected synthetic call " + id)
        val step = steps.removeFirst(); eq(id, step.id, "synthetic call order")
        calls += id
        if (body != null) { expect(isCurrent != null && isCurrent(), "every write passes current identity callback"); writes += body }
        step.inspectBody(body); step.effect(); step.fail?.let { throw it }; return step.reply
    }
    override fun updateValues(values: JSONObject) { updates += values }
    override fun speedReadValid(valid: Boolean) { speedValidity += valid }
    override fun writing(key: String?) { writingKeys += key }
    override fun status(message: String) { statuses += message }
    override fun text(resource: Int, vararg args: Any): String = OfflineResources.name(resource) + if (args.isEmpty()) "" else ":" + args.joinToString("|")
    suspend fun execute(write: PendingVehicleWrite) {
        CouiVehicleSettingsService(this) { millis -> pauses += millis; pauseEffect(pauses.size) }.execute(write)
        expect(steps.isEmpty(), "every scripted synthetic response was consumed")
    }
    fun read(value: JSONObject) { steps += Step("vehicle_set_info", CouiReply(ok = true, data = value)) }
    fun write(reply: CouiReply = CouiReply(ok = true, data = true), effect: () -> Unit = {}) { steps += Step("set_property", reply, effect) }
    fun finalStatus() = statuses.lastOrNull().orEmpty()
}
private suspend fun serviceContract() {
    val before = json("mileageUnit" to 1); val after = json("mileageUnit" to 2)
    val write = pending(before = before)
    val seatBefore = electronicSeatValues(1, 0)
    val electronicSeat = CouiVehicleSettingResolver.withReadbackField(spec("cushionSensor"), seatBefore)
    val seatWrite = pending(electronicSeat, "1", seatBefore)
    run {
        val host = SyntheticHost(); host.read(seatBefore); host.write(); host.read(electronicSeatValues(0, 1)); host.execute(seatWrite)
        eq(host.writes.single().optString("commond"), "66", "electronic seat uses the verified command")
        eq(host.finalStatus(), "cv_verified", "electronic seat confirms from its own readback")
    }
    run {
        val host = SyntheticHost(); host.read(json("cushionSensor" to 0, "ecushionSensor" to 0)); host.execute(seatWrite)
        expect(host.writes.isEmpty(), "changed seat generation invalidates the pending action")
    }
    run {
        val host = SyntheticHost(); host.read(seatBefore); host.write(); repeat(3) { host.read(electronicSeatValues(1, 0)) }; host.execute(seatWrite)
        eq(host.finalStatus(), "cv_toast_not_applied", "mechanical seat value cannot verify electronic write")
    }
    for ((reason, changed) in identityChanges(syntheticState())) {
        val host = SyntheticHost(changed); host.execute(write)
        expect(host.calls.isEmpty(), "stale before execute sends nothing " + reason)
        eq(host.finalStatus(), "cv_stale", "stale before execute diagnosis")
    }
    for ((reason, changed) in identityChanges(syntheticState(true))) {
        val state = syntheticState(true); val host = SyntheticHost(state)
        host.steps += Step("vehicle_set_info", CouiReply(ok = true, data = before), effect = { host.now = changed })
        host.execute(pending(before = before, state = state))
        expect(host.writes.isEmpty(), "identity changed after fresh read blocks write " + reason)
        eq(host.writingKeys.last(), null, "stale read releases writing")
    }
    run { val host = SyntheticHost(); host.read(json("mileageUnit" to 2)); host.execute(write)
        expect(host.writes.isEmpty(), "concurrent current-value change blocks write"); eq(host.finalStatus(), "cv_current_changed", "concurrent value diagnosis") }
    run { val host = SyntheticHost(); host.supported = false; host.read(before); host.execute(write)
        expect(host.writes.isEmpty(), "support rechecked after fresh read") }
    run { val host = SyntheticHost(); host.steps += Step("vehicle_set_info", CouiReply(ok = false)); host.execute(write)
        expect(host.writes.isEmpty(), "failed initial read blocks write"); eq(host.finalStatus(), "cv_read_error", "initial read failure diagnosis") }
    run { val host = SyntheticHost(); host.read(before); host.write(CouiReply(ok = true, data = false)); host.execute(write)
        eq(host.writes.size, 1, "denied ack was sent once"); expect(host.pauses.isEmpty(), "ack=false does not verify"); eq(host.finalStatus(), "cv_toast_failed", "ack=false is failure") }
    run { val host = SyntheticHost(); host.read(before); host.write(CouiReply(ok = false, data = true)); host.execute(write)
        eq(host.finalStatus(), "cv_toast_failed", "failed transport cannot become accepted") }
    run { val host = SyntheticHost(); host.read(before); host.write(); host.read(after); host.execute(write)
        eq(host.pauses, listOf(650L), "successful write first read delay"); eq(host.finalStatus(), "cv_verified", "readback match verified"); eq(host.writingKeys, listOf("mileageUnit", null), "writing lifetime releases") }
    run { val host = SyntheticHost(); host.read(before); host.write(); repeat(3) { host.read(before) }; host.execute(write)
        eq(host.pauses, listOf(650L, 650L, 650L), "at most three spaced read attempts"); eq(host.calls.count { it == "vehicle_set_info" }, 4, "fresh before plus three verification reads"); eq(host.finalStatus(), "cv_toast_not_applied", "mismatched readback never success") }
    run { val host = SyntheticHost(); host.read(before); host.write(); repeat(3) { host.steps += Step("vehicle_set_info", CouiReply(ok = false)) }; host.execute(write)
        eq(host.finalStatus(), "cv_toast_not_applied", "failed readback never success"); expect(host.updates.isEmpty(), "failed readback publishes no fabricated values") }
    run { val host = SyntheticHost(); host.steps += Step("vehicle_set_info", fail = CancellationException("synthetic-before-send"))
        var cancelled = false; try { host.execute(write) } catch (_: CancellationException) { cancelled = true }
        expect(cancelled && host.writes.isEmpty(), "cancel before send propagates without side effects"); eq(host.writingKeys.last(), null, "cancel before send releases writing") }
    run { val host = SyntheticHost(); host.read(before); host.steps += Step("set_property", fail = CancellationException("synthetic-after-send"))
        var cancelled = false; try { host.execute(write) } catch (_: CancellationException) { cancelled = true }
        expect(cancelled && host.writes.size == 1, "cancel after send records already-sent effect"); expect(host.pauses.isEmpty(), "cancel after send starts no verification"); eq(host.writingKeys.last(), null, "cancel after send releases writing") }
    run { val host = SyntheticHost(); host.read(before); host.steps += Step("set_property", fail = IllegalStateException("synthetic transport failure")); host.execute(write)
        eq(host.finalStatus(), "cv_unconfirmed", "write exception cannot become success"); eq(host.writingKeys.last(), null, "exception releases writing") }
    val maxBefore = json("maximumSpeed" to 0, "maximumSpeedLimit" to 10)
    run { val host = SyntheticHost(); host.read(json("maximumSpeedLimit" to 10))
        host.execute(pending(spec("maximumSpeed"), "25", maxBefore))
        expect(host.writes.isEmpty(), "missing fresh gate cannot match a confirmed off state")
        eq(host.finalStatus(), "cv_current_changed", "missing gate aborts the confirmed write before sending") }
    val maxWrite = pending(spec("maximumSpeed"), "25", maxBefore)
    run { val host = SyntheticHost(); host.read(maxBefore); host.write(CouiReply(ok = true, data = false)); host.execute(maxWrite)
        eq(host.writes.size, 1, "first-step ack=false blocks second command") }
    run { val state = syntheticState(true); val host = SyntheticHost(state); host.read(maxBefore)
        host.write(effect = { host.now = state.copy(vehicles = state.vehicles.map { it.copy(ownerAccountId = syntheticActive.id) }) })
        host.execute(pending(spec("maximumSpeed"), "25", maxBefore, state)); eq(host.writes.size, 1, "same VIN owner changed after first step blocks second") }
    run { val host = SyntheticHost(); host.read(maxBefore); host.write(); host.write(CouiReply(ok = true, data = false)); host.execute(maxWrite)
        eq(host.writes.size, 2, "second-step denial retains already-sent first command"); expect(host.pauses.isEmpty(), "second-step denial skips verification"); eq(host.finalStatus(), "cv_toast_failed", "second-step denial diagnosis") }
    run { val host = SyntheticHost(); host.read(maxBefore); host.write(); host.write(); host.read(json("maximumSpeed" to 1, "maximumSpeedLimit" to 25)); host.execute(maxWrite)
        eq(host.writes.map { it.optString("commond") }, listOf("71", "69"), "service executes both maxspeed commands in order"); eq(host.finalStatus(), "cv_verified", "both maxspeed readback fields verify") }
    run { val host = SyntheticHost(); host.read(before); host.write(); host.pauseEffect = { host.receipt = 0 }; host.execute(write)
        eq(host.calls.size, 2, "receipt revoked during delay prevents verification read"); eq(host.finalStatus(), "cv_stale", "receipt revocation diagnosis") }
    for ((id, mode) in speedModes) {
        val speedBefore = json(id to 48)
        run { val host = SyntheticHost(); host.read(json(id to true)); host.execute(pending(spec(id), "49", speedBefore))
            expect(host.writes.isEmpty(), "fresh Boolean speed blocks write " + mode); eq(host.speedValidity.first(), false, "speed invalidates old evidence before read " + mode); eq(host.finalStatus(), "cvs_speed_not_applicable", "invalid speed diagnosis " + mode) }
        run { val host = SyntheticHost()
            host.read(JSONObject().apply { speedModes.filter { it.first != id }.forEach { put(it.first, 49) } })
            host.execute(pending(spec(id), "49", speedBefore))
            expect(host.writes.isEmpty(), "fresh adjacent modes cannot supply missing speed " + mode); eq(host.finalStatus(), "cvs_speed_not_applicable", "fresh missing mode diagnosis " + mode) }
        run { val host = SyntheticHost(); host.read(speedBefore); host.write(); host.read(json(id to 49)); host.execute(pending(spec(id), "49", speedBefore))
            eq(host.speedValidity, listOf(false, true), "fresh speed read restores evidence " + mode); eq(host.finalStatus(), "cv_verified", "numeric speed verifies " + mode)
            val sent = JSONObject(host.writes.single().optString("commondParam"))
            eq(sent.optString("rideModel"), mode, "service sends the selected mode " + mode) }
    }
    val phoneSpec = spec("lowPowerPhoneReminder")
    val phoneBefore = json("withdrawalStartTime" to "08:00:00", "withdrawalEndTime" to "20:00:00")
    run { val host = SyntheticHost(); host.read(json("withdrawalStartTime" to "09:00:00", "withdrawalEndTime" to "20:00:00")); host.execute(pending(phoneSpec, "1", phoneBefore))
        expect(host.writes.isEmpty(), "noState concurrent time change blocks overwrite"); eq(host.finalStatus(), "cv_current_changed", "noState changed time diagnosis") }
    run { val host = SyntheticHost(); host.read(phoneBefore)
        host.steps += Step("set_low_power_phone_remind", inspectBody = { body -> eq(body!!.optString("lowPowerPhoneReminderStartTime"), "08:00:00", "noState body uses fresh pre-send hours") })
        val fresh = json("withdrawalStartTime" to "08:00:00", "withdrawalEndTime" to "20:00:00", "syntheticFresh" to 1); host.read(fresh)
        host.execute(pending(phoneSpec, "1", phoneBefore)); eq(host.pauses, listOf(650L), "noState refresh exactly once after 650")
        eq(host.updates.single().optInt("syntheticFresh"), 1, "noState publishes fresh response"); eq(host.finalStatus(), "cvp_phone_accepted", "noState reports accepted without fabricated verification"); expect("cv_verified" !in host.statuses, "noState never claims switch readback") }
    run { val host = SyntheticHost(); host.read(phoneBefore); host.steps += Step("set_low_power_phone_remind"); host.steps += Step("vehicle_set_info", CouiReply(ok = false)); host.execute(pending(phoneSpec, "1", phoneBefore))
        expect(host.updates.isEmpty(), "failed noState refresh publishes no fabricated values"); eq(host.finalStatus(), "cvp_phone_accepted", "accepted noState write does not fabricate verified state after failed refresh") }
    run { val host = SyntheticHost(); host.read(phoneBefore); host.steps += Step("set_low_power_phone_remind")
        host.steps += Step("vehicle_set_info", CouiReply(ok = true, data = JSONArray()))
        host.execute(pending(phoneSpec, "1", phoneBefore))
        expect(host.updates.isEmpty(), "non-object phone refresh cannot erase the previous snapshot")
        eq(host.finalStatus(), "cvp_phone_accepted", "malformed read does not change accepted-only phone status") }
    run { val host = SyntheticHost(); host.read(before); host.write(); host.read(before)
        host.steps += Step("vehicle_set_info", CouiReply(ok = true, data = null))
        host.steps += Step("vehicle_set_info", CouiReply(ok = true, data = JSONArray()))
        host.execute(write)
        // The Android/common bridge reconstructs JSON objects; retain exact update count, values and wire types.
        eq(host.updates.map { Json.parseToJsonElement(it.toString()) }, listOf(Json.parseToJsonElement(before.toString())),
            "malformed verification attempts cannot replace the last valid snapshot")
        eq(host.pauses, List(3) { 650L }, "malformed readback still uses bounded retries")
        eq(host.finalStatus(), "cv_toast_not_applied", "malformed readback never verifies") }
    run { val host = SyntheticHost(); val easyBefore = json("easyReadyGo" to 0, "kineticEnergyRecovery" to 0); host.read(easyBefore); host.write(); host.read(json("easyReadyGo" to 1, "kineticEnergyRecovery" to 1))
        host.execute(pending(spec("easyReadyGo"), "1", easyBefore)); expect(host.finalStatus().startsWith("cv_verified") && host.finalStatus().contains("cv_side_changed"), "observed side effect disclosed without failing primary verification") }
}

private suspend fun loaderContract() = kotlinx.coroutines.coroutineScope {
    val calls = mutableListOf<Pair<String, Map<String, String>>>()
    val allStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
    val loaded = async {
        CouiVehicleSettingsLoader.load { id, params ->
            calls += id to params
            if (calls.size == 4) allStarted.complete(Unit)
            allStarted.await()
            CouiReply(ok = id != "charge_power_options", data = id)
        }
    }
    val read = kotlinx.coroutines.withTimeout(2000) { loaded.await() }
    eq(calls.map { it.first }.toSet(), setOf("vehicle_set_items", "vehicle_set_info", "vehicle_home", "charge_power_options"), "loader starts all four production endpoints concurrently")
    eq(calls.single { it.first == "charge_power_options" }.second, mapOf("flag" to "0"), "loader requests real charge options flag zero")
    expect(calls.filter { it.first != "charge_power_options" }.all { it.second.isEmpty() }, "other loader queries have no injected parameters")
    eq(listOf(read.items.data, read.info.data, read.home.data, read.powers.data), listOf("vehicle_set_items", "vehicle_set_info", "vehicle_home", "charge_power_options"), "loader result preserves endpoint association")
    expect(!read.powers.ok && read.items.ok && read.info.ok && read.home.ok, "power failure receipt retained without discarding other read results")
    val partial = CouiVehicleSettingsLoader.load { id, _ -> CouiReply(ok = id != "vehicle_set_info", data = "synthetic-" + id) }
    expect(!partial.info.ok && partial.items.ok && partial.home.ok && partial.powers.ok, "failed settings refresh receipt remains associated with info")
    val entered = mutableSetOf<String>(); val cancelled = mutableSetOf<String>()
    val waiting = kotlinx.coroutines.CompletableDeferred<Unit>()
    val parent = launch {
        CouiVehicleSettingsLoader.load { id, _ ->
            entered += id
            if (entered.size == 4) waiting.complete(Unit)
            try { kotlinx.coroutines.awaitCancellation() } finally { cancelled += id }
        }
    }
    kotlinx.coroutines.withTimeout(2000) { waiting.await() }
    parent.cancel(); parent.join()
    eq(cancelled, entered, "cancelling owner scope cancels every outstanding loader child")
    eq(cancelled.size, 4, "all four loader reads observe cancellation")
}

private fun encoded(value: Any?): Any = when (value) {
    null -> JSONObject.NULL
    is JSONObject, is JSONArray, is String, is Number, is Boolean -> value
    is Enum<*> -> value.name
    is Pair<*, *> -> json("first" to encoded(value.first), "second" to encoded(value.second))
    is ClosedFloatingPointRange<*> -> json("start" to value.start, "endInclusive" to value.endInclusive)
    is Map<*, *> -> JSONObject().apply { value.forEach { (key, item) -> put(key.toString(), encoded(item)) } }
    is Iterable<*> -> JSONArray().apply { value.forEach { put(encoded(it)) } }
    else -> JSONObject().apply {
        value.javaClass.declaredFields.filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }.forEach { member ->
            member.isAccessible = true; put(member.name, encoded(member.get(value)))
        }
    }
}
private fun exportCatalog() {
    for (entry in CouiVehicleSettingCatalog.entries) {
        val item = encoded(entry) as JSONObject
        item.put("visibilityRule", entry.visibilityRule.name).put("eligibilityRule", entry.eligibilityRule.name)
            .put("optionsRule", entry.optionsRule.name).put("actionRef", encoded(entry.actionRef))
        item.put("titleResource", OfflineResources.name(entry.title)).put("resourceIdScope", "offline-symbols")
        item.put("groupTitleResource", entry.group?.let { OfflineResources.name(it.title) } ?: JSONObject.NULL)
        item.put("visibleInLayout", entry.visibleInLayout)
        item.put("businessGroup", entry.setting?.group?.name ?: JSONObject.NULL)
        entry.setting?.let { setting ->
            val detail = item.optJSONObject("setting")!!
            detail.put("titleResource", OfflineResources.name(setting.title)).put("rowKey", setting.rowKey)
            detail.put("options", JSONArray().apply { setting.options.forEach { (value, title) -> put(json("value" to value, "title" to title, "titleResource" to OfflineResources.name(title))) } })
        }
        println(item.toString())
    }
}
fun main(args: Array<String>) = runBlocking {
    if (args.toList() == listOf("--catalog-json")) { exportCatalog(); return@runBlocking }
    catalogContract(); previewContract(); resolverContract(); activityProjectionContract(); actionContract(); guardContract(); serviceContract(); loaderContract()
    println("PASS vehicle settings architecture: " + checks + " assertions; 60 production settings / 71 retained entries / 69 in layout / 10 active groups / 2 hidden; synthetic identities and offline boundary only")
}
