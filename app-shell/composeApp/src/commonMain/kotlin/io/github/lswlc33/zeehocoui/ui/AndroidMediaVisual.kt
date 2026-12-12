package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaWallpaperPage(state:AppState,onBack:()->Unit,onOpen:(String)->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    var tab by remember { mutableStateOf(0) };var editorOpen by remember { mutableStateOf(false) };var name by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<JsonObject?>(null) };var preparedSpec by remember { mutableStateOf<JsonObject?>(null) };var manual by remember { mutableStateOf(false) }
    val main=remember(session) { AndroidMediaLayerDraft { session.dismissReview() } };val speed=remember(session) { AndroidMediaLayerDraft { session.dismissReview() } }
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) };val canvas=mediaWallpaperCanvas(home,state)
    val rows=session.rows("wallpaper_page");val review=stringResource(Res.string.media_host_review);val writeNote=stringResource(Res.string.media_host_write_note)
    fun refresh() { session.launch { read("vehicle_home");read("vehicle_set_items");read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50")) } }
    LaunchedEffect(session) { if(state.vehicle!=null) refresh() }
    AndroidMediaFloatingPage(title=stringResource(if(editorOpen) Res.string.media_cw_new else Res.string.media_cw_title),modifier=modifier,
        onBack={ if(editorOpen) editorOpen=false else if(selected!=null) { selected=null;preparedSpec=null;session.host.cancel() } else onBack() },
        actions={ IconButton(onClick=::refresh,enabled=!session.busy) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cw_refresh)) };IconButton(onClick={ onOpen("wallpaper_experimental") }) { Icon(COUIIcons.UploadCloud,stringResource(Res.string.media_cw_exp_entry)) } },
        topBarBottomContent={ if(!editorOpen && selected==null) SegmentButton(items=listOf(stringResource(Res.string.media_cw_tab_mine),stringResource(Res.string.media_cw_tab_market)),selectedIndex=tab,onSelectedIndexChange={ tab=it },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(top=4.dp,bottom=10.dp)) },
        floatingToolbar={ if(!editorOpen && selected==null && tab==0) Box(Modifier.navigationBarsPadding()) { FloatingEditToolbar(visible=true,materialEffect=true) {
            FloatingEditToolbarItem(onClick={ session.launch { offerWrite(review,writeNote,"wallpaper_use",body=mediaJson("wallpaperId" to "0","vinNo" to state.selectedVin)) { sent -> val back=read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"));mediaMutationAccepted(sent) && back.ok && androidMediaRows(back.data).none { it.text("usingFlag","useFlag","isUse") in setOf("1","true") } } } },icon=COUIIcons.Reset,label=stringResource(Res.string.media_cw_restore_default),enabled=!session.busy && state.vehicle?.shared==false)
            FloatingEditToolbarItem(onClick={ editorOpen=true },icon=COUIIcons.Add,label=stringResource(Res.string.media_cw_new))
        } } },overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        when {
            editorOpen -> {
                item("name") { AndroidMediaCard { item { InputPreference(title=stringResource(Res.string.media_cw_name),value=name,onValueChange={ name=it.take(30);session.dismissReview() }) } } }
                item("canvas") { AndroidMediaNote(stringResource(Res.string.media_cw_area_hint));AndroidMediaNote(canvas?.let { it.width.toString()+" × "+it.height } ?: stringResource(Res.string.media_cwp_experimental_canvas_unknown)) }
                item("main") { AndroidMediaLayerEditor(session,main,Res.string.media_cw_main_area,canvas?.width ?: 0,canvas?.height ?: 0,false) }
                item("speed") { AndroidMediaLayerEditor(session,speed,Res.string.media_cw_speed_area,canvas?.speed?.pixelWidth ?: 0,canvas?.speed?.pixelHeight ?: 0,false) }
                item("align") { AndroidMediaAction(stringResource(Res.string.media_cwp_align_speed),{ speed.source=main.source;speed.zoom=main.zoom;speed.panX=main.panX;speed.panY=main.panY;speed.invalidate();session.dismissReview() },enabled=main.source!=null && !session.busy) }
                item("upload") { AndroidMediaAction(stringResource(Res.string.media_cw_upload_send),{ session.launch {
                    val dimensions=checkNotNull(canvas);val title=name.trim();require(title.isNotBlank())
                    val mainImage=checkNotNull(main.render(this,dimensions.width,dimensions.height,false));val speedImage=speed.render(this,dimensions.speed.pixelWidth,dimensions.speed.pixelHeight,false)
                    val files=listOf(AppFeatureUploadFile("files","wallpaper-main.jpg","image/jpeg",mainImage.bytes))+listOfNotNull(speedImage?.let { AppFeatureUploadFile("files","wallpaper-speed.jpg","image/jpeg",it.bytes) })
                    val held=uploadTicket("wallpaper_save",mapOf("wallpaperName" to title),files)
                    offer(review,title+"\n"+writeNote,listOf(held)) {
                        val accepted=send(held);val id=(accepted.data as? JsonPrimitive)?.content.orEmpty()
                        if(!accepted.ok || !id.matches(Regex("[0-9]+"))) false else {
                            val back=read("wallpaper_detail",mapOf("wallpaperId" to id));val detail=mediaDetail(back.data)
                            read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"));editorOpen=false;selected=detail
                            if(back.ok && mediaId(detail)==id && detail.text("state","auditState")!="1") feedback(Res.string.media_host_pending_audit)
                            back.ok && mediaId(detail)==id
                        }
                    }
                } },enabled=!session.busy && main.source!=null && canvas!=null && name.isNotBlank() && state.vehicle?.shared==false) }
            }
            selected!=null -> {
                val row=checkNotNull(selected)
                item("detail") { AndroidMediaCard {
                    item { AndroidMediaRemoteImage(session,mediaWallpaperThumbnail(row),mediaName(row),Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(CardDefaults.CornerRadius)),contentScale=ContentScale.Crop) }
                    item { BasicComponent(title=mediaName(row),summary=row.text("reason")) }
                } }
                item("prepare") { AndroidMediaAction(stringResource(Res.string.media_cwt_build),{ session.launch {
                    if(MediaCapability.WallpaperTransfer !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                    val latest=mediaDetail(read("wallpaper_detail",mapOf("wallpaperId" to mediaId(row))).data);val freshHome=read("vehicle_home").obj()
                    val spec=mediaWallpaperSpec(latest,freshHome,state.selectedVin);host.wallpaper(checkNotNull(identity),"cancel",spec)
                    check(prepareWallpaper(spec));preparedSpec=spec;selected=latest
                } },enabled=!session.busy) }
                item("connection") { AndroidMediaWallpaperConnection(session,home,manual,{ manual=it },preparedSpec) }
                item("send") { AndroidMediaAction(stringResource(Res.string.media_cwt_send),{ session.launch { offerWallpaperSend(review,mediaName(row)+"\n"+writeNote,checkNotNull(preparedSpec),mediaId(row),manual) } },enabled=!session.busy && preparedSpec!=null) }
                item("delete") { AndroidMediaAction(stringResource(Res.string.media_cm_delete),{ session.launch {
                    val id=mediaId(row);offerWrite(review,mediaName(row),"wallpaper_delete",mapOf("wallpaperId" to id)) { sent -> val back=read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"));val removed=mediaMutationAccepted(sent) && back.ok && androidMediaRows(back.data).none { mediaId(it)==id };if(removed) selected=null;removed }
                } },enabled=!session.busy && state.vehicle?.shared==false) }
                item("publish") { AndroidMediaWallpaperPublishAction(session,state,row,canvas) }
                item("log") { AndroidMediaNote(snapshot.wallpaper.text("error","stage","status")) }
            }
            tab==1 -> androidMediaWallpaperMarketItems(session,state,canvas)
            else -> {
                if(state.vehicle==null) item("missing") { AndroidMediaCard { item { BasicComponent(summary=stringResource(Res.string.media_cw_no_vehicle)) } } }
                item("grid_head") { AndroidMediaNote(stringResource(Res.string.media_cw_count,rows.size)) }
                if(rows.isEmpty()) item("empty") { AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_cw_empty),onClick=::refresh) } } }
                items(count=(rows.size+2)/3,key={ rowIndex -> "wall-grid:"+mediaId(rows[rowIndex*3]) },contentType={ "wallpaper-grid-row" }) { rowIndex ->
                    val group=rows.subList(rowIndex*3,minOf(rowIndex*3+3,rows.size))
                    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        group.forEach { row ->
                            AndroidMediaWallpaperGridTile(session,mediaWallpaperThumbnail(row),mediaName(row),onClick={ session.launch { selected=mediaDetail(read("wallpaper_detail",mapOf("wallpaperId" to mediaId(row))).data);preparedSpec=null } },modifier=Modifier.weight(1f),enabled=!session.busy)
                        }
                        repeat(3-group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** Wallpaper tiles keep the preview ratio while sizing their text area to its content. */
internal object AndroidMediaWallpaperGridDefaults {
    val PreviewHeight=72.dp
    val MineFooterHeight=32.dp
    val MarketFooterHeight=48.dp
}

@Composable
internal fun AndroidMediaWallpaperGridTile(
    session:AndroidMediaSession,
    url:String,
    title:String,
    onClick:()->Unit,
    modifier:Modifier=Modifier,
    enabled:Boolean=true,
    footerHeight: androidx.compose.ui.unit.Dp = AndroidMediaWallpaperGridDefaults.MineFooterHeight,
    metadata:@Composable ColumnScope.()->Unit = {},
) {
    Card(modifier=modifier.height(AndroidMediaWallpaperGridDefaults.PreviewHeight+footerHeight),insideMargin=PaddingValues(0.dp),onClick=onClick.takeIf { enabled }) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val previewHeight=AndroidMediaWallpaperGridDefaults.PreviewHeight
                Box(Modifier.fillMaxWidth().height(previewHeight)
                    .clip(RoundedCornerShape(topStart=CardDefaults.CornerRadius,topEnd=CardDefaults.CornerRadius))) {
                    AndroidMediaRemoteImage(session,url,title,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                }
            }
            Column(Modifier.fillMaxWidth().height(footerHeight).padding(horizontal=8.dp,vertical=4.dp),
                verticalArrangement=Arrangement.spacedBy(2.dp,Alignment.CenterVertically)) {
                Text(title.ifBlank { stringResource(Res.string.media_cw_unnamed) },modifier=Modifier.fillMaxWidth().height(20.dp),style=COUITheme.textStyles.bodyS,maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)
                Column(Modifier.fillMaxWidth().heightIn(max=30.dp),verticalArrangement=Arrangement.Center) { metadata() }
            }
        }
    }
}

@Composable
internal fun AndroidMediaWallpaperLayer(title:StringResource,@Suppress("UNUSED_PARAMETER") choose:StringResource,onChoose:()->Unit) {
    AndroidMediaCard { item { ArrowPreference(title=stringResource(title),summary=stringResource(Res.string.media_cwp_choose_crop),onClick=onChoose) } }
}

@Composable
internal fun AndroidMediaWallpaperConnection(session:AndroidMediaSession,home:JsonObject,manual:Boolean,onManual:(Boolean)->Unit,prepared:JsonObject?=null) {
    val snapshot by session.host.snapshot.collectAsState()
    val id=session.identity
    AndroidMediaCard {
        item { SegmentButton(items=listOf(stringResource(Res.string.media_cwt_auto),stringResource(Res.string.media_cwt_manual)),selectedIndex=if(manual) 1 else 0,onSelectedIndexChange={ onManual(it==1) },modifier=Modifier.fillMaxWidth().padding(16.dp)) }
        if(manual) {
            item { BasicComponent(title=stringResource(Res.string.media_cwt_ssid),summary=snapshot.wallpaper.text("ssid","wifiSsid")) }
            item { BasicComponent(title=stringResource(Res.string.media_cwt_password),summary=snapshot.wallpaper.text("password")) }
            item { BasicComponent(title=stringResource(Res.string.media_cwt_wifi_settings),onClick={ session.launch { check(host.wallpaper(checkNotNull(identity),"wifi-settings",prepared ?: mediaWallpaperConnection(home,checkNotNull(id).vin))) } }) }
        } else item { BasicComponent(title=stringResource(Res.string.media_cwt_connect_now),enabled=!session.busy,onClick={ session.launch { check(host.wallpaper(checkNotNull(identity),"connect",prepared ?: mediaWallpaperConnection(home,checkNotNull(id).vin))) } }) }
    }
}

@Composable
internal fun AndroidMediaWallpaperExperimentalPage(state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    val preparation=remember(session) { AndroidMediaWallpaperPreparation() }
    fun invalidatePrepared() { preparation.invalidate();session.dismissReview();session.host.discardWallpaperPreparation() }
    val main=remember(session) { AndroidMediaLayerDraft { invalidatePrepared() } }
    val speed=remember(session) { AndroidMediaLayerDraft { invalidatePrepared() } }
    var manual by remember(session) { mutableStateOf(false) }
    val prepared=preparation.prepared
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) };val canvas=mediaWallpaperCanvas(home,state,true)
    val review=stringResource(Res.string.media_host_review);val note=stringResource(Res.string.media_host_write_note)
    fun refresh() { if(!session.busy) { invalidatePrepared();session.launch { read("vehicle_home") } } }
    LaunchedEffect(session,home,canvas) { invalidatePrepared() }
    LaunchedEffect(session) { if(state.vehicle!=null) refresh() }
    CouiPage(title=stringResource(Res.string.media_cw_exp_title),modifier=modifier,onBack=onBack,
        actions={ IconButton(onClick=::refresh) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cw_exp_refresh)) } },overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        item("canvas") { AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_cwp_canvas),summary=canvas?.let { it.width.toString()+" × "+it.height } ?: stringResource(Res.string.media_cwp_experimental_canvas_unknown)) } } }
        item("main") { AndroidMediaLayerEditor(session,main,Res.string.media_cw_main_area,canvas?.width ?: 0,canvas?.height ?: 0,true) }
        item("speed") { AndroidMediaLayerEditor(session,speed,Res.string.media_cw_speed_area,canvas?.speed?.pixelWidth ?: 0,canvas?.speed?.pixelHeight ?: 0,true) }
        item("align_speed") { AndroidMediaAction(stringResource(Res.string.media_cwp_align_speed),{ speed.source=main.source;speed.zoom=main.zoom;speed.panX=main.panX;speed.panY=main.panY;speed.invalidate() },enabled=main.source!=null && !session.busy) }
        item("package") { PreferenceCategory(title=stringResource(Res.string.media_cwt_step_prepare));AndroidMediaAction(stringResource(Res.string.media_cwt_build),{ session.launch {
            if(MediaCapability.WallpaperTransfer !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
            invalidatePrepared();val preparedRevision=preparation.revision
            val size=checkNotNull(canvas);val a=main.render(this,size.width,size.height,true);val b=speed.render(this,size.speed.pixelWidth,size.speed.pixelHeight,true)
            val spec=mediaWallpaperLocalSpec(home,state.selectedVin,a,b);host.wallpaper(checkNotNull(identity),"cancel",spec)
            check(prepareWallpaper(spec,a,b));check(preparation.complete(preparedRevision,spec))
        } },enabled=!session.busy && canvas!=null && (main.source!=null || speed.source!=null)) }
        item("vehicle_connection") { PreferenceCategory(title=stringResource(Res.string.media_cwt_step_connect));AndroidMediaWallpaperConnection(session,home,manual,{ manual=it;session.dismissReview() },prepared?.spec) }
        item("send") { PreferenceCategory(title=stringResource(Res.string.media_cwt_step_send));AndroidMediaAction(stringResource(Res.string.media_cwt_send),{ session.launch { val held=checkNotNull(preparation.prepared);offerWallpaperSend(review,note,held.spec,manual=manual,stillPrepared={ preparation.current(held) }) } },enabled=!session.busy && prepared!=null) }
        item("transfer_log") { AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_cwt_log),summary=snapshot.wallpaper.text("error","stage","status").ifBlank { stringResource(Res.string.media_cwt_log_empty) }) } } }
    }
}

