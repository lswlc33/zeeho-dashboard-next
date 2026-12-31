package io.github.lswlc33.zeehocoui.ui.home

import io.github.lswlc33.zeehocoui.platform.AppHostCapabilities
import io.github.lswlc33.zeehocoui.resources.*
import kotlin.random.Random

private val launchTipSeed = Random.nextInt()

internal fun homeDashboardTip(capabilities: AppHostCapabilities) = buildList {
    add(Res.string.home_tip_range)
    add(Res.string.home_tip_battery)
    add(Res.string.home_tip_history)
    add(Res.string.home_tip_ride)
    add(Res.string.home_tip_parking)
    if (capabilities.allowsRoute("automation")) add(Res.string.home_tip_automation)
    if (capabilities.allowsRoute("notifications")) add(Res.string.home_tip_notifications)
    add(Res.string.home_tip_seat)
    add(Res.string.home_tip_controller)
    add(Res.string.home_tip_music)
    add(Res.string.home_tip_bms)
    if (capabilities.androidSystem) add(Res.string.home_tip_nearby)
}.random(Random(launchTipSeed))
