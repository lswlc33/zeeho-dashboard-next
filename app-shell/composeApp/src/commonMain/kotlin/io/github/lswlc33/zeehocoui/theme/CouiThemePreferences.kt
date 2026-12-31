package io.github.lswlc33.zeehocoui.theme

/** Existing Android preference names are the wire format on every platform. */
public object CouiThemePreferenceKeys {
    public const val STORE: String = "coui_ui"
    public const val HOME_LAYOUT: String = "home_layout"
    public const val WS_VEHICLES: String = "ws_vehicles"
    public const val MODE: String = "theme_mode"
    public const val ACCENT: String = "accent"
    public const val MONET: String = "monet_enabled"
    public const val MUSIC_CARD_VISIBLE: String = "music_card_visible"
    public const val CURRENT_MEDIA_ARTWORK_BACKGROUND: String = "current_media_artwork_background"
}

public const val DEFAULT_COUI_ACCENT: String = "cyan"

public enum class CouiThemeMode(public val key: String) {
    System("system"), Light("light"), Dark("dark");

    public companion object {
        public fun fromKey(key: String?): CouiThemeMode = entries.firstOrNull { it.key == key } ?: System
    }
}

/** System colors remain a color source; the independent Monet flag selects full tonal palettes. */
public enum class CouiAccent(public val key: String) {
    Monet("monet"), Blue("blue"), Cyan("cyan"), Teal("teal"), Green("green"), Lime("lime"),
    Yellow("yellow"), Orange("orange"), Red("red"), Pink("pink"), Purple("purple");

    public companion object {
        public fun fromKey(key: String?): CouiAccent = entries.firstOrNull { it.key == key } ?: Cyan
    }
}

public data class CouiThemePreferences(
    public val mode: CouiThemeMode = CouiThemeMode.System,
    public val accent: CouiAccent = CouiAccent.Cyan,
    public val monetEnabled: Boolean = false,
    public val musicCardVisible: Boolean = true,
    public val currentMediaArtworkBackgroundEnabled: Boolean = false,
    public val homeLayout: String = "default",
    public val wsVehicles: String = "",
) {
    public companion object {
        /** Parsing never writes defaults back over an existing saved choice. */
        public fun fromStored(
            themeMode: String?,
            accentKey: String?,
            monetEnabled: Boolean = false,
            musicCardVisible: Boolean = true,
            currentMediaArtworkBackgroundEnabled: Boolean = false,
            homeLayout: String = "default",
            wsVehicles: String = "",
        ): CouiThemePreferences = CouiThemePreferences(
            mode = CouiThemeMode.fromKey(themeMode),
            accent = CouiAccent.fromKey(accentKey),
            monetEnabled = monetEnabled,
            musicCardVisible = musicCardVisible,
            currentMediaArtworkBackgroundEnabled = currentMediaArtworkBackgroundEnabled,
            homeLayout = homeLayout,
            wsVehicles = wsVehicles,
        )
    }
}