@Composable
internal fun AndroidMediaHomeWallpaperPage(onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    var config by remember(session) { mutableStateOf(MediaHomeAppearance()) }
    LaunchedEffect(session) { session.host.loadAppearance(session.identity);config=session.host.snapshot.value.home }
    fun save(value:MediaHomeAppearance,image:MediaAsset?=null,remove:Boolean=false) { session.launch {
        if(MediaCapability.HomeWallpaper !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.saveHomeAppearance(value,image,remove));requireCurrent();config=host.snapshot.value.home
    } }
    CouiPage(title=stringResource(Res.string.media_app_custom_wallpaper_title),modifier=modifier,onBack=onBack,overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        item("home_wallpaper_controls") { AndroidMediaCard {
            item { SwitchPreference(title=stringResource(Res.string.media_home_wallpaper_enabled),summary=stringResource(Res.string.media_home_wallpaper_enabled_summary),checked=config.enabled,enabled=!session.busy,onCheckedChange={ val next=config.copy(enabled=it);config=next;save(next) }) }
            item { ArrowPreference(title=stringResource(Res.string.media_home_wallpaper_choose),summary=config.imageName.ifBlank { stringResource(Res.string.media_home_wallpaper_no_image) },enabled=config.enabled && !session.busy,onClick={ session.launch {
                if(MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                val picked=host.pick(MediaAssetKind.Image) ?: return@launch;requireCurrent();if(!config.enabled) return@launch
                check(host.saveHomeAppearance(config,picked));config=host.snapshot.value.home
            } }) }
            item { SliderPreference(title=stringResource(Res.string.media_home_wallpaper_alpha),value=config.alpha,enabled=config.enabled && !session.busy,valueRange=0f..1f,
                onValueChange={ value -> config=config.copy(alpha=value) },onValueChangeFinished={ save(config) }) }
            item { SwitchPreference(title=stringResource(Res.string.media_home_wallpaper_blur),summary=stringResource(Res.string.media_home_wallpaper_blur_summary),checked=config.blur,enabled=config.enabled && !session.busy,onCheckedChange={ val next=config.copy(blur=it);config=next;save(next) }) }
            if(config.imageName.isNotBlank()) item { BasicComponent(title=stringResource(Res.string.media_host_remove),enabled=!session.busy,onClick={ save(config.copy(enabled=false),remove=true) }) }
        } }
        snapshot.homeImage?.let { image -> item("preview") { Image(image,stringResource(Res.string.media_app_custom_wallpaper_title),Modifier.fillMaxWidth().heightIn(max=300.dp).padding(horizontal=16.dp),contentScale=ContentScale.Fit) } }
    }
}

internal fun isPaintableVehicle3dModel(
    artwork: MediaArtworkChoice,
    officialModelUrl: String,
    repoRows: List<JsonObject> = emptyList(),
): Boolean {
    if (!artwork.channel3d) return false
    return when (artwork.source) {
        "default", "" -> officialModelUrl.isNotBlank()
        "preset" -> {
            val matched = repoRows.firstOrNull { row ->
                val rid = mediaId(row)
                val rfile = row.text("file")
                (artwork.id.isNotBlank() && rid == artwork.id) || (artwork.file.isNotBlank() && rfile == artwork.file)
            }
            if (matched != null) {
                val note = matched.text("note")
                if (note.contains("第三方")) return false
                val origin = matched.text("origin")
                if (origin.contains("zeehoev.com", ignoreCase = true)) return true
            }
            val key = (artwork.id + " " + artwork.file + " " + artwork.name).lowercase()
            if (key.contains("gugugaga") || key.contains("fumo") || key.contains("玩偶") || key.contains("企鹅") || key.contains("第三方")) {
                return false
            }
            artwork.url.contains("zeehoev.com", ignoreCase = true) ||
                Regex("\\b(ae|cy|ez|zh)[0-9]").containsMatchIn(key) ||
                key.startsWith("ae") || key.startsWith("zh")
        }
        else -> false
    }
}

@Composable
internal fun AndroidMediaVehicleModelPage(state:AppState,onBack:()->Unit,onOpen:(String)->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    val home=androidMediaVehicleHome(state);val officialPic=androidMediaOfficialPic(home);val modelRaw=home.text("vehiclePic3dUrl").trim()
    val officialModel=modelRaw.takeIf { androidMediaUsableArtwork(it,model=true) }.orEmpty()
    var channel by remember { mutableStateOf(if(officialModel.isNotBlank()) 1 else 0) };var source by remember { mutableStateOf(0) }
    var rows by remember(session) { mutableStateOf<List<JsonObject>>(emptyList()) }
    var repoLoading by remember(session) { mutableStateOf(false) }
    var repoError by remember(session) { mutableStateOf(false) }
    var downloadingKey by remember(session) { mutableStateOf("") }
    var downloadingName by remember(session) { mutableStateOf("") }
    var downloadProgress by remember(session) { mutableStateOf<Float?>(null) }

    fun loadRepo(for3d: Boolean) {
        repoLoading = true
        repoError = false
        rows = emptyList()
        session.launch {
            try {
                rows = checkNotNull(publicCloud).modelList(for3d)
                repoError = rows.isEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                repoError = true
            } finally {
                repoLoading = false
            }
        }
    }

    LaunchedEffect(session) {
        session.host.loadAppearance(session.identity)
        val art = session.host.snapshot.value.artwork
        channel = if (art.channel3d) 1 else 0
        source = when (art.source) { "preset" -> 1; "custom" -> 2; else -> 0 }
    }
    LaunchedEffect(session, channel, source) {
        if (source == 1) {
            loadRepo(channel == 1)
        } else {
            repoLoading = false
            repoError = false
        }
    }

    fun chooseOfficial(next: Int) {
        if (session.busy) return
        channel = next
        source = 0
        session.launch {
            if (MediaCapability.VehicleArtwork !in host.capabilities) {
                feedback(Res.string.media_host_native_unsupported)
                return@launch
            }
            val currentArt = host.snapshot.value.artwork
            check(
                host.saveArtwork(
                    checkNotNull(identity),
                    MediaArtworkChoice(
                        channel3d = next == 1,
                        paintColor = if (next == 1) currentArt.paintColor else "",
                        paintFinish = if (next == 1) currentArt.paintFinish else "gloss",
                    ),
                )
            )
        }
    }

    val canPaint = isPaintableVehicle3dModel(snapshot.artwork, officialModel, rows)

    CouiPage(title=stringResource(Res.string.media_vm_title),subtitle=stringResource(Res.string.media_vm_subtitle),modifier=modifier,onBack=onBack,
        overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        if(state.vehicle==null) item("no_vehicle") { AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_vm_no_vehicle),summary=stringResource(Res.string.media_vm_no_vehicle_hint)) } } }
        item("official") { PreferenceCategory(title=stringResource(Res.string.media_vm_official));AndroidMediaCard {
            item { BasicComponent(title=stringResource(Res.string.media_vm_official_type),summary=androidMediaOfficialType(home).ifBlank { stringResource(Res.string.media_vm_type_unknown) }) }
            item { BasicComponent(title=stringResource(Res.string.media_vm_style_pic),summary=stringResource(if(officialPic.isNotBlank()) Res.string.media_vm_support else Res.string.media_vm_missing)) }
            item { BasicComponent(title=stringResource(Res.string.media_vm_style_3d),summary=stringResource(when { officialModel.isNotBlank()->Res.string.media_vm_support;modelRaw.isNotBlank()->Res.string.media_vm_missing_bad_url;else->Res.string.media_vm_missing })) }
        }
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                TextButton(text=stringResource(Res.string.media_vm_copy_info),onClick={ session.launch { host.copyText(androidMediaOfficialType(home)+"\n"+officialPic+"\n"+officialModel) } },modifier=Modifier.weight(1f),minWidth=0.dp)
                TextButton(text=stringResource(Res.string.media_vm_feedback),onClick={ session.launch { host.openArtworkFeedback() } },modifier=Modifier.weight(1f),minWidth=0.dp)
            }
        }
        item("channel") { PreferenceCategory(title=stringResource(Res.string.media_vm_style_title));SegmentButton(items=listOf(stringResource(Res.string.media_vm_style_pic),stringResource(Res.string.media_vm_style_3d)),selectedIndex=channel,onSelectedIndexChange=::chooseOfficial,modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp)) }
        item("kind") { PreferenceCategory(title=stringResource(Res.string.media_vm_source_title));SegmentButton(items=listOf(stringResource(Res.string.media_vm_source_official),stringResource(Res.string.media_vm_source_repo),stringResource(Res.string.media_vm_source_custom)),selectedIndex=source,onSelectedIndexChange={ if(!session.busy) { if(it==0) chooseOfficial(channel) else { source=it;if(it==2) session.launch { check(host.saveArtwork(checkNotNull(identity),MediaArtworkChoice(channel==1,"custom"))) } } } },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp)) }
        item("current") { AndroidMediaCard {
            item { BasicComponent(title=stringResource(Res.string.media_vm_repo_current),summary=snapshot.artwork.name.ifBlank { stringResource(Res.string.media_vm_source_official) }) }
            if (canPaint) {
                item {
                    val paintHex = snapshot.artwork.paintColor
                    val parsedColor = parsePaintHexColor(paintHex)
                    ArrowPreference(
                        title = stringResource(Res.string.media_vm_paint_entry),
                        summary = stringResource(Res.string.media_vm_paint_entry_hint),
                        endActions = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (parsedColor != null) {
                                    Box(
                                        Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(parsedColor)
                                            .border(1.dp, COUITheme.colorScheme.divider, CircleShape)
                                    )
                                }
                                Text(
                                    text = if (paintHex.isNotBlank()) paintHex.uppercase() else stringResource(Res.string.media_vm_paint_original),
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelTertiary,
                                )
                            }
                        },
                        onClick = { onOpen("vehicle_model_paint") },
                    )
                }
            }
        } }
        item("preview") { Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
            session.host.VehicleArtworkPreview(session.identity,Modifier.fillMaxWidth().height(220.dp)) { fallback ->
                Box(fallback) { Text(stringResource(Res.string.media_vm_no_image),modifier=Modifier.padding(16.dp)) }
            }
        } }
        if (downloadingKey.isNotEmpty()) {
            item("download-progress") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val pct = downloadProgress?.let { (it * 100f).roundToInt().coerceIn(0, 100) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(size = 18.dp)
                            Text(
                                text = if (pct != null) stringResource(Res.string.media_vm_downloading_pct, downloadingName, pct)
                                else stringResource(Res.string.media_vm_downloading, downloadingName),
                                style = COUITheme.textStyles.bodyM,
                                color = COUITheme.colorScheme.labelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (downloadProgress != null) {
                            LinearProgressIndicator(
                                progress = downloadProgress!!.coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        if(source==1) {
            item("repo-header") { PreferenceCategory(title=stringResource(Res.string.media_vm_repo_title)) }
            if (repoLoading) {
                item("repo-loading") {
                    AndroidMediaCard {
                        item {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CircularProgressIndicator(size = 20.dp)
                                Text(
                                    text = stringResource(Res.string.media_vm_repo_loading),
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelSecondary,
                                )
                            }
                        }
                    }
                }
            } else if (rows.isEmpty() || repoError) {
                item("repo-empty") {
                    AndroidMediaCard {
                        item {
                            BasicComponent(
                                title = stringResource(Res.string.media_vm_repo_unavailable),
                                onClick = { if (!session.busy) loadRepo(channel == 1) },
                            )
                        }
                    }
                }
            } else {
                item("repo-list") {
                    AndroidMediaCard {
                        rows.forEach { row ->
                            val rowId = mediaId(row)
                            val rowFile = row.text("file")
                            val rowKey = rowId.ifBlank { rowFile }
                            val rowTitle = mediaName(row).ifBlank { rowFile }
                            val rowSize = row.number("size")?.toLong()?.takeIf { it > 0L }
                            val sizeLabel = rowSize?.let { bytes ->
                                val mb = ((bytes / (1024.0 * 1024.0)) * 10.0).roundToInt() / 10.0
                                mb.toString() + " MB"
                            }
                            val rowSummary = listOfNotNull(
                                row.text("note").takeIf { it.isNotBlank() },
                                sizeLabel,
                            ).joinToString(" · ").takeIf { it.isNotBlank() }

                            val isSelected = snapshot.artwork.channel3d == (channel == 1) &&
                                snapshot.artwork.source == "preset" &&
                                ((rowId.isNotBlank() && snapshot.artwork.id == rowId) ||
                                    (rowFile.isNotBlank() && snapshot.artwork.file == rowFile))
                            val isDownloading = downloadingKey == rowKey

                            val selectRow = {
                                if (!session.busy) {
                                    downloadingKey = rowKey
                                    downloadingName = rowTitle
                                    downloadProgress = 0f
                                    session.launch {
                                        try {
                                            if (MediaCapability.VehicleArtwork !in host.capabilities) {
                                                feedback(Res.string.media_host_native_unsupported)
                                                return@launch
                                            }
                                            val cloud = checkNotNull(publicCloud)
                                            var asset: MediaAsset? = null
                                            var sourceUrl = ""
                                            for (url in cloud.modelCandidates(row, channel == 1)) {
                                                try {
                                                    val bytes = cloud.asset(
                                                        url,
                                                        if (channel == 1) 20 * 1024 * 1024 else 8 * 1024 * 1024,
                                                        fallbackTotal = rowSize,
                                                    ) { downloaded, total ->
                                                        downloadProgress = if (total != null && total > 0L) {
                                                            (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                                        } else null
                                                    }
                                                    requireCurrent()
                                                    asset = MediaAsset(rowFile, if (channel == 1) "model/gltf-binary" else "image/jpeg", bytes)
                                                    sourceUrl = url
                                                    break
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    downloadProgress = 0f
                                                }
                                            }
                                            val file = checkNotNull(asset)
                                            val nextChoice = MediaArtworkChoice(
                                                channel3d = channel == 1,
                                                source = "preset",
                                                name = rowTitle,
                                                id = rowId,
                                                file = rowFile,
                                                url = sourceUrl,
                                            )
                                            check(host.saveArtwork(checkNotNull(identity), nextChoice, file))
                                        } finally {
                                            downloadingKey = ""
                                            downloadingName = ""
                                            downloadProgress = null
                                        }
                                    }
                                }
                            }

                            item {
                                BasicComponent(
                                    title = rowTitle,
                                    summary = rowSummary,
                                    enabled = !session.busy,
                                    endActions = {
                                        if (isDownloading) {
                                            val pct = downloadProgress?.let { (it * 100f).roundToInt().coerceIn(0, 100) }
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                if (pct != null) {
                                                    Text(pct.toString() + "%", style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.primary)
                                                }
                                                CircularProgressIndicator(size = 18.dp)
                                            }
                                        } else {
                                            RadioButton(
                                                selected = isSelected,
                                                enabled = !session.busy,
                                                onClick = selectRow,
                                            )
                                        }
                                    },
                                    onClick = selectRow,
                                )
                            }
                        }
                    }
                }
            }
        }
        if(source==2) item("custom") { PreferenceCategory(title=stringResource(Res.string.media_vm_custom_title));AndroidMediaCard { item { ArrowPreference(title=stringResource(Res.string.media_vm_custom_pick),summary=snapshot.artwork.name.ifBlank { stringResource(Res.string.media_vm_custom_none) },enabled=!session.busy,onClick={ session.launch {
            if(MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
            val asset=host.pick(if(channel==1) MediaAssetKind.Model else MediaAssetKind.Image) ?: return@launch;requireCurrent()
            check(host.saveArtwork(checkNotNull(identity),MediaArtworkChoice(channel==1,"custom",asset.name),asset))
        } }) } };AndroidMediaNote(stringResource(if(channel==1) Res.string.media_vm_custom_hint_3d else Res.string.media_vm_custom_hint_pic)) }
        item("note") { AndroidMediaNote(stringResource(Res.string.media_vm_note)) }
    }
}

private data class VehiclePaintPreset(val label: String, val hex: String)

private val vehiclePaintPresets = listOf(
    VehiclePaintPreset("原厂", ""),
    VehiclePaintPreset("烈焰红", "#D93025"),
    VehiclePaintPreset("星际蓝", "#1A73E8"),
    VehiclePaintPreset("极光青", "#00ACC1"),
    VehiclePaintPreset("薄荷绿", "#2E9E6B"),
    VehiclePaintPreset("竞速黄", "#F4B400"),
    VehiclePaintPreset("落日橙", "#F57C00"),
    VehiclePaintPreset("樱花粉", "#E86C9A"),
    VehiclePaintPreset("电光紫", "#7E57C2"),
    VehiclePaintPreset("珍珠白", "#F2F4F7"),
    VehiclePaintPreset("水泥灰", "#7A848E"),
    VehiclePaintPreset("暗夜黑", "#1E2228"),
)

private fun parsePaintHexColor(hex: String): Color? {
    val clean = hex.trim().removePrefix("#")
    if (clean.length != 6) return null
    val rgb = clean.toLongOrNull(16) ?: return null
    return Color((0xFF000000L or rgb).toInt())
}

private fun hslToHex(h: Float, s: Float, l: Float): String {
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    fun ch(v: Float) = ((v + m) * 255f).roundToInt().coerceIn(0, 255).toString(16).padStart(2, '0').uppercase()
    return "#" + ch(r1) + ch(g1) + ch(b1)
}

private fun hexToHsl(hex: String): Triple<Float, Float, Float> {
    val clean = hex.trim().removePrefix("#")
    if (clean.length != 6) return Triple(210f, 0.8f, 0.5f)
    val r = (clean.substring(0, 2).toIntOrNull(16) ?: 26) / 255f
    val g = (clean.substring(2, 4).toIntOrNull(16) ?: 115) / 255f
    val b = (clean.substring(4, 6).toIntOrNull(16) ?: 232) / 255f
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val d = maxC - minC
    val l = (maxC + minC) / 2f
    val s = if (d == 0f) 0f else d / (1f - abs(2f * l - 1f))
    val h = when {
        d == 0f -> 0f
        maxC == r -> 60f * (((g - b) / d) % 6f)
        maxC == g -> 60f * (((b - r) / d) + 2f)
        else -> 60f * (((r - g) / d) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    return Triple(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
}

@Composable
internal fun AndroidMediaVehicleModelPaintPage(state: AppState, onBack: () -> Unit, modifier: Modifier) {
    val session = rememberAndroidMediaSession()
    val snapshot by session.host.snapshot.collectAsState()
    val home = androidMediaVehicleHome(state)
    val officialModel = home.text("vehiclePic3dUrl").trim().takeIf { androidMediaUsableArtwork(it, model = true) }.orEmpty()

    var draftColor by remember(session) { mutableStateOf("") }
    var draftFinish by remember(session) { mutableStateOf("gloss") }
    var hue by remember(session) { mutableStateOf(210f) }
    var sat by remember(session) { mutableStateOf(0.8f) }
    var light by remember(session) { mutableStateOf(0.5f) }
    var initialized by remember(session) { mutableStateOf(false) }

    LaunchedEffect(session) {
        session.host.loadAppearance(session.identity)
        val art = session.host.snapshot.value.artwork
        draftColor = art.paintColor
        draftFinish = art.paintFinish.ifBlank { "gloss" }
        if (art.paintColor.isNotBlank()) {
            val (h, s, l) = hexToHsl(art.paintColor)
            hue = h; sat = s; light = l
        }
        initialized = true
    }

    val canPaint = isPaintableVehicle3dModel(snapshot.artwork, officialModel)
    val finishValues = listOf("gloss", "matte", "metallic")
    val finishLabels = listOf(
        stringResource(Res.string.media_vm_paint_finish_gloss),
        stringResource(Res.string.media_vm_paint_finish_matte),
        stringResource(Res.string.media_vm_paint_finish_metallic),
    )

    fun savePaint(color: String, finish: String) {
        if (session.busy || !canPaint) return
        session.launch {
            if (MediaCapability.VehicleArtwork !in host.capabilities) {
                feedback(Res.string.media_host_native_unsupported)
                return@launch
            }
            val current = host.snapshot.value.artwork
            val updated = current.copy(paintColor = color, paintFinish = finish)
            check(host.saveArtwork(checkNotNull(identity), updated, null))
            feedback(Res.string.media_vm_paint_saved)
        }
    }

    CouiPage(
        title = stringResource(Res.string.media_vm_paint_title),
        subtitle = stringResource(Res.string.media_vm_paint_subtitle),
        modifier = modifier,
        onBack = onBack,
        overlays = { AndroidMediaSessionOverlays(session) },
        snackbarHostState = session.snackbar,
    ) {
        if (initialized && !canPaint) {
            item("paint-unavailable") {
                AndroidMediaCard {
                    item { BasicComponent(title = stringResource(Res.string.media_vm_paint_unavailable)) }
                }
            }
            return@CouiPage
        }

        item("paint-preview") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                session.host.VehicleArtworkPreview(
                    identity = session.identity,
                    modifier = Modifier.fillMaxWidth().height(260.dp),
                    paintColorOverride = draftColor,
                    paintFinishOverride = draftFinish,
                ) { fallback ->
                    Box(fallback) { Text(stringResource(Res.string.media_vm_no_image), modifier = Modifier.padding(16.dp)) }
                }
            }
        }

        item("paint-presets-title") { PreferenceCategory(title = stringResource(Res.string.media_vm_paint_presets)) }
        item("paint-presets") {
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    vehiclePaintPresets.chunked(4).forEach { rowPresets ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            rowPresets.forEach { preset ->
                                val selected = draftColor.equals(preset.hex, ignoreCase = true)
                                val swatch = parsePaintHexColor(preset.hex)
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(enabled = !session.busy) {
                                            draftColor = preset.hex
                                            if (preset.hex.isNotBlank()) {
                                                val (h, s, l) = hexToHsl(preset.hex)
                                                hue = h; sat = s; light = l
                                            }
                                        }
                                        .padding(vertical = 6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(swatch ?: COUITheme.colorScheme.surface)
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) COUITheme.colorScheme.primary else COUITheme.colorScheme.divider,
                                                shape = CircleShape,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (swatch == null) {
                                            Text("原", style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary)
                                        }
                                    }
                                    Text(
                                        text = preset.label,
                                        style = COUITheme.textStyles.bodyXS,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelSecondary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item("paint-custom-title") { PreferenceCategory(title = stringResource(Res.string.media_vm_paint_custom)) }
        item("paint-custom") {
            AndroidMediaCard {
                item {
                    val previewColor = parsePaintHexColor(draftColor)
                    BasicComponent(
                        title = stringResource(Res.string.media_vm_paint_custom),
                        endActions = {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (previewColor != null) {
                                    Box(
                                        Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(previewColor)
                                            .border(1.dp, COUITheme.colorScheme.divider, CircleShape)
                                    )
                                }
                                Text(
                                    text = draftColor.ifBlank { stringResource(Res.string.media_vm_paint_original) },
                                    style = COUITheme.textStyles.bodyM,
                                    color = COUITheme.colorScheme.labelSecondary,
                                )
                            }
                        },
                    )
                }
                item {
                    SliderPreference(
                        value = hue,
                        onValueChange = {
                            hue = it
                            draftColor = hslToHex(hue, sat, light)
                        },
                        title = stringResource(Res.string.media_vm_paint_hue),
                        valueText = hue.roundToInt().toString() + "°",
                        valueRange = 0f..360f,
                        enabled = !session.busy,
                    )
                }
                item {
                    SliderPreference(
                        value = sat,
                        onValueChange = {
                            sat = it
                            draftColor = hslToHex(hue, sat, light)
                        },
                        title = stringResource(Res.string.media_vm_paint_sat),
                        valueText = (sat * 100f).roundToInt().toString() + "%",
                        valueRange = 0f..1f,
                        enabled = !session.busy,
                    )
                }
                item {
                    SliderPreference(
                        value = light,
                        onValueChange = {
                            light = it
                            draftColor = hslToHex(hue, sat, light)
                        },
                        title = stringResource(Res.string.media_vm_paint_light),
                        valueText = (light * 100f).roundToInt().toString() + "%",
                        valueRange = 0.08f..0.95f,
                        enabled = !session.busy,
                    )
                }
            }
        }

        item("paint-finish-title") { PreferenceCategory(title = stringResource(Res.string.media_vm_paint_finish)) }
        item("paint-finish") {
            SegmentButton(
                items = finishLabels,
                selectedIndex = finishValues.indexOf(draftFinish).coerceAtLeast(0),
                onSelectedIndexChange = { idx -> if (!session.busy) draftFinish = finishValues[idx] },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            )
        }

        item("paint-actions") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        draftColor = ""
                        draftFinish = "gloss"
                        savePaint("", "gloss")
                    },
                    enabled = !session.busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(Res.string.media_vm_paint_reset))
                }
                Button(
                    onClick = { savePaint(draftColor, draftFinish) },
                    enabled = !session.busy,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(Res.string.media_vm_paint_save))
                }
            }
        }
    }
}
