package io.github.lswlc33.zeehocoui.navigation

import io.github.suqi8.coui.kmp.nav.core.NavKey
import kotlinx.serialization.Serializable

/** Typed shared routes; [Feature] deliberately retains every Android-only/forward-compatible id. */
@Serializable
public sealed interface CouiRoute : NavKey {
    public val path: String

    @Serializable public data object Home : CouiRoute { override val path: String = "" }
    @Serializable public data object Accounts : CouiRoute { override val path: String = "accounts" }
    @Serializable public data object AddToken : CouiRoute { override val path: String = "add_token" }
    @Serializable public data object Vehicles : CouiRoute { override val path: String = "vehicles" }

    /** Binding is account-scoped (bindCar_v3), so the page never needs a selected vehicle. */
    @Serializable public data object VehicleBind : CouiRoute { override val path: String = "vehicle_bind" }
    @Serializable public data object History : CouiRoute { override val path: String = "history" }
    @Serializable public data object Settings : CouiRoute { override val path: String = "settings" }
    @Serializable public data class VehicleSettingsFocus(public val focus: String) : CouiRoute {
        init { require(focus.matches(Regex("[A-Za-z0-9_.-]{1,120}"))) }
        override val path: String get() = "settings?focus=$focus"
    }
    @Serializable public data object Appearance : CouiRoute { override val path: String = "appearance" }
    @Serializable public data object SystemSurfaces : CouiRoute { override val path: String = "system_surfaces" }
    @Serializable public data object Capabilities : CouiRoute { override val path: String = "capabilities" }
    @Serializable public data object IosDiagnostics : CouiRoute { override val path: String = "ios_diagnostics" }

    @Serializable public data object Ride : CouiRoute { override val path: String = "ride" }
    @Serializable public data object Charge : CouiRoute { override val path: String = "charge" }
    @Serializable public data object Tire : CouiRoute { override val path: String = "tire" }
    @Serializable public data object Audio : CouiRoute { override val path: String = "audio" }
    @Serializable public data object AudioMarket : CouiRoute { override val path: String = "audio_market" }
    @Serializable public data object SoundApplyLocal : CouiRoute { override val path: String = "sound_apply" }
    @Serializable public data object Battery : CouiRoute { override val path: String = "battery" }
    @Serializable public data object BatteryHistory : CouiRoute { override val path: String = "battery_history" }
    @Serializable public data object BatteryTelemetryHistory : CouiRoute { override val path: String = "battery_telemetry_history" }
    @Serializable public data object BigMap : CouiRoute { override val path: String = "big_map" }
    @Serializable public data object Location : CouiRoute { override val path: String = "location" }
    @Serializable public data object Mall : CouiRoute { override val path: String = "mall" }
    @Serializable public data object Cast : CouiRoute { override val path: String = "cast" }
    @Serializable public data object ProjectionMirror : CouiRoute { override val path: String = "projection_mirror" }
    @Serializable public data object ProjectionCarLink : CouiRoute { override val path: String = "projection_car_link" }
    @Serializable public data object ProjectionNavigation : CouiRoute { override val path: String = "projection_navigation" }
    @Serializable public data object ProjectionSettings : CouiRoute { override val path: String = "projection_settings" }
    @Serializable public data object CarLife : CouiRoute { override val path: String = "carlife" }
    @Serializable public data object CarPlay : CouiRoute { override val path: String = "carplay" }
    @Serializable public data object VehicleLink : CouiRoute { override val path: String = "vehicle_link" }
    @Serializable public data object VehicleLinkSettings : CouiRoute { override val path: String = "vehicle_link/settings" }
    @Serializable public data object NotificationHistory : CouiRoute { override val path: String = "notification_history" }
    @Serializable public data object Background : CouiRoute { override val path: String = "background" }
    @Serializable public data object Notifications : CouiRoute { override val path: String = "notifications" }
    @Serializable public data object Widgets : CouiRoute { override val path: String = "widgets" }
    @Serializable public data object VehicleShare : CouiRoute { override val path: String = "vehicle_share" }
    @Serializable public data object VehicleNfc : CouiRoute { override val path: String = "vehicle_nfc" }
    @Serializable public data object Wallpapers : CouiRoute { override val path: String = "wallpapers" }
    @Serializable public data object Themes : CouiRoute { override val path: String = "themes" }
    @Serializable public data object WallpaperExperimental : CouiRoute { override val path: String = "wallpaper_experimental" }
    @Serializable public data object HomeWallpaper : CouiRoute { override val path: String = "home_wallpaper" }
    @Serializable public data object VehicleModel : CouiRoute { override val path: String = "vehicle_model" }
    @Serializable public data object VehicleModelPaint : CouiRoute { override val path: String = "vehicle_model_paint" }
    @Serializable public data object Logs : CouiRoute { override val path: String = "logs" }
    @Serializable public data object Cache : CouiRoute { override val path: String = "cache" }
    @Serializable public data object Automation : CouiRoute { override val path: String = "automation" }
    @Serializable public data object Tasks : CouiRoute { override val path: String = "tasks" }
    @Serializable public data object AppCenter : CouiRoute { override val path: String = "app_center" }
    @Serializable public data object Ota : CouiRoute { override val path: String = "ota" }
    @Serializable public data object OtaPush : CouiRoute { override val path: String = "ota_push" }
    @Serializable public data object OtaSettings : CouiRoute { override val path: String = "ota_settings" }
    @Serializable public data object CustomDriveMode : CouiRoute { override val path: String = "custom_drive_mode" }
    @Serializable public data object Controller : CouiRoute { override val path: String = "controller" }
    @Serializable public data object ExternalDevices : CouiRoute { override val path: String = "external_devices" }
    @Serializable public data object Inductive : CouiRoute { override val path: String = "inductive" }
    @Serializable public data object Inductive3 : CouiRoute { override val path: String = "inductive3" }
    @Serializable public data object Gauge : CouiRoute { override val path: String = "gauge" }
    @Serializable public data object Catalog : CouiRoute { override val path: String = "catalog" }

