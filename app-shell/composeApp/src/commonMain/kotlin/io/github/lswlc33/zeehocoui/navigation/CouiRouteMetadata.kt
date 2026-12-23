package io.github.lswlc33.zeehocoui.navigation

/** Stable platform ownership metadata for shared navigation entries. */
public data class CouiRouteMetadata(
    val path: String,
    val isIosOnly: Boolean = false,
    val isAndroidOnly: Boolean = false,
    /** Legacy deep-link aliases stay platform-owned but are omitted from the shared catalog. */
    val isLegacyAlias: Boolean = false,
)

public val couiRouteMetadata: List<CouiRouteMetadata> = listOf(
    CouiRouteMetadata("cast"),
    CouiRouteMetadata("projection_navigation", isAndroidOnly = true),
    CouiRouteMetadata("carlife", isAndroidOnly = true, isLegacyAlias = true),
    CouiRouteMetadata("carplay", isIosOnly = true, isLegacyAlias = true),
    CouiRouteMetadata("ios_diagnostics", isIosOnly = true),
    CouiRouteMetadata("vehicle_link"),
)

public fun couiRouteMetadata(path: String): CouiRouteMetadata =
    couiRouteMetadata.firstOrNull { it.path == path.substringBefore('/').substringBefore('?') }
        ?: CouiRouteMetadata(path.substringBefore('/').substringBefore('?'))
