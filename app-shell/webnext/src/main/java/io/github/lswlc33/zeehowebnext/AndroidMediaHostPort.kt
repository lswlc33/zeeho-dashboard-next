package io.github.lswlc33.zeehowebnext

import io.github.lswlc33.zeehocoui.ui.ProjectionHudState
import io.github.lswlc33.zeehocoui.ui.ProjectionNavFix
import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import com.example.carwithin.AmapTarget
import com.example.carwithin.CarLifeKeyAction
import com.example.carwithin.CarLifeKeyBinding
import io.github.lswlc33.zeehocoui.ui.MediaHomeWallpaperHost
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.carwithin.ProjectionService
import com.example.carwithin.projectionFix
import com.example.carwithin.validForMs
import com.example.carwithin.DisplayArea
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.data.AppState as SharedAppState
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferenceKeys
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.platform.PREVIEW_CORNER_RADIUS
import io.github.lswlc33.zeehocoui.projection.ProjectionContent
import io.github.lswlc33.zeehowebnext.vehiclelink.CastP2pLink
import io.github.lswlc33.zeehowebnext.vehiclelink.CastProfile
import io.github.lswlc33.zeehowebnext.vehiclelink.VehicleLinkPermissions
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer

private fun SharedAppState.artworkHome(identity: AppFeatureIdentity?): JsonObject =
    (responses["vehicle_home"]?.data as? JsonObject)?.takeIf {
        val vin = (it["vinNo"] as? JsonPrimitive)?.content ?: (it["vin"] as? JsonPrimitive)?.content
        vin == identity?.vin
    } ?: vehicle?.raw ?: JsonObject(emptyMap())

/** Engine/SAF/codec/native adapter; cloud and the media UI stay in commonMain. */
@Composable
fun rememberAndroidMediaHostPort(repository: AppRepository): MediaHostPort {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = remember(context, repository) { AndroidMediaHostPort(context, repository, scope) }
    var documentWait by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    var permissionWait by remember { mutableStateOf<CompletableDeferred<Map<String,Boolean>>?>(null) }
    var activityWait by remember { mutableStateOf<CompletableDeferred<Pair<Int,Intent?>>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val waiter = documentWait; documentWait = null; waiter?.complete(uri)
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val waiter = permissionWait; permissionWait = null; waiter?.complete(result)
    }
    val activity = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val waiter = activityWait; activityWait = null; waiter?.complete(result.resultCode to result.data)
    }
    SideEffect {
        host.selectDocument = { types ->
            check(documentWait == null)
            val waiter = CompletableDeferred<Uri?>(); documentWait = waiter
            picker.launch(types); waiter.await()
        }
        host.requestPermissions = { names ->
            val missing = names.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toMutableList()
            if (Build.VERSION.SDK_INT >= 31 && Manifest.permission.ACCESS_FINE_LOCATION in missing &&
                Manifest.permission.ACCESS_COARSE_LOCATION !in missing) missing.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (missing.isEmpty()) true else {
                check(permissionWait == null)
                val waiter = CompletableDeferred<Map<String,Boolean>>(); permissionWait = waiter
                permissions.launch(missing.toTypedArray()); waiter.await()
                names.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
            }
        }
        host.requestActivity = { intent ->
            check(activityWait == null)
            val waiter = CompletableDeferred<Pair<Int,Intent?>>(); activityWait = waiter
            activity.launch(intent); waiter.await()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, host) {
        val observer = LifecycleEventObserver { _, event ->
            host.foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            host.setViewerForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            if (event == Lifecycle.Event.ON_STOP) host.pause()
            if (event == Lifecycle.Event.ON_RESUME) host.resumeWallpaper()
        }
        host.foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        host.setViewerForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); host.dispose() }
    }
    return host
}

internal fun nativeMatches(session: NativeStore.Session, state: SharedAppState): Boolean {
    val account = state.account ?: return false
    val owner = state.accounts.firstOrNull { it.id == state.selectedVehicleAccountId } ?: return false
    return state.vehicle != null && session.vehicleReady() && session.accountId == account.id && session.token == account.token &&
        session.uid == account.userid && session.vin == state.selectedVin && session.vehicleAccountId == owner.id &&
        session.vehicleToken == owner.token && session.vehicleUid == owner.userid && NativeStore.receiptState(session) == 1
}

private val sharedMediaConnectionPool: okhttp3.ConnectionPool by lazy {
    okhttp3.ConnectionPool()
}