    @Serializable public data class RideDay(public val date: String) : CouiRoute {
        override val path: String get() = "ride_day/$date"
    }

    /** One membership: the owner account scopes a shared VIN that another account also holds. */
    @Serializable public data class VehicleDetail(public val ownerAccountId: String, public val vin: String) : CouiRoute {
        init {
            require(ownerAccountId.matches(Regex("[A-Za-z0-9_-]{1,80}")))
            require(vin.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        }
        override val path: String get() = "vehicles/$ownerAccountId/$vin"
    }

    /** The key is intentionally allowed to contain '/' because older callers pass compound IDs. */
    @Serializable public data class RideTrip(public val date: String, public val key: String) : CouiRoute {
        override val path: String get() = "ride_trip/$date/$key"
    }

    @Serializable public data class RideReplay(public val date: String, public val key: String) : CouiRoute {
        override val path: String get() = "ride_replay/$date/$key"
    }

    @Serializable public data class CustomDriveModeDetail(public val mode: String) : CouiRoute {
        init { require(mode in setOf("CUSTOM_M1", "CUSTOM_M2")) }
        override val path: String get() = "custom_drive_mode/$mode"
    }

    /** 主题详情：source 1=主题商城，2=我的主题（官方 getThemeProductDetail 的 source 口径）。 */
    @Serializable public data class ThemeDetail(public val themeId: String, public val source: Int = 1) : CouiRoute {
        init { require(themeId.matches(Regex("[0-9]{1,12}"))); require(source in 1..2) }
        override val path: String get() = "theme_detail/" + themeId + "/" + source
    }

    @Serializable public data class SoundApply(public val audioId: String, public val slotCode: Int? = null) : CouiRoute {
        init { require(audioId.matches(Regex("[0-9]{1,30}"))); require(slotCode == null || slotCode in 1..4) }
        override val path: String get() = "sound_apply/$audioId" + (slotCode?.let { "/$it" } ?: "")
    }

