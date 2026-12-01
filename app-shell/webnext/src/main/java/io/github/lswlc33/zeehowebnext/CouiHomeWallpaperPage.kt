package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import io.github.suqi8.coui.kmp.blur.LayerBackdrop
import io.github.suqi8.coui.kmp.blur.layerBackdrop
import io.github.suqi8.coui.kmp.theme.COUITheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Stable route name for the independent local home wallpaper page. */
const val HOME_WALLPAPER_ROUTE = "home_wallpaper"

private const val HOME_WALLPAPER_FILENAME = "home_wallpaper_image"
internal const val HOME_WALLPAPER_FILENAME_KEY = "home_wallpaper_filename"
private const val HOME_WALLPAPER_REVISION_KEY = "home_wallpaper_revision"
internal const val HOME_SURFACE_ALPHA_KEY = "home_surface_alpha"
internal const val HOME_SURFACE_BLUR_KEY = "home_surface_blur"
private const val DEFAULT_HOME_SURFACE_ALPHA = 1f
private const val MAX_HOME_WALLPAPER_BYTES = 24L * 1024L * 1024L

internal val LocalHomeWallpaperSurface = staticCompositionLocalOf { CouiHomeWallpaperSurfaceConfig() }
internal val LocalHomeWallpaperBackdrop = staticCompositionLocalOf<io.github.suqi8.coui.kmp.blur.LayerBackdrop?> { null }

internal val LocalRootWallpaper = staticCompositionLocalOf { false }

@Composable
internal fun CouiRootWallpaperHost(
    surfaces: CouiHomeWallpaperSurfaceConfig,
    backdrop: LayerBackdrop?,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalRootWallpaper provides true,
        LocalHomeWallpaperSurface provides surfaces,
        LocalHomeWallpaperBackdrop provides backdrop,
    ) {
        Box(Modifier.fillMaxSize()) {
            // Keep wallpaper stationary during pager motion and record only this layer for blur.
            Box(Modifier.matchParentSize()
                .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                .background(COUITheme.colorScheme.background)) {
                CouiHomeWallpaperBackground()
            }
            content()
        }
    }
}

@Composable
private fun CouiHomeWallpaperBackground(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val revision = rememberUiPrefsRevision()
    val file = remember(context, revision) {
        val name = context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
            .getString(HOME_WALLPAPER_FILENAME_KEY, null)
        name?.takeIf { it == HOME_WALLPAPER_FILENAME }?.let { File(context.filesDir, it) }?.takeIf(File::isFile)
    }
    val imageRevision = remember(context, revision) {
        context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).getLong(HOME_WALLPAPER_REVISION_KEY, 0L)
    }
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file?.absolutePath, imageRevision) {
        value = withContext(Dispatchers.IO) {
            file?.let { runCatching { decodeHomeWallpaper(it)?.asImageBitmap() }.getOrNull() }
        }
    }
    bitmap?.let { image ->
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize(),
        )
    }
}

private const val MAX_HOME_WALLPAPER_PIXELS = 32_000_000L

private fun decodeHomeWallpaper(file: File): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth.toLong() * bounds.outHeight > MAX_HOME_WALLPAPER_PIXELS) return null
    val sample = Integer.highestOneBit(kotlin.math.ceil(kotlin.math.sqrt((bounds.outWidth.toDouble() * bounds.outHeight) / 4_000_000.0)).toInt().coerceAtLeast(1))
    return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 })
}

internal data class CouiHomeWallpaperSurfaceConfig(
    val alpha: Float = DEFAULT_HOME_SURFACE_ALPHA,
    val blur: Boolean = false,
)

internal object CouiHomeWallpaperStore {
    fun load(context: Context): CouiHomeWallpaperSurfaceConfig {
        val prefs = context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
        return CouiHomeWallpaperSurfaceConfig(
            alpha = prefs.getFloat(HOME_SURFACE_ALPHA_KEY, DEFAULT_HOME_SURFACE_ALPHA).coerceIn(0f, 1f),
            blur = prefs.getBoolean(HOME_SURFACE_BLUR_KEY, false),
        )
    }

    fun save(context: Context, config: CouiHomeWallpaperSurfaceConfig) {
        context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).edit()
            .putFloat(HOME_SURFACE_ALPHA_KEY, config.alpha.coerceIn(0f, 1f))
            .putBoolean(HOME_SURFACE_BLUR_KEY, config.blur)
            .apply()
    }
}

/**
 * Local-only home wallpaper settings. The selected source is copied into filesDir immediately;
 * the preference file contains no URI, content-provider grant, or image bytes.
 */
