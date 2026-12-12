@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import io.github.lswlc33.zeehocoui.data.*
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.jetbrains.skia.Image as SkiaImage
import platform.Foundation.*
import platform.UIKit.UIApplication
import platform.UIKit.UIColor
import platform.UIKit.UIPasteboard
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration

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
) : MediaHostPort {
    override val capabilities: Set<MediaCapability> = setOf(MediaCapability.VehicleArtwork)

    private val defaults = NSUserDefaults.standardUserDefaults
    private val json = Json { ignoreUnknownKeys = true }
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

    override suspend fun decodeImage(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
        if (bytes.isEmpty() || bytes.size > 24 * 1024 * 1024) return@withContext null
        runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
    }

    override suspend fun loadAppearance(identity: AppFeatureIdentity?) {
        if (identity == null || !repository.featureIdentityCurrent(identity)) return
        val home = repository.state.value.responses["vehicle_home"]?.data as? JsonObject
        val official3d = home?.text("vehiclePic3dUrl")?.trim().orEmpty()
        val choice = readChoice(identity.vin, official3d)
        mutable.update { it.copy(artwork = choice, artworkRevision = it.artworkRevision + 1) }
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
            val url = localAssetUrl(vin, value.channel3d) ?: return false
            val nsData = asset.bytes.usePinned { pinned ->
                NSData.dataWithBytes(pinned.addressOf(0), asset.bytes.size.toULong())
            }
            if (!nsData.writeToURL(url, atomically = true)) return false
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
        RenderIosArtwork(identity, modifier, paintColorOverride = null, paintFinishOverride = null, fallback = fallback)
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
        RenderIosArtwork(identity, modifier, paintColorOverride, paintFinishOverride, fallback)
    }

    @Composable
    private fun RenderIosArtwork(
        identity: AppFeatureIdentity?,
        modifier: Modifier,
        paintColorOverride: String?,
        paintFinishOverride: String?,
        fallback: @Composable (Modifier) -> Unit,
    ) {
        val appState by repository.state.collectAsState()
        val appearance by snapshot.collectAsState()
        LaunchedEffect(identity) { loadAppearance(identity) }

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

        if (active3dUrl.isNotBlank()) {
            IosModelViewer3D(
                modelUrl = active3dUrl,
                paintColor = effectivePaintColor,
                paintFinish = effectivePaintFinish,
                modifier = modifier,
            )
            return
        }

        if (activePicUrl.isNotBlank()) {
            var bitmap by remember(activePicUrl) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(activePicUrl) {
                bitmap = runCatching {
                    val bytes = client.get(activePicUrl).readRawBytes()
                    decodeImage(bytes)
                }.getOrNull()
            }
            val bmp = bitmap
            if (bmp != null) {
                Box(modifier, contentAlignment = Alignment.Center) {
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

@Composable
private fun IosModelViewer3D(
    modelUrl: String,
    paintColor: String,
    paintFinish: String,
    modifier: Modifier = Modifier,
) {
    val loadedUrl = remember { mutableStateOf("") }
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
                loadHTMLString(iosModelViewerHtml(modelUrl, paintColor, paintFinish), baseURL = NSURL.URLWithString("https://cdn.jsdelivr.net/"))
            }
        },
        update = { webView ->
            if (loadedUrl.value != modelUrl) {
                loadedUrl.value = modelUrl
                webView.loadHTMLString(iosModelViewerHtml(modelUrl, paintColor, paintFinish), baseURL = NSURL.URLWithString("https://cdn.jsdelivr.net/"))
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