    /** Retains Android routes owned by platform-only pages and routes introduced by later Android releases. */
    @Serializable public data class Feature(public val routeId: String) : CouiRoute {
        init { require(routeId.isNotEmpty()) }
        override val path: String get() = routeId
    }
}

public fun parseCouiRoute(path: String): CouiRoute {
    val settingsFocus = Regex("settings\\?focus=([A-Za-z0-9_.-]{1,120})").matchEntire(path)
    if (settingsFocus != null) return CouiRoute.VehicleSettingsFocus(settingsFocus.groupValues[1])
    couiRoutesByPath[path]?.let { return it }
    if (path.startsWith("ride_day/")) return path.substringAfter('/').takeIf { it.isNotBlank() }?.let { CouiRoute.RideDay(it) }
        ?: CouiRoute.Feature(path)
    val tripParts = path.split('/', limit = 3)
    if (tripParts.size == 3 && tripParts[0] == "ride_trip" && tripParts[1].isNotBlank() && tripParts[2].isNotBlank()) {
        return CouiRoute.RideTrip(tripParts[1], tripParts[2])
    }
    if (tripParts.size == 3 && tripParts[0] == "ride_replay" && tripParts[1].isNotBlank() && tripParts[2].isNotBlank()) {
        return CouiRoute.RideReplay(tripParts[1], tripParts[2])
    }
    val detail = Regex("vehicles/([A-Za-z0-9_-]{1,80})/([A-Za-z0-9_-]{1,128})").matchEntire(path)
    if (detail != null) return CouiRoute.VehicleDetail(detail.groupValues[1], detail.groupValues[2])
    val customMode = Regex("custom_drive_mode/(CUSTOM_M[12])").matchEntire(path)
    if (customMode != null) return CouiRoute.CustomDriveModeDetail(customMode.groupValues[1])
    val theme = Regex("theme_detail/([0-9]{1,12})/([12])").matchEntire(path)
    if (theme != null) return CouiRoute.ThemeDetail(theme.groupValues[1], theme.groupValues[2].toInt())
    val sound = Regex("sound_apply/([0-9]{1,30})(?:/([1-4]))?").matchEntire(path)
    if (sound != null) return CouiRoute.SoundApply(sound.groupValues[1], sound.groupValues[2].toIntOrNull())
    return CouiRoute.Feature(path)
}

private val couiRoutesByPath: Map<String, CouiRoute> by lazy {
    listOf(
        CouiRoute.Home, CouiRoute.Accounts, CouiRoute.AddToken, CouiRoute.Vehicles, CouiRoute.VehicleBind, CouiRoute.History,
        CouiRoute.Settings, CouiRoute.VehicleSettingsFocus("focus"), CouiRoute.Appearance, CouiRoute.SystemSurfaces, CouiRoute.Capabilities, CouiRoute.IosDiagnostics,
        CouiRoute.Ride, CouiRoute.Charge, CouiRoute.Tire, CouiRoute.Audio, CouiRoute.AudioMarket,
        CouiRoute.SoundApplyLocal, CouiRoute.Battery, CouiRoute.BatteryHistory, CouiRoute.BatteryTelemetryHistory,
        CouiRoute.BigMap, CouiRoute.Location, CouiRoute.Mall, CouiRoute.Cast, CouiRoute.ProjectionMirror,
        CouiRoute.ProjectionCarLink, CouiRoute.ProjectionNavigation, CouiRoute.ProjectionSettings,
        CouiRoute.CarLife, CouiRoute.CarPlay, CouiRoute.VehicleLink,
        CouiRoute.VehicleLinkSettings,
        CouiRoute.NotificationHistory, CouiRoute.Background, CouiRoute.Notifications, CouiRoute.Widgets,
        CouiRoute.VehicleShare, CouiRoute.VehicleNfc, CouiRoute.Wallpapers, CouiRoute.WallpaperExperimental,
        CouiRoute.Themes, CouiRoute.ThemeDetail("1", 1),
        CouiRoute.HomeWallpaper, CouiRoute.VehicleModel, CouiRoute.VehicleModelPaint, CouiRoute.Logs, CouiRoute.Cache, CouiRoute.Automation,
        CouiRoute.Tasks, CouiRoute.AppCenter, CouiRoute.Ota, CouiRoute.OtaPush, CouiRoute.OtaSettings, CouiRoute.CustomDriveMode, CouiRoute.Controller,
        CouiRoute.ExternalDevices, CouiRoute.Inductive, CouiRoute.Gauge, CouiRoute.Catalog,
    ).associateBy { it.path }
}

public fun openCouiRoute(history: List<CouiRoute>, route: CouiRoute): List<CouiRoute> {
    val stack = history.takeIf { it.firstOrNull()?.path == "" } ?: listOf(CouiRoute.Home)
    if (route.path.isEmpty()) return listOf(CouiRoute.Home)
    if (stack.last().path == route.path) return stack
    val index = stack.indexOfFirst { it.path == route.path }
    return if (index >= 0) stack.take(index + 1) else stack + route
}

public fun backCouiRoute(history: List<CouiRoute>): List<CouiRoute> =
    if (history.size > 1 && history.first().path.isEmpty()) history.dropLast(1) else listOf(CouiRoute.Home)
