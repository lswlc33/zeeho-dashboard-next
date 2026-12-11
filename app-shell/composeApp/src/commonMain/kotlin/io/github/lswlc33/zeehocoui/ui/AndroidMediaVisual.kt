package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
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
        topBarBottomContent={ if(!editorOpen && selected==null) TabRowWithContour(tabs=listOf(stringResource(Res.string.media_cw_tab_mine),stringResource(Res.string.media_cw_tab_market)),selectedTabIndex=tab,onTabSelected={ tab=it },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(top=4.dp,bottom=10.dp)) },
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
                            AndroidMediaWallpaperGridTile(session,mediaWallpaperThumbnail(row),mediaName(row),onClick={ session.launch { selected=mediaDetail(read("wallpaper_detail",mapOf("wallpaperId" to mediaId(row))).data);preparedSpec=null } },modifier=Modifier.weight(1f),enabled=!session.busy) {
                                Text(row.text("reason"),style=COUITheme.textStyles.bodyXS,color=COUITheme.colorScheme.labelSecondary,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                        repeat(3-group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** All wallpaper tiles reserve the same bounds before image loading and for long metadata. */
internal object AndroidMediaWallpaperGridDefaults {
    val TileHeight=136.dp
    val PreviewHeight=72.dp
    val FooterHeight=TileHeight-PreviewHeight
}

@Composable
internal fun AndroidMediaWallpaperGridTile(
    session:AndroidMediaSession,
    url:String,
    title:String,
    onClick:()->Unit,
    modifier:Modifier=Modifier,
    enabled:Boolean=true,
    metadata:@Composable ColumnScope.()->Unit,
) {
    Card(modifier=modifier.height(AndroidMediaWallpaperGridDefaults.TileHeight),insideMargin=PaddingValues(0.dp),onClick=onClick.takeIf { enabled }) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val previewHeight=AndroidMediaWallpaperGridDefaults.PreviewHeight
                Box(Modifier.fillMaxWidth().height(previewHeight)
                    .clip(RoundedCornerShape(topStart=CardDefaults.CornerRadius,topEnd=CardDefaults.CornerRadius))) {
                    AndroidMediaRemoteImage(session,url,title,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                }
            }
            Column(Modifier.fillMaxWidth().height(AndroidMediaWallpaperGridDefaults.FooterHeight).padding(horizontal=8.dp,vertical=4.dp),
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

@Composable
internal fun AndroidMediaVehicleModelPage(state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    val home=androidMediaVehicleHome(state);val officialPic=androidMediaOfficialPic(home);val modelRaw=home.text("vehiclePic3dUrl").trim()
    val officialModel=modelRaw.takeIf { androidMediaUsableArtwork(it,model=true) }.orEmpty()
    var channel by remember { mutableStateOf(if(officialModel.isNotBlank()) 1 else 0) };var source by remember { mutableStateOf(0) }
    var rows by remember(session) { mutableStateOf<List<JsonObject>>(emptyList()) }
    LaunchedEffect(session) { session.host.loadAppearance(session.identity);channel=if(session.host.snapshot.value.artwork.channel3d) 1 else 0;source=when(session.host.snapshot.value.artwork.source) { "preset"->1;"custom"->2;else->0 } }
    LaunchedEffect(session,channel,source) { rows=emptyList();if(source==1) session.launch { rows=checkNotNull(publicCloud).modelList(channel==1) } }
    fun chooseOfficial(next:Int) { if(session.busy) return;channel=next;source=0;session.launch {
        if(MediaCapability.VehicleArtwork !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.saveArtwork(checkNotNull(identity),MediaArtworkChoice(channel3d=next==1)))
    } }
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
        item("channel") { PreferenceCategory(title=stringResource(Res.string.media_vm_style_title));TabRowWithContour(tabs=listOf(stringResource(Res.string.media_vm_style_pic),stringResource(Res.string.media_vm_style_3d)),selectedTabIndex=channel,onTabSelected=::chooseOfficial,modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp)) }
        item("kind") { PreferenceCategory(title=stringResource(Res.string.media_vm_source_title));TabRowWithContour(tabs=listOf(stringResource(Res.string.media_vm_source_official),stringResource(Res.string.media_vm_source_repo),stringResource(Res.string.media_vm_source_custom)),selectedTabIndex=source,onTabSelected={ if(!session.busy) { if(it==0) chooseOfficial(channel) else { source=it;if(it==2) session.launch { check(host.saveArtwork(checkNotNull(identity),MediaArtworkChoice(channel==1,"custom"))) } } } },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp)) }
        item("current") { AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_vm_repo_current),summary=snapshot.artwork.name.ifBlank { stringResource(Res.string.media_vm_source_official) }) } } }
        item("preview") { Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
            session.host.VehicleArtworkPreview(session.identity,Modifier.fillMaxWidth().height(220.dp)) { fallback ->
                Box(fallback) { Text(stringResource(Res.string.media_vm_no_image),modifier=Modifier.padding(16.dp)) }
            }
        } }
        if(source==1) {
            item("repo") { PreferenceCategory(title=stringResource(Res.string.media_vm_repo_title));if(rows.isEmpty()) AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_vm_repo_unavailable),onClick={ session.launch { rows=checkNotNull(publicCloud).modelList(channel==1) } }) } } }
            rows.forEach { row -> item("model:"+mediaId(row).ifBlank { row.text("file") }) { AndroidMediaCard { item { BasicComponent(title=mediaName(row).ifBlank { row.text("file") },enabled=!session.busy,onClick={ session.launch {
                if(MediaCapability.VehicleArtwork !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                val cloud=checkNotNull(publicCloud);var asset:MediaAsset?=null;var sourceUrl=""
                for(url in cloud.modelCandidates(row,channel==1)) { try { val bytes=cloud.asset(url,if(channel==1) 20*1024*1024 else 8*1024*1024);requireCurrent();asset=MediaAsset(row.text("file"),if(channel==1) "model/gltf-binary" else "image/jpeg",bytes);sourceUrl=url;break } catch(cancelled:CancellationException) { throw cancelled } catch(_:Exception) {} }
                val file=checkNotNull(asset);check(host.saveArtwork(checkNotNull(identity),MediaArtworkChoice(channel==1,"preset",mediaName(row),mediaId(row),row.text("file"),sourceUrl),file))
            } }) } } } }
        }
        if(source==2) item("custom") { PreferenceCategory(title=stringResource(Res.string.media_vm_custom_title));AndroidMediaCard { item { ArrowPreference(title=stringResource(Res.string.media_vm_custom_pick),summary=snapshot.artwork.name.ifBlank { stringResource(Res.string.media_vm_custom_none) },enabled=!session.busy,onClick={ session.launch {
            if(MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
            val asset=host.pick(if(channel==1) MediaAssetKind.Model else MediaAssetKind.Image) ?: return@launch;requireCurrent()
            check(host.saveArtwork(checkNotNull(identity),MediaArtworkChoice(channel==1,"custom",asset.name),asset))
        } }) } };AndroidMediaNote(stringResource(if(channel==1) Res.string.media_vm_custom_hint_3d else Res.string.media_vm_custom_hint_pic)) }
        item("note") { AndroidMediaNote(stringResource(Res.string.media_vm_note)) }
    }
}
