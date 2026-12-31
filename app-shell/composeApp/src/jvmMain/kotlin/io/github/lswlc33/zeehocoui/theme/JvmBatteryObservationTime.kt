package io.github.lswlc33.zeehocoui.battery

import java.text.DateFormat
import java.util.Date

internal actual fun formatBatteryObservationTime(timeMs: Long): String =
    if (timeMs <= 0L) "—" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timeMs))
