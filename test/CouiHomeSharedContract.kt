package io.github.lswlc33.zeehocoui.ui.home

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import io.github.lswlc33.zeehocoui.ui.CouiTopBarStyle
import io.github.lswlc33.zeehocoui.ui.HomeFallbackProbe
import io.github.suqi8.coui.kmp.basic.SnackbarHostState

/** Runs production model and page delegation logic with a recording platform boundary. */
fun main() {
    var checks = 0
    fun expect(value: Boolean, label: String) { checks++; check(value) { label } }
    val empty = HomePageModel()
    expect(empty.identity == null, "Fresh model has no demo or account identity")
    expect(!empty.locationVisible, "Fresh location is hidden")
    expect(empty.soc == null && empty.validSoc == null, "Missing SOC stays unknown")
    expect(empty.primaryMetricValue == "—" && empty.totalMileage == "—", "Missing readouts stay unknown")
    expect(listOf(empty.todayMileageKm, empty.monthMileageKm, empty.monthRideMinutes, empty.averageSpeed).all { it == null }, "Missing ride values stay unknown")
    expect(empty.rideDays.isEmpty(), "No synthetic ride history")
    expect(!empty.charging && !empty.matchesCapture(empty), "Empty identities cannot authorize a captured action")
    for (soc in listOf(-1.0, -0.01, 100.01, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
        expect(empty.copy(soc = soc).validSoc == null, "Invalid SOC is not clamped into a measurement: $soc")
    }
    for (soc in listOf(0.0, 0.1, 29.5, 50.0, 99.9, 100.0)) {
        expect(empty.copy(soc = soc).validSoc == soc, "Finite boundary/fractional SOC preserved: $soc")
    }
    for (state in listOf(null, "", "0", "2", "true", "charging", " 1")) {
        expect(!empty.copy(chargeState = state).charging, "Only explicit server chargeState 1 means charging: $state")
    }
    expect(empty.copy(chargeState = "1").charging, "Server chargeState 1 means charging")
    for (active in listOf(false, true)) for (busy in listOf(false, true)) for (readOnly in listOf(false, true)) {
        val model = empty.copy(active = active, busy = busy, readOnly = readOnly)
        expect(model.canInteract == (active && !busy && !readOnly), "Inactive, busy or read-only host disables interaction")
    }
    val identity = HomePageIdentity("contract-account", "contract-shared-owner", "contract-vehicle")
    val capture = empty.copy(identity = identity, accountEpoch = 5, vehicleEpoch = 9)
    expect(capture.matchesCapture(capture.copy()), "Equal captured values remain valid")
    expect(capture.matchesCapture(capture.copy(soc = 12.5, busy = true, locationVisible = true)), "Readout changes do not replace identity/epoch validation")
    expect(!capture.matchesCapture(empty), "Missing captured identity is rejected")
    expect(!empty.matchesCapture(capture), "Missing current identity is rejected")
    val changed = listOf(
        capture.copy(identity = identity.copy(accountId = "other-account")),
        capture.copy(identity = identity.copy(vehicleOwnerAccountId = "other-owner")),
        capture.copy(identity = identity.copy(vin = "other-vehicle")),
        capture.copy(accountEpoch = 6),
        capture.copy(vehicleEpoch = 10),
    )
    changed.forEach { model ->
        expect(!model.matchesCapture(capture) && !capture.matchesCapture(model), "Account, owner, VIN and both epochs are independent capture boundaries")
    }
    expect(!capture.copy(accountEpoch = 7).matchesCapture(capture), "Switching account away/back never revives a prior capture")
    expect(!capture.copy(vehicleEpoch = 11).matchesCapture(capture), "Switching vehicle away/back never revives a prior capture")
    val days = listOf(HomeRideDay("d1", 0.0), HomeRideDay("d2", 12.5))
    val observed = capture.copy(todayMileageKm = 0.0, monthMileageKm = 12.5, monthRideMinutes = 90.0, averageSpeed = 8.5, rideDays = days)
    expect(observed.todayMileageKm == 0.0 && observed.monthMileageKm == 12.5, "Measured zero and fractional distance preserved")
    expect(observed.monthRideMinutes == 90.0 && observed.averageSpeed == 8.5 && observed.rideDays == days, "Host production ride projection preserved")

    val calls = mutableListOf<String>()
    val modifier = object : Modifier {}
    val listState = LazyListState()
    val snackbar = SnackbarHostState()
    val back: () -> Unit = { calls += "back" }
    val actions: RowScope.() -> Unit = { calls += "actions" }
    val topBottom: () -> Unit = { calls += "top-bottom" }
    val bottom: () -> Unit = { calls += "bottom" }
    val refresh: () -> Unit = { calls += "refresh" }
    val overlays: () -> Unit = { calls += "overlays" }
    val topContainer: (() -> Unit) -> Unit = { top -> calls += "top-before"; top(); calls += "top-after" }
    val list: LazyListScope.() -> Unit = { calls += "list" }
    val backdrop: (() -> Unit) -> Unit = { page -> calls += "backdrop-before"; page(); calls += "backdrop-after" }
    HomeFallbackProbe.reset()
    HomeSharedPage(
        title = "contract-title", modifier = modifier, subtitle = "contract-subtitle", onBack = back,
        topBarStyle = CouiTopBarStyle.Large, wide = true, actions = actions,
        topBarBottomContent = topBottom, snackbarHostState = snackbar, bottomBar = bottom,
        listState = listState, refreshing = true, onRefresh = refresh, overlays = overlays,
        topBarContainer = topContainer, backdrop = backdrop, content = list,
    )
    val fallback = checkNotNull(HomeFallbackProbe.chrome)
    expect(HomeFallbackProbe.calls == 1, "Common host delegates to its real page once")
    expect(calls == listOf("backdrop-before", "backdrop-after"), "Backdrop encloses common page invocation")
    expect(fallback.title == "contract-title" && fallback.subtitle == "contract-subtitle", "Common page receives titles")
    expect(fallback.modifier === modifier && fallback.topBarStyle == CouiTopBarStyle.Large && fallback.wide, "Common page receives sizing and chrome")
    expect(fallback.onBack === back && fallback.actions === actions && fallback.topBarBottomContent === topBottom, "Common back and toolbar callbacks remain host-owned")
    expect(fallback.snackbarHostState === snackbar && fallback.bottomBar === bottom && fallback.listState === listState, "Common feedback, navigation and scroll state are forwarded")
    expect(fallback.refreshing && fallback.onRefresh === refresh && fallback.overlays === overlays, "Common refresh and overlay lifetimes remain injected")
    expect(fallback.topBarContainer === topContainer && HomeFallbackProbe.content === list, "Common topbar and all lazy slots are forwarded without replacement")

    calls.clear()
    HomeFallbackProbe.reset()
    var injected: HomePageChrome? = null
    HomeSharedPage(
        title = "platform-title", modifier = modifier, subtitle = "platform-subtitle", onBack = back,
        topBarStyle = CouiTopBarStyle.Large, wide = true, transparentBackground = true,
        actions = actions, topBarBottomContent = topBottom, snackbarHostState = snackbar,
        bottomBar = bottom, listState = listState, refreshing = true, onRefresh = refresh,
        overlays = overlays, topBarContainer = topContainer, backdrop = backdrop,
        platformPage = { chrome, content ->
            injected = chrome
            calls += "platform-before"
            expect(content === list, "Platform host retains every original lazy slot")
            chrome.topBarContainer { chrome.actions(object : RowScope {}); chrome.topBarBottomContent() }
            content(object : LazyListScope {})
            chrome.bottomBar()
            chrome.overlays()
            calls += "platform-after"
        }, content = list,
    )
    val platform = checkNotNull(injected)
    expect(HomeFallbackProbe.calls == 0, "Platform injection retains its original page instead of rendering a second page")
    expect(platform.title == "platform-title" && platform.subtitle == "platform-subtitle", "Platform receives titles")
    expect(platform.modifier === modifier && platform.transparentBackground && platform.wide && platform.topBarStyle == CouiTopBarStyle.Large, "Platform receives wallpaper transparency, size and topbar style")
    expect(platform.onBack === back && platform.snackbarHostState === snackbar && platform.listState === listState, "Platform retains feedback, back and scroll objects")
    expect(platform.refreshing && platform.onRefresh === refresh && platform.bottomBar === bottom && platform.overlays === overlays, "Platform retains refresh, bottom navigation and overlays")
    expect(calls == listOf("backdrop-before", "platform-before", "top-before", "actions", "top-bottom", "top-after", "list", "bottom", "overlays", "platform-after", "backdrop-after"), "Both hosts keep original topbar, list, bottom navigation and overlay order inside backdrop")
    println("PASS production shared Home model and page delegation: $checks identity/epoch/unknown/interaction/chrome assertions")
}
