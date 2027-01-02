package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioCapabilities
import io.github.lswlc33.zeehocoui.surfaces.WidgetStudioPolicy

public enum class AppHostPlatform { Android, Ios, Other }

/** Platform capabilities are independent of the diagnostics destination. */
@Immutable
public data class AppHostCapabilities(
    val androidSystem: Boolean = false,
    val widgets: Boolean = false,
    /** Shared CarWithin page and native transport are available on this host. */
    val carWithin: Boolean = false,
    /** Native CarPlay receiver, exposed only by the iOS host. */
    val carPlay: Boolean = false,
    val meterApps: Boolean = false,
    val androidProjection: Boolean = false,
    val diagnostics: Boolean = false,
    /** Shared cloud task page/shortcuts can run without Android system services. */
    val tasks: Boolean = false,
    /** Manual token paste/import can run without Android VPN capture services. */
    val captureManual: Boolean = false,
    val platform: AppHostPlatform = AppHostPlatform.Other,
) {
    public val iosSystemSurfaces: Boolean get() = platform == AppHostPlatform.Ios && widgets

    public fun widgetStudio(size: String, iosMajor: Int, iosMinor: Int): WidgetStudioCapabilities =
        WidgetStudioPolicy.capabilities(androidSystem, size, iosMajor, iosMinor)

    public fun allowsRoute(path: String): Boolean {
        val metadata = io.github.lswlc33.zeehocoui.navigation.couiRouteMetadata(path)
        if (metadata.isIosOnly && platform != AppHostPlatform.Other && platform != AppHostPlatform.Ios) return false
        if (metadata.isAndroidOnly && platform != AppHostPlatform.Other && platform != AppHostPlatform.Android) return false
        return when (path.substringBefore('/').substringBefore('?')) {
        "background", "notification_history", "cache", "automation", "recovery" -> androidSystem
        "notifications" -> androidSystem || iosSystemSurfaces
        "logs" -> androidSystem || platform == AppHostPlatform.Ios
        "capture" -> androidSystem || captureManual
        "tasks" -> androidSystem || tasks
        "widgets" -> widgets
        "system_surfaces" -> widgets && !androidSystem
        // A diagnostic destination alone never grants access to an Android-native projection route.
        "cast", "projection_mirror", "projection_car_link", "projection_navigation", "projection_settings" ->
            androidProjection || carWithin || carPlay
        "carlife" -> carWithin
        "app_center" -> meterApps
        "carplay" -> carPlay
        "vehicle_link" -> carWithin || carPlay
        "ios_diagnostics" -> diagnostics
        else -> true
        }
    }
}

public val LocalAppHostCapabilities = staticCompositionLocalOf { AppHostCapabilities() }
