package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.ui.ProjectionHudState
import io.github.lswlc33.zeehocoui.ui.ProjectionNavFix
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Native work only. Cloud requests and their confirmation/readback live in common UI. */
enum class MediaCapability { Files, Playback, AudioEditing, SoundTransfer, SoundDirect, WallpaperRendering, WallpaperTransfer, ScreenCast, CarLife, HomeWallpaper, VehicleArtwork }
enum class MediaAssetKind { Audio, Image, Model }

/** sourceRef is opaque to common UI; bytes are bounded and belong to this selection. */
class MediaAsset(
    val name: String,
    val mime: String,
    val bytes: ByteArray,
    val sourceRef: String = "",
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
)

data class MediaRasterSpec(val width: Int, val height: Int, val png: Boolean = false,
    val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f)
data class MediaHomeAppearance(val enabled: Boolean = false, val alpha: Float = 1f,
    val blur: Boolean = false, val imageName: String = "")
data class MediaArtworkChoice(val channel3d: Boolean = false, val source: String = "default",
    val name: String = "", val id: String = "", val file: String = "", val url: String = "",
    val paintColor: String = "", val paintFinish: String = "gloss")

data class MediaHostSnapshot(
    val sound: JsonObject = JsonObject(emptyMap()),
    val cast: JsonObject = JsonObject(emptyMap()),
    val carLife: JsonObject = JsonObject(emptyMap()),
    val navigationFix: ProjectionNavFix? = null,
    val wallpaper: JsonObject = JsonObject(emptyMap()),
    val home: MediaHomeAppearance = MediaHomeAppearance(),
    val artwork: MediaArtworkChoice = MediaArtworkChoice(),
    val homeImage: androidx.compose.ui.graphics.ImageBitmap? = null,
    val homeRevision: Long = 0,
    val artworkRevision: Long = 0,
)

interface MediaHostPort {
    fun castSettings(): Map<String, String> = emptyMap()
    fun saveCastSettings(options: Map<String, String>) {}
    val capabilities: Set<MediaCapability>
    /** iOS uses the system ReplayKit picker instead of the Android capture start button. */
    val usesSystemScreenCastPicker: Boolean get() = false
    val snapshot: StateFlow<MediaHostSnapshot>
    /** Platform HTTP engine only; common owns fixed-route requests, bounds, identity and parsing. */
    fun createResourceClient(): io.ktor.client.HttpClient? = io.ktor.client.HttpClient { followRedirects = false; expectSuccess = false }
    fun createFirmwareClient(): io.ktor.client.HttpClient? = createResourceClient()
    suspend fun pick(kind: MediaAssetKind): MediaAsset? = null
    /** Returns a validated <=200KB audio file; cropping/transcoding uses system codecs. */
    suspend fun prepareAudio(asset: MediaAsset, startMs: Long = 0, endMs: Long = asset.durationMs): MediaAsset? = null
    suspend fun renderWallpaper(asset: MediaAsset, spec: MediaRasterSpec): MediaAsset? = null
    suspend fun decodeImage(bytes: ByteArray): androidx.compose.ui.graphics.ImageBitmap? = null
    suspend fun previewAudio(asset: MediaAsset): Boolean = false
    fun stopPreview() {}
    /** Bundled catalog only, never a network request. */
    suspend fun audioCatalog(): String? = null
    suspend fun scanSound(identity: AppFeatureIdentity): Boolean = false
    /** true only after the vehicle acknowledges this payload. Does not update the cloud. */
    suspend fun sendSound(identity: AppFeatureIdentity, address: String, deviceName: String, audioNo: Int, payload: ByteArray): Boolean = false

    /**
     * The single phone-to-instrument projection entry. [content] picks the frame source
     * (whole-phone mirror, local car link or navigation map); the platform owns connection,
     * encoding and the instrument protocol. `action` is one of `status`, `start`, `stop`,
     * `test`, `wifi-settings`. A true result only means the request was accepted: a frame is
     * reported through [snapshot] and never inferred from this return value.
     */
    suspend fun project(
        identity: AppFeatureIdentity,
        action: String,
        content: ProjectionContent? = null,
        args: JsonObject = JsonObject(emptyMap()),
    ): Boolean = false

