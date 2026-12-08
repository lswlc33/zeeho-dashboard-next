package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf

/** Platform capabilities are independent of the diagnostics destination. */
@Immutable
public data class AppHostCapabilities(
    val androidSystem: Boolean = false,
    val widgets: Boolean = false,
    val carPlay: Boolean = false,
    val androidProjection: Boolean = false,
    val diagnostics: Boolean = false,
) {
    public fun allowsRoute(path: String): Boolean = when (path.substringBefore('/').substringBefore('?')) {
        "background", "notifications", "notification_history", "logs", "cache", "automation", "recovery", "tasks", "capture" -> androidSystem
        "widgets" -> widgets
        "system_surfaces" -> widgets && !androidSystem
        "cast", "carlife" -> androidProjection
        "carplay" -> carPlay
        "ios_diagnostics" -> diagnostics
        else -> true
    }
}

public val LocalAppHostCapabilities = staticCompositionLocalOf { AppHostCapabilities() }
