package io.github.lswlc33.zeehocoui.battery

/** Format an observed instant using the host locale/time zone. Never fabricate a sample. */
internal expect fun formatBatteryObservationTime(timeMs: Long): String
