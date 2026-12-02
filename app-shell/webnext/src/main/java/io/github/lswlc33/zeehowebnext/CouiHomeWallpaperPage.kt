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

private const val MAX_HOME_WALLPAPER_BYTES = 24L * 1024L * 1024L

internal val LocalHomeWallpaperSurface = staticCompositionLocalOf { CouiHomeWallpaperSurfaceConfig() }
internal val LocalHomeWallpaperBackdrop = staticCompositionLocalOf<io.github.suqi8.coui.kmp.blur.LayerBackdrop?> { null }

internal val LocalRootWallpaper = staticCompositionLocalOf { false }

@Composable
internal fun CouiRootWallpaperHost(
    surfaces: CouiHomeWallpaperSurfaceConfig,
    image: androidx.compose.ui.graphics.ImageBitmap?,
    backdrop: LayerBackdrop?,
    content: @Composable () -> Unit,
) {
    val active = surfaces.enabled && image != null
    CompositionLocalProvider(
        LocalRootWallpaper provides active,
        LocalHomeWallpaperSurface provides if (active) surfaces else CouiHomeWallpaperSurfaceConfig(),
        LocalHomeWallpaperBackdrop provides if (active) backdrop else null,
    ) {
        Box(Modifier.fillMaxSize()) {
            if (active) {
                // Record only the stationary sibling image, never the controls sampling it.
                Box(Modifier.matchParentSize()
                    .then(if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier)
                    .background(COUITheme.colorScheme.background)) {
                    Image(
                        bitmap = requireNotNull(image),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            content()
        }
    }
}

@Composable
internal fun rememberHomeWallpaperBitmap(enabled: Boolean): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    val revision = rememberUiPrefsRevision()
    val file = remember(context, revision, enabled) {
        if (enabled) CouiHomeWallpaperStore.imageFile(context) else null
    }
    val imageRevision = remember(context, revision) {
        context.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).getLong(HOME_WALLPAPER_REVISION_KEY, 0L)
    }
    // produceState retains its last value across key changes. Reset its holder with the image
    // identity so removal, disabling or a failed replacement cannot expose a stale bitmap.
    return androidx.compose.runtime.key(file?.absolutePath, imageRevision) {
        val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, file?.absolutePath, imageRevision) {
            value = withContext(Dispatchers.IO) {
                file?.let { runCatching { decodeHomeWallpaper(it)?.asImageBitmap() }.getOrNull() }
            }
        }
        if (enabled && file != null) bitmap else null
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
    val initialConfig = remember(context) { CouiHomeWallpaperStore.load(context) }
    var wallpaperEnabled by remember { mutableStateOf(initialConfig.enabled) }
    var surfaceAlpha by remember { mutableFloatStateOf(initialConfig.alpha) }
    var surfaceBlur by remember { mutableStateOf(initialConfig.blur) }

    val imageFile = remember(filename, copyRevision) {
        filename?.takeIf { it == HOME_WALLPAPER_FILENAME }
            ?.let { File(context.filesDir, it) }
            ?.takeIf(File::isFile)
    }

    var importError by remember { mutableStateOf(false) }
    var importRevision by remember { mutableIntStateOf(0) }
    var pickerRevision by remember { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val requestRevision = pickerRevision
        pickerRevision = null
        if (uri == null || !wallpaperEnabled || requestRevision != importRevision) return@rememberLauncherForActivityResult
        scope.launch {
            var temporary: File? = null
            try {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        val staged = File.createTempFile("home-wallpaper-", ".tmp", context.filesDir)
                        temporary = staged
                        val input = context.contentResolver.openInputStream(uri)
                            ?: error("HOME_WALLPAPER_SOURCE_UNAVAILABLE")
                        input.use { source ->
                            staged.outputStream().use { output ->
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
                        val validationBitmap = decodeHomeWallpaper(staged)
                            ?: error("HOME_WALLPAPER_INVALID_IMAGE")
                        validationBitmap.recycle()
                        staged
                    }.getOrNull()
                }
                // Check on the UI thread before the atomic rename and preference publication.
                // Off, removal, a newer selection or scope cancellation must win over late IO.
                if (!wallpaperEnabled || requestRevision != importRevision) return@launch
                val destination = File(context.filesDir, HOME_WALLPAPER_FILENAME)
                val published = copied != null && runCatching {
                    java.nio.file.Files.move(
                        copied.toPath(), destination.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                }.isSuccess
                if (published) {
                    preferences.edit()
                        .putString(HOME_WALLPAPER_FILENAME_KEY, destination.name)
                        .putLong(HOME_WALLPAPER_REVISION_KEY, System.currentTimeMillis())
                        .apply()
                    filename = destination.name
                    copyRevision++
                    importError = false
                } else {
                    importError = true
                }
            } finally {
                temporary?.delete()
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
                            SwitchPreference(
                                title = stringResource(R.string.home_wallpaper_enabled),
                                summary = stringResource(R.string.home_wallpaper_enabled_summary),
                                checked = wallpaperEnabled,
                                onCheckedChange = { enabled ->
                                    wallpaperEnabled = enabled
                                    importRevision++
                                    importError = false
                                    CouiHomeWallpaperStore.save(
                                        context,
                                        CouiHomeWallpaperSurfaceConfig(surfaceAlpha, surfaceBlur, enabled),
                                    )
                                },
                            )
                        }
                        item {
                            ArrowPreference(
                                title = stringResource(R.string.home_wallpaper_choose),
                                enabled = wallpaperEnabled,
                                summary = when {
                                    importError -> stringResource(R.string.home_wallpaper_import_error)
                                    imageFile != null -> imageFile.name
                                    else -> stringResource(R.string.home_wallpaper_no_image)
                                },
                                onClick = {
                                    if (wallpaperEnabled) {
                                        pickerRevision = ++importRevision
                                        picker.launch(arrayOf("image/*"))
                                    }
                                },
                            )
                        }
                        if (filename == HOME_WALLPAPER_FILENAME) item {
                            ArrowPreference(
                                title = stringResource(R.string.home_wallpaper_remove),
                                enabled = wallpaperEnabled,
                                summary = stringResource(R.string.home_wallpaper_remove_summary),
                                onClick = {
                                    if (!wallpaperEnabled) return@ArrowPreference
                                    importRevision++
                                    CouiHomeWallpaperStore.removeImage(context, wallpaperEnabled)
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
                                enabled = wallpaperEnabled,
                                onValueChange = { value ->
                                    if (!wallpaperEnabled) return@SliderPreference
                                    surfaceAlpha = value.coerceIn(0f, 1f)
                                    CouiHomeWallpaperStore.save(
                                        context,
                                        CouiHomeWallpaperSurfaceConfig(surfaceAlpha, surfaceBlur, wallpaperEnabled),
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
                                enabled = wallpaperEnabled,
                                onCheckedChange = { enabled ->
                                    if (!wallpaperEnabled) return@SwitchPreference
                                    surfaceBlur = enabled
                                    CouiHomeWallpaperStore.save(
                                        context,
                                        CouiHomeWallpaperSurfaceConfig(surfaceAlpha, surfaceBlur, wallpaperEnabled),
                                    )
                                },
                            )
                        }
                    }
                }
            }
    }
}
