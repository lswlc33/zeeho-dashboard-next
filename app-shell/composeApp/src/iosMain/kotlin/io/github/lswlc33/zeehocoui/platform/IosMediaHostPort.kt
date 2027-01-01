@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.projection.ProjectionConnectionMode
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehocoui.ui.MediaHomeWallpaperHost
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.jetbrains.skia.Image as SkiaImage
import platform.AVFoundation.*
import platform.AVFAudio.AVAudioPlayer
import platform.CoreGraphics.*
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeRangeMake
import platform.Foundation.*
import platform.NetworkExtension.NEHotspotConfiguration
import platform.NetworkExtension.NEHotspotConfigurationManager
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeAudio
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import kotlin.coroutines.resume

/**
 * iOS implementation of [MediaHostPort]:
 * - Persists vehicle artwork selection (2D/3D, official/repo preset, paintColor, paintFinish) per VIN in NSUserDefaults.
 * - Renders 2D vehicle artwork with Skia ImageBitmap (remote official or local cached bytes).
 * - Renders 3D GLB vehicle models inside a transparent native [WKWebView] using model-viewer,
 *   including live real-time vehicle paint color & finish updates.
 * - Supports clipboard copy and opening the vehicle artwork feedback form.
 */
public class IosMediaHostPort(
    private val repository: AppRepository,
    private val client: HttpClient,
    private val presenter: () -> UIViewController? = { null },
    private val screenCast: IosScreenCastDelegate? = null,
    private val carPlay: IosCarPlayBridge? = null,
) : MediaHostPort {
    override val capabilities: Set<MediaCapability> = setOf(
        MediaCapability.Files,
        MediaCapability.Playback,
        MediaCapability.AudioEditing,
        MediaCapability.WallpaperRendering,
        MediaCapability.HomeWallpaper,
        MediaCapability.VehicleArtwork,
        MediaCapability.SoundTransfer,
        MediaCapability.WallpaperTransfer,
    ) + if (screenCast?.targetAvailable == true) setOf(MediaCapability.ScreenCast) else emptySet()

    private val bleSound = IosBleTransport()
    private val documentPicker = IosMediaDocumentPicker(presenter)
    private var previewPlayer: AVAudioPlayer? = null
    private var previewFile: NSURL? = null
    private var audioOperationSerial = 0L
    private var homeOperationSerial = 0L
    private var carWithinModel = "ZEEHO"
    private var carWithinSerial = 0L
    private var carWithinHost = "192.168.0.1"
    private var carWithinConnected = false
    private var carWithinConnecting = false
    private var carWithinSource = false
    private var carWithinOutput = false
    private var carWithinPort = IosMeterNetworkClient.DEFAULT_PXC_PORT
    private var carWithinError = ""
    private var castNetwork = IosCastNetwork("192.168.0.1", "", "", "ZEEHO")
    private var castWifiVerified = false
    private var mirrorOwner: AppFeatureIdentity? = null
    private var castListener = ""
    private var castLastProbeAtMs = 0L
    private val castLogs = mutableListOf<String>()

    private data class IosCastNetwork(
        val host: String,
        val ssid: String,
        val password: String,
        val modelId: String,
        val channel: String = "36",
    ) {
        val profileReady: Boolean get() =
            ssid.encodeToByteArray().size in 1..32 && password.encodeToByteArray().size in 8..63 &&
                '\u0000' !in ssid && '\u0000' !in password
    }

    private data class CarWithinProfile(
        val id: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrate: Int,
        val transport: String,
    )

    private fun carWithinProfile(): CarWithinProfile = when (carWithinModel) {
        "ZEEHO_AE5I" -> CarWithinProfile(carWithinModel, 1024, 600, 25, 3_750_000, "ZEEHO_TCP")
        "ZEEHO_AE4I", "ZEEHO_AE6" -> CarWithinProfile(carWithinModel, 2048, 968, 25, 8_000_000, "ZEEHO_TCP")
        "ZEEHO_AE3" -> CarWithinProfile(carWithinModel, 1600, 770, 25, 6_000_000, "ZEEHO_TCP")
        "ZEEHO_SEPLUS" -> CarWithinProfile(carWithinModel, 800, 480, 25, 2_500_000, "ZEEHO_SE_PLUS_TCP")
        "ZEEHO_AE2" -> CarWithinProfile(carWithinModel, 1024, 480, 25, 2_500_000, "ZEEHO_AE2_TCP")
        else -> CarWithinProfile("ZEEHO", 1024, 480, 25, 2_500_000, "ZEEHO_TCP")
    }

    private companion object {
        const val AUDIO_PICK_LIMIT = 10 * 1024 * 1024
        const val IMAGE_PICK_LIMIT = 24 * 1024 * 1024
        const val MODEL_PICK_LIMIT = 20 * 1024 * 1024
        const val IOS_SOUND_MAX_PAYLOAD = 0xFFFF - 5
        const val IMAGE_PIXEL_LIMIT = 32_000_000L
        const val RENDER_PIXEL_LIMIT = 16_000_000L
        const val RENDER_EDGE_LIMIT = 4096
        const val OUTPUT_IMAGE_LIMIT = 8 * 1024 * 1024
        const val AUDIO_OUTPUT_LIMIT = 200_000
        const val HOME_IMAGE_LIMIT = 24 * 1024 * 1024
        const val HOME_FILE = "home-wallpaper.img"
        const val HOME_PREF = "zeehocoui.ios.home_wallpaper.v1"
        const val CARWITHIN_CONTROL_PORT = 10922
        const val CARWITHIN_STATUS_PORT = 10930
        const val CARWITHIN_HEARTBEAT_SECONDS = 1
        const val CARWITHIN_MIRROR_CONTROL = 0x00020590
        const val CARWITHIN_MIRROR_START = 1
        const val CARWITHIN_MIRROR_STOP = 0
        const val IOS_PROJECTION_PREFS = "zeehocoui.ios.projection.settings.v1"
    }

    private val defaults = NSUserDefaults.standardUserDefaults
    private val json = Json { ignoreUnknownKeys = true }

    override val usesSystemScreenCastPicker: Boolean get() = screenCast?.targetAvailable == true

    @Composable
    override fun ScreenCastPicker(modifier: Modifier) {
        val delegate = screenCast ?: return
        UIKitView(modifier = modifier, factory = { delegate.pickerView }, update = {})
    }

    private class HeroPhoto(
        val owner: AppFeatureIdentity, val source: String, val revision: Long,
        val official: Boolean, val bitmap: ImageBitmap,
    )
    private var heroPhoto by mutableStateOf<HeroPhoto?>(null)
    private var localPhotoRevision by mutableLongStateOf(0L)
    private var artworkOwner by mutableStateOf<AppFeatureIdentity?>(null)
    private val mutable = MutableStateFlow(MediaHostSnapshot())
    override val snapshot: StateFlow<MediaHostSnapshot> = mutable.asStateFlow()

    private fun normVin(vin: String): String = vin.trim().uppercase()
    private fun artworkPrefKey(vin: String): String = "zeehocoui.ios.vehicle_artwork.v1." + normVin(vin)

    private fun artworkDir(): NSURL? {
        val parent = NSFileManager.defaultManager.URLsForDirectory(
            NSApplicationSupportDirectory,
            inDomains = NSUserDomainMask,
        ).firstOrNull() as? NSURL ?: return null
        val dir = parent.URLByAppendingPathComponent("coui-vehicle-art-v1", isDirectory = true) ?: return null
        NSFileManager.defaultManager.createDirectoryAtURL(dir, withIntermediateDirectories = true, attributes = null, error = null)
        return dir
    }

    private fun localAssetUrl(vin: String, channel3d: Boolean): NSURL? {
        val ext = if (channel3d) "glb" else "img"
        return artworkDir()?.URLByAppendingPathComponent(normVin(vin) + "." + ext, isDirectory = false)
    }

    private fun readChoice(vin: String, official3d: String): MediaArtworkChoice {
        val raw = defaults.stringForKey(artworkPrefKey(vin))
        if (raw.isNullOrBlank()) {
            return MediaArtworkChoice(channel3d = official3d.isNotBlank(), source = "default")
        }
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: return MediaArtworkChoice(channel3d = official3d.isNotBlank(), source = "default")
        return MediaArtworkChoice(
            channel3d = (obj["channel3d"] as? JsonPrimitive)?.booleanOrNull ?: official3d.isNotBlank(),
            source = obj.text("source").ifBlank { "default" },
            name = obj.text("name"),
            id = obj.text("id"),
            file = obj.text("file"),
            url = obj.text("url"),
            paintColor = obj.text("paintColor"),
            paintFinish = obj.text("paintFinish").ifBlank { "gloss" },
        )
    }

    override fun createResourceClient(): HttpClient = createIosHttpClient()
    override fun createFirmwareClient(): HttpClient = createIosHttpClient(resourceSeconds = 900)

    override suspend fun pick(kind: MediaAssetKind): MediaAsset? = withContext(Dispatchers.Default) {
        val types = when (kind) {
            MediaAssetKind.Audio -> listOf(UTTypeAudio)
            MediaAssetKind.Image -> listOf(UTTypeImage)
            MediaAssetKind.Model -> listOf(UTTypeData)
        }
        val url = documentPicker.pick(types) ?: return@withContext null
        val scoped = runCatching { url.startAccessingSecurityScopedResource() }.getOrDefault(false)
        var bytes: ByteArray? = null
        try {
            val limit = when (kind) {
                MediaAssetKind.Audio -> AUDIO_PICK_LIMIT
                MediaAssetKind.Image -> IMAGE_PICK_LIMIT
                MediaAssetKind.Model -> MODEL_PICK_LIMIT
            }
            bytes = runCatching { iosReadBounded(url, limit) }.getOrNull() ?: return@withContext null
            val source = bytes ?: return@withContext null
            if (source.isEmpty()) return@withContext null
            val name = (url.lastPathComponent ?: "file.bin").take(120)
            val mime = when (kind) {
                MediaAssetKind.Audio -> "audio/*"
                MediaAssetKind.Image -> "image/*"
                MediaAssetKind.Model -> "model/gltf-binary"
            }
            var duration = 0L
            var width = 0
            var height = 0
            when (kind) {
                MediaAssetKind.Audio -> {
                    val player = runCatching { AVAudioPlayer(data = source.iosData(), error = null) }.getOrNull()
                        ?: return@withContext null
                    val seconds = player.duration
                    if (!seconds.isFinite() || seconds <= 0.0 || seconds > 300.0) return@withContext null
                    duration = (seconds * 1000.0).toLong().coerceIn(1L, 300_000L)
                }
                MediaAssetKind.Image -> {
                    val size = iosEncodedImageSize(source) ?: return@withContext null
                    width = size.first
                    height = size.second
                    if (width.toLong() * height.toLong() > IMAGE_PIXEL_LIMIT) return@withContext null
                }
                MediaAssetKind.Model -> {
                    if (source.size < 12 || !source.copyOfRange(0, 4).contentEquals(byteArrayOf(0x67, 0x6c, 0x54, 0x46))) {
                        return@withContext null
                    }
                }
            }
            MediaAsset(name, mime, source.copyOf(), "ios.document", duration, width, height)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            bytes?.fill(0)
            if (scoped) runCatching { url.stopAccessingSecurityScopedResource() }
        }
    }

    override suspend fun prepareAudio(asset: MediaAsset, startMs: Long, endMs: Long): MediaAsset? = withContext(Dispatchers.Default) {
        val source = asset.bytes.copyOf()
        var input: NSURL? = null
        var output: NSURL? = null
        try {
            if (source.isEmpty() || source.size > AUDIO_PICK_LIMIT) return@withContext null
            val player = runCatching { AVAudioPlayer(data = source.iosData(), error = null) }.getOrNull()
                ?: return@withContext null
            val seconds = player.duration
            if (!seconds.isFinite() || seconds <= 0.0 || seconds > 300.0) return@withContext null
            val durationMs = (seconds * 1000.0).toLong().coerceIn(1L, 300_000L)
            if (startMs < 0 || endMs <= startMs || endMs > durationMs || endMs - startMs > 60_000L) return@withContext null
            if (startMs == 0L && endMs == durationMs && source.size <= AUDIO_OUTPUT_LIMIT) {
                return@withContext MediaAsset(asset.name, asset.mime, source.copyOf(), asset.sourceRef, durationMs)
            }
            val dir = NSURL.fileURLWithPath(NSTemporaryDirectory(), isDirectory = true)
            input = dir.URLByAppendingPathComponent("coui-audio-in-" + IosAppPlatform().randomId() + ".audio")
            output = dir.URLByAppendingPathComponent("coui-audio-out-" + IosAppPlatform().randomId() + ".m4a")
            val inUrl = input ?: return@withContext null
            val outUrl = output ?: return@withContext null
            if (!source.iosData().writeToURL(inUrl, options = NSDataWritingAtomic, error = null)) return@withContext null
            val sourceAsset = AVURLAsset.URLAssetWithURL(inUrl, options = null)
            val exporter = AVAssetExportSession(sourceAsset, presetName = AVAssetExportPresetAppleM4A)
                ?: return@withContext null
            exporter.outputURL = outUrl
            exporter.outputFileType = AVFileTypeAppleM4A
            exporter.timeRange = CMTimeRangeMake(CMTimeMake(startMs, 1000), CMTimeMake(endMs - startMs, 1000))
            val serial = ++audioOperationSerial
            val completed = suspendCancellableCoroutine<Boolean> { continuation ->
                continuation.invokeOnCancellation { exporter.cancelExport() }
                exporter.exportAsynchronouslyWithCompletionHandler {
                    if (continuation.isActive) continuation.resume(exporter.status == AVAssetExportSessionStatusCompleted)
                }
            }
            if (!completed || serial != audioOperationSerial) return@withContext null
            val encoded = runCatching { iosReadBounded(outUrl, AUDIO_OUTPUT_LIMIT) }.getOrNull() ?: return@withContext null
            if (encoded.isEmpty() || encoded.size > AUDIO_OUTPUT_LIMIT) {
                encoded.fill(0)
                return@withContext null
            }
            MediaAsset("audio.m4a", "audio/mp4", encoded, durationMs = endMs - startMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            source.fill(0)
            input?.let(::iosRemoveBestEffort)
            output?.let(::iosRemoveBestEffort)
        }
    }

    override suspend fun renderWallpaper(asset: MediaAsset, spec: MediaRasterSpec): MediaAsset? = withContext(Dispatchers.Default) {
        if (asset.bytes.isEmpty() || asset.bytes.size > IMAGE_PICK_LIMIT ||
            spec.width !in 1..RENDER_EDGE_LIMIT || spec.height !in 1..RENDER_EDGE_LIMIT ||
            spec.width.toLong() * spec.height.toLong() > RENDER_PIXEL_LIMIT || !spec.zoom.isFinite() ||
            !spec.panX.isFinite() || !spec.panY.isFinite()) return@withContext null
        val encoded = asset.bytes.copyOf()
        try {
            val dimensions = iosEncodedImageSize(encoded) ?: return@withContext null
            val source = UIImage(data = encoded.iosData()) ?: return@withContext null
            val sourceSize = source.size.useContents { width to height }
            if (sourceSize.first <= 0.0 || sourceSize.second <= 0.0 ||
                dimensions.first.toLong() * dimensions.second.toLong() > IMAGE_PIXEL_LIMIT) return@withContext null
            val scale = maxOf(spec.width / sourceSize.first, spec.height / sourceSize.second) * spec.zoom.coerceIn(1f, 4f)
            val drawWidth = sourceSize.first * scale
            val drawHeight = sourceSize.second * scale
            val left = (spec.width - drawWidth) / 2.0 + spec.panX.coerceIn(-1f, 1f) * (drawWidth - spec.width) / 2.0
            val top = (spec.height - drawHeight) / 2.0 + spec.panY.coerceIn(-1f, 1f) * (drawHeight - spec.height) / 2.0
            UIGraphicsBeginImageContextWithOptions(CGSizeMake(spec.width.toDouble(), spec.height.toDouble()), true, 1.0)
            val rendered = try {
                source.drawInRect(CGRectMake(left, top, drawWidth, drawHeight))
                UIGraphicsGetImageFromCurrentImageContext()
            } finally {
                UIGraphicsEndImageContext()
            } ?: return@withContext null
            val data = if (spec.png) UIImagePNGRepresentation(rendered) else UIImageJPEGRepresentation(rendered, 0.9)
            val output = data?.iosBytes(OUTPUT_IMAGE_LIMIT) ?: return@withContext null
            if (output.isEmpty()) {
                output.fill(0)
                return@withContext null
            }
            MediaAsset(if (spec.png) "wallpaper.png" else "wallpaper.jpg", if (spec.png) "image/png" else "image/jpeg", output, width = spec.width, height = spec.height)
        } catch (_: Exception) {
            null
        } finally {
            encoded.fill(0)
        }
    }

    override suspend fun decodeImage(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
        if (bytes.isEmpty() || bytes.size > IMAGE_PICK_LIMIT) return@withContext null
        val size = iosEncodedImageSize(bytes) ?: return@withContext null
        if (size.first.toLong() * size.second.toLong() > IMAGE_PIXEL_LIMIT) return@withContext null
        runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
    }

    override suspend fun previewAudio(asset: MediaAsset): Boolean = withContext(Dispatchers.Main.immediate) {
        stopPreview()
        if (asset.bytes.isEmpty() || asset.bytes.size > AUDIO_PICK_LIMIT) return@withContext false
        val file = NSURL.fileURLWithPath(NSTemporaryDirectory(), isDirectory = true)
            .URLByAppendingPathComponent("coui-audio-preview-" + IosAppPlatform().randomId() + ".audio") ?: return@withContext false
        val bytes = asset.bytes.copyOf()
        try {
            if (!bytes.iosData().writeToURL(file, options = NSDataWritingAtomic, error = null)) return@withContext false
            val player = AVAudioPlayer(contentsOfURL = file, error = null) ?: return@withContext false
            if (!player.prepareToPlay() || !player.play()) return@withContext false
            previewFile = file
            previewPlayer = player
            true
        } catch (_: Exception) {
            false
        } finally {
            bytes.fill(0)
            if (previewPlayer == null) iosRemoveBestEffort(file)
        }
    }

    override fun stopPreview() {
        previewPlayer?.let { player ->
            runCatching { if (player.isPlaying()) player.stop() }
            player.delegate = null
        }
        previewPlayer = null
        previewFile?.let(::iosRemoveBestEffort)
        previewFile = null
    }

    private fun homeDir(): NSURL? {
        val parent = NSFileManager.defaultManager.URLsForDirectory(NSApplicationSupportDirectory, NSUserDomainMask).firstOrNull() as? NSURL ?: return null
        return runCatching { iosProtectedDirectory(parent, "coui-home-wallpaper-v1") }.getOrNull()
    }

    private fun homeImageUrl(): NSURL? = homeDir()?.URLByAppendingPathComponent(HOME_FILE, isDirectory = false)

    private suspend fun readHomeImage(): ImageBitmap? = withContext(Dispatchers.Default) {
        val url = homeImageUrl() ?: return@withContext null
        val bytes = runCatching { iosReadBounded(url, HOME_IMAGE_LIMIT) }.getOrNull() ?: return@withContext null
        try {
            val size = iosEncodedImageSize(bytes) ?: return@withContext null
            if (size.first.toLong() * size.second.toLong() > IMAGE_PIXEL_LIMIT) return@withContext null
            runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
        } finally {
            bytes.fill(0)
        }
    }

    override suspend fun loadAppearance(identity: AppFeatureIdentity?) {
        val enabled = defaults.boolForKey(HOME_PREF + ".enabled")
        val imageName = defaults.stringForKey(HOME_PREF + ".name").orEmpty()
        val image = if (enabled && imageName == HOME_FILE) readHomeImage() else null
        val alphaKey = HOME_PREF + ".alpha"
        val alpha = if (defaults.objectForKey(alphaKey) == null) 1f else defaults.doubleForKey(alphaKey).toFloat().coerceIn(0f, 1f)
        // Choosing the first image requires the preference to stay enabled without a file.
        val home = MediaHomeAppearance(enabled, alpha, defaults.boolForKey(HOME_PREF + ".blur"), imageName)
        val artwork = if (identity != null && repository.featureIdentityCurrent(identity)) {
            val raw = repository.state.value.responses["vehicle_home"]?.data as? JsonObject
            readChoice(identity.vin, raw?.text("vehiclePic3dUrl")?.trim().orEmpty())
        } else null
        mutable.update { old -> old.copy(home = home, homeImage = image, homeRevision = old.homeRevision + 1,
            artwork = artwork ?: old.artwork, artworkRevision = if (artwork != null) old.artworkRevision + 1 else old.artworkRevision) }
        if (artwork != null) artworkOwner = identity
    }

    override suspend fun saveHomeAppearance(value: MediaHomeAppearance, image: MediaAsset?, remove: Boolean): Boolean = withContext(Dispatchers.Default) {
        val serial = ++homeOperationSerial
        try {
            if (image != null) {
                if (image.bytes.size !in 1..HOME_IMAGE_LIMIT || iosEncodedImageSize(image.bytes) == null) return@withContext false
                val url = homeImageUrl() ?: return@withContext false
                val bytes = image.bytes.copyOf()
                try {
                    if (!bytes.iosData().writeToURL(url, options = NSDataWritingAtomic or NSDataWritingFileProtectionComplete, error = null)) return@withContext false
                } finally { bytes.fill(0) }
            } else if (remove) {
                homeImageUrl()?.let(::iosRemoveBestEffort)
            }
            if (serial != homeOperationSerial) return@withContext false
            val retainedImage = !remove && image == null && defaults.stringForKey(HOME_PREF + ".name") == HOME_FILE && homeImageUrl()?.let { NSFileManager.defaultManager.fileExistsAtPath(it.path ?: "") } == true
            val hasImage = image != null || retainedImage
            defaults.setBool(value.enabled, forKey = HOME_PREF + ".enabled")
            defaults.setDouble(value.alpha.coerceIn(0f, 1f).toDouble(), forKey = HOME_PREF + ".alpha")
            defaults.setBool(value.blur, forKey = HOME_PREF + ".blur")
            defaults.setObject(if (hasImage) HOME_FILE else "", forKey = HOME_PREF + ".name")
            defaults.synchronize()
            loadAppearance(repository.captureFeatureIdentity())
            true
        } catch (_: Exception) { false }
    }

    private fun iosEncodedImageSize(bytes: ByteArray): Pair<Int, Int>? = runCatching {
        val image = SkiaImage.makeFromEncoded(bytes)
        val width = image.width
        val height = image.height
        if (width > 0 && height > 0 && width.toLong() * height.toLong() <= IMAGE_PIXEL_LIMIT) {
            width to height
        } else null
    }.getOrNull()


    @Composable
    override fun HomeWallpaper(modifier: Modifier, content: @Composable () -> Unit) {
        val appearance by snapshot.collectAsState()
        LaunchedEffect(Unit) { loadAppearance(repository.captureFeatureIdentity()) }
        MediaHomeWallpaperHost(appearance.home, appearance.homeImage, modifier, content)
    }

    override suspend fun saveArtwork(
        identity: AppFeatureIdentity,
        value: MediaArtworkChoice,
        asset: MediaAsset?,
    ): Boolean {
        if (!repository.featureIdentityCurrent(identity)) return false
        val vin = normVin(identity.vin)
        if (vin.isEmpty()) return false
        if (asset != null && asset.bytes.isNotEmpty()) {
            if (value.source != "custom") return false
            val limit = if (value.channel3d) MODEL_PICK_LIMIT else IMAGE_PICK_LIMIT
            if (asset.bytes.size > limit) return false
            val url = localAssetUrl(vin, value.channel3d) ?: return false
            try {
                iosWriteProtected(url, asset.bytes)
                if (!value.channel3d) localPhotoRevision++
            } catch (_: Exception) {
                return false
            }
            // A previous 2D/3D custom file for the same VIN must not remain selectable after switching.
            localAssetUrl(vin, !value.channel3d)?.let(::iosRemoveBestEffort)
        } else if (value.source == "custom") {
            // A custom choice without bytes can only refer to an already stored file for this VIN.
            val url = localAssetUrl(vin, value.channel3d)
            if (url?.path?.let { NSFileManager.defaultManager.fileExistsAtPath(it) } != true) return false
        }
        val obj = buildJsonObject {
            put("channel3d", value.channel3d)
            put("source", value.source)
            put("name", value.name)
            put("id", value.id)
            put("file", value.file)
            put("url", value.url)
            put("paintColor", value.paintColor)
            put("paintFinish", value.paintFinish.ifBlank { "gloss" })
        }
        defaults.setObject(obj.toString(), forKey = artworkPrefKey(vin))
        defaults.synchronize()
        mutable.update { it.copy(artwork = value, artworkRevision = it.artworkRevision + 1) }
        return true
    }

    private var soundOwner: AppFeatureIdentity? = null

    private fun soundCandidate(device: IosBleScannedDevice): Boolean {
        val names = listOfNotNull(device.name, device.peripheral.name).map { it.filterNot(Char::isWhitespace).uppercase() }
        fun String.matchesModel(model: String) = this == model || startsWith("$model-") || startsWith("${model}_")
        if (names.any { it.matchesModel("K2") || it.startsWith("ZEEHOK2") }) return false
        return device.serviceUuids.any { it.equals(ZeehoBleUuids.BLE2_SOUND_SERVICE, ignoreCase = true) } ||
            names.any { it.matchesModel("K1") || it.matchesModel("ZEEHOK1") || it.startsWith("CFMOTO") }
    }

    override suspend fun scanSound(identity: AppFeatureIdentity): Boolean {
        if (!repository.featureIdentityCurrent(identity)) return false
        soundOwner = null
        mutable.update { it.copy(sound = buildJsonObject { put("scanning", true); put("state", "scanning") }) }
        var reason = "permission_required"
        try {
            if (!bleSound.awaitAuthorization()) return false
            reason = "bluetooth_unavailable"
            if (!bleSound.waitForPoweredOn() || !repository.featureIdentityCurrent(identity)) return false
            val interrupted = CompletableDeferred<Unit>()
            if (!bleSound.startScan(onInterrupted = { interrupted.complete(Unit) }) {}) return false
            if (withTimeoutOrNull(12_000L) { interrupted.await() } != null) return false
            currentCoroutineContext().ensureActive()
            if (!repository.featureIdentityCurrent(identity)) return false
            val devices = bleSound.scannedDevices().filter(::soundCandidate).sortedByDescending { it.rssi }
            soundOwner = identity
            mutable.update { snap -> snap.copy(sound = buildJsonObject {
                put("scanning", false)
                put("state", "idle")
                put("devices", buildJsonArray { devices.forEach { dev -> add(buildJsonObject {
                    put("address", dev.id); put("name", dev.name); put("rssi", dev.rssi)
                }) } })
            }) }
            return true
        } finally {
            bleSound.stopScan()
            if (soundOwner == null) mutable.update { snap -> snap.copy(sound = buildJsonObject {
                put("scanning", false); put("state", "error"); put("reason", reason)
            }) }
        }
    }

    override suspend fun sendSound(
        identity: AppFeatureIdentity,
        address: String,
        deviceName: String,
        audioNo: Int,
        payload: ByteArray,
    ): Boolean {
        if (identity != soundOwner || !repository.featureIdentityCurrent(identity)) return false
        if (audioNo !in 1..255 || payload.size !in 1..IOS_SOUND_MAX_PAYLOAD) return false
        // The selection is the CoreBluetooth identifier from this account and vehicle scan.
        val device = bleSound.scannedDevices().singleOrNull { it.id == address && it.name == deviceName } ?: return false
        if (!soundCandidate(device)) return false
        val service = ZeehoBleUuids.BLE2_SOUND_SERVICE
        val acked = CompletableDeferred<Boolean>()
        var lastWriteStarted = false
        var reason = "connect_failed"
        try {
            val chars = bleSound.connect(device.peripheral, timeoutMs = 15_000L,
                onNotify = { uuid, bytes ->
                    if (lastWriteStarted && uuid.equals(ZeehoBleUuids.NOTIFY_CHAR, ignoreCase = true)) {
                        val result = iosSoundAckResult(bytes)
                        if (result >= 0) acked.complete(result == 0)
                    }
                },
                onDisconnect = { acked.complete(false) },
            ) ?: return false
            if (!repository.featureIdentityCurrent(identity)) return false
            reason = "write_unavailable"
            if (chars.none { it.serviceUuid.equals(service, true) && it.uuid.equals(ZeehoBleUuids.WRITE_CHAR, true) && it.supportsWriteWithResponse }) return false
            reason = "notify_failed"
            if (!bleSound.enableNotifyAndWait(ZeehoBleUuids.NOTIFY_CHAR, serviceUuid = service)) return false
            val frame = iosSoundFrame(audioNo, payload)
            val chunkSize = minOf(200, bleSound.maxWriteLength(withResponse = true))
            var offset = 0
            reason = "write_failed"
            while (offset < frame.size) {
                if (!repository.featureIdentityCurrent(identity) || acked.isCompleted) return false
                val end = (offset + chunkSize).coerceAtMost(frame.size)
                lastWriteStarted = end == frame.size
                if (!bleSound.write(ZeehoBleUuids.WRITE_CHAR, frame.copyOfRange(offset, end),
                    withResponse = true, serviceUuid = service, maxChunkBytes = chunkSize)) return false
                offset = end
                if (offset < frame.size) delay(90L)
            }
            reason = "response_timeout"
            val accepted = withTimeoutOrNull(20_000L) { acked.await() } ?: return false
            reason = "vehicle_rejected"
            if (!accepted || !repository.featureIdentityCurrent(identity)) return false
            reason = "vehicle_acked"
            return true
        } finally {
            bleSound.disconnect()
            if (repository.featureIdentityCurrent(identity)) mutable.update { snap ->
                snap.copy(sound = buildJsonObject {
                    put("state", if (reason == "vehicle_acked") "done" else "error")
                    put("reason", reason)
                    snap.sound["devices"]?.let { put("devices", it) }
                })
            }
        }
    }

    private fun iosSoundFrame(audioNo: Int, payload: ByteArray): ByteArray {
        val bodySize = 5 + payload.size
        val frame = ByteArray(5 + bodySize + 2)
        frame[0] = 0xAB.toByte()
        frame[1] = 0xCD.toByte()
        frame[2] = 0x13
        frame[3] = (bodySize and 0xFF).toByte()
        frame[4] = ((bodySize shr 8) and 0xFF).toByte()
        frame[5] = 0
        frame[6] = 0
        frame[7] = ((payload.size shr 8) and 0xFF).toByte()
        frame[8] = (payload.size and 0xFF).toByte()
        frame[9] = audioNo.toByte()
        payload.copyInto(frame, 10)
        var sum = 0
        for (index in 2 until 5 + bodySize) sum = (sum + (frame[index].toInt() and 0xFF)) and 0xFF
        frame[frame.size - 2] = sum.toByte()
        frame[frame.size - 1] = 0xCF.toByte()
        return frame
    }

    private fun iosSoundAckResult(bytes: ByteArray): Int {
        if (bytes.size < 8) return -1
        if ((bytes[0].toInt() and 0xFF) != 0xAB || (bytes[1].toInt() and 0xFF) != 0xCD) return -1
        if ((bytes[2].toInt() and 0xFF) != 0x93 || (bytes[bytes.size - 1].toInt() and 0xFF) != 0xCF) return -1
        val rawLen = ((bytes[4].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
        if (5 + rawLen + 2 != bytes.size || rawLen < 1) return -1
        var sum = 0
        for (index in 2 until 5 + rawLen) sum = (sum + (bytes[index].toInt() and 0xFF)) and 0xFF
        if (sum != (bytes[bytes.size - 2].toInt() and 0xFF)) return -1
        return bytes[5].toInt() and 0xFF
    }

    private data class CarWithinNetwork(val host: String, val ssid: String, val password: String, val port: Int)

    private fun carWithinNetwork(): CarWithinNetwork {
        val home = repository.state.value.responses["vehicle_home"]?.data as? JsonObject ?: JsonObject(emptyMap())
        val raw = home.text("wifiAddress")
        val values = raw.substringAfter('?', "").split('&', ';').mapNotNull { part ->
            val at = part.indexOf('=')
            if (at <= 0) null else part.substring(0, at).trim().lowercase() to part.substring(at + 1).trim()
        }.toMap()
        val host = home.text("wifiHost", "instrumentIp", "ipAddress", "localIp").ifBlank {
            values["host"] ?: values["ip"] ?: "192.168.0.1"
        }
        val ssid = home.text("wifiSsid", "ssid").ifBlank { values["ssid"].orEmpty() }
        val password = home.text("wifiPassword", "password", "wifiPwd").ifBlank {
            values["password"] ?: values["pwd"].orEmpty()
        }
        val port = home.text("wifiPort", "port").toIntOrNull() ?: IosMeterNetworkClient.DEFAULT_PXC_PORT
        return CarWithinNetwork(host, ssid, password, port)
    }

    private fun updateCarWithin(error: String = carWithinError) {
        val network = carWithinNetwork()
        val profile = carWithinProfile()
        mutable.update { old -> old.copy(carLife = buildJsonObject {
            put("model", profile.id)
            put("modelTitle", profile.id)
            put("profileModelId", profile.id)
            put("width", profile.width)
            put("height", profile.height)
            put("fps", profile.fps)
            put("bitrate", profile.bitrate)
            put("transport", profile.transport)
            put("host", carWithinHost)
            put("port", carWithinPort)
            put("controlPort", CARWITHIN_CONTROL_PORT)
            put("statusPort", CARWITHIN_STATUS_PORT)
            put("heartbeatSeconds", CARWITHIN_HEARTBEAT_SECONDS)
            put("mirrorControlType", CARWITHIN_MIRROR_CONTROL)
            put("mirrorStartControl", CARWITHIN_MIRROR_START)
            put("mirrorStopControl", CARWITHIN_MIRROR_STOP)
            put("connected", carWithinConnected)
            put("connecting", carWithinConnecting)
            put("carLifeRunning", carWithinSource)
            put("outputRunning", carWithinOutput)
            put("connection", when {
                carWithinConnecting -> "正在检查车机网络"
                carWithinConnected -> "已连接 " + network.host
                error.isNotBlank() -> "连接失败：" + error
                else -> "车机网络未连接"
            })
            put("source", if (carWithinSource) "已启动" else "未启动")
            put("output", if (carWithinOutput) "投送中" else "未投送")
            put("preview", "unavailable_ios_replaykit_decoder")
            put("pagePreview", false)
            put("fullscreen", false)
            put("pip", false)
            put("ssid", network.ssid)
            put("credentialReady", network.ssid.isNotBlank() && network.password.isNotBlank())
            put("error", error)
            put("models", buildJsonArray {
                listOf("ZEEHO", "ZEEHO_AE5I", "ZEEHO_AE4I", "ZEEHO_AE6", "ZEEHO_AE3", "ZEEHO_SEPLUS", "ZEEHO_AE2").forEach { id ->
                    add(buildJsonObject { put("id", id); put("title", id) })
                }
            })
            put("logs", buildJsonArray { if (error.isNotBlank()) add("CarWithin: " + error) })
        }) }
    }

    private suspend fun joinCarWithinHotspot(ssid: String, password: String): Boolean =
        suspendCancellableCoroutine { continuation ->
            val configuration = NEHotspotConfiguration(sSID = ssid, passphrase = password, isWEP = false)
            NEHotspotConfigurationManager.sharedManager.applyConfiguration(configuration) { error ->
                if (continuation.isActive) continuation.resume(error == null)
            }
        }

    private fun parseCastNetwork(home: JsonObject): IosCastNetwork {
        val raw = home.text("wifiAddress")
        val query = raw.substringAfter('?', raw)
        val params = query.split('&', ';', '\n').mapNotNull { part ->
            val at = part.indexOf('=')
            if (at <= 0) null else decodeCastValue(part.substring(0, at)).trim().lowercase() to decodeCastValue(part.substring(at + 1)).trim()
        }.toMap()
        val host = home.text("wifiHost", "instrumentIp", "ipAddress", "localIp", "mmiWifiIp").ifBlank {
            params["host"] ?: params["ip"] ?: "192.168.0.1"
        }
        val ssid = home.text("wifiSsid", "ssid").ifBlank { params["ssid"] ?: params["name"] ?: "" }
        val password = home.text("wifiPassword", "password", "wifiPwd").ifBlank {
            params["pwd"] ?: params["password"] ?: params["pass"] ?: params["psk"] ?: ""
        }
        val model = params["modelid"].orEmpty().ifBlank { "ZEEHO" }
        val channel = home.text("wifiChannel").ifBlank { params["channel"] ?: "36" }
        return IosCastNetwork(host, ssid, password, model, channel)
    }

    private fun decodeCastValue(value: String): String {
        if ('%' !in value && '+' !in value) return value
        val out = mutableListOf<Byte>()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '+') {
                out.add(' '.code.toByte()); i++
            } else if (c == '%' && i + 2 < value.length &&
                value[i + 1].digitToIntOrNull(16) != null && value[i + 2].digitToIntOrNull(16) != null) {
                out.add(((value[i + 1].digitToInt(16) shl 4) or value[i + 2].digitToInt(16)).toByte()); i += 3
            } else {
                out.add(c.code.toByte()); i++
            }
        }
        return out.toByteArray().decodeToString()
    }

    private fun addCastLog(line: String) {
        IosAppLog.event("screen-cast", "投屏", line)
        castLogs.add(line)
        while (castLogs.size > 30) castLogs.removeAt(0)
    }

    private suspend fun probeCast(network: IosCastNetwork, displayMode: String): Boolean {
        val hosts = listOf(network.host, "192.168.0.1", "192.168.49.1", "192.168.1.1").filter { it.isNotBlank() }.distinct()
        for (host in hosts) {
            if (IosMeterNetworkClient.probeCastStatus(host, displayMode)) return true
        }
        return false
    }

    private fun openCastWifiSettings(): Boolean {
        val wifi = NSURL.URLWithString("App-Prefs:root=WIFI")
        if (wifi != null) {
            UIApplication.sharedApplication.openURL(wifi, options = emptyMap<Any?, Any?>(), completionHandler = null)
            return true
        }
        val settings = NSURL.URLWithString(UIApplicationOpenSettingsURLString)
        if (settings != null) UIApplication.sharedApplication.openURL(settings, options = emptyMap<Any?, Any?>(), completionHandler = null)
        return settings != null
    }

    /**
     * The single projection entry on iOS. The platform has two verified producers only:
     * ReplayKit for whole-phone mirroring and the existing CarPlay accessory session for
     * the phone link. Navigation has no native map-frame producer on iOS, so it is refused
     * instead of being reported as started.
     */
    override suspend fun project(
        identity: AppFeatureIdentity,
        action: String,
        content: ProjectionContent?,
        args: JsonObject,
    ): Boolean {
        // Only the owner of the previous local session may stop it after an account change.
        if (content is ProjectionContent.FullScreenMirror && action == "stop") {
            if (mirrorOwner != identity || screenCast?.stop() != true) return false
            mirrorOwner = null
            carWithinSerial++
            castListener = ""
            castWifiVerified = false
            updateCastSnapshot(castNetwork)
            return true
        }
        if (!repository.featureIdentityCurrent(identity)) return false
        return when (content) {
            is ProjectionContent.FullScreenMirror -> screenProject(identity, action, args)
            is ProjectionContent.LocalCarLink -> carPlayProject(identity, action, args)
            is ProjectionContent.NavigationMap -> false
            null -> when (action) {
                "status" -> { updateCarWithin(); refreshCastStatus(identity, args); true }
                "request-permission" -> screenProject(identity, "request-permission", args)
                "stop" -> {
                    val stopped = mirrorOwner == null || project(identity, "stop", ProjectionContent.FullScreenMirror)
                    carPlay?.stop() != false && stopped
                }
                "wifi-settings" -> openCastWifiSettings()
                else -> false
            }
        }
    }

    /** Joins (manual = only verifies) the vehicle network. Starts no capture and no output. */
    override suspend fun connectProjection(identity: AppFeatureIdentity, manual: Boolean): Boolean {
        if (!repository.featureIdentityCurrent(identity)) return false
        val network = parseCastNetwork(repository.state.value.responses["vehicle_home"]?.data as? JsonObject ?: JsonObject(emptyMap()))
        if (network != castNetwork) {
            castNetwork = network
            castWifiVerified = false
            carWithinSerial++
        }
        if (!network.profileReady) {
            addCastLog("Cast Wi-Fi profile is incomplete")
            updateCastSnapshot(network)
            return false
        }
        val serial = ++carWithinSerial
        if (!manual) {
            addCastLog("Cast Wi-Fi connect requested")
            joinCarWithinHotspot(network.ssid, network.password)
            if (serial != carWithinSerial || !repository.featureIdentityCurrent(identity)) return false
        }
        val verified = probeCast(network, "original")
        if (serial != carWithinSerial || !repository.featureIdentityCurrent(identity)) return false
        castWifiVerified = verified
        addCastLog(if (castWifiVerified) "Vehicle cast probe succeeded" else "Vehicle cast probe did not answer")
        updateCastSnapshot(network)
        return castWifiVerified
    }

    /** Changes one engine setting while idle. iOS owns only the instrument class. */
    override suspend fun configureProjection(identity: AppFeatureIdentity, key: String, args: JsonObject): Boolean {
        if (!repository.featureIdentityCurrent(identity)) return false
        return when (key) {
            "model" -> {
                val id = args.text("model")
                if (id.isBlank()) return false
                carWithinModel = id
                updateCarWithin()
                true
            }
            else -> false
        }
    }

    override suspend fun openProjectionWifiSettings(): Boolean = openCastWifiSettings()

    override fun castSettings(): Map<String, String> {
        val prefs = defaults.stringForKey(IOS_PROJECTION_PREFS) ?: return emptyMap()
        return runCatching {
            val obj = json.parseToJsonElement(prefs) as? JsonObject ?: return@runCatching emptyMap()
            obj.entries.mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.contentOrNull?.let { key to it }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    override fun saveCastSettings(options: Map<String, String>) {
        val merged = castSettings().toMutableMap().apply { putAll(options) }
        defaults.setObject(JsonObject(merged.mapValues { JsonPrimitive(it.value) }).toString(), forKey = IOS_PROJECTION_PREFS)
    }

    private suspend fun screenProject(identity: AppFeatureIdentity, action: String, args: JsonObject): Boolean {
        val delegate = screenCast ?: return false
        val state = delegate.status()
        if (state == 5 || (state in 2..4 && mirrorOwner != null && mirrorOwner != identity)) return false
        val ok = when (action) {
            "status" -> true
            "request-permission", "start" -> {
                // iOS has no consent dialog: prepare the system broadcast picker, which the
                // page embeds so the user can tap it.
                val started = delegate.start()
                if (started) addCastLog("ReplayKit broadcast picker requested")
                started
            }
            else -> false
        }
        if (!ok) return false
        mirrorOwner = identity
        refreshCastStatus(identity, args)
        return repository.featureIdentityCurrent(identity)
    }

    private suspend fun refreshCastStatus(identity: AppFeatureIdentity, args: JsonObject) {
        val home = repository.state.value.responses["vehicle_home"]?.data as? JsonObject
        val source = if (args.containsKey("wifiAddress") || args.containsKey("wifiSsid") || args.containsKey("ssid")) args else home
        val network = parseCastNetwork(source ?: JsonObject(emptyMap()))
        val car = carPlay?.state?.value
        val mirror = if (mirrorOwner == identity) screenCast?.outputState() ?: 0 else 0
        val listener = when {
            car?.outputListening == true -> "carplay"
            mirror and 1 != 0 -> "mirror"
            else -> ""
        }
        val newListener = listener != castListener || !castNetwork.profileReady
        if (listener != castListener || network != castNetwork) {
            castNetwork = network
            castListener = listener
            castWifiVerified = false
            castLastProbeAtMs = 0L
            carWithinSerial++
        }
        val connected = car?.outputConnected == true || mirror and 2 != 0
        if (connected) castLastProbeAtMs = 0L
        val nowMs = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
        val interval = if (castWifiVerified) 20_000L else 4_000L
        if (listener.isNotEmpty() && !connected && nowMs - castLastProbeAtMs >= interval) {
            castLastProbeAtMs = nowMs
            if (newListener && network.profileReady) {
                val preferences = castSettings()
                val custom = listener == "carplay" && carPlay?.projectionSettings()?.get("wifiMode").equals("custom", true)
                if (!custom && preferences["rememberConnection"] != "false" &&
                    projectionConnectionMode(preferences["connectionMode"]) != ProjectionConnectionMode.ManualWifi) {
                    connectProjection(identity, manual = false)
                    return
                }
            }
            val serial = ++carWithinSerial
            val verified = probeCast(network, "original")
            if (serial != carWithinSerial || !repository.featureIdentityCurrent(identity)) return
            castWifiVerified = verified
            addCastLog(if (verified) "Vehicle cast probe succeeded" else "Vehicle cast probe did not answer")
        }
        updateCastSnapshot(network)
    }

    private fun updateCastSnapshot(network: IosCastNetwork, state: Int = screenCast?.status() ?: 0) {
        val delegate = screenCast
        val output = if (state == 3) delegate?.outputState() ?: 0 else 0
        val phase = when (state) {
            2 -> "starting"
            3 -> "active"
            4 -> "paused"
            5 -> "stopping"
            6 -> "stopped"
            7 -> "failed"
            else -> "idle"
        }
        mutable.update { it.copy(cast = buildJsonObject {
            put("phase", phase)
            put("sessionActive", state in setOf(2, 3, 4, 5))
            put("previewReady", delegate?.hasPreviewFrame() == true)
            put("outputListening", output and 1 != 0)
            put("outputConnected", output and 2 != 0)
            put("outputStarted", output and 4 != 0)
            put("firstFrame", output and 8 != 0)
            put("outputFailed", state == 7)
            put("channel", network.channel)
            put("targetAvailable", delegate?.targetAvailable == true)
            put("wifiVerified", castWifiVerified)
            put("profileAvailable", delegate?.targetAvailable == true && network.profileReady)
            put("ssid", network.ssid)
            put("password", network.password)
            put("model", network.modelId)
            put("host", network.host)
            put("logs", buildJsonArray { castLogs.forEach { line -> add(line) } })
        }) }
    }

    private suspend fun carPlayProject(identity: AppFeatureIdentity, action: String, args: JsonObject): Boolean {
        val bridge = carPlay ?: return false
        return when (action) {
            "status" -> bridge.available
            "start" -> {
                if (!validCarPlayOptions(args)) return false
                bridge.start(args.stringValues())
            }
            "stop" -> bridge.stop()
            "test" -> {
                // iOS has no verified CarLife decoder or ReplayKit-to-CarLife encoder, so a
                // dynamic test pattern cannot be produced here.
                carWithinError = "IOS_PREVIEW_UNAVAILABLE"
                updateCarWithin()
                false
            }
            else -> false
        }
    }

    private fun validCarPlayOptions(args: JsonObject): Boolean {
        val values = args.stringValues()
        val width = values["width"]?.toIntOrNull() ?: return false
        val height = values["height"]?.toIntOrNull() ?: return false
        val channel = values["channel"]?.toIntOrNull() ?: return false
        val ssid = values["ssid"].orEmpty()
        val password = values["password"].orEmpty()
        return width in 320..3840 && height in 240..2160 && channel in 1..196 &&
            ssid.encodeToByteArray().size in 1..32 && '\u0000' !in ssid &&
            (password.isEmpty() || password.encodeToByteArray().size in 8..63 && '\u0000' !in password)
    }

    private fun JsonObject.stringValues(): Map<String, String> = entries.mapNotNull { (key, value) ->
        val primitive = value as? JsonPrimitive ?: return@mapNotNull null
        primitive.contentOrNull?.let { key to it }
    }.toMap()

    @Composable
    override fun CarLifePreview(identity: AppFeatureIdentity?, modifier: Modifier) {
        val delegate = screenCast
        if (delegate == null || identity == null || identity != mirrorOwner) {
            Box(modifier)
            return
        }
        UIKitView(modifier = modifier, factory = { delegate.previewView }, update = {})
    }

    internal var wallpaperWifi: IosMeterAppsDelegate? = null
    private val wallpaperTransfer = IosWallpaperTransfer(
        repository, client, { wallpaperWifi?.wifiAddress() }, ::joinCarWithinHotspot,
    ) { status -> mutable.update { it.copy(wallpaper = status) } }

    override fun discardWallpaperPreparation() = wallpaperTransfer.discard()

    override fun cancel() {
        discardWallpaperPreparation()
        stopPreview()
    }

    override suspend fun wallpaper(
        identity: AppFeatureIdentity,
        action: String,
        spec: JsonObject,
        main: MediaAsset?,
        speed: MediaAsset?,
        manual: Boolean,
    ): Boolean = wallpaperTransfer.action(identity, action, spec, main, speed, manual)

    override suspend fun copyText(value: String): Boolean {
        UIPasteboard.generalPasteboard.string = value
        return true
    }

    override suspend fun openArtworkFeedback(): Boolean {
        val url = NSURL.URLWithString("https://docs.qq.com/form/page/DSWZQQU9XcmxjbWZD") ?: return false
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
        return true
    }

    @Composable
    override fun VehicleArtwork(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        onDoubleTap: (() -> Unit)?,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        if (identity == null) {
            fallback(modifier)
            return
        }
        RenderIosArtwork(identity, modifier, paintColorOverride = null, paintFinishOverride = null, hero = true, onDoubleTap = onDoubleTap, fallback = fallback)
    }

    @Composable
    override fun VehicleArtworkPreview(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        RenderIosArtwork(identity, modifier, paintColorOverride = null, paintFinishOverride = null, fallback = fallback)
    }

    @Composable
    override fun VehicleArtworkPreview(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        paintColorOverride: String?,
        paintFinishOverride: String?,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        RenderIosArtwork(identity, modifier, paintColorOverride, paintFinishOverride, fallback = fallback)
    }

    private suspend fun loadPhoto(localPath: String?, url: String): ImageBitmap? = try {
        val bytes = if (localPath != null) withContext(Dispatchers.Default) {
            iosReadBounded(NSURL.fileURLWithPath(localPath, isDirectory = false), IMAGE_PICK_LIMIT)
        } else client.get(url).readRawBytes().takeIf { it.size <= IMAGE_PICK_LIMIT }
        bytes?.let { decodeImage(it) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    @Composable
    private fun RenderIosArtwork(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        paintColorOverride: String?,
        paintFinishOverride: String?,
        hero: Boolean = false,
        onDoubleTap: (() -> Unit)? = null,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        val appState by repository.state.collectAsState()
        val appearance by snapshot.collectAsState()
        LaunchedEffect(identity) { loadAppearance(identity) }
        if (hero && artworkOwner != identity) return

        val home = (appState.responses["vehicle_home"]?.data as? JsonObject)?.takeIf {
            val vin = it.text("vinNo").ifBlank { it.text("vin") }
            vin == identity?.vin
        } ?: appState.vehicle?.raw ?: JsonObject(emptyMap())

        val officialPic = listOf(
            home.text("vehicleScalePicUrl"),
            home.text("scalePic"),
            home.text("vehiclePicUrl"),
        ).firstOrNull { it.startsWith("https://") }.orEmpty()
        val official3d = home.text("vehiclePic3dUrl").trim().takeIf { it.startsWith("https://") }.orEmpty()

        val art = appearance.artwork
        val localArtUrl = if (art.source == "custom") {
            identity?.vin?.let { vin ->
                localAssetUrl(normVin(vin), art.channel3d)
                    ?.takeIf { url -> url.path?.let { NSFileManager.defaultManager.fileExistsAtPath(it) } == true }
                    ?.path
            }
        } else null
        val active3dUrl = when {
            !art.channel3d -> ""
            art.source == "preset" && art.url.startsWith("https://") -> art.url
            art.source == "default" || art.source.isBlank() -> official3d
            else -> ""
        }
        val activePicUrl = when {
            art.source == "preset" && !art.channel3d && art.url.startsWith("https://") -> art.url
            else -> officialPic
        }
        val effectivePaintColor = paintColorOverride ?: art.paintColor
        val effectivePaintFinish = (paintFinishOverride ?: art.paintFinish).ifBlank { "gloss" }
        val artIdentity = listOf(identity, art.channel3d, art.source, active3dUrl, activePicUrl, localArtUrl, effectivePaintColor, effectivePaintFinish)
        val currentDoubleTap by rememberUpdatedState(onDoubleTap)
        val doubleTap = doubleTap@{
            if (currentDoubleTap != null &&
                (identity == null || repository.featureIdentityCurrent(identity))) currentDoubleTap?.invoke()
        }

        if (localArtUrl != null && art.channel3d) {
            IosModelViewer3D(
                modelUrl = NSURL.fileURLWithPath(localArtUrl, isDirectory = false).absoluteString ?: "",
                paintColor = effectivePaintColor,
                paintFinish = effectivePaintFinish,
                modifier = modifier.then(Modifier.pointerInput(artIdentity) { detectTapGestures(onDoubleTap = { doubleTap() }) }),
            )
            return
        }

        if (active3dUrl.isNotBlank()) {
            IosModelViewer3D(
                modelUrl = active3dUrl,
                paintColor = effectivePaintColor,
                paintFinish = effectivePaintFinish,
                modifier = modifier.then(Modifier.pointerInput(artIdentity) { detectTapGestures(onDoubleTap = { doubleTap() }) }),
            )
            return
        }

        val localPicPath = if (localArtUrl != null && !art.channel3d) localArtUrl else null
        if (hero && identity != null) {
            val source = localPicPath ?: activePicUrl
            val revision = if (localPicPath != null) localPhotoRevision else 0L
            val official = art.source == "default"
            val cached = heroPhoto?.takeIf {
                it.owner == identity && (it.source == source || (official && it.official))
            }
            var failed by remember(identity, source, revision) { mutableStateOf(false) }
            LaunchedEffect(identity, source, revision, official) {
                if (source.isBlank() || (cached?.source == source && cached.revision == revision)) return@LaunchedEffect
                val framed = loadPhoto(localPicPath, activePicUrl)?.let { frameHeroPhoto(it) }
                currentCoroutineContext().ensureActive()
                if (!repository.featureIdentityCurrent(identity)) return@LaunchedEffect
                if (framed != null) heroPhoto = HeroPhoto(identity, source, revision, official, framed)
                failed = framed == null
            }
            // Do not render a differently sized fallback while the first real photo is loading.
            if (cached == null) {
                val unavailable = source.isBlank() && !appState.busy &&
                    (appState.responses["vehicle_home"] != null || appState.error.isNotBlank())
                if (failed || unavailable) fallback(modifier)
                return
            }
            val visible = remember(identity) { MutableTransitionState(false).apply { targetState = true } }
            AnimatedVisibility(visibleState = visible, enter = fadeIn(tween(160))) {
                Image(
                    bitmap = cached.bitmap,
                    contentDescription = art.name.ifBlank { appState.vehicle?.name },
                    alignment = Alignment.BottomCenter,
                    contentScale = ContentScale.Fit,
                    modifier = modifier.padding(bottom = 2.dp).pointerInput(identity) {
                        detectTapGestures(onDoubleTap = { doubleTap() })
                    },
                )
            }
            return
        }
        if (localPicPath != null || activePicUrl.isNotBlank()) {
            var bitmap by remember(artIdentity) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(artIdentity) {
                bitmap = loadPhoto(localPicPath, activePicUrl)
            }
            val bmp = bitmap
            if (bmp != null) {
                Box(modifier.then(Modifier.pointerInput(artIdentity) { detectTapGestures(onDoubleTap = { doubleTap() }) }), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = bmp,
                        contentDescription = art.name.ifBlank { appState.vehicle?.name },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(8.dp),
                    )
                }
                return
            }
        }
        fallback(modifier)
    }
}

// Match Android Hero framing before the first visible frame, not after the fade.
private suspend fun frameHeroPhoto(source: ImageBitmap): ImageBitmap = withContext(Dispatchers.Default) {
    val edge = maxOf(source.width, source.height)
    val image = if (edge <= 1280) source else {
        val w = (source.width * 1280L / edge).toInt().coerceAtLeast(1)
        val h = (source.height * 1280L / edge).toInt().coerceAtLeast(1)
        ImageBitmap(w, h).also {
            Canvas(it).drawImageRect(source, dstSize = IntSize(w, h), paint = Paint())
        }
    }
    val width = image.width
    val height = image.height
    val pixels = IntArray(width * height)
    image.readPixels(pixels)
    var left = width
    var top = height
    var right = -1
    var bottom = -1
    for (y in 0 until height) {
        ensureActive()
        for (x in 0 until width) {
            if (pixels[y * width + x] ushr 24 < 24) continue
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x)
            bottom = y
        }
    }
    if (right < left) return@withContext image
    val rim = (maxOf(width, height) / 100).coerceAtLeast(1)
    left = (left - rim).coerceAtLeast(0)
    top = (top - rim).coerceAtLeast(0)
    right = (right + rim + 1).coerceAtMost(width)
    bottom = (bottom + rim + 1).coerceAtMost(height)
    if (left == 0 && top == 0 && right == width && bottom == height) return@withContext image
    val size = IntSize(right - left, bottom - top)
    ImageBitmap(size.width, size.height).also {
        Canvas(it).drawImageRect(image, IntOffset(left, top), size, IntOffset.Zero, size, Paint())
    }
}

@Composable
private fun IosModelViewer3D(
    modelUrl: String,
    paintColor: String,
    paintFinish: String,
    modifier: Modifier = Modifier,
) {
    val loadedUrl = remember { mutableStateOf("") }
    val loadedHtmlPath = remember { mutableStateOf("") }
    val tempDir = remember { NSTemporaryDirectory().trimEnd('/') + "/coui-model-viewer" }
    val localModel = modelUrl.startsWith("file://")
    fun viewerPage(): Pair<NSURL?, String> {
        if (!localModel) return null to iosModelViewerHtml(modelUrl, paintColor, paintFinish)
        // A file:// GLB cannot be fetched from an HTML document whose base URL is the CDN.
        // Stage a tiny page in the same directory and load it with loadFileURL(..., allowingReadAccessToURL:).
        val manager = NSFileManager.defaultManager
        val dir = NSURL.fileURLWithPath(tempDir, isDirectory = true)
        val page = dir.URLByAppendingPathComponent("viewer.html", isDirectory = false) ?: return null to ""
        val modelPath = NSURL.URLWithString(modelUrl)?.path.orEmpty()
        val html = iosModelViewerHtml(modelPath, paintColor, paintFinish)
        runCatching {
            manager.createDirectoryAtURL(dir, withIntermediateDirectories = true, attributes = null, error = null)
            if (!html.encodeToByteArray().iosData().writeToURL(page, options = NSDataWritingAtomic, error = null)) return null to ""
        }.onFailure { return null to "" }
        return page to html
    }
    UIKitView(
        modifier = modifier,
        factory = {
            val cfg = WKWebViewConfiguration()
            WKWebView(frame = platform.CoreGraphics.CGRectMake(0.0, 0.0, 1.0, 1.0), configuration = cfg).apply {
                opaque = false
                backgroundColor = UIColor.clearColor
                scrollView.scrollEnabled = false
                scrollView.bounces = false
                scrollView.backgroundColor = UIColor.clearColor
                loadedUrl.value = modelUrl
                if (localModel) {
                    val (page, html) = viewerPage()
                    if (page != null) {
                        val root = NSURL.fileURLWithPath(tempDir, isDirectory = true)
                        loadedHtmlPath.value = page.path.orEmpty()
                        loadFileURL(page, allowingReadAccessToURL = root)
                    } else {
                        loadHTMLString(html, baseURL = null)
                    }
                } else {
                    loadHTMLString(iosModelViewerHtml(modelUrl, paintColor, paintFinish), baseURL = NSURL.URLWithString("https://cdn.jsdelivr.net/"))
                }
            }
        },
        update = { webView ->
            if (loadedUrl.value != modelUrl) {
                loadedUrl.value = modelUrl
                if (localModel) {
                    val (page, html) = viewerPage()
                    if (page != null) {
                        val root = NSURL.fileURLWithPath(tempDir, isDirectory = true)
                        loadedHtmlPath.value = page.path.orEmpty()
                        webView.loadFileURL(page, allowingReadAccessToURL = root)
                    } else {
                        webView.loadHTMLString(html, baseURL = null)
                    }
                } else {
                    loadedHtmlPath.value = ""
                    webView.loadHTMLString(iosModelViewerHtml(modelUrl, paintColor, paintFinish), baseURL = NSURL.URLWithString("https://cdn.jsdelivr.net/"))
                }
            } else {
                val c = iosJsEscape(paintColor)
                val f = iosJsEscape(paintFinish.ifBlank { "gloss" })
                webView.evaluateJavaScript("window.__zeehoApplyPaint && window.__zeehoApplyPaint('$c','$f')", completionHandler = null)
            }
        },
    )
}

private fun iosJsEscape(value: String): String = buildString(value.length + 8) {
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\'' -> append("\\'")
            '<' -> append("\\u003c")
            '>' -> append("\\u003e")
            '\n', '\r' -> Unit
            else -> append(ch)
        }
    }
}

private fun iosModelViewerHtml(rawUrl: String, paintColor: String, paintFinish: String): String {
    val src = iosJsEscape(rawUrl)
    val initColor = iosJsEscape(paintColor)
    val initFinish = iosJsEscape(paintFinish.ifBlank { "gloss" })
    return """
        <!doctype html>
        <html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
        <style>
          html,body{margin:0;padding:0;width:100%;height:100%;background:transparent;overflow:hidden}
          model-viewer{width:100%;height:100%;background:transparent;--progress-bar-color:transparent}
        </style>
        <script type="module" src="https://cdn.jsdelivr.net/npm/@google/model-viewer@4.0.0/dist/model-viewer.min.js"></script>
        </head><body>
        <model-viewer id="mv" src="$src" camera-controls touch-action="none" interaction-prompt="none"
          shadow-intensity="0" exposure="1" camera-orbit="0deg 90deg 2.6m" camera-target="0m auto auto"
          min-camera-orbit="-90deg 0deg auto" max-camera-orbit="90deg 180deg auto"
          disable-tap disable-zoom disable-pan loading="eager" reveal="auto"></model-viewer>
        <script>
          (function(){
            var mv = document.getElementById('mv');
            var pending = { color: '$initColor', finish: '$initFinish' };
            var orig = null;
            function parseHex(h){
              var s = (h || '').trim().replace(/^#/, '');
              if (!/^[0-9a-fA-F]{6}$/.test(s)) return null;
              function lin(c){ var v = c / 255; return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }
              return [lin(parseInt(s.slice(0,2),16)), lin(parseInt(s.slice(2,4),16)), lin(parseInt(s.slice(4,6),16)), 1];
            }
            function isBody(m, base){
              var n = ((m && m.name) || '').toLowerCase();
              if (/tire|tyre|wheel|rim|glass|window|lamp|light|led|chrome|seat|saddle|rubber|brake|disc|screen|dash|meter|logo|badge|bolt|screw|spring|shock|mirror|chain|belt|cable|hose|wire|stand|pedal|grip|handle|black|dark|carbon/.test(n)) return false;
              if (/body|paint|shell|fairing|carpaint|panel|cover|fender|hood|tank|side|front|rear|main|color|coat/.test(n)) return true;
              if (m.alphaMode === 'BLEND' || (base && base[3] < 0.95)) return false;
              if (base && base[0] < 0.04 && base[1] < 0.04 && base[2] < 0.04) return false;
              return true;
            }
            window.__zeehoApplyPaint = function(hex, fin){
              pending = { color: hex || '', finish: fin || 'gloss' };
              try {
                if (!mv || !mv.model || !mv.model.materials) return;
                var mats = mv.model.materials;
                if (!orig) {
                  orig = mats.map(function(m){
                    var p = m.pbrMetallicRoughness;
                    return { base: p && p.baseColorFactor ? p.baseColorFactor.slice() : [1,1,1,1], met: p ? p.metallicFactor : 0, rough: p ? p.roughnessFactor : 0.5, body: isBody(m, p && p.baseColorFactor) };
                  });
                }
                var rgba = parseHex(pending.color);
                var met = pending.finish === 'metallic' ? 0.72 : (pending.finish === 'matte' ? 0.12 : 0.28);
                var rough = pending.finish === 'matte' ? 0.68 : (pending.finish === 'metallic' ? 0.24 : 0.18);
                for (var i = 0; i < mats.length; i++) {
                  var o = orig[i], p = mats[i].pbrMetallicRoughness;
                  if (!p || !o.body) continue;
                  if (!rgba) { p.setBaseColorFactor(o.base); p.setMetallicFactor(o.met); p.setRoughnessFactor(o.rough); }
                  else { p.setBaseColorFactor(rgba); p.setMetallicFactor(met); p.setRoughnessFactor(rough); }
                }
              } catch(e){}
            };
            mv.addEventListener('load', function(){
              if (pending.color) window.__zeehoApplyPaint(pending.color, pending.finish);
            });
          })();
        </script>
        </body></html>
    """.trimIndent()
}
