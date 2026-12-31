package io.github.lswlc33.zeehowebnext

import android.content.Context
import java.io.File

internal const val HOME_WALLPAPER_FILENAME = "home_wallpaper_image"
internal const val HOME_WALLPAPER_FILENAME_KEY = "home_wallpaper_filename"
internal const val HOME_WALLPAPER_ENABLED_KEY = "home_wallpaper_enabled"
internal const val HOME_WALLPAPER_REVISION_KEY = "home_wallpaper_revision"
internal const val HOME_SURFACE_ALPHA_KEY = "home_surface_alpha"
internal const val HOME_SURFACE_BLUR_KEY = "home_surface_blur"

internal data class CouiHomeWallpaperSurfaceConfig(
    val alpha: Float = 1f,
    val blur: Boolean = false,
    val enabled: Boolean = false,
)

internal object CouiHomeWallpaperStore {
    fun imageFile(context: Context): File? {
        val name = context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
            .getString(HOME_WALLPAPER_FILENAME_KEY, null)
        return name?.takeIf { it == HOME_WALLPAPER_FILENAME }
            ?.let { File(context.filesDir, it) }?.takeIf(File::isFile)
    }

    fun load(context: Context): CouiHomeWallpaperSurfaceConfig {
        val prefs = context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
        return CouiHomeWallpaperSurfaceConfig(
            alpha = prefs.getFloat(HOME_SURFACE_ALPHA_KEY, 1f).coerceIn(0f, 1f),
            blur = prefs.getBoolean(HOME_SURFACE_BLUR_KEY, false),
            // Preserve a previously selected wallpaper; fresh installs and removed images stay off.
            enabled = prefs.getBoolean(HOME_WALLPAPER_ENABLED_KEY, imageFile(context) != null),
        )
    }

    fun save(context: Context, config: CouiHomeWallpaperSurfaceConfig) {
        context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).edit()
            .putBoolean(HOME_WALLPAPER_ENABLED_KEY, config.enabled)
            .putFloat(HOME_SURFACE_ALPHA_KEY, config.alpha.coerceIn(0f, 1f))
            .putBoolean(HOME_SURFACE_BLUR_KEY, config.blur)
            .apply()
    }

    fun removeImage(context: Context, enabled: Boolean) {
        context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).edit()
            .remove(HOME_WALLPAPER_FILENAME_KEY)
            .putBoolean(HOME_WALLPAPER_ENABLED_KEY, enabled)
            .putLong(HOME_WALLPAPER_REVISION_KEY, System.currentTimeMillis())
            .apply()
    }
}
