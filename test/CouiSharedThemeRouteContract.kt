package io.github.lswlc33.zeehocoui.navigation

import io.github.lswlc33.zeehocoui.theme.*

fun main() {
    var checks = 0
    fun expect(ok: Boolean) { check(ok); checks++ }
    val defaults = CouiThemePreferences.fromStored(null, null)
    expect(defaults == CouiThemePreferences())
    expect(defaults.accent.key == "cyan" && defaults.mode.key == "system" && !defaults.monetEnabled)
    for (mode in CouiThemeMode.entries) for (accent in CouiAccent.entries) for (monet in listOf(false, true)) {
        val p = CouiThemePreferences.fromStored(mode.key, accent.key, monet)
        expect(p == CouiThemePreferences(mode, accent, monet))
    }
    expect(CouiThemePreferences.fromStored("obsolete", "unknown", true) == CouiThemePreferences(monetEnabled = true))
    expect(CouiThemePreferences.fromStored("", "") == defaults)
    expect(CouiThemePreferenceKeys.STORE == "coui_ui")
    expect(CouiThemePreferenceKeys.MODE == "theme_mode" && CouiThemePreferenceKeys.ACCENT == "accent" && CouiThemePreferenceKeys.MONET == "monet_enabled")
    val platformIds = listOf("cast", "carlife", "capture", "auth_login", "external_devices", "gauge", "wifi", "vehicle_nfc", "ota_push", "home_wallpaper", "future_android_route/a/b")
    for (id in platformIds) expect(parseCouiRoute(id).path == id)
    expect(parseCouiRoute("") == CouiRoute.Home)
    expect(parseCouiRoute("appearance") == CouiRoute.Appearance)
    expect(parseCouiRoute("accounts") == CouiRoute.Accounts)
    val day = CouiRoute.RideDay("2026-11-01")
    val trip = CouiRoute.RideTrip("2026-11-01", "trip/1:2/3")
    expect(day.path == "ride_day/2026-11-01")
    expect(trip.path == "ride_trip/2026-11-01/trip/1:2/3")
    expect(parseCouiRoute(day.path) == day)
    expect(parseCouiRoute(trip.path) == trip)
    // Legacy day args consume the complete suffix, including any slash; do not add stricter date validation.
    expect(parseCouiRoute("ride_day/date/legacy") == CouiRoute.RideDay("date/legacy"))
    for (raw in listOf("ride_day/", "ride_trip/date/", "ride_trip//key", "ride_trip/date", "sound_apply/x/4", "sound_apply/123/0", "sound_apply/123/5", "sound_apply/123/4/extra", "sound_apply/" + "1".repeat(31))) {
        expect(parseCouiRoute(raw) is CouiRoute.Feature)
        expect(parseCouiRoute(raw).path == raw)
    }
    for (slot in listOf(null, 1, 2, 3, 4)) {
        val route = CouiRoute.SoundApply("123456", slot)
        expect(parseCouiRoute(route.path) == route)
    }
    var stack: List<CouiRoute> = listOf(CouiRoute.Home)
    stack = openCouiRoute(stack, CouiRoute.Ride)
    val dayStack = openCouiRoute(stack, day)
    val tripStack = openCouiRoute(dayStack, trip)
    expect(backCouiRoute(tripStack) == dayStack)
    expect(backCouiRoute(dayStack) == stack)
    expect(openCouiRoute(tripStack, day) == dayStack)
    expect(openCouiRoute(tripStack, trip) == tripStack)
    expect(openCouiRoute(tripStack, CouiRoute.Home) == listOf(CouiRoute.Home))
    expect(openCouiRoute(emptyList(), CouiRoute.Cast) == listOf(CouiRoute.Home, CouiRoute.Cast))
    expect(backCouiRoute(emptyList()) == listOf(CouiRoute.Home))
    expect(backCouiRoute(listOf(CouiRoute.Cast)) == listOf(CouiRoute.Home))
    expect(openCouiRoute(listOf(CouiRoute.Cast), CouiRoute.CarLife) == listOf(CouiRoute.Home, CouiRoute.CarLife))
    println("PASS $checks shared theme preferences/typed routes assertions")
}