@Composable
fun CouiHomeWallpaperPage(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
    }
    val scope = rememberCoroutineScope()
    var filename by remember {
        mutableStateOf(preferences.getString(HOME_WALLPAPER_FILENAME_KEY, null))
    }
    var copyRevision by remember { mutableIntStateOf(0) }
    var surfaceAlpha by remember { mutableFloatStateOf(CouiHomeWallpaperStore.load(context).alpha) }
    var surfaceBlur by remember { mutableStateOf(CouiHomeWallpaperStore.load(context).blur) }

    val imageFile = remember(filename, copyRevision) {
        filename?.takeIf { it == HOME_WALLPAPER_FILENAME }
            ?.let { File(context.filesDir, it) }
            ?.takeIf(File::isFile)
    }

    var importError by remember { mutableStateOf(false) }
    var importRevision by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val requestRevision = ++importRevision
        scope.launch {
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    val destination = File(context.filesDir, HOME_WALLPAPER_FILENAME)
                    val temporary = File.createTempFile("home-wallpaper-", ".tmp", context.filesDir)
                    try {
                        val input = context.contentResolver.openInputStream(uri)
                            ?: error("HOME_WALLPAPER_SOURCE_UNAVAILABLE")
                        input.use { source ->
                            temporary.outputStream().use { output ->
                                var total = 0L
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                while (true) {
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= MAX_HOME_WALLPAPER_BYTES) { "HOME_WALLPAPER_TOO_LARGE" }
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        val validationBitmap = decodeHomeWallpaper(temporary)
                            ?: error("HOME_WALLPAPER_INVALID_IMAGE")
                        validationBitmap.recycle()
                        java.nio.file.Files.move(
                            temporary.toPath(), destination.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                        destination
                    } finally {
                        temporary.delete()
                    }
                }.getOrNull()
            }
            // A removal made while copying must win over the late import result.
            if (requestRevision != importRevision) return@launch
            if (copied != null) {
                preferences.edit()
                    .putString(HOME_WALLPAPER_FILENAME_KEY, copied.name)
                    .putLong(HOME_WALLPAPER_REVISION_KEY, System.currentTimeMillis())
                    .apply()
                filename = copied.name
                copyRevision++
                importError = false
            } else {
                importError = true
            }
        }
    }

    CouiPage(
        title = stringResource(R.string.app_custom_wallpaper_title),
        onBack = onBack,
        modifier = modifier,
    ) {
        item(key = "home_wallpaper_controls") {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    CardListGroup {
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.home_wallpaper_choose),
                                summary = when {
                                    importError -> stringResource(R.string.home_wallpaper_import_error)
                                    imageFile != null -> imageFile.name
                                    else -> stringResource(R.string.home_wallpaper_no_image)
                                },
                                onClick = { picker.launch(arrayOf("image/*")) },
                            )
                        }
                        if (filename == HOME_WALLPAPER_FILENAME) item {
                            ArrowPreference(
                                title = stringResource(R.string.home_wallpaper_remove),
                                summary = stringResource(R.string.home_wallpaper_remove_summary),
                                onClick = {
                                    importRevision++
                                    preferences.edit()
                                        .remove(HOME_WALLPAPER_FILENAME_KEY)
                                        .putLong(HOME_WALLPAPER_REVISION_KEY, System.currentTimeMillis())
                                        .apply()
                                    filename = null
                                    copyRevision++
                                    importError = false
                                },
                            )
                        }
                        item {
                            SliderPreference(
                                title = stringResource(R.string.home_wallpaper_alpha),
                                value = surfaceAlpha,
                                onValueChange = { value ->
                                    surfaceAlpha = value.coerceIn(0f, 1f)
                                    CouiHomeWallpaperStore.save(
                                        context,
                                        CouiHomeWallpaperSurfaceConfig(surfaceAlpha, surfaceBlur),
                                    )
                                },
                                valueRange = 0f..1f,
                            )
                        }
                        item {
                            SwitchPreference(
                                title = stringResource(R.string.home_wallpaper_blur),
                                summary = stringResource(R.string.home_wallpaper_blur_summary),
                                checked = surfaceBlur,
                                onCheckedChange = { enabled ->
                                    surfaceBlur = enabled
                                    CouiHomeWallpaperStore.save(
                                        context,
                                        CouiHomeWallpaperSurfaceConfig(surfaceAlpha, surfaceBlur),
                                    )
                                },
                            )
                        }
                    }
                }
            }
    }
}
