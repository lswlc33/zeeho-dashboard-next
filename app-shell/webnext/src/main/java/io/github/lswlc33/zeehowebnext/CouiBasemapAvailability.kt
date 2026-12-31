package io.github.lswlc33.zeehowebnext

internal enum class MapBasemapAvailability { Pending, Available, Unavailable }

internal fun mapBasemapAvailability(
    visible: Int,
    loaded: Int,
    failed: Int,
    staticReady: Boolean,
    staticPending: Boolean,
): MapBasemapAvailability = when {
    staticReady || loaded > 0 -> MapBasemapAvailability.Available
    visible == 0 || staticPending || failed < visible -> MapBasemapAvailability.Pending
    else -> MapBasemapAvailability.Unavailable
}
