package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** 按感应解锁版本区分新旧仪表：3=新仪表（C-link OS，网络下发壁纸/不支持孪生仪表），1/2=旧仪表（本地 P2P/支持孪生仪表）。 */
internal fun meterInductiveGeneration(home: JsonObject?, vehicleRaw: JsonObject? = null): Int {
    fun flag(raw: JsonElement?): Int = when {
        raw == null || raw is JsonNull -> -1
        raw is JsonPrimitive && raw.booleanOrNull != null -> if (raw.booleanOrNull == true) 1 else 0
        raw is JsonPrimitive -> when (raw.content.trim().lowercase()) {
            "1", "true", "yes", "on" -> 1
            "0", "false", "no", "off" -> 0
            else -> -1
        }
        else -> -1
    }
    fun merged(a: JsonObject?, b: JsonObject?, key: String): Int {
        val left = flag(a?.get(key)); val right = flag(b?.get(key))
        if (left == 1 || right == 1) return 1
        if (left == 0 || right == 0) return 0
        return -1
    }
    val v3 = merged(home, vehicleRaw, "inductiveUnlocking3Flag")
    val v2 = merged(home, vehicleRaw, "inductiveUnlocking2")
    val v1 = merged(home, vehicleRaw, "inductiveUnlocking")
    return if (v3 == 1) 3 else if (v2 == 1) 2 else if (v1 == 1) 1 else if (v3 == 0 && v2 == 0 && v1 == 0) 0 else -1
}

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
    val slot=zip.text("wallpaperNum").ifBlank { detail.text("wallpaperNum","wallpaperNo") }.ifBlank { "1" }
    val display=zip.text("displayWallpaperSet").ifBlank { detail.text("displayWallpaperSet") }.ifBlank { "1" }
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
internal fun mediaWallpaperMainUrl(row:JsonObject):String =
    mediaWallpaperAreas(row).firstOrNull { it.text("type","areaType")=="2" }?.text("url","subjectUrl").orEmpty()
        .ifBlank { mediaWallpaperThumbnail(row) }
internal fun mediaWallpaperSpeedUrl(row:JsonObject):String =
    mediaWallpaperAreas(row).firstOrNull { it.text("type","areaType")=="1" }?.text("url","subjectUrl").orEmpty()
internal fun wallpaperTransferError(code: String): StringResource = when (code) {
    "permission_denied" -> Res.string.media_cwt_error_permission
    "auto_unavailable" -> Res.string.media_cwt_auto_unavailable
    "not_connected", "connection_failed", "route_missing", "route_lost" -> Res.string.media_cwt_error_connection
    "timeout" -> Res.string.media_cwt_error_timeout
    "result_unknown", "result_locked" -> Res.string.media_cwt_error_unknown
    "stale_navigation", "stale_session", "invalid_ticket" -> Res.string.media_cwt_error_stale
    "target_changed" -> Res.string.media_cwt_target_changed
    "download_failed" -> Res.string.media_cwt_error_download
    "internet_unavailable" -> Res.string.media_cwt_error_internet
    "preparation_failed" -> Res.string.media_cwt_error_build
    else -> Res.string.media_cwt_error_generic
}

