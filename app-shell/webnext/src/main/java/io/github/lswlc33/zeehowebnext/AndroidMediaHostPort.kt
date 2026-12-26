package io.github.lswlc33.zeehowebnext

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.example.carwithin.CarLifeKeyAction
import com.example.carwithin.CarLifeKeyBinding
import io.github.lswlc33.zeehocoui.ui.MediaHomeWallpaperHost
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.carwithin.ProjectionService
import com.example.carwithin.DisplayArea
import io.github.lswlc33.zeehocoui.data.AppFeatureIdentity
import io.github.lswlc33.zeehocoui.data.AppRepository
import io.github.lswlc33.zeehocoui.theme.CouiThemePreferenceKeys
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehowebnext.cast.*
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
    private var castLink: CastP2pLink? = null
    private val castSerial = AtomicLong()
    private var castOwner: AppFeatureIdentity? = null
    private var projection: ProjectionService? = null
    private var bound = false
    private var projectionCollection: Job? = null
    private var wallpaperJobs: WallpaperTransferJobs? = null
    private var wallpaperTicket = ""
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
        val home = (state.responses["vehicle_home"]?.data as? JsonObject)?.takeIf {
            val vin = (it["vinNo"] as? JsonPrimitive)?.content ?: (it["vin"] as? JsonPrimitive)?.content
            vin == identity?.vin
        } ?: state.vehicle?.raw ?: JsonObject(emptyMap())
        LaunchedEffect(identity) { loadAppearance(identity) }
        val baseStyle = remember(identity, home, appearance.artworkRevision, live) {
            if (live) CouiVehicleStyle.resolve(app, requireNotNull(identity).vin, JSONObject(home.toString())) else null
        }
        val style = if (baseStyle != null && (paintColorOverride != null || paintFinishOverride != null)) {
            baseStyle.copy(
                paintColor = paintColorOverride ?: baseStyle.paintColor,
                paintFinish = paintFinishOverride ?: baseStyle.paintFinish,
            )
        } else baseStyle
        val retained = if (live && identity != null) {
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
        val status by snapshot.collectAsState()
        val held = projection
        val active = identity != null && current(identity) && carLifeOwner == identity &&
            (status.carLife["carLifeRunning"] as? JsonPrimitive)?.booleanOrNull == true
        key(identity, held, active) {
            if (active && held != null) AndroidView(modifier = modifier,
                factory = { SharedCarLifePreview(it, held) { foreground && current(requireNotNull(identity)) } })
            else Box(modifier)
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
        var written=false
        NativeStore.withVehicle(app,frame) { if(current(identity)) written=CouiVehicleStyle.write(app,identity.vin,CouiVehicleStyle.Choice(channel,kind,value.id,value.name,value.file,value.url,asset?.name ?: value.name,value.paintColor,value.paintFinish.ifBlank { "gloss" })) }
        if(written) loadAppearance(identity)
        return written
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
    private var castP2pPhase: String = ""
    private var castTarget: String? = null
    private var castWifiVerified = false

    private fun castProfile(home: JsonObject): CastProfile? =
        CastProfile.parse((home["wifiAddress"] as? JsonPrimitive)?.contentOrNull.orEmpty()).takeIf { it.ok }?.profile

    private fun targetP2pReady(profile: CastProfile): Boolean =
        castTarget == profile.p2pMac && castLink?.isTargetP2pConnected() == true

    private suspend fun targetWifiReady(profile: CastProfile): Boolean =
        targetP2pReady(profile) || withContext(Dispatchers.IO) { CastP2pLink.isTargetWifiConnected(app, profile) }

    private fun clearCastLink() {
        castSerial.incrementAndGet()
        castLink?.stop()
        castLink = null
        castTarget = null
        castWifiVerified = false
        castP2pPhase = ""
        castP2pReason = ""
    }
    private var castP2pReason: String = ""
    private val castLogs = ArrayDeque<String>()
    private fun appendCastLog(line: String) {
        synchronized(castLogs) {
            if (castLogs.size >= 40) castLogs.removeFirst()
            castLogs.addLast(line)
        }
    }
    private fun buildCastSnapshot(home: JsonObject): JsonObject {
        val serviceSnap = json(CastService.statusSnapshot())
        val parsed = castProfile(home)
        val active = CastService.isSessionActive()
        val logsCopy = synchronized(castLogs) { castLogs.toList() }
        val diagLines = runCatching {
            val arr = CastService.diagnostics(30)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val ev = item.optString("event").orEmpty()
                    if (ev.isBlank()) continue
                    val detail = (item.optJSONObject("payload") ?: item.optJSONObject("data"))?.let { d ->
                        val parts = mutableListOf<String>()
                        listOf("from", "to", "code", "reason", "detail", "port", "host", "error", "tier", "width", "height", "fps").forEach { k ->
                            val v = d.optString(k, "")
                            if (v.isNotBlank() && v != "null") parts.add("$k=$v")
                        }
                        if (parts.isEmpty()) "" else " (" + parts.joinToString(", ") + ")"
                    }.orEmpty()
                    add("[投屏] $ev$detail")
                }
            }
        }.getOrDefault(emptyList())
        return buildJsonObject {
            serviceSnap.forEach { (k, v) -> put(k, v) }
            if (parsed != null) {
                put("ssid", parsed.ssid)
                put("password", parsed.password)
                put("profileModelId", parsed.modelId)
            }
            // The running service does not by itself prove a connection to the selected meter.
            val verified = parsed != null && !active && (castWifiVerified || targetP2pReady(parsed))
            put("wifiVerified", verified)
            put("profileAvailable", parsed != null)
            if (!active && (verified || castP2pPhase.isNotBlank())) {
                put("phase", if (verified) CastP2pLink.PHASE_WIFI_READY else castP2pPhase)
                put("reason", if (verified) "" else castP2pReason)
            }
            // Plain facts for the unified projection host. The environment code is a
            // CastErrors id so the page can explain a disabled Wi-Fi or an active hotspot
            // instead of reporting a generic "not connected".
            val stats = serviceSnap["stats"] as? JsonObject
            val sentFrames = stats?.let { (it["sentFrames"] as? JsonPrimitive)?.intOrNull } ?: 0
            val projectionReady = (serviceSnap["projectionReady"] as? JsonPrimitive)?.booleanOrNull == true
            put("firstFrame", sentFrames > 0)
            put("permissionGranted", projectionReady || active)
            val environment = if (verified || active) "" else CastP2pLink.environmentError(app).orEmpty()
            put("environmentError", environment)
            put("wifiEnabled", wifiEnabled())
            put("logs", JsonArray((logsCopy + diagLines).takeLast(60).map { JsonPrimitive(it) }))
        }
    }

    private fun wifiEnabled(): Boolean = runCatching {
        (app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)?.isWifiEnabled == true
    }.getOrDefault(false)

    override fun castSettings(): Map<String, String> {
        val preferences = app.getSharedPreferences("coui_ui", Context.MODE_PRIVATE)
        return buildMap {
            listOf("displayMode", "fps", "quality", "connectionMode", "rememberConnection").forEach { key ->
                preferences.getString("cast_" + key, null)?.let { put(key, it) }
            }
        }
    }

    override fun saveCastSettings(options: Map<String, String>) {
        val editor = app.getSharedPreferences("coui_ui", Context.MODE_PRIVATE).edit()
        options.filterKeys { it in setOf("displayMode", "fps", "quality", "connectionMode", "rememberConnection") }.forEach { (key, value) ->
            editor.putString("cast_" + key, value)
        }
        editor.apply()
    }

    /**
     * Single native projection boundary used by the three projection surfaces.
     * The existing cast and CarLife implementations remain the protocol owners;
     * this adapter only normalizes target and action names so pages cannot grow
     * separate connection lifecycles.
     */
    override suspend fun unifiedProjection(
        identity: AppFeatureIdentity,
        target: UnifiedProjectionTarget,
        action: String,
        args: JsonObject,
    ): Boolean = when (target) {
        UnifiedProjectionTarget.Screen -> cast(
            identity = identity,
            action = action,
            home = args,
            tier = (args["tier"] as? JsonPrimitive)?.contentOrNull ?: "auto",
            displayMode = (args["displayMode"] as? JsonPrimitive)?.contentOrNull ?: "original",
            fps = (args["fps"] as? JsonPrimitive)?.intOrNull ?: 60,
            bitrate = (args["bitrate"] as? JsonPrimitive)?.intOrNull ?: 6_291_456,
        )
        UnifiedProjectionTarget.CarLife -> carLife(identity, action, args)
        UnifiedProjectionTarget.Navigation -> carLife(identity, when (action) {
            "connect" -> "navigation-connect"
            "start" -> "navigation-start"
            "stop" -> "navigation-stop"
            else -> action
        }, args)
    }

    override suspend fun cast(identity:AppFeatureIdentity,action:String,home:JsonObject,tier:String,displayMode:String,fps:Int,bitrate:Int):Boolean {
        if (!current(identity)) return false
        if(action=="stop") {
            clearCastLink(); CastService.stopSession(app); castOwner=null
            castP2pPhase = "idle"; castP2pReason = "已停止投屏"
            appendCastLog("投屏会话已停止")
            mutable.update { it.copy(cast = buildCastSnapshot(home)) }
            return true
        }
        if(action=="wifi-settings") { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)); return true }
        val profile = castProfile(home)
        if (action == "status") {
            if (!foreground) return false
            val serial = castSerial.get()
            val ready = !CastService.isSessionActive() && profile != null && targetWifiReady(profile)
            if (!current(identity) || serial != castSerial.get()) return false
            castWifiVerified = ready
            if (!ready && castP2pPhase == CastP2pLink.PHASE_WIFI_READY) {
                castP2pPhase = "idle"
                castP2pReason = ""
            }
            mutable.update { it.copy(cast = buildCastSnapshot(home)) }
            return true
        }
        if (!foreground || profile == null || CastService.isSessionActive()) return false
        val frame = native(identity)
        if (!requestPermissions(ZeehoCastShell.castPermissions()) || !current(identity) || !foreground) return false
        val ready = targetWifiReady(profile)
        if (!current(identity) || !foreground || CastService.isSessionActive()) return false
        castWifiVerified = ready
        if (action == "check" || (action == "connect" && ready)) {
            mutable.update { it.copy(cast = buildCastSnapshot(home)) }
            return ready
        }
        if(action=="connect") {
            if (castP2pPhase in setOf("connecting", "provisioning")) return false
            clearCastLink()
            val serial = castSerial.get(); val wait=CompletableDeferred<Boolean>()
            castP2pPhase = "connecting"; castP2pReason = "正在连接车机 Wi-Fi…"
            appendCastLog("开始连接极核车机 Wi-Fi Direct")
            mutable.update { it.copy(cast = buildCastSnapshot(home)) }
            val link=CastP2pLink(context,object:CastP2pLink.Callback {
                override fun onPhase(phase:String,reason:String) {
                    if(serial!=castSerial.get() || !current(identity)) return
                    castP2pPhase = phase; castP2pReason = reason
                    castWifiVerified = phase == CastP2pLink.PHASE_WIFI_READY
                    appendCastLog("Wi-Fi 状态：" + phase + (if (reason.isNotBlank()) " · " + reason else ""))
                    mutable.update { it.copy(cast = buildCastSnapshot(home)) }
                    if(phase==CastP2pLink.PHASE_WIFI_READY) wait.complete(true)
                }
                override fun onError(code:String,detail:String) {
                    if(serial==castSerial.get() && current(identity)) {
                        castWifiVerified = false
                        castP2pPhase = "failed"; castP2pReason = (code + " " + detail).trim()
                        appendCastLog("Wi-Fi 连接失败：" + code + " " + detail)
                        mutable.update { it.copy(cast = buildCastSnapshot(home)) }
                        wait.complete(false)
                    }
                }
                override fun onProbed(host:String,elapsedMs:Long) { appendCastLog("已探测到车机：" + host + " (" + elapsedMs + "ms)") }
                override fun onListenersReady() {}
                override fun onSocket(port:Int,socket:java.net.Socket) { socket.close() }
                override fun onLog(event:String,payload:JSONObject) { appendCastLog(event) }
            },castSerial)
            castLink=link; castOwner=identity; castTarget=profile.p2pMac
            var connected = false
            try {
                link.connectWifi(profile,serial)
                connected = withTimeoutOrNull(40_000) { wait.await() } == true && current(identity) && serial == castSerial.get()
                return connected
            } finally {
                if (!connected && serial == castSerial.get()) {
                    val reason = castP2pReason.takeIf { castP2pPhase == "failed" }.orEmpty()
                    clearCastLink()
                    castP2pPhase = "failed"
                    castP2pReason = reason
                    if (current(identity)) mutable.update { it.copy(cast = buildCastSnapshot(home)) }
                }
            }
        }
        if (action != "start" || !ready) {
            mutable.update { it.copy(cast = buildCastSnapshot(home)) }
            return false
        }
        if (projection?.state?.value?.localScreenRunning == true) return false
        val manager=context.getSystemService(MediaProjectionManager::class.java) ?: return false
        val (code,data)=requestActivity(ZeehoCastShell.screenCaptureIntent(manager))
        if (code != Activity.RESULT_OK || data == null || !current(identity) || !targetWifiReady(profile) ||
            !current(identity) || projection?.state?.value?.localScreenRunning == true || CastService.isSessionActive()) return false
        val receipt=CastService.deliverProjectionResultWithReceipt(context,code,data)
        if(receipt<=0) return false
        return try {
            withTimeout(10_000) { while(!CastService.isProjectionReady(receipt)) { check(current(identity));delay(50) } }
            check(current(identity))
            // Auto is model-independent: the receiver supplies its actual capture dimensions in command 16.
            // The service learns the automatic tier itself. Do not pin it to performance.
            val effectiveTier = if (tier == "safe") CastTiers.DECODER_SAFE else tier
            val options=JSONObject()
                .put("profile", profile.toJson())
                .put("requireConnectedTarget", true)
                .put("captureSource", "screen")
                .put("frameFormat", "traditional")
                .put("tier", effectiveTier)
                .put("displayMode", displayMode)
                .put("fps", fps)
                .put("bitrate", bitrate)
            appendCastLog("启动车机投屏（档位：" + effectiveTier + "）")
            val started=CastService.startSession(context,options.toString()) { current(identity) && NativeStore.receiptState(frame)==1 }
            if (started) {
                castOwner = identity
                castLink?.detachConnectedWifi()
                clearCastLink()
            }
            mutable.update { it.copy(cast = buildCastSnapshot(home)) }; started
        } catch(cancelled:kotlinx.coroutines.CancellationException) { CastService.stopSession(app);throw cancelled }
    }
    private var carLifeOwner:AppFeatureIdentity?=null
    private var projectionWait:CompletableDeferred<ProjectionService>?=null
    private val connection=object:ServiceConnection {
        override fun onServiceConnected(name:ComponentName,binder:IBinder) {
            val held=(binder as ProjectionService.LocalBinder).service;projection=held;projectionWait?.complete(held)
            projectionCollection?.cancel();projectionCollection=scope.launch { held.state.collect { state ->
                if(carLifeOwner?.let(::current)==false) { held.stopLocalScreenCapture();held.pauseOutput();held.stopCarLife();held.disconnect();return@collect }
                mutable.update { old -> old.copy(carLife=buildJsonObject {
                    put("source",state.source);put("connection",state.connection);put("output",state.output)
                    put("connected",state.connected);put("connecting",state.connecting);put("carLifeRunning",state.carLifeRunning);put("localScreenRunning",state.localScreenRunning);put("navigationRunning",state.navigationRunning)
                    put("outputRunning",state.outputRunning);put("testPattern",state.testPattern);put("width",state.width);put("height",state.height)
                    put("fps",state.fps);put("highRateSupported",state.highRateSupported)
                    put("displayMode",state.displayMode);put("highQuality",state.highQuality)
                    put("outputWidth",state.model.profile.width());put("outputHeight",state.model.profile.height())
                    put("minAreaSize",DisplayArea.MIN_SIZE);put("modelTitle",state.model.title);put("model",state.model.name)
                    put("models",JsonArray(com.example.carwithin.InstrumentModel.entries.map { m -> buildJsonObject { put("id",m.name);put("title",m.title);put("width",m.profile.width());put("height",m.profile.height());put("fps",m.profile.fps()) } }))
                    // Installed phone link hosts, so the protocol picker only offers what this
                    // device can actually launch. Probing packages is cheap and read-only.
                    val installedHosts = runCatching { com.example.carwithin.LocalCarLifeHost.installed(app) }.getOrDefault(emptyList())
                    put("linkHosts",JsonArray(com.example.carwithin.LocalCarLifeHost.entries.map { h -> buildJsonObject {
                        put("id",h.name);put("title",h.title);put("installed",h in installedHosts);put("protocolMinor",h.protocolMinor)
                    } }))
                    put("hostMode",state.hostMode)
                    put("resolvedHostTitle",held.resolvedHost()?.title.orEmpty())
                    put("rotation",state.model.profile.rotation());put("scale",state.model.profile.scale().name)
                    put("keyActions",buildJsonObject { CarLifeKeyBinding.entries.forEach { binding ->
                        put(binding.name,(state.keyActions[binding] ?: binding.defaultAction).name)
                    } })
                    put("left",state.displayArea.left());put("right",state.displayArea.right());put("top",state.displayArea.top());put("bottom",state.displayArea.bottom())
                    put("peers",JsonArray(state.peers.filter { state.model.matches(it.deviceName) }.map { device -> buildJsonObject { put("name",device.deviceName.orEmpty());put("address",device.deviceAddress.orEmpty()) } }))
                    put("logs",JsonArray(state.logs.takeLast(30).map { JsonPrimitive(it) }))
                }) }
            } }
        }
        override fun onServiceDisconnected(name:ComponentName) { projection=null;projectionCollection?.cancel() }
    }
    private suspend fun projectionService(identity:AppFeatureIdentity):ProjectionService {
        check(current(identity) && foreground);carLifeOwner=identity
        projection?.let { return it }
        val wait=CompletableDeferred<ProjectionService>();projectionWait=wait
        if(!bound) bound=context.bindService(Intent(context,ProjectionService::class.java),connection,Context.BIND_AUTO_CREATE)
        check(bound);return withTimeout(10_000) { wait.await() }
    }
    override suspend fun carLife(identity:AppFeatureIdentity,action:String,args:JsonObject):Boolean {
        val held=projectionService(identity)
        check(current(identity) && foreground)
        if (action in listOf("status", "source", "test", "local-screen", "display-mode")) {
            val keys = app.getSharedPreferences(CouiThemePreferenceKeys.STORE, Context.MODE_PRIVATE)
                .getString(CouiThemePreferenceKeys.WS_VEHICLES, "").orEmpty().split(',')
            val ws = repository.featureSha256(identity.vin.encodeToByteArray()) in keys
            if (!ws && action == "display-mode") return false
            held.applyFirmwareMode(ws)
        }
        when(action) {
            "status" -> Unit // Bind and restore local settings without scanning or starting output.
            "scan","connect" -> {
                val permissions=if(Build.VERSION.SDK_INT>=33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION)
                check(requestPermissions(permissions));check(current(identity))
                if(action=="scan") held.scan() else held.state.value.peers.singleOrNull { it.deviceAddress==(args["address"] as? JsonPrimitive)?.content }?.let(held::connect) ?: return false
            }
            "disconnect" -> held.disconnect()
            "model" -> {
                val id = (args["model"] as? JsonPrimitive)?.content.orEmpty()
                if (id.isBlank()) return false
                held.selectModel(id)
            }
            "host" -> {
                val mode = (args["host"] as? JsonPrimitive)?.content.orEmpty()
                if (mode.isBlank()) return false
                held.selectHostMode(mode)
            }
            "source" -> {
                val permission=if(Build.VERSION.SDK_INT>=33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
                held.startCarLife(withInstrument=true,canReconnect=context.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED)
                held.launchHost(context)
            }
            "stop-source" -> held.stopCarLife()
            "local-screen" -> {
                val requestedWidth = (args["width"] as? JsonPrimitive)?.intOrNull
                val requestedHeight = (args["height"] as? JsonPrimitive)?.intOrNull
                val requestedSize = if (requestedWidth == null && requestedHeight == null) null else {
                    if (requestedWidth == null || requestedWidth !in 320..3840 || requestedHeight == null || requestedHeight !in 240..2160) return false
                    requestedWidth to requestedHeight
                }
                val state = held.state.value
                if (!state.connected || state.carLifeRunning || state.outputRunning || state.localScreenRunning || CastService.isSessionActive()) return false
                val manager = context.getSystemService(MediaProjectionManager::class.java) ?: return false
                val (code, data) = requestActivity(ZeehoCastShell.screenCaptureIntent(manager))
                if (code != Activity.RESULT_OK || data == null || !current(identity) || CastService.isSessionActive()) return false
                if (!held.startLocalScreenCapture(code, data, requestedSize)) return false
            }
            "stop-local-screen" -> held.stopLocalScreenCapture()
            "projection-navigation", "navigation-start" -> {
                val state = held.state.value
                if (!state.connected || state.localScreenRunning || CastService.isSessionActive()) return false
                if (!held.startNavigation(args)) return false
            }
            "navigation-connect", "vehicle-connect" -> {
                val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
                    else Manifest.permission.ACCESS_FINE_LOCATION
                check(requestPermissions(arrayOf(permission))); check(current(identity))
                val vehicleWifi = held.connectedVehicleWifi()
                // Navigation reuses the CarLife source session; phone link only needs the
                // instrument route, so it never starts the local CarLife host here.
                if (action == "navigation-connect") {
                    if (!held.ensureNavigationConnection(canReconnect = true)) return false
                }
                // Prefer the already validated vehicle Wi-Fi route. CarLife gets first chance to
                // complete its direct handshake; discovery remains the bounded fallback when no
                // route is present or the direct handshake does not produce an instrument route.
                // This host currently uses the CarLife instrument route for navigation;
                // the CastP2pLink Wi-Fi Network is only used as a readiness signal here.
                // Keep the wording explicit so the UI/logs do not claim a direct socket
                // handoff that has not been wired into ProjectionService yet.
                held.record(if (vehicleWifi) "已检测到车辆 Wi-Fi，启动车联并保留 P2P 回退" else "未检测到车辆 Wi-Fi，启动 P2P 扫描")
                if (!vehicleWifi) held.scan()
                // Keep the connection attempt inside this operation so the navigation page can
                // present one clear connecting/failed state instead of asking the user to switch
                // to CarLife and guess when it is ready.
                // A direct Wi-Fi route is only a first attempt.  CarLife can still fail to
                // expose the instrument route (or the initial P2P discovery can fail on a
                // transient Android Wi-Fi state), so keep a bounded, throttled discovery
                // fallback for both paths.  The old branch scanned only when `vehicleWifi`
                // was true, which left a failed first scan stuck until the 45 second timeout.
                val ready = withTimeoutOrNull(45_000) {
                    var nextScanAt = 0L
                    while (!held.state.value.connected) {
                        val now = SystemClock.elapsedRealtime()
                        if (!held.state.value.connecting && now >= nextScanAt) {
                            held.scan()
                            nextScanAt = now + 3_000L
                        }
                        held.connectDiscoveredTarget()
                        delay(300)
                    }
                    true
                } != null
                check(current(identity))
                ready
            }
            "stop-projection-navigation", "navigation-stop" -> held.stopNavigation()
            "output" -> { check(held.state.value.connected && held.state.value.carLifeRunning && !held.state.value.outputRunning);held.startOutput(false) }
            "test" -> { check(held.state.value.connected && !held.state.value.outputRunning);held.startOutput(true) }
            "stop-output" -> held.pauseOutput()
            "fps" -> {
                val fps=(args["fps"] as? JsonPrimitive)?.intOrNull ?: return false
                check(!held.state.value.carLifeRunning && !held.state.value.outputRunning)
                require(fps in listOf(20,25,30,60))
                held.selectFps(fps)
            }
            "display-mode" -> {
                check(!held.state.value.carLifeRunning && !held.state.value.outputRunning)
                val mode = (args["displayMode"] as? JsonPrimitive)?.content ?: return false
                require(mode in listOf("fullscreen", "original"))
                held.selectDisplayMode(mode)
            }
            "quality" -> {
                check(!held.state.value.carLifeRunning && !held.state.value.outputRunning)
                val quality = (args["quality"] as? JsonPrimitive)?.content ?: return false
                require(quality in listOf("high", "standard"))
                held.selectQuality(quality == "high")
            }
            "key-action" -> {
                val binding=CarLifeKeyBinding.entries.firstOrNull { it.name==(args["binding"] as? JsonPrimitive)?.content } ?: return false
                val actionValue=CarLifeKeyAction.entries.firstOrNull { it.name==(args["action"] as? JsonPrimitive)?.content } ?: return false
                held.selectKeyAction(binding,actionValue)
            }
            "area" -> {
                check(!held.state.value.outputRunning)
                fun value(key:String)=checkNotNull((args[key] as? JsonPrimitive)?.intOrNull).also { require(it>=0) }
                val left=value("left");val right=value("right");val top=value("top");val bottom=value("bottom")
                val profile=held.state.value.model.profile
                require(left.toLong()+right<=maxOf(0,profile.width()-DisplayArea.MIN_SIZE) &&
                    top.toLong()+bottom<=maxOf(0,profile.height()-DisplayArea.MIN_SIZE))
                held.setDisplayArea(DisplayArea(left,right,top,bottom))
            }
            else -> return false
        }
        return current(identity)
    }
    fun resumeWallpaper() {
        if (!openingWallpaperWifiSettings) return
        openingWallpaperWifiSettings = false
        val jobs = wallpaperJobs ?: return
        if (wallpaperIdentity?.let(::current) != true) return discardWallpaperPreparation()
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
        check(current(identity));val frame=native(identity)
        // Never replace a lost or cancelled ticket with an empty job while awaiting a transfer.
        if (action in setOf("poll", "confirm-preparation", "apply") &&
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
        if(action=="poll") { mutable.update { it.copy(wallpaper=json(JSONObject(jobs.poll(null,wallpaperTicket)))) };return true }
        val reply=when(action) {
            "prepare" -> {
                fun png(asset:MediaAsset?)=asset?.let { "data:image/png;base64,"+android.util.Base64.encodeToString(it.bytes,android.util.Base64.NO_WRAP) }
                jobs.prepareNative(wallpaperTicket,spec.toString(),png(main),png(speed))
            }
            "connect","check","wifi-settings","confirm-preparation","download","apply" -> jobs.action(null,wallpaperTicket,action,manual)
            else -> return false
        }
        mutable.update { it.copy(wallpaper=json(JSONObject(jobs.poll(null,wallpaperTicket)))) }
        return JSONObject(reply).optBoolean("accepted") && current(identity)
    }
    private val identityWatcher=scope.launch {
        repository.state.collect {
            if(soundIdentity?.let(::current)==false) clearSoundSession()
            if (wallpaperIdentity?.let(::current) == false) discardWallpaperPreparation()
            if (castOwner?.let(::current) == false) {
                clearCastLink(); CastService.stopSession(app); castOwner = null
                mutable.update { old -> old.copy(cast = JsonObject(emptyMap())) }
            }
            if(carLifeOwner?.let(::current)==false) { projection?.let { service -> service.stopNavigation();service.stopLocalScreenCapture();service.pauseOutput();service.stopCarLife();service.disconnect() };carLifeOwner=null }
        }
    }
    fun pause() {
        stopPreview();clearSoundSession()
        // Visiting Wi-Fi settings may stop the Activity. Retain only that foreground hand-off.
        if (!openingWallpaperWifiSettings) discardWallpaperPreparation()
    }
    override fun cancel() {
        openingWallpaperWifiSettings = false
        generation.incrementAndGet();pause();clearCastLink()
        mutable.update { it.copy(cast = JsonObject(emptyMap())) }
        if(!CastService.isSessionActive()) castOwner=null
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
) : SurfaceView(context), SurfaceHolder.Callback {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    init {
        holder.addCallback(this)
        contentDescription = context.getString(R.string.cl_touch)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!current()) return
        surface = holder.surface
        service.attachPreview(holder.surface)
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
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
        lastX = (event.x / width).coerceIn(0f, 1f);lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }
    private fun cancelTouch() {
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false);dragging = false
        }
    }
}