    suspend fun requestNavigationLocation(identity: AppFeatureIdentity): Boolean = false

    /** Preview only. While casting, the location service supplies snapshot.navigationFix. */
    @Composable
    fun navigationFix(identity: AppFeatureIdentity): ProjectionNavFix? = null
    fun updateNavigationHud(identity: AppFeatureIdentity, view: ProjectionHudState) {}

    @Composable
    fun ProjectionNavigationPreview(identity: AppFeatureIdentity?, modifier: Modifier, interactive: Boolean = false) { Box(modifier) }

    /** Joins (manual = only verifies) the vehicle network. Starts no content. */
    suspend fun connectProjection(identity: AppFeatureIdentity, manual: Boolean = false): Boolean = false

    /** Changes one engine setting (model, host, fps, displayMode, quality) while idle. */
    suspend fun configureProjection(identity: AppFeatureIdentity, key: String, args: JsonObject = JsonObject(emptyMap())): Boolean = false

    suspend fun openProjectionWifiSettings(): Boolean = false

    @Composable
    fun ScreenCastPicker(modifier: Modifier) {}
    /** Native package/connection work. Cloud detail and receipt calls remain in common. */
    suspend fun wallpaper(identity: AppFeatureIdentity, action: String, spec: JsonObject,
        main: MediaAsset? = null, speed: MediaAsset? = null, manual: Boolean = false): Boolean = false
    /** Drop the local package synchronously when its source or framing changes. */
    fun discardWallpaperPreparation() {}
    suspend fun loadAppearance(identity: AppFeatureIdentity?) {}
    suspend fun saveHomeAppearance(value: MediaHomeAppearance, image: MediaAsset? = null, remove: Boolean = false): Boolean = false
    suspend fun saveArtwork(identity: AppFeatureIdentity, value: MediaArtworkChoice, asset: MediaAsset? = null): Boolean = false
    suspend fun copyText(value: String): Boolean = false
    suspend fun openArtworkFeedback(): Boolean = false
    suspend fun marketChallenge(siteKey: String): String? = null
    @Composable
    fun HomeWallpaper(modifier: Modifier, content: @Composable () -> Unit) { Box(modifier) { content() } }
    @Composable
    fun VehicleArtwork(identity: AppFeatureIdentity?, modifier: Modifier, onDoubleTap: (() -> Unit)? = null, fallback: @Composable (Modifier) -> Unit) { fallback(modifier) }
    /** Same native renderer as the home hero; settings retain their own shared page and controls. */
    @Composable
    fun VehicleArtworkPreview(identity: AppFeatureIdentity?, modifier: Modifier, fallback: @Composable (Modifier) -> Unit) {
        VehicleArtwork(identity, modifier, fallback = fallback)
    }
    @Composable
    fun VehicleArtworkPreview(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        paintColorOverride: String?,
        paintFinishOverride: String?,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        VehicleArtworkPreview(identity, modifier, fallback = fallback)
    }
    /**
     * Live decoded source surface of the running projection (car link picture or the
     * mirrored phone screen) and its touch bridge. Idle platforms render nothing.
     */
    @Composable
    fun CarLifePreview(identity: AppFeatureIdentity?, modifier: Modifier) { Box(modifier) }
    /** Reports a frame from the live preview source, not merely a running capture session. */
    @Composable
    fun CarLifePreviewWithFrameState(identity: AppFeatureIdentity?, modifier: Modifier, onFrameState: (Boolean) -> Unit) {
        CarLifePreview(identity, modifier)
    }
    fun cancel() { stopPreview() }
}

/** Apple hosts opt into implemented native capabilities individually; Android must inject its host. */
object NoMediaHostPort : MediaHostPort {
    override val capabilities: Set<MediaCapability> = emptySet()
    override val snapshot: StateFlow<MediaHostSnapshot> = MutableStateFlow(MediaHostSnapshot())
}

val LocalMediaHostPort = staticCompositionLocalOf<MediaHostPort> { NoMediaHostPort }