private class AndroidMediaHostPort(private val context: Context, private val repository: AppRepository,
    private val scope: CoroutineScope) : MediaHostPort {
    override val capabilities = MediaCapability.entries.toSet()
    private val mutable = MutableStateFlow(MediaHostSnapshot())
    override val snapshot: StateFlow<MediaHostSnapshot> = mutable.asStateFlow()
    override fun createResourceClient() = HttpClient(OkHttp) {
        engine { config { connectionPool(sharedMediaConnectionPool) } }
        followRedirects = false
        expectSuccess = false
    }
    var selectDocument: suspend (Array<String>) -> Uri? = { null }
    var requestPermissions: suspend (Array<String>) -> Boolean = { false }
    var requestActivity: suspend (Intent) -> Pair<Int,Intent?> = { Activity.RESULT_CANCELED to null }
    @Volatile var foreground = true
    private val generation = AtomicLong()
    private var player: MediaPlayer? = null
    private var previewFile: File? = null
    private var sound: CouiSoundSession? = null
    private var soundIdentity: AppFeatureIdentity? = null
    private var soundWait: CompletableDeferred<Boolean>? = null
    private var projection: ProjectionService? = null
    private var projectionWait: CompletableDeferred<ProjectionService>? = null
    private var carLifeOwner: AppFeatureIdentity? = null
    /** Last granted MediaProjection result for the current identity, consumed by a start. */
    private var grantedCapture: Pair<Int, Intent>? = null
    private var bound = false
    private var projectionCollection: Job? = null
    private var wallpaperJobs: WallpaperTransferJobs? = null
    private var wallpaperTicket = ""
    private var wallpaperReadVersion = 0L
    private var openingWallpaperWifiSettings = false
    private var wallpaperIdentity: AppFeatureIdentity? = null
    private var sharedViewerSession: CouiVehicleViewerSession? = null
    private var sharedViewerVin: String = ""
    private var viewerForeground: Boolean = false
    private val app get() = context.applicationContext

    init {
        scope.launch(Dispatchers.IO) { CouiVehicleViewerRequests.warmAssets(app) }
    }

    fun setViewerForeground(resumed: Boolean) {
        viewerForeground = resumed
        sharedViewerSession?.setForeground(resumed)
    }

    private fun obtainViewerSession(vin: String): CouiVehicleViewerSession {
        val existing = sharedViewerSession
        if (existing != null && sharedViewerVin == vin) return existing
        existing?.close()
        return CouiVehicleViewerSession(app).also {
            it.setForeground(viewerForeground)
            sharedViewerSession = it
            sharedViewerVin = vin
        }
    }
    private fun current(identity: AppFeatureIdentity) = repository.featureIdentityCurrent(identity)
    private fun native(identity: AppFeatureIdentity): NativeStore.Session {
        check(current(identity))
        return checkNotNull(NativeStore.receiptSnapshot()).also {
            check(it.accountId == identity.accountId && it.vehicleAccountId == identity.ownerAccountId && it.vin == identity.vin)
            check(NativeStore.receiptState(it) == 1 && NativeStore.sameVehicle(app, it))
        }
    }
    private fun json(value: JSONObject): JsonObject = Json.parseToJsonElement(value.toString()).jsonObject
    override suspend fun pick(kind: MediaAssetKind): MediaAsset? {
        val captured = repository.captureFeatureIdentity(); val serial = generation.incrementAndGet()
        val types = when (kind) { MediaAssetKind.Audio -> arrayOf("audio/*"); MediaAssetKind.Image -> arrayOf("image/*"); MediaAssetKind.Model -> arrayOf("model/gltf-binary", "application/octet-stream", "*/*") }
        val uri = selectDocument(types) ?: return null
        if (generation.get() != serial || captured != repository.captureFeatureIdentity()) return null
        return withContext(Dispatchers.IO) {
            val limit = when (kind) { MediaAssetKind.Audio -> 10 * 1024 * 1024; MediaAssetKind.Image -> 24 * 1024 * 1024; MediaAssetKind.Model -> 20 * 1024 * 1024 }
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(16 * 1024)
                while (true) { ensureActive(); check(generation.get() == serial && captured == repository.captureFeatureIdentity())
                    val n = input.read(buffer); if (n < 0) break; require(out.size() + n <= limit); out.write(buffer, 0, n) }
                out.toByteArray()
            } ?: return@withContext null
            require(bytes.isNotEmpty())
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().take(120)
            val mime = context.contentResolver.getType(uri).orEmpty()
            var duration = 0L; var width = 0; var height = 0
            when (kind) {
                MediaAssetKind.Audio -> { require(CouiAudioClip.looksLikeAudio(bytes)); val retriever = MediaMetadataRetriever()
                    try { retriever.setDataSource(context, uri); duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L }
                    finally { retriever.release() }; require(duration in 1..300_000) }
                MediaAssetKind.Image -> { val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    width = bounds.outWidth; height = bounds.outHeight; require(width > 0 && height > 0 && width.toLong() * height <= 32_000_000) }
                MediaAssetKind.Model -> require(bytes.size >= 12 && bytes.copyOfRange(0,4).contentEquals(byteArrayOf(0x67,0x6c,0x54,0x46)))
            }
            check(generation.get() == serial && captured == repository.captureFeatureIdentity())
            MediaAsset(name, mime, bytes, uri.toString(), duration, width, height)
        }
    }
    override suspend fun prepareAudio(asset: MediaAsset, startMs: Long, endMs: Long): MediaAsset? = withContext(Dispatchers.IO) {
        val serial = generation.get(); val identity = repository.captureFeatureIdentity()
        check(CouiAudioClip.looksLikeAudio(asset.bytes))
        var picked = CouiAudioUpload.Picked(asset.bytes, asset.name, asset.mime, asset.bytes.sha256Hex())
        val duration = asset.durationMs
        if (duration > 0 && (startMs > 0 || endMs in 1 until duration)) {
            require(startMs >= 0 && endMs > startMs && endMs - startMs <= 60_000)
            picked = CouiAudioClip.clip(app, picked, startMs, endMs) ?: return@withContext null
        } else if (duration > 60_000) return@withContext null
        if (picked.bytes.size > 200_000) picked = CouiAudioTranscode.transcode(app, picked, 200_000) ?: return@withContext null
        ensureActive(); check(serial == generation.get() && identity == repository.captureFeatureIdentity())
        MediaAsset(picked.fileName, picked.mime, picked.bytes, durationMs = if (endMs > startMs) endMs - startMs else duration)
    }
    override suspend fun renderWallpaper(asset: MediaAsset, spec: MediaRasterSpec): MediaAsset? = withContext(Dispatchers.IO) {
        val serial = generation.get(); require(spec.width in 1..4096 && spec.height in 1..4096 && spec.width.toLong()*spec.height <= 16_000_000)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(asset.bytes,0,asset.bytes.size,bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong()*bounds.outHeight <= 32_000_000)
        var sample = 1; while (maxOf(bounds.outWidth,bounds.outHeight)/sample > 4096) sample *= 2
        val source = BitmapFactory.decodeByteArray(asset.bytes,0,asset.bytes.size,BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@withContext null
        val target = Bitmap.createBitmap(spec.width,spec.height,Bitmap.Config.ARGB_8888)
        try {
            val scale = maxOf(spec.width.toFloat()/source.width,spec.height.toFloat()/source.height)*spec.zoom.coerceIn(1f,4f)
            val w=source.width*scale; val h=source.height*scale
            val left=(spec.width-w)/2+spec.panX.coerceIn(-1f,1f)*(w-spec.width)/2
            val top=(spec.height-h)/2+spec.panY.coerceIn(-1f,1f)*(h-spec.height)/2
            Canvas(target).apply { drawColor(Color.BLACK); drawBitmap(source,null,RectF(left,top,left+w,top+h),Paint(Paint.FILTER_BITMAP_FLAG)) }
            // 官方上传的壁纸 PNG 以质量 100 导出；JPEG 仅用于本地实验预览。
            val out=ByteArrayOutputStream(); check(target.compress(if(spec.png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,if(spec.png) 100 else 90,out))
            check(serial == generation.get()); ensureActive(); val bytes=out.toByteArray(); require(bytes.size in 1..8*1024*1024)
            MediaAsset(if(spec.png) "wallpaper.png" else "wallpaper.jpg",if(spec.png) "image/png" else "image/jpeg",bytes,width=spec.width,height=spec.height)
        } finally { source.recycle(); target.recycle() }
    }
    override suspend fun decodeImage(bytes:ByteArray):androidx.compose.ui.graphics.ImageBitmap? = withContext(Dispatchers.IO) {
        if(bytes.size !in 1..24*1024*1024) return@withContext null
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true };BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        if(bounds.outWidth<=0 || bounds.outHeight<=0 || bounds.outWidth.toLong()*bounds.outHeight>32_000_000) return@withContext null
        var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1600) sample*=2
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply { inSampleSize=sample })?.asImageBitmap()
    }
    override suspend fun previewAudio(asset: MediaAsset): Boolean {
        stopPreview()
        val file=withContext(Dispatchers.IO) { File.createTempFile("shared-audio-",".audio",app.cacheDir).apply { writeBytes(asset.bytes) } }
        previewFile=file
        return try { val held=MediaPlayer(); player=held; held.setDataSource(file.absolutePath)
            held.setOnCompletionListener { stopPreview() }; held.setOnErrorListener { _,_,_ -> stopPreview(); true }
            held.setOnPreparedListener { if(player===it && foreground) it.start() else stopPreview() }; held.prepareAsync(); true
        } catch (_:Exception) { stopPreview(); false }
    }
    override fun stopPreview() { player?.let { runCatching { it.stop() }; it.release() }; player=null; previewFile?.delete(); previewFile=null }
    override suspend fun audioCatalog(): String? = withContext(Dispatchers.IO) {
        app.assets.open("coui_audio_market.json").use { it.takeBoundedBytes(2*1024*1024).toString(Charsets.UTF_8) }
    }
    private val appearanceMutex = Mutex()
    override suspend fun loadAppearance(identity: AppFeatureIdentity?) = appearanceMutex.withLock {
        val previous = mutable.value
        val home = withContext(Dispatchers.IO) {
            val config = CouiHomeWallpaperStore.load(app)
            val file = CouiHomeWallpaperStore.imageFile(app)
            val revision = app.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).getLong(HOME_WALLPAPER_REVISION_KEY, 0)
            val bitmap = if (!config.enabled || file == null) null else if (
                previous.homeRevision == revision && previous.home.imageName == file.name && previous.homeImage != null
            ) previous.homeImage else try { file.inputStream().use { decodeImage(it.takeBoundedBytes(24 * 1024 * 1024)) } }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            Triple(MediaHomeAppearance(config.enabled, config.alpha, config.blur, file?.name.orEmpty()), bitmap, revision)
        }
        val choice = if (identity != null && current(identity)) withContext(Dispatchers.IO) {
            val saved = CouiVehicleStyle.read(app, identity.vin)
            if (saved.kind == CouiVehicleStyle.Kind.Custom && saved.customName.isBlank()) saved.copy(
                customName = CouiVehicleArtStore.read(app, identity.vin, saved.channel != CouiVehicleStyle.Channel.Pic)?.fileName.orEmpty(),
            ) else saved
        } else null
        if (identity != repository.captureFeatureIdentity()) return@withLock
        val rawHome = repository.state.value.responses["vehicle_home"]?.data as? JsonObject
        val official3d = rawHome?.get("vehiclePic3dUrl")?.let { (it as? JsonPrimitive)?.content }.orEmpty()
        mutable.update { old -> old.copy(home = home.first, homeImage = home.second, homeRevision = home.third,
            artwork = choice?.let { c -> MediaArtworkChoice(
                c.channel == CouiVehicleStyle.Channel.Model3d || c.channel == CouiVehicleStyle.Channel.Auto && CouiVehicleStyle.usableModelAddress(official3d),
                c.kind.wire, c.customName.ifBlank { c.presetName }, c.presetId, c.presetFile, c.presetUrl,
                c.paintColor, c.paintFinish,
            ) } ?: MediaArtworkChoice(), artworkRevision = old.artworkRevision + 1) }
    }

    @Composable
    override fun HomeWallpaper(modifier: Modifier, content: @Composable () -> Unit) {
        val state by repository.state.collectAsState()
        val appearance by snapshot.collectAsState()
        val identity = repository.captureFeatureIdentity()
        LaunchedEffect(state.accountEpoch, state.vehicleEpoch) { loadAppearance(identity) }
        MediaHomeWallpaperHost(appearance.home, appearance.homeImage, modifier, content)
    }

    @Composable
    override fun VehicleArtwork(identity: AppFeatureIdentity?, modifier: Modifier, onDoubleTap: (() -> Unit)?, fallback: @Composable (Modifier) -> Unit) {
        RenderArtwork(identity, modifier, hero = true, onDoubleTap = onDoubleTap, fallback = fallback)
    }

    @Composable
    override fun VehicleArtworkPreview(identity: AppFeatureIdentity?, modifier: Modifier, fallback: @Composable (Modifier) -> Unit) {
        RenderArtwork(identity, modifier, hero = false, fallback = fallback)
    }

    @Composable
    override fun VehicleArtworkPreview(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        paintColorOverride: String?,
        paintFinishOverride: String?,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        RenderArtwork(identity, modifier, hero = false, paintColorOverride = paintColorOverride,
            paintFinishOverride = paintFinishOverride, fallback = fallback)
    }

    @Composable
    private fun RenderArtwork(identity: AppFeatureIdentity?, modifier: Modifier, hero: Boolean, onDoubleTap: (() -> Unit)? = null,
        paintColorOverride: String? = null, paintFinishOverride: String? = null,
        fallback: @Composable (Modifier) -> Unit) {
        val state by repository.state.collectAsState()
        val appearance by snapshot.collectAsState()
        val live = identity != null && current(identity)
        val home = state.artworkHome(identity)
        LaunchedEffect(identity) { loadAppearance(identity) }
        val official = remember(home, live) {
            if (live) CouiVehicleStyle.officialAssets(JSONObject(home.toString())) else null
        }
        // Telemetry changes do not invalidate the persisted style or its custom files.
        val baseStyle = remember(identity, official, appearance.artworkRevision) {
            official?.let { CouiVehicleStyle.resolve(app, requireNotNull(identity).vin, it) }
        }
        val style = if (baseStyle != null && (paintColorOverride != null || paintFinishOverride != null)) {
            baseStyle.copy(
                paintColor = paintColorOverride ?: baseStyle.paintColor,
                paintFinish = paintFinishOverride ?: baseStyle.paintFinish,
            )
        } else baseStyle
        // A WebView has one parent. Previews own their stage while Home keeps its retained viewer.
        val retained = if (hero && live && identity != null) {
            LocalHomeVehicleViewerSession.current ?: obtainViewerSession(identity.vin)
        } else null
        key(identity) {
            if (!live || style == null || !style.hasVisual) fallback(modifier)
            else CouiVehicleArtStage(style, requireNotNull(identity).vin, modifier,
                contentDescription = style.name, showStatusOverlay = !hero,
                emptyContent = { fallback(Modifier.fillMaxSize()) },
                framing = if (hero) VehicleArtFraming.Hero else VehicleArtFraming.Centered,
                doubleTapIdentity = identity, onDoubleTap = onDoubleTap.takeIf { hero },
                retainedSession = retained,
                active = foreground && live)
        }
    }

    @Composable
    override fun CarLifePreview(identity: AppFeatureIdentity?, modifier: Modifier) {
        CarLifePreviewWithFrameState(identity, modifier) {}
    }

    @Composable
    override fun CarLifePreviewWithFrameState(identity: AppFeatureIdentity?, modifier: Modifier, onFrameState: (Boolean) -> Unit) {
        val status by snapshot.collectAsState()
        val held = projection
        val amap = AmapTarget.fromProtocol(status.carLife["amapProtocol"]?.jsonPrimitive?.content)
        val carLink = status.carLife["carLifeRunning"] as? JsonPrimitive
        val mirroring = status.carLife["localScreenRunning"] as? JsonPrimitive
        val active = identity != null && current(identity) && carLifeOwner == identity &&
            (carLink?.booleanOrNull == true || mirroring?.booleanOrNull == true)
        key(identity, held, active, amap) {
            when {
                !active || held == null -> Box(modifier)
                // The car link decodes its own Surface; the mirror has no Surface, so its
                // latest frame comes from the engine preview bitmap.
                mirroring?.booleanOrNull == true && carLink?.booleanOrNull != true ->
                    ProjectionFramePreview(held, { foreground && projection === held && carLifeOwner == identity && current(requireNotNull(identity)) },
                        modifier, onFrameState = onFrameState)
                else -> {
                    // factory 不是组合作用域，圆角像素值要先在这里算好。
                    val radius = with(LocalDensity.current) { PREVIEW_CORNER_RADIUS.toPx() }
                    if (amap != null) {
                        val report = rememberUpdatedState(onFrameState)
                        DisposableEffect(held) {
                            report.value(true)
                            onDispose { report.value(false) }
                        }
                    }
                    AndroidView(modifier = modifier, factory = { viewContext ->
                        SharedCarLifePreview(viewContext, held, {
                            foreground && current(requireNotNull(identity)) && held.state.value.amapTarget == amap
                        }, radius, amap)
                    })
                }
            }
        }
    }

    @Composable
    override fun ProjectionNavigationPreview(identity: AppFeatureIdentity?, modifier: Modifier, interactive: Boolean) {
        val status by snapshot.collectAsState()
        val held = projection
        val active = identity != null && current(identity) && carLifeOwner == identity &&
            status.carLife["navigationRunning"]?.jsonPrimitive?.booleanOrNull == true
        if (!active || held == null) {
            Box(modifier)
        } else {
            key(identity, held) {
                val owned = { foreground && projection === held && carLifeOwner == identity && current(identity) }
                val surface = if (!interactive) modifier else modifier
                    .pointerInput(held, identity) {
                        detectTapGestures(onDoubleTap = { p ->
                            if (owned()) held.transformNavigation(size, p, Offset.Zero, 2f, 0f)
                        })
                    }
                    .pointerInput(held, identity) {
                        detectTransformGestures { focus, pan, factor, rotation ->
                            if (owned()) held.transformNavigation(size, focus, pan, factor, rotation)
                        }
                    }
                ProjectionFramePreview(held, owned, surface, navigation = true)
            }
        }
    }

    /** Polls only published frames. Navigation gestures belong to the fullscreen parent, never the card. */
    @Composable
    private fun ProjectionFramePreview(
        service: ProjectionService,
        current: () -> Boolean,
        modifier: Modifier,
        navigation: Boolean = false,
        onFrameState: (Boolean) -> Unit = {},
    ) {
        var frame by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
        val reportFrameState = rememberUpdatedState(onFrameState)
        DisposableEffect(service, navigation) {
            reportFrameState.value(false)
            onDispose { reportFrameState.value(false) }
        }
        LaunchedEffect(service) {
            var serial = -1L
            while (currentCoroutineContext().isActive) {
                if (current()) {
                    // A fresh bitmap only when the engine published a new frame (serial
                    // changed): Compose may still be drawing the previous one, so it is
                    // never reused as the destination buffer.
                    val (nextSerial, next) = if (navigation) service.copyNavigationPreviewForUi(serial, null) else service.copyPreviewForUi(serial, null)
                    if (next != null && current()) {
                        serial = nextSerial
                        frame = next.asImageBitmap()
                        reportFrameState.value(true)
                    }
                }
                delay(120)
            }
        }
        Box(modifier, contentAlignment = androidx.compose.ui.Alignment.Center) {
            frame?.let { image ->
                androidx.compose.foundation.Image(
                    bitmap = image,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
            }
        }
    }
    override suspend fun saveHomeAppearance(value: MediaHomeAppearance, image: MediaAsset?, remove: Boolean): Boolean {
        val serial=generation.incrementAndGet()
        var staged:File?=null
        try {
            if(image!=null) staged=withContext(Dispatchers.IO) {
                require(image.bytes.size in 1..24*1024*1024)
                val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }; BitmapFactory.decodeByteArray(image.bytes,0,image.bytes.size,bounds)
                require(bounds.outWidth>0 && bounds.outHeight>0 && bounds.outWidth.toLong()*bounds.outHeight<=32_000_000)
                File.createTempFile("home-wallpaper-",".tmp",app.filesDir).apply { writeBytes(image.bytes) }
            }
            currentCoroutineContext().ensureActive(); if(serial!=generation.get()) return false
            if(staged!=null) {
                java.nio.file.Files.move(staged!!.toPath(),File(app.filesDir,HOME_WALLPAPER_FILENAME).toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                app.getSharedPreferences("coui_ui",Context.MODE_PRIVATE).edit().putString(HOME_WALLPAPER_FILENAME_KEY,HOME_WALLPAPER_FILENAME).putLong(HOME_WALLPAPER_REVISION_KEY,System.currentTimeMillis()).apply()
            }
            if(remove) CouiHomeWallpaperStore.removeImage(app,value.enabled)
            CouiHomeWallpaperStore.save(app,CouiHomeWallpaperSurfaceConfig(value.alpha,value.blur,value.enabled))
            loadAppearance(repository.captureFeatureIdentity()); return true
        } finally { staged?.delete() }
    }
    override suspend fun saveArtwork(identity: AppFeatureIdentity,value: MediaArtworkChoice,asset: MediaAsset?): Boolean {
        val frame=native(identity); val serial=generation.incrementAndGet()
        if(asset!=null) {
            if(value.source == "preset" && value.channel3d && value.url.isNotBlank()) {
                withContext(Dispatchers.IO) { CouiVehicleAssetCache.storePreset(app, value.url, asset.bytes) }
            }
            val temporary=withContext(Dispatchers.IO) { File.createTempFile("shared-art-",if(value.channel3d) ".glb" else ".img",app.cacheDir).apply { writeBytes(asset.bytes) } }
            try {
                check(current(identity) && serial==generation.get())
                val saved=withContext(Dispatchers.IO) { CouiVehicleArtStore.save(app,identity.vin,value.channel3d,Uri.fromFile(temporary),asset.name) }
                if(saved==null) return false
            } finally { temporary.delete() }
        }
        check(current(identity) && serial==generation.get())
        val channel=if(value.channel3d) CouiVehicleStyle.Channel.Model3d else CouiVehicleStyle.Channel.Pic
        val kind=when(value.source) { "custom" -> CouiVehicleStyle.Kind.Custom; "preset" -> CouiVehicleStyle.Kind.Preset; else -> CouiVehicleStyle.Kind.Default }
        val choice = CouiVehicleStyle.Choice(channel, kind, value.id, value.name, value.file, value.url,
            asset?.name ?: value.name, value.paintColor, value.paintFinish.ifBlank { "gloss" })
        var written = false
        NativeStore.withVehicle(app, frame) {
            if (current(identity)) written = CouiVehicleStyle.write(app, identity.vin, choice)
        }
        if (!written) return false

        // 宿主负责已保存图片的同步；从立绘页返回不会取消缩略图生成。
        val states = repository.state
        val presetPictureSaved = asset != null && !value.channel3d && kind == CouiVehicleStyle.Kind.Preset
        scope.launch(Dispatchers.IO) {
            val home = states.value.artworkHome(identity)
            projectWidgetCar(app, frame, choice, JSONObject(home.toString()), presetPictureSaved) {
                val now = states.value
                now.accountsLoaded && now.accountEpoch == identity.accountEpoch &&
                    now.vehicleEpoch == identity.vehicleEpoch && nativeMatches(frame, now)
            }
        }
        loadAppearance(identity)
        return true
    }
    override suspend fun copyText(value:String):Boolean { (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("",value)) ?: return false; return true }
    override suspend fun openArtworkFeedback():Boolean = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(CouiVehicleStyle.QUESTION_URL))); true }.getOrDefault(false)
    override suspend fun marketChallenge(siteKey:String):String? {
        if(siteKey.isEmpty()) return ""
        require(siteKey.matches(Regex("0x[A-Za-z0-9_-]{8,64}")))
        val identity=repository.captureFeatureIdentity();val waiter=CompletableDeferred<String?>()
        val view=android.webkit.WebView(context)
        val dialog=android.app.Dialog(context)
        val main=Handler(Looper.getMainLooper())
        view.settings.apply { javaScriptEnabled=true;domStorageEnabled=false;allowFileAccess=false;allowContentAccess=false;mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW }
        view.webViewClient=object:android.webkit.WebViewClient() {
            override fun shouldOverrideUrlLoading(view:android.webkit.WebView,request:android.webkit.WebResourceRequest):Boolean = request.isForMainFrame && !MarketChallenge.allowedNavigation(request.url.toString())
        }
        view.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun challenge(token:String?,reason:String?) {
                val result=MarketChallenge.validToken(token)
                main.post { if(identity==repository.captureFeatureIdentity() && foreground) waiter.complete(result) else waiter.complete(null) }
            }
        },"ZeehoMarket")
        dialog.setContentView(view,android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,400))
        dialog.setOnCancelListener { waiter.complete(null) }
        try { dialog.show();view.loadDataWithBaseURL(MarketChallenge.origin,MarketChallenge.html(siteKey,MarketChallenge.origin),"text/html","utf-8",null)
            return withTimeout(95_000) { waiter.await() }
        } finally { dialog.dismiss();view.removeJavascriptInterface("ZeehoMarket");view.stopLoading();view.destroy() }
    }
    private fun soundUpdate(value: JSONObject) {
        mutable.update { it.copy(sound=json(value)) }
        if(value.optString("state") in setOf("done","error")) soundWait?.complete(value.optString("state")=="done" && value.optString("reason")=="vehicle_acked")
    }
    private fun clearSoundSession() {
        sound?.close()
        sound = null
        soundIdentity = null
        soundWait?.cancel()
        soundWait = null
        mutable.update { it.copy(sound = JsonObject(emptyMap())) }
    }
    private suspend fun soundSession(identity:AppFeatureIdentity):CouiSoundSession {
        check(foreground && current(identity))
        val permissions=if(Build.VERSION.SDK_INT>=31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()
        check(requestPermissions(permissions))
        if(app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled!=true) {
            requestActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            check(app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled==true)
        }
        if(soundIdentity!=identity || sound==null) {
            sound?.close(); soundWait?.cancel(); soundWait=null
            val frame=native(identity)
            sound=CouiSoundSession(app,frame,{ foreground && current(identity) && NativeStore.receiptState(frame)==1 },{ value ->
                Handler(Looper.getMainLooper()).post { if(soundIdentity==identity && current(identity)) soundUpdate(value) }
            }); soundIdentity=identity
        }
        return checkNotNull(sound)
    }
    override suspend fun sendSound(identity:AppFeatureIdentity,address:String,deviceName:String,audioNo:Int,payload:ByteArray):Boolean {
        require(payload.isNotEmpty() && payload.size<=CouiSoundFrame.MAX_PAYLOAD)
        val held=soundSession(identity); check(soundWait==null)
        val wait=CompletableDeferred<Boolean>(); soundWait=wait
        try { check(foreground && current(identity)); held.send(address,audioNo,payload.copyOf(),deviceName)
            val acknowledged=withTimeout(CouiSoundSession.sendTimeoutMs(payload.size)) { wait.await() }
            check(current(identity)); return acknowledged
        } finally { if(soundWait===wait) soundWait=null; held.close(); if(sound===held) { sound=null; soundIdentity=null } }
    }
    private fun buildProjectionSnapshot(state: com.example.carwithin.ProjectionState): JsonObject = buildJsonObject {
        put("source", state.source); put("connection", state.connection); put("output", state.output)
        put("connected", state.connected); put("connecting", state.connecting)
        put("carLifeRunning", state.carLifeRunning); put("localScreenRunning", state.localScreenRunning)
        put("navigationRunning", state.navigationRunning)
        put("amapProtocol", state.amapProtocol); put("amapError", state.amapError)
        put("amapAccess", state.amapAccess?.name.orEmpty())
        put("linkError", state.linkError); put("outputError", state.outputError)
        put("outputRunning", state.outputRunning); put("testPattern", state.testPattern)
        put("width", state.width); put("height", state.height)
        put("amapAspectRatio", state.amapSize.aspectRatio)
        put("fps", state.fps); put("highRateSupported", state.highRateSupported)
        put("displayMode", state.displayMode); put("highQuality", state.highQuality)
        put("outputWidth", state.model.profile.width()); put("outputHeight", state.model.profile.height())
        put("minAreaSize", DisplayArea.MIN_SIZE); put("modelTitle", state.model.title); put("model", state.model.name)
        put("models", JsonArray(com.example.carwithin.InstrumentModel.entries.map { m -> buildJsonObject {
            put("id", m.name); put("title", m.title); put("width", m.profile.width()); put("height", m.profile.height()); put("fps", m.profile.fps())
        } }))
        // Installed phone link hosts, so the protocol picker only offers what this
        // device can actually launch. Probing packages is cheap and read-only.
        val installedHosts = runCatching { com.example.carwithin.LocalCarLifeHost.installed(app) }.getOrDefault(emptyList())
        val hosts = com.example.carwithin.LocalCarLifeHost.entries.map { h -> buildJsonObject {
            put("id", h.name); put("title", h.title); put("installed", h in installedHosts); put("protocolMinor", h.protocolMinor)
        } }
        val amapHosts = AmapTarget.entries.map { target -> buildJsonObject {
            put("id", target.protocol); put("title", context.getString(target.titleRes))
            put("installed", target.canLaunch(app))
        } }
        put("linkHosts", JsonArray(hosts + amapHosts))
        put("hostMode", state.hostMode)
        put("peers", JsonArray(state.peers.filter { state.model.matches(it.deviceName) }.map { device ->
            buildJsonObject { put("name", device.deviceName.orEmpty()); put("address", device.deviceAddress.orEmpty()) }
        }))
        put("logs", JsonArray(state.logs.takeLast(30).map { JsonPrimitive(it) }))
        // Frame facts come from the engine state; the page never infers a frame from a command.
        // A running source is not a delivered frame: firstFrame/previewAvailable only come
        // from real engine output (the frameSent callback or a live preview bitmap).
        put("firstFrame", state.firstFrameSent)
        put("previewAvailable", (state.amapProtocol.isNotEmpty() && state.carLifeRunning) || state.firstFrameSent || state.localScreenRunning || state.navigationRunning)
        // The consent stays valid until it is consumed by a start, the session stops or the
        // identity changes; a granted-but-not-yet-started capture is still "permission granted".
        put("permissionGranted", state.localScreenRunning || grantedCapture != null)
        vehicleLinkSnapshot(state.connected).forEach { (key, value) -> put(key, value) }
    }

    /** Environment facts only: no join, no permission request, no output. */
    private fun vehicleLinkSnapshot(connected: Boolean): JsonObject = buildJsonObject {
        val pairing = vehiclePairing()
        val environment = if (connected) "" else runCatching { CastP2pLink.environmentError(app).orEmpty() }.getOrDefault("")
        put("environmentError", environment)
        put("wifiEnabled", wifiEnabled())
        put("vehicleWifiRoute", CastP2pLink.isTargetWifiConnected(app, pairing))
        put("directSupported", CastP2pLink.hasWifiDirect(app))
        put("profileAvailable", pairing != null)
        pairing?.let { put("ssid", it.ssid); put("password", it.password); put("profileModelId", it.modelId) }
    }

    private fun wifiEnabled(): Boolean = runCatching {
        (app.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)?.isWifiEnabled == true
    }.getOrDefault(false)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val held = (binder as ProjectionService.LocalBinder).service; projection = held; projectionWait?.complete(held)
            projectionCollection?.cancel(); projectionCollection = scope.launch { held.state.collect { state ->
                if (carLifeOwner?.let(::current) == false) {
                    held.stopProjection(); held.stopCarLife(); held.disconnect(); return@collect
                }
                publishProjection(state)
            } }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            projection = null
            projectionCollection?.cancel()
            mutable.update { it.copy(carLife = JsonObject(emptyMap()), navigationFix = null) }
        }
    }

    private suspend fun projectionService(identity: AppFeatureIdentity): ProjectionService {
        check(current(identity) && foreground); carLifeOwner = identity
        projection?.let { return it }
        val wait = CompletableDeferred<ProjectionService>(); projectionWait = wait
        if (!bound) bound = context.bindService(Intent(context, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        check(bound); return withTimeout(10_000) { wait.await() }
    }

    /* ---------------- unified projection engine: the only phone-to-instrument path ---------------- */

    private val projectionSettingsStore by lazy { app.getSharedPreferences("coui_ui", Context.MODE_PRIVATE) }

    /** The pairing credentials of the selected vehicle; the only source of SSID and password. */
    private fun vehiclePairing(): CastProfile? {
        val home = repository.state.value.responses["vehicle_home"]?.data as? JsonObject ?: return null
        val pairingText = (home["wifiAddress"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        return CastProfile.parse(pairingText).takeIf { it.ok }?.profile
    }

    override fun castSettings(): Map<String, String> = buildMap {
        val preferences = projectionSettingsStore
        listOf("displayMode", "fps", "quality", "connectionMode", "rememberConnection", "mapKind", "followTheme", "targetModel", "protocol", "amapAccess").forEach { key ->
            preferences.getString("projection_" + key, null)?.let { put(key, it) }
        }
    }

    override fun saveCastSettings(options: Map<String, String>) {
        val editor = projectionSettingsStore.edit()
        options.filterKeys { it in setOf("displayMode", "fps", "quality", "connectionMode", "rememberConnection", "mapKind", "followTheme", "targetModel", "protocol", "amapAccess") }
            .forEach { (key, value) -> editor.putString("projection_" + key, value) }
        editor.apply()
    }

    override suspend fun requestNavigationLocation(identity: AppFeatureIdentity): Boolean =
        foreground && current(identity) && requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)) &&
            current(identity)

    @Composable
    override fun navigationFix(identity: AppFeatureIdentity): ProjectionNavFix? {
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED) && current(identity) &&
            app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // This listener only requests GPS_PROVIDER; no vehicle session or gauge preferences.
        val fix = rememberCouiGaugeGps(active, listOf(identity))?.projectionFix() ?: return null
        return key(fix) {
            var current by remember { mutableStateOf<ProjectionNavFix?>(fix) }
            LaunchedEffect(Unit) {
                delay(fix.validForMs)
                current = null
            }
            current
        }
    }

    override fun updateNavigationHud(identity: AppFeatureIdentity, view: ProjectionHudState) {
        if (carLifeOwner == identity && current(identity)) {
            projection?.updateNavigationHud(view)
        }
    }

    /**
     * Joins (or, in manual mode, only verifies) the vehicle network. It starts no content.
     * Android negotiates the Wi-Fi Direct group from the pairing credentials; a manual join
     * is accepted once the phone is already on the vehicle SSID or an instrument P2P route.
     */
    override suspend fun connectProjection(identity: AppFeatureIdentity, manual: Boolean): Boolean {
        if (!current(identity) || !foreground) return false
        val service = projectionService(identity)
        if (service.state.value.connected) return true
        val pairing = vehiclePairing()
        val permissions = if (manual) VehicleLinkPermissions.locationPermissions()
            else VehicleLinkPermissions.nearbyDevicesPermissions()
        val allowed = requestPermissions(permissions)
        if (!current(identity) || !foreground || projection !== service) return false
        val ready = when {
            !allowed -> service.linkFailed(R.string.cl_instrument_permission)
            service.state.value.connected -> true
            pairing != null && service.useVehicleWifi(pairing) -> true
            manual -> service.linkFailed(R.string.cl_instrument_wifi)
            else -> service.connectVehicle(pairing?.p2pMac)
        }
        if (!current(identity) || !foreground || projection !== service) return false
        publishProjection()
        return ready
    }

    /**
     * The single projection entry. [content] selects the frame source; the engine owns
     * connection, encoding and the instrument protocol. A true result only means the
     * engine accepted the request: frames are reported through the snapshot.
     */
    override suspend fun project(
        identity: AppFeatureIdentity,
        action: String,
        content: ProjectionContent?,
        args: JsonObject,
    ): Boolean {
        if (!current(identity) || !foreground) return false
        val service = projectionService(identity)
        if (!current(identity) || !foreground) return false
        val result = when (action) {
            "status" -> true
            "stop" -> {
                grantedCapture = null
                service.stopProjection()
                // CarLink step 1 starts a source that stopProjection does not own; release it
                // or later Mirror/Navigation starts would hit "已有投送内容在运行".
                service.stopCarLife()
                true
            }
            "wifi-settings" -> openProjectionWifiSettings()
            "test" -> service.runDynamicTest()
            "request-permission" -> when {
                service.state.value.localScreenRunning -> true
                grantedCapture != null -> true
                else -> {
                    val consent = requestCaptureConsent(identity) ?: return@project false
                    service.startLocalScreenPreview(consent.first, consent.second).also { started ->
                        if (started) grantedCapture = null
                    }
                }
            }
            "start-source" -> when (val target = content) {
                is ProjectionContent.LocalCarLink -> service.startCarLinkSource(target.protocol, target.amapAccess)
                else -> false
            }
            "start" -> {
                when (val target = content ?: return false) {
                    is ProjectionContent.FullScreenMirror -> {
                        // The preview capture is already running from the permission step;
                        // starting the projection reuses it and only starts the instrument output.
                        if (service.state.value.localScreenRunning) {
                            service.project(com.example.carwithin.ProjectionContent.Screen(0, Intent()))
                        } else {
                            // A previously granted capture (step 1) is reused; otherwise ask now
                            // so a one-tap start still asks the system only when needed.
                            val consent = grantedCapture ?: requestCaptureConsent(identity)
                            grantedCapture = null
                            if (consent == null) return@project false
                            service.project(com.example.carwithin.ProjectionContent.Screen(consent.first, consent.second))
                        }
                    }
                    is ProjectionContent.LocalCarLink ->
                        service.project(com.example.carwithin.ProjectionContent.CarLink(target.protocol, target.amapAccess))
                    is ProjectionContent.NavigationMap ->
                        // The frame arguments travel inside the content (built by the page);
                        // the separate args parameter is only a fallback.
                        service.project(com.example.carwithin.ProjectionContent.Navigation(
                            if (target.frameArgs.isNotEmpty()) target.frameArgs else args,
                        ))
                }
            }
            else -> false
        }
        if (!current(identity)) return false
        publishProjection()
        return result
    }

    /** Asks the system screen-capture consent; null when denied or the identity changed. */
    private suspend fun requestCaptureConsent(identity: AppFeatureIdentity): Pair<Int, Intent>? {
        if (!current(identity) || !foreground) return null
        if (!requestPermissions(VehicleLinkPermissions.projectionPermissions())) return null
        val manager = context.getSystemService(MediaProjectionManager::class.java) ?: return null
        val (code, data) = requestActivity(VehicleLinkPermissions.screenCaptureIntent(manager))
        if (code != Activity.RESULT_OK || data == null || !current(identity)) return null
        return code to data
    }

    override suspend fun openProjectionWifiSettings(): Boolean = runCatching {
        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)); true
    }.getOrDefault(false)

    private fun publishProjection() {
        projection?.state?.value?.let(::publishProjection)
    }

    private fun publishProjection(state: com.example.carwithin.ProjectionState) {
        mutable.update { it.copy(carLife = buildProjectionSnapshot(state), navigationFix = state.navigationFix) }
    }

    /** Engine configuration (instrument class, link host, output shape); valid only while idle. */
    override suspend fun configureProjection(identity: AppFeatureIdentity, key: String, args: JsonObject): Boolean {
        if (!current(identity) || !foreground) return false
        val held = projectionService(identity)
        val text = { name: String -> (args[name] as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val idle = !held.state.value.carLifeRunning && !held.state.value.outputRunning && !held.state.value.localScreenRunning && !held.state.value.navigationRunning
        val applied = when (key) {
            "model" -> text("model").takeIf { it.isNotBlank() }?.let { model ->
                held.selectModel(model)
                held.state.value.amapProtocol.isEmpty() || held.state.value.model.name == model
            } ?: false
            "host" -> text("host").takeIf { it.isNotBlank() }?.let { held.selectHostMode(it); true } ?: false
            "fps" -> (args["fps"] as? JsonPrimitive)?.intOrNull?.takeIf { it in listOf(20, 25, 30, 60) && idle }
                ?.let { held.selectFps(it); true } ?: false
            "displayMode" -> text("displayMode").takeIf { it in listOf("fullscreen", "original") && idle }
                ?.let { held.selectDisplayMode(it); true } ?: false
            // The settings page offers auto / compatibility / performance / safe; the engine
            // owns a single high-quality flag (performance and auto request the high bitrate).
            "quality" -> text("quality").takeIf { it in listOf("auto", "compatibility", "performance", "safe", "high", "standard") && idle }
                ?.let { held.selectQuality(it == "high" || it == "performance" || it == "auto"); true } ?: false
            else -> false
        }
        if (!current(identity)) return false
        publishProjection()
        return applied
    }
    fun resumeWallpaper() {
        if (!openingWallpaperWifiSettings) return
        openingWallpaperWifiSettings = false
        val jobs = wallpaperJobs ?: return
        if (wallpaperIdentity?.let(::current) != true) return discardWallpaperPreparation()
        wallpaperReadVersion++
        jobs.resumed()
        val status = json(JSONObject(jobs.poll(null, wallpaperTicket)))
        mutable.update { it.copy(wallpaper = status) }
    }
    override fun discardWallpaperPreparation() {
        openingWallpaperWifiSettings = false
        wallpaperJobs?.close();wallpaperJobs=null;wallpaperTicket="";wallpaperIdentity=null
        mutable.update { it.copy(wallpaper=JsonObject(emptyMap())) }
    }
    override suspend fun wallpaper(identity:AppFeatureIdentity,action:String,spec:JsonObject,main:MediaAsset?,speed:MediaAsset?,manual:Boolean):Boolean {
        if(action=="cancel") { discardWallpaperPreparation();return true }
        if (action == "poll") {
            val jobs = wallpaperJobs ?: return false
            val ticket = wallpaperTicket
            if (wallpaperIdentity != identity || ticket.isEmpty()) return false
            val version = ++wallpaperReadVersion
            val (frame, status) = withContext(Dispatchers.IO) {
                val captured = native(identity)
                ensureActive()
                captured to json(JSONObject(jobs.poll(null, ticket)))
            }
            if (wallpaperJobs !== jobs || wallpaperTicket != ticket || !current(identity) || NativeStore.receiptState(frame) != 1) return false
            // A resume or control action may already have published a newer snapshot of this ticket.
            if (version == wallpaperReadVersion) mutable.update { it.copy(wallpaper = status) }
            return true
        }
        check(current(identity));val frame=native(identity)
        // Never replace a lost or cancelled ticket with an empty job while awaiting a transfer.
        if (action in setOf("confirm-preparation", "apply") &&
            (wallpaperIdentity != identity || wallpaperJobs == null || wallpaperTicket.isEmpty())) return false
        if(wallpaperIdentity!=identity || wallpaperJobs==null) {
            wallpaperJobs?.close();wallpaperTicket="";wallpaperIdentity=identity
            wallpaperJobs=WallpaperTransferJobs(app,object:WallpaperTransferJobs.NativeHost {
                override fun current()=this@AndroidMediaHostPort.current(identity) && NativeStore.receiptState(frame)==1
                override fun foreground()=this@AndroidMediaHostPort.foreground
                override fun allowAuto()=true
                override fun requestPermission(manual:Boolean,callback:Consumer<Boolean>) {
                    scope.launch {
                        val permission = if (manual) Manifest.permission.ACCESS_FINE_LOCATION else VehicleP2pConnection.permission(app)
                        val permissions = if (permission == Manifest.permission.ACCESS_FINE_LOCATION)
                            arrayOf(permission, Manifest.permission.ACCESS_COARSE_LOCATION) else arrayOf(permission)
                        val allowed = runCatching { requestPermissions(permissions) }.getOrDefault(false)
                        callback.accept(allowed && current() && foreground())
                    }
                }
                override fun openWifiSettings(): Boolean = runCatching {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    openingWallpaperWifiSettings = true
                    true
                }.getOrDefault(false)
            })
        }
        val jobs=checkNotNull(wallpaperJobs)
        if(wallpaperTicket.isEmpty()) {
            val connectionSpec=JSONObject(spec.toString()).put("wallpaperNum","1").put("displayWallpaperSet","1")
            wallpaperTicket=jobs.begin(null,identity.vin,frame.vehicleEpoch,connectionSpec.toString());check(wallpaperTicket.isNotEmpty())
            withTimeout(16_000) { while(JSONObject(jobs.poll(null,wallpaperTicket)).optString("status")=="initializing") { check(current(identity));delay(60) } }
        }
        if (wallpaperJobs !== jobs || !current(identity)) return false
        val reply=when(action) {
            "prepare" -> {
                fun png(asset:MediaAsset?)=asset?.let { "data:image/png;base64,"+android.util.Base64.encodeToString(it.bytes,android.util.Base64.NO_WRAP) }
                val ticket = wallpaperTicket
                val (mainPng, speedPng) = if (main == null && speed == null) null to null else withContext(Dispatchers.Default) {
                    val encodedMain = png(main)
                    ensureActive()
                    encodedMain to png(speed)
                }
                if (wallpaperJobs !== jobs || wallpaperTicket != ticket || !current(identity) || NativeStore.receiptState(frame) != 1) return false
                jobs.prepareNative(ticket, spec.toString(), mainPng, speedPng)
            }
            "connect","check","wifi-settings","confirm-preparation","download","apply" -> jobs.action(null,wallpaperTicket,action,manual)
            else -> return false
        }
        wallpaperReadVersion++
        mutable.update { it.copy(wallpaper=json(JSONObject(jobs.poll(null,wallpaperTicket)))) }
        return JSONObject(reply).optBoolean("accepted") && current(identity)
    }
    private val identityWatcher=scope.launch {
        repository.state.collect {
            if(soundIdentity?.let(::current)==false) clearSoundSession()
            if (wallpaperIdentity?.let(::current) == false) discardWallpaperPreparation()
            if(carLifeOwner?.let(::current)==false) { grantedCapture=null; projection?.let { service -> service.stopNavigation();service.stopLocalScreenCapture();service.pauseOutput();service.stopCarLife();service.disconnect() };carLifeOwner=null }
        }
    }
    fun pause() {
        stopPreview();clearSoundSession()
        // Visiting Wi-Fi settings may stop the Activity. Retain only that foreground hand-off.
        if (!openingWallpaperWifiSettings) discardWallpaperPreparation()
    }
    override fun cancel() {
        openingWallpaperWifiSettings = false
        generation.incrementAndGet();pause()
        projection?.let { it.stopProjection(); it.stopCarLife(); it.disconnect() }
        mutable.update { it.copy(cast = JsonObject(emptyMap())) }
    }
    fun dispose() {
        cancel();identityWatcher.cancel();projectionCollection?.cancel();projectionCollection=null
        sharedViewerSession?.close();sharedViewerSession=null;sharedViewerVin=""
        if(bound) { runCatching { context.unbindService(connection) };bound=false };projection=null
    }
}

/** Native decoded source and touch bridge; the shared page owns every control and its layout. */
private class SharedCarLifePreview(
    context: Context,
    private val service: ProjectionService,
    private val current: () -> Boolean,
    cornerRadius: Float,
    target: AmapTarget?,
) : SurfaceView(context), SurfaceHolder.Callback {
    private val amap = target != null
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    init {
        holder.addCallback(this)
        contentDescription = target?.message(context, R.string.cl_amap_ready) ?: context.getString(R.string.cl_touch)
        // SurfaceView 不在窗口层绘制，Compose 的 clip 裁不到它；用 outline 裁出与卡片一致的圆角。
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, width, height, cornerRadius)
            }
        }
        clipToOutline = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!current()) return
        surface = holder.surface
        service.attachPreview(holder.surface)
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (amap && current()) service.attachPreview(holder.surface)
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) { releasePreview() }
    override fun onDetachedFromWindow() { releasePreview();super.onDetachedFromWindow() }

    private fun releasePreview() {
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!current()) { cancelTouch();return false }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent?.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE -> if (dragging) send(event, MotionEvent.ACTION_MOVE)
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP);dragging = false
                parent?.requestDisallowInterceptTouchEvent(false);performClick();return true
            }
            MotionEvent.ACTION_CANCEL -> { cancelTouch();return true }
        }
        return dragging
    }
    override fun performClick(): Boolean = super.performClick()
    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0 || !current()) return false
        val bounds = if (amap) service.state.value.amapSize.fit(width, height, ::RectF)
            else RectF(0f, 0f, width.toFloat(), height.toFloat())
        if (action == MotionEvent.ACTION_DOWN && !bounds.contains(event.x, event.y)) return false
        lastX = ((event.x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
        lastY = ((event.y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }
    private fun cancelTouch() {
        if (dragging) {
            service.touch(if (amap) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false);dragging = false
        }
    }
}
