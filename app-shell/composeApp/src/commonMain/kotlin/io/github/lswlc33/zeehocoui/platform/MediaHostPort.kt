package io.github.lswlc33.zeehocoui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** Native work only. Cloud requests and their confirmation/readback live in common UI. */
enum class MediaCapability { Files, Playback, AudioEditing, SoundTransfer, WallpaperRendering, WallpaperTransfer, ScreenCast, CarLife, HomeWallpaper, VehicleArtwork }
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
    val wallpaper: JsonObject = JsonObject(emptyMap()),
    val home: MediaHomeAppearance = MediaHomeAppearance(),
    val artwork: MediaArtworkChoice = MediaArtworkChoice(),
    val homeImage: androidx.compose.ui.graphics.ImageBitmap? = null,
    val homeRevision: Long = 0,
    val artworkRevision: Long = 0,
)

interface MediaHostPort {
    val capabilities: Set<MediaCapability>
    val snapshot: StateFlow<MediaHostSnapshot>
    /** Platform HTTP engine only; common owns fixed-route requests, bounds, identity and parsing. */
    fun createResourceClient(): io.ktor.client.HttpClient? = io.ktor.client.HttpClient { followRedirects = false; expectSuccess = false }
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
    suspend fun sendSound(identity: AppFeatureIdentity, address: String, audioNo: Int, payload: ByteArray): Boolean = false
    suspend fun cast(identity: AppFeatureIdentity, action: String, home: JsonObject, tier: String = "auto", model: String = "AUTO"): Boolean = false
    suspend fun carLife(identity: AppFeatureIdentity, action: String, args: JsonObject = JsonObject(emptyMap())): Boolean = false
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
    /** Live decoded source surface and touch bridge only; settings/layout remain in common UI. */
    @Composable
    fun CarLifePreview(identity: AppFeatureIdentity?, modifier: Modifier) { Box(modifier) }
    fun cancel() { stopPreview() }
}

/** Apple hosts opt into implemented native capabilities individually; Android must inject its host. */
object NoMediaHostPort : MediaHostPort {
    override val capabilities: Set<MediaCapability> = emptySet()
    override val snapshot: StateFlow<MediaHostSnapshot> = MutableStateFlow(MediaHostSnapshot())
}

val LocalMediaHostPort = staticCompositionLocalOf<MediaHostPort> { NoMediaHostPort }
