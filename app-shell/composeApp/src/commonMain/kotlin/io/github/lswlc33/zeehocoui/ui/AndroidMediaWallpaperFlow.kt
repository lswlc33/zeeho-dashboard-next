package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal fun mediaWallpaperCanvas(home:JsonObject,state:AppState,experimental:Boolean=false):AndroidMediaWallpaperCanvas? =
    AndroidMediaWallpaperCanvasPolicy.resolve(home.text("vehicleType").ifBlank { state.vehicle?.raw?.text("vehicleType").orEmpty() },
        if(experimental) null else home.text("wallpaperResolutionWidth"),if(experimental) null else home.text("wallpaperResolutionHeight"))
internal fun mediaWallpaperConnection(home:JsonObject,vin:String):JsonObject {
    require(home.text("vinNo","vin")==vin && home.text("wifiAddress").isNotBlank())
    return mediaJson("wallpaperNum" to "1","displayWallpaperSet" to "1","wifiAddress" to home.text("wifiAddress"),"carIp" to home.text("mmiWifiIp"))
}
internal fun mediaWallpaperSpec(detail:JsonObject,home:JsonObject,vin:String):JsonObject {
    require(detail.text("state","auditState","reviewState","status")=="1")
    val raw=detail["wallpaperContentZip"]
    val decoded=if(raw is JsonPrimitive) runCatching { Json.parseToJsonElement(raw.content) }.getOrNull() ?: raw else raw
    val zip=when(decoded) { is JsonArray -> { require(decoded.size==1);decoded.single() as? JsonObject ?: error("PACKAGE_METADATA") };is JsonObject -> decoded;is JsonPrimitive -> mediaJson("url" to decoded.content);else -> detail }
    val target=zip.text("url","fileUrl");val url=Url(target)
    require(url.protocol==URLProtocol.HTTPS && url.host in setOf("oss-cfmoto-private.zeehoev.com","zeeho-user.oss-cn-hangzhou.aliyuncs.com") && url.encodedPath.endsWith(".zip",true) && url.user.isNullOrEmpty() && url.password.isNullOrEmpty() && url.fragment.isEmpty() && url.port==443)
    val slot=zip.text("wallpaperNum").ifBlank { detail.text("wallpaperNum","wallpaperNo") }
    val display=zip.text("displayWallpaperSet").ifBlank { detail.text("displayWallpaperSet") };require(slot.isNotBlank() && display.isNotBlank())
    return JsonObject(mediaWallpaperConnection(home,vin)+zip.filterKeys { it in setOf("fileName","fileSize","md5") }+mediaJson("url" to target,"wallpaperNum" to slot,"displayWallpaperSet" to display))
}
internal fun mediaWallpaperLocalSpec(home:JsonObject,vin:String,main:MediaAsset?,speed:MediaAsset?):JsonObject {
    require(main!=null || speed!=null)
    return JsonObject(mediaWallpaperConnection(home,vin)+mediaJson("fileName" to "local-wallpaper.zip","mainWidth" to (main?.width ?: 0),"mainHeight" to (main?.height ?: 0),"speedWidth" to (speed?.width ?: 0),"speedHeight" to (speed?.height ?: 0)))
}
internal fun mediaWallpaperAreas(detail:JsonObject):List<JsonObject> {
    val raw=detail["wallpaperContent"];val decoded=if(raw is JsonPrimitive) runCatching { Json.parseToJsonElement(raw.content) }.getOrNull() else raw
    return (decoded as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
}
internal fun mediaWallpaperThumbnail(row:JsonObject):String = row.text("thumbUrl","thumbnailUrl","coverUrl","imageUrl","thumb_url").ifBlank {
    mediaWallpaperAreas(row).firstOrNull { it.text("type","areaType")=="2" }?.text("url","subjectUrl").orEmpty()
}
internal suspend fun AndroidMediaSession.waitWallpaper(spec:JsonObject,stage:String):JsonObject = withTimeout(120_000) {
    val captured=checkNotNull(identity)
    while(true) {
        requireCurrent();host.wallpaper(captured,"poll",spec)
        val status=host.snapshot.value.wallpaper
        if(status.text("error").isNotBlank()) return@withTimeout status
        if(stage=="prepare" && status.text("packageReady")=="true" || stage=="apply" && status.text("status")=="done") return@withTimeout status
        delay(200)
    }
    @Suppress("UNREACHABLE_CODE") JsonObject(emptyMap())
}
internal suspend fun AndroidMediaSession.prepareWallpaper(spec:JsonObject,main:MediaAsset?=null,speed:MediaAsset?=null):Boolean {
    val captured=checkNotNull(identity);check(host.wallpaper(captured,"prepare",spec,main,speed))
    return waitWallpaper(spec,"prepare").text("packageReady")=="true"
}
internal suspend fun AndroidMediaSession.offerWallpaperSend(title:String,summary:String,spec:JsonObject,wallpaperId:String="",manual:Boolean=false,stillPrepared:()->Boolean={ true }) {
    val captured=checkNotNull(identity)
    offer(title,summary) {
        requireCurrent();check(stillPrepared()) { "WALLPAPER_PREPARATION_STALE" }
        if(spec.text("fileName")=="local-wallpaper.zip") check(host.wallpaper(captured,"confirm-preparation",spec))
        check(host.wallpaper(captured,"apply",spec,manual=manual))
        val status=waitWallpaper(spec,"apply")
        val verified=status.text("status")=="done" && status.text("error").isBlank()
        if(!verified || wallpaperId.isBlank()) verified else {
            // This continuation is covered by the same explicit send confirmation; no native cloud call.
            val use=ticket("wallpaper_use",body=mediaJson("wallpaperId" to wallpaperId,"vinNo" to captured.vin));val used=send(use)
            val record=used.obj().text("jobId","recordId","id").ifBlank { (used.data as? JsonPrimitive)?.content.orEmpty() }
            if(!mediaMutationAccepted(used) || !record.matches(Regex("[A-Za-z0-9_-]{1,128}"))) false else {
                val report=ticket("wallpaper_bt_report",body=mediaJson("jobId" to record,"success" to true));val reported=send(report)
                val back=read("vehicle_home");mediaMutationAccepted(reported) && back.ok
            }
        }
    }
}

@Composable
internal fun AndroidMediaAssetPreview(asset:MediaAsset?,label:String,modifier:Modifier=Modifier) {
    val host=LocalMediaHostPort.current
    key(asset) { var image by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(asset) { image=asset?.let { host.decodeImage(it.bytes) } }
        image?.let { Image(it,label,modifier.fillMaxWidth().heightIn(max=300.dp),contentScale=ContentScale.Fit) }
    }
}
@Composable
internal fun AndroidMediaRemoteImage(session:AndroidMediaSession,url:String,label:String,modifier:Modifier=Modifier,contentScale:ContentScale=ContentScale.Fit) {
    key(session,url) { var image by remember { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(url) { try { val cloud=session.publicCloud ?: return@LaunchedEffect;val safe=cloud.authorize(url) ?: return@LaunchedEffect
            val bytes=cloud.asset(safe,8*1024*1024);session.requireCurrent();image=session.host.decodeImage(bytes)
        } catch(cancelled:CancellationException) { throw cancelled } catch(_:Exception) {} }
        image?.let { Image(it,label,modifier.fillMaxWidth().heightIn(max=360.dp),contentScale=contentScale) }
    }
}
/** A prepared package is bound to one generation, including its confirmation callback. */
@Stable
internal class AndroidMediaWallpaperPreparation {
    class Ticket(val revision: Long, val spec: JsonObject)
    var revision by mutableStateOf(0L); private set
    var prepared by mutableStateOf<Ticket?>(null); private set
    fun invalidate() { revision++;prepared = null }
    fun complete(startedAt: Long, spec: JsonObject): Boolean {
        if (startedAt != revision) return false
        prepared = Ticket(startedAt, spec)
        return true
    }
    fun current(ticket: Ticket): Boolean = ticket === prepared && ticket.revision == revision
}

@Stable
internal class AndroidMediaLayerDraft(private val onChanged: () -> Unit = {}) {
    private var inputSource by mutableStateOf<MediaAsset?>(null)
    private var inputZoom by mutableStateOf(1f)
    private var inputPanX by mutableStateOf(0f)
    private var inputPanY by mutableStateOf(0f)
    var revision by mutableStateOf(0L); private set
    var output by mutableStateOf<MediaAsset?>(null); private set
    var source: MediaAsset?
        get() = inputSource
        set(value) { if (inputSource !== value) { inputSource = value;invalidate() } }
    var zoom: Float
        get() = inputZoom
        set(value) { if (inputZoom != value) { inputZoom = value;invalidate() } }
    var panX: Float
        get() = inputPanX
        set(value) { if (inputPanX != value) { inputPanX = value;invalidate() } }
    var panY: Float
        get() = inputPanY
        set(value) { if (inputPanY != value) { inputPanY = value;invalidate() } }
    fun invalidate() { revision++;output = null;onChanged() }
    suspend fun render(session:AndroidMediaSession,width:Int,height:Int,png:Boolean):MediaAsset? {
        val asset=source ?: return null
        val captured=revision
        val rendered=session.host.renderWallpaper(asset,MediaRasterSpec(width,height,png,zoom,panX,panY))
        session.requireCurrent()
        if (captured != revision) throw CancellationException("wallpaper_draft_changed")
        output=rendered
        return rendered
    }
}
@Composable
internal fun AndroidMediaLayerEditor(session:AndroidMediaSession,draft:AndroidMediaLayerDraft,title:StringResource,width:Int,height:Int,png:Boolean) {
    val label=stringResource(title)
    AndroidMediaCard {
        item { ArrowPreference(title=label,summary=draft.source?.name ?: stringResource(Res.string.media_cwp_choose_crop),enabled=!session.busy,onClick={ session.launch {
            if(MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
            host.pick(MediaAssetKind.Image)?.let { requireCurrent();draft.source=it;draft.zoom=1f;draft.panX=0f;draft.panY=0f;dismissReview() }
        } }) }
        if(draft.source!=null) {
            item { AndroidMediaAssetPreview(draft.output ?: draft.source,label,Modifier.padding(16.dp)) }
            item { SliderPreference(title=stringResource(Res.string.media_host_zoom),value=draft.zoom,valueRange=1f..4f,enabled=!session.busy,onValueChange={ draft.zoom=it;session.dismissReview() }) }
            item { SliderPreference(title=stringResource(Res.string.media_host_pan_x),value=draft.panX,valueRange=-1f..1f,enabled=!session.busy,onValueChange={ draft.panX=it;session.dismissReview() }) }
            item { SliderPreference(title=stringResource(Res.string.media_host_pan_y),value=draft.panY,valueRange=-1f..1f,enabled=!session.busy,onValueChange={ draft.panY=it;session.dismissReview() }) }
            item { BasicComponent(title=stringResource(Res.string.media_cw_preview_title),enabled=!session.busy && width>0 && height>0,onClick={ session.launch { draft.render(this,width,height,png) } }) }
        }
    }
}