/** A job being accepted only means it was queued. Wait for the same native ticket to finish. */
internal suspend fun AndroidMediaSession.waitWallpaper(spec: JsonObject, stage: String): JsonObject {
    val captured = checkNotNull(identity)
    val ticket = host.snapshot.value.wallpaper.text("ticket")
    val timeout = if (stage == "connect") 40_000L else 125_000L
    val result = withTimeoutOrNull(timeout) {
        while (true) {
            requireCurrent()
            if (!host.wallpaper(captured, "poll", spec)) return@withTimeoutOrNull mediaJson("error" to "invalid_ticket")
            requireCurrent()
            val status = host.snapshot.value.wallpaper
            if (ticket.isNotEmpty() && status.text("ticket") != ticket) return@withTimeoutOrNull mediaJson("error" to "invalid_ticket")
            if (status.text("error").isNotBlank() || status.text("status") in setOf("error", "rejected")) return@withTimeoutOrNull status
            if (status.text("busy") != "true" && when (stage) {
                    "prepare" -> status.text("packageReady") == "true"
                    "connect" -> status.text("status") == "ready" && status.text("connected") == "true"
                    "apply" -> status.text("status") == "done"
                    else -> error("Unknown wallpaper stage")
                }) return@withTimeoutOrNull status
            delay(200)
        }
        @Suppress("UNREACHABLE_CODE") JsonObject(emptyMap())
    }
    return result ?: mediaJson("error" to if (stage == "apply") "result_unknown" else "timeout")
}
internal suspend fun AndroidMediaSession.prepareWallpaper(spec:JsonObject,main:MediaAsset?=null,speed:MediaAsset?=null):Boolean {
    val captured=checkNotNull(identity);check(host.wallpaper(captured,"prepare",spec,main,speed))
    val ready = waitWallpaper(spec, "prepare")
    return ready.text("packageReady") == "true" && ready.text("error").isBlank()
}
internal suspend fun AndroidMediaSession.offerWallpaperSend(title:String,summary:String,spec:JsonObject,wallpaperId:String="",manual:Boolean=false,stillPrepared:()->Boolean={ true }) {
    val captured=checkNotNull(identity)
    offer(title,summary) {
        requireCurrent();check(stillPrepared()) { "WALLPAPER_PREPARATION_STALE" }
        if(spec.text("fileName")=="local-wallpaper.zip") check(host.wallpaper(captured,"confirm-preparation",spec))
        // A downloaded file says nothing about the Wi-Fi link. The native connect action first
        // verifies an existing route, then discovers the selected meter if it is not connected.
        if (!manual) {
            if (host.snapshot.value.wallpaper.text("autoAvailable") == "false") {
                feedback(Res.string.media_cwt_auto_unavailable)
                return@offer false
            }
            if (!host.wallpaper(captured, "connect", spec)) {
                feedback(Res.string.media_cwt_error_connection)
                return@offer false
            }
            val link = waitWallpaper(spec, "connect")
            if (link.text("error").isNotEmpty() || link.text("connected") != "true" || link.text("status") != "ready") {
                feedback(wallpaperTransferError(link.text("error")))
                return@offer false
            }
        }
        requireCurrent()
        check(stillPrepared()) { "WALLPAPER_PREPARATION_STALE" }
        check(host.wallpaper(captured,"apply",spec,manual=manual))
        val status=waitWallpaper(spec,"apply")
        val verified=status.text("status")=="done" && status.text("error").isBlank()
        if (!verified) {
            feedback(wallpaperTransferError(status.text("error")))
            return@offer false
        }
        if (wallpaperId.isBlank()) true else {
            // This continuation is covered by the same explicit send confirmation; no native cloud call.
            val use=ticket("wallpaper_use",body=androidMediaWallpaperUseBody(captured.vin,wallpaperId));val used=send(use)
            val record=used.obj().text("jobId","recordId","id").ifBlank { (used.data as? JsonPrimitive)?.content.orEmpty() }
            if(!mediaMutationAccepted(used) || !record.matches(Regex("[A-Za-z0-9_-]{1,128}"))) false else {
                val report=ticket("wallpaper_bt_report",body=androidMediaWallpaperReportBody(record,true));val reported=send(report)
                val back=read("vehicle_home")
                // 应用后必须回读云端列表：使用中标记只可能来自服务端；云端显式回答“没有自定义壁纸”时不能算成功。
                val list=read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"))
                mediaMutationAccepted(reported) && back.ok && list.ok && androidMediaWallpaperListInUse(list.data) != false &&
                    androidMediaWallpaperTargetInUse(list.data, wallpaperId) == true
            }
        }
    }
}
/** 新仪表（感应解锁 3.0 / C-link OS）专用：直接通过云端 useWallpaper + useWallpaperProgress 轮询下发，不走本地 P2P。 */
internal suspend fun AndroidMediaSession.offerWallpaperNetworkSend(
    title: String,
    summary: String,
    wallpaperId: String,
    onState: (InstallLoadState, Float, String) -> Unit = { _, _, _ -> },
) {
    val captured = checkNotNull(identity)
    offer(title, summary) {
        onState(InstallLoadState.Loading, 0.05f, "下发中…")
        requireCurrent()
        val use = ticket("wallpaper_use", body = androidMediaWallpaperUseBody(captured.vin, wallpaperId))
        val used = send(use)
        val record = used.obj().text("jobId", "recordId", "id").ifBlank { (used.data as? JsonPrimitive)?.content.orEmpty() }
        if (!mediaMutationAccepted(used) || !record.matches(Regex("[A-Za-z0-9_-]{1,128}"))) {
            onState(InstallLoadState.Failed, 0f, "下发失败，点击重试")
            return@offer false
        }
        var completed = false
        for (attempt in 0 until 60) {
            requireCurrent()
            val prog = read("wallpaper_progress", mapOf("recordId" to record))
            // 官方进度体未被抓包覆盖：同时接受 data.progress 与 data 直接为数字两种形态，未知就不猜测完成。
            val pct = prog.obj().text("progress", "percent", "rate").toIntOrNull()
                ?: (prog.data as? JsonPrimitive)?.takeIf { it.isString || it.intOrNull != null }?.content?.toIntOrNull()
                ?: -1
            if (prog.ok && pct >= 0) {
                val clamped = pct.coerceIn(0, 100)
                onState(InstallLoadState.Loading, (clamped / 100f).coerceIn(0.05f, 0.99f), "下发中 $clamped%")
            }
            if (prog.ok && pct >= 100) { completed = true; break }
            if (attempt < 59) delay(1_000)
        }
        val back = read("vehicle_home")
        // 云端下发完成后回读列表与详情：使用中标记只能来自服务端，云端显式回答“没有自定义壁纸”时视为未确认。
        val list = read("wallpaper_page", mapOf("pageNum" to "1", "pageSize" to "50"))
        read("wallpaper_detail", mapOf("wallpaperId" to wallpaperId))
        val targetUsing = androidMediaWallpaperTargetInUse(list.data, wallpaperId)
        val ok = completed && back.ok && targetUsing == true
        if (ok) onState(InstallLoadState.Idle, 1f, "已应用")
        else onState(InstallLoadState.Failed, 0f, "下发失败，点击重试")
        ok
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
private object AndroidMediaImageCache {
    private const val MAX_ENTRIES = 80
    private val map = LinkedHashMap<String, ImageBitmap>()
    fun get(url: String): ImageBitmap? {
        if (url.isBlank()) return null
        val hit = map.remove(url) ?: return null
        map[url] = hit
        return hit
    }
    fun put(url: String, bitmap: ImageBitmap) {
        if (url.isBlank()) return
        map.remove(url)
        map[url] = bitmap
        while (map.size > MAX_ENTRIES) {
            val oldest = map.entries.firstOrNull()?.key ?: break
            map.remove(oldest)
        }
    }
}

@Composable
internal fun AndroidMediaRemoteImage(session:AndroidMediaSession,url:String,label:String,modifier:Modifier=Modifier,contentScale:ContentScale=ContentScale.Fit) {
    key(session,url) {
        var image by remember(url) { mutableStateOf(AndroidMediaImageCache.get(url)) }
        var loading by remember(url) { mutableStateOf(image == null && url.isNotBlank()) }
        LaunchedEffect(url) {
            if (image != null || url.isBlank()) { loading = false; return@LaunchedEffect }
            loading = true
            try {
                val cloud = session.publicCloud ?: return@LaunchedEffect
                val safe = cloud.authorize(url) ?: return@LaunchedEffect
                val bytes = cloud.asset(safe, 8 * 1024 * 1024)
                session.requireCurrent()
                val decoded = session.host.decodeImage(bytes)
                if (decoded != null) {
                    AndroidMediaImageCache.put(url, decoded)
                    image = decoded
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            } finally {
                loading = false
            }
        }
        Box(
            modifier = modifier.background(COUITheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            val current = image
            if (current != null) {
                DashboardCardVisibility(visible = true, modifier = Modifier.fillMaxSize(), animateInitial = true) { active ->
                    if (active) Image(current, label, Modifier.fillMaxSize(), contentScale = contentScale)
                }
            } else if (loading) {
                CircularProgressIndicator(size = 20.dp)
            }
        }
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
