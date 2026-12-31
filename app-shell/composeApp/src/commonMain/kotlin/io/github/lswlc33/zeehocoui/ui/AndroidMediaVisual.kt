package io.github.lswlc33.zeehocoui.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
import io.github.lswlc33.zeehocoui.ui.DashboardCard as Card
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
    val session=rememberAndroidMediaSession()
    var tab by remember { mutableStateOf(0) }
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) };val canvas=mediaWallpaperCanvas(home,state)
    var mineLoaded by remember(session) { mutableStateOf(false) }
    val rows=session.rows("wallpaper_page");val review=stringResource(Res.string.media_host_review);val writeNote=stringResource(Res.string.media_host_write_note)
    val listUsing=androidMediaWallpaperListUsing(session.records["wallpaper_page"] as? JsonObject)
    val anyCloudActive=when(listUsing) { true -> true;false -> false;else -> rows.any(::androidMediaWallpaperRowInUse) }
    fun refresh() { session.launch("read") { try { read("vehicle_home");read("vehicle_set_items");read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50")) } finally { mineLoaded=true } } }
    LaunchedEffect(session) { if(state.vehicle!=null) refresh() }
    AndroidMediaFloatingPage(
        title=stringResource(Res.string.media_cw_title),
        modifier=modifier,
        onBack=onBack,
        actions={ IconButton(onClick=::refresh,enabled=!session.busy) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cw_refresh)) };if(tab==0) IconButton(onClick={ onOpen("wallpaper_experimental") }) { Icon(COUIIcons.UploadCloud,"本地应用壁纸") } },
        floatingToolbarScrim=tab==0,
        topBarBottomContent={ SegmentButton(items=listOf(stringResource(Res.string.media_cw_tab_mine),stringResource(Res.string.media_cw_tab_market)),selectedIndex=tab,onSelectedIndexChange={ tab=it },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(top=4.dp,bottom=10.dp)) },
        floatingToolbar={
            if(tab==0) FloatingEditToolbar(visible=true,materialEffect=true,defaultWindowInsetsPadding=false) {
                FloatingEditToolbarItem(onClick={ session.launch { offerWrite(review,writeNote,"wallpaper_use",body=androidMediaWallpaperUseBody(state.selectedVin,0L)) { sent -> val back=read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"));mediaMutationAccepted(sent) && back.ok && androidMediaWallpaperListInUse(back.data)==false } } },icon=COUIIcons.Reset,label=stringResource(Res.string.media_cw_restore_default),enabled=!session.busy && state.vehicle?.shared==false)
                FloatingEditToolbarItem(onClick={ onOpen("wallpaper_new") },icon=COUIIcons.Add,label=stringResource(Res.string.media_cw_new))
            }
        },
        overlays={ AndroidMediaSessionOverlays(session) },
        snackbarHostState=session.snackbar,
    ) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        if(tab==1) {
            androidMediaWallpaperMarketItems(session,state,canvas,onOpen)
        } else {
            if(state.vehicle==null) item("missing") { AndroidMediaCard { item { BasicComponent(summary=stringResource(Res.string.media_cw_no_vehicle)) } } }
            if(rows.isEmpty() && state.vehicle!=null && (!mineLoaded || session.readBusy)) {
                item("loading") { LoadingPlaceholder(height = 160.dp) }
            } else {
                item("grid_head") { AndroidMediaNote(stringResource(Res.string.media_cw_count,rows.size)) }
                if (listUsing == true && rows.isNotEmpty() && rows.none(::androidMediaWallpaperRowInUse)) {
                    item("grid_sync") { AndroidMediaNote(stringResource(Res.string.media_host_wallpaper_sync_pending)) }
                }
                val allTiles: List<JsonObject?> = listOf(null) + rows
                items(count=(allTiles.size+2)/3,key={ rowIndex -> "wall-grid:"+(allTiles[rowIndex*3]?.let(::mediaId) ?: "default") },contentType={ "wallpaper-grid-row" }) { rowIndex ->
                    val group=allTiles.subList(rowIndex*3,minOf(rowIndex*3+3,allTiles.size))
                    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        group.forEach { row ->
                            if (row == null) {
                                AndroidMediaWallpaperGridTile(
                                    session = session,
                                    url = "",
                                    title = "默认壁纸",
                                    onClick = {
                                        session.launch {
                                            offerWrite(review, writeNote, "wallpaper_use", body = androidMediaWallpaperUseBody(state.selectedVin, 0L)) { sent ->
                                                val back = read("wallpaper_page", mapOf("pageNum" to "1", "pageSize" to "50"))
                                                mediaMutationAccepted(sent) && back.ok && androidMediaWallpaperListInUse(back.data) == false
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = !session.busy && state.vehicle?.shared == false,
                                    selectedBadge = mineLoaded && !anyCloudActive,
                                    solidBlackPreview = true,
                                )
                            } else {
                                val isActive = androidMediaWallpaperRowInUse(row) && listUsing != false
                                AndroidMediaWallpaperGridTile(
                                    session = session,
                                    url = mediaWallpaperThumbnail(row),
                                    title = mediaName(row),
                                    onClick = {
                                        val id = mediaId(row)
                                        if (id.isNotBlank()) onOpen("wallpaper_detail/" + id)
                                    },
                                    modifier = Modifier.weight(1f),
                                    enabled = !session.busy,
                                    selectedBadge = isActive,
                                )
                            }
                        }
                        repeat(3-group.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** 按与原生 renderWallpaper 完全一致的裁剪与平移公式，将速度卡几何对齐到背景卡对应区域。 */
private fun alignSpeedDraftToMain(
    main: AndroidMediaLayerDraft,
    speed: AndroidMediaLayerDraft,
    canvas: AndroidMediaWallpaperCanvas,
    imageWidth: Int,
    imageHeight: Int,
) {
    val src = main.source ?: return
    speed.source = src
    val iw = imageWidth.coerceAtLeast(1).toFloat()
    val ih = imageHeight.coerceAtLeast(1).toFloat()
    val mainW = canvas.width.toFloat()
    val mainH = canvas.height.toFloat()
    val box = canvas.speed
    val speedW = box.width.toFloat()
    val speedH = box.height.toFloat()
    val scaleMain = max(mainW / iw, mainH / ih) * main.zoom.coerceIn(1f, 4f)
    val wMain = iw * scaleMain
    val hMain = ih * scaleMain
    val leftMain = (mainW - wMain) / 2f + main.panX.coerceIn(-1f, 1f) * (wMain - mainW) / 2f
    val topMain = (mainH - hMain) / 2f + main.panY.coerceIn(-1f, 1f) * (hMain - mainH) / 2f

    val scaleSpeedBase = max(speedW / iw, speedH / ih)
    val targetZoom = (scaleMain / scaleSpeedBase).coerceIn(1f, 4f)
    val scaleSpeed = scaleSpeedBase * targetZoom
    val wSpeed = iw * scaleSpeed
    val hSpeed = ih * scaleSpeed
    val targetLeft = leftMain - box.left.toFloat()
    val targetTop = topMain - box.top.toFloat()
    val targetPanX = if (wSpeed - speedW > 0.5f) {
        ((targetLeft - (speedW - wSpeed) / 2f) / ((wSpeed - speedW) / 2f)).coerceIn(-1f, 1f)
    } else 0f
    val targetPanY = if (hSpeed - speedH > 0.5f) {
        ((targetTop - (speedH - hSpeed) / 2f) / ((hSpeed - speedH) / 2f)).coerceIn(-1f, 1f)
    } else 0f

    speed.zoom = targetZoom
    speed.panX = targetPanX
    speed.panY = targetPanY
    speed.invalidate()
}

@Composable
private fun AndroidMediaDraftLayerPreview(
    asset: MediaAsset?,
    zoom: Float,
    panX: Float,
    panY: Float,
    @Suppress("UNUSED_PARAMETER") label: String,
    modifier: Modifier = Modifier,
    onDecodedSize: ((Int, Int) -> Unit)? = null,
) {
    val host = LocalMediaHostPort.current
    var bitmap by remember(asset) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(asset) {
        val decoded = asset?.let { runCatching { host.decodeImage(it.bytes) }.getOrNull() }
        bitmap = decoded
        if (decoded != null) onDecodedSize?.invoke(decoded.width, decoded.height)
    }
    Box(
        modifier = modifier.background(COUITheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val current = bitmap
        if (current != null) {
            Canvas(Modifier.fillMaxSize()) {
                val cw = size.width
                val ch = size.height
                val iw = current.width.toFloat().coerceAtLeast(1f)
                val ih = current.height.toFloat().coerceAtLeast(1f)
                val scale = max(cw / iw, ch / ih) * zoom.coerceIn(1f, 4f)
                val w = iw * scale
                val h = ih * scale
                val left = (cw - w) / 2f + panX.coerceIn(-1f, 1f) * (w - cw) / 2f
                val top = (ch - h) / 2f + panY.coerceIn(-1f, 1f) * (h - ch) / 2f
                drawImage(
                    image = current,
                    dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                    dstSize = IntSize(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1)),
                )
            }
        }
    }
}

@Composable
internal fun AndroidMediaWallpaperNewPage(state:AppState,onBack:()->Unit,onOpen:(String)->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession()
    var name by remember { mutableStateOf("") }
    var activeSlot by remember { mutableIntStateOf(0) }
    var mainImageSize by remember { mutableStateOf(Pair(0, 0)) }
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val canvas=mediaWallpaperCanvas(home,state)
    val effectiveCanvas=canvas ?: AndroidMediaWallpaperCanvas(1024, 600)
    val aspect=(effectiveCanvas.width.toFloat() / effectiveCanvas.height.toFloat()).coerceIn(1.2f, 2.4f)
    val speedBox=effectiveCanvas.speed
    val slots=remember(home) { androidMediaWallpaperSlots(home) }
    val slotRasters=remember(home,canvas,slots) { slots.associate { it.type to androidMediaWallpaperRaster(it.type, home, canvas) } }
    val drafts=remember(session,slots) {
        mutableStateMapOf<String, AndroidMediaLayerDraft>().apply {
            slots.forEach { slot -> put(slot.type, AndroidMediaLayerDraft { session.dismissReview() }) }
        }
    }
    val mainDraft=drafts["2"]
    val speedDraft=drafts["1"]
    val review=stringResource(Res.string.media_host_review);val writeNote=stringResource(Res.string.media_host_write_note)
    // 固定两槽：名称取自车辆的 subjectWallpaperConfig，缺失时用双语文案兜底。
    val slotLabels=slots.map { slot ->
        slot.name.ifBlank {
            when (slot.type) {
                "2" -> stringResource(Res.string.media_host_wallpaper_slot_main)
                else -> stringResource(Res.string.media_host_wallpaper_slot_speed)
            }
        }
    }
    val activeIndex=activeSlot.coerceIn(0,slots.lastIndex)
    val activeType=slots[activeIndex].type
    val activeDraft=drafts.getValue(activeType)
    val activeRaster=slotRasters.getValue(activeType)
    LaunchedEffect(session) { if(state.vehicle!=null) session.launch("read") { read("vehicle_home");read("vehicle_set_items") } }
    AndroidMediaFloatingPage(title=stringResource(Res.string.media_cw_new),modifier=modifier,onBack=onBack,overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        item("name") {
            AndroidMediaCard { item { InputPreference(title=stringResource(Res.string.media_cw_name),value=name,hint=stringResource(Res.string.media_host_wallpaper_name_hint),maxCount=ANDROID_WALLPAPER_NAME_MAX,onValueChange={ name=it.take(ANDROID_WALLPAPER_NAME_MAX);session.dismissReview() }) } }
        }
        item("preview") {
            PreferenceCategory(title=stringResource(Res.string.media_host_wallpaper_preview))
            Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp),insideMargin=PaddingValues(0.dp)) {
                BoxWithConstraints(
                    Modifier.fillMaxWidth().aspectRatio(aspect)
                        .background(COUITheme.colorScheme.surfaceContainerHighest),
                ) {
                    if (mainDraft?.source != null) {
                        AndroidMediaDraftLayerPreview(mainDraft.source, mainDraft.zoom, mainDraft.panX, mainDraft.panY, "背景卡", Modifier.fillMaxSize()) { w, h -> mainImageSize = w to h }
                    } else {
                        Box(Modifier.fillMaxSize().padding(14.dp), contentAlignment = Alignment.TopStart) {
                            Text(stringResource(Res.string.media_host_wallpaper_slot_main), style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                    val leftFraction = (speedBox.left / effectiveCanvas.width).toFloat().coerceIn(0f, 0.9f)
                    val topFraction = (speedBox.top / effectiveCanvas.height).toFloat().coerceIn(0f, 0.9f)
                    val widthFraction = (speedBox.width / effectiveCanvas.width).toFloat().coerceIn(0.1f, 1f)
                    val heightFraction = (speedBox.height / effectiveCanvas.height).toFloat().coerceIn(0.1f, 1f)
                    val cardShape = RoundedCornerShape(14.dp)
                    if (speedDraft?.source != null) {
                        Box(
                            Modifier
                                .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                                .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                                .graphicsLayer { rotationZ = 15f; scaleX = 0.98f; scaleY = 0.98f }
                                .clip(cardShape),
                        ) {
                            AndroidMediaDraftLayerPreview(speedDraft.source, speedDraft.zoom, speedDraft.panX, speedDraft.panY, "背衬卡", Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF00D6A3).copy(alpha = 0.52f), Color(0xFF008F7A).copy(alpha = 0.42f)))))
                        }
                        Box(
                            Modifier
                                .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                                .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                                .clip(cardShape)
                                .border(1.dp, Color.White.copy(alpha = 0.28f), cardShape),
                        ) {
                            AndroidMediaDraftLayerPreview(speedDraft.source, speedDraft.zoom, speedDraft.panX, speedDraft.panY, "速度卡", Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF00E5B0).copy(alpha = 0.16f), Color.Transparent, Color.Black.copy(alpha = 0.22f)))))
                        }
                    } else if (drafts.containsKey("1")) {
                        Box(
                            Modifier
                                .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                                .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                                .clip(cardShape)
                                .border(1.dp, Color.White.copy(alpha = 0.35f), cardShape)
                                .background(Color.Black.copy(alpha = 0.25f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(stringResource(Res.string.media_host_wallpaper_slot_speed), style = COUITheme.textStyles.bodyS, color = Color.White.copy(alpha = 0.8f))
                        }
                    }
                }
            }
        }
        item("slots") {
            PreferenceCategory(title=stringResource(Res.string.media_host_wallpaper_slots))
            SegmentButton(
                items = slotLabels,
                selectedIndex = activeIndex,
                onSelectedIndexChange = { activeSlot = it; session.dismissReview() },
                modifier = Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),
            )
        }
        item("layer_adjust") {
            PreferenceCategory(title=stringResource(Res.string.media_host_wallpaper_adjust))
            AndroidMediaCard {
                item {
                    ArrowPreference(
                        title = stringResource(if (activeDraft.source == null) Res.string.media_host_wallpaper_pick else Res.string.media_host_wallpaper_repick),
                        summary = (activeDraft.source?.name ?: stringResource(Res.string.media_host_wallpaper_pick_hint)) + " · " + activeRaster.width + "×" + activeRaster.height,
                        enabled = !session.busy,
                        onClick = {
                            session.launch {
                                if (MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported); return@launch }
                                host.pick(MediaAssetKind.Image)?.let {
                                    requireCurrent()
                                    activeDraft.source = it
                                    activeDraft.zoom = 1f
                                    activeDraft.panX = 0f
                                    activeDraft.panY = 0f
                                    dismissReview()
                                }
                            }
                        },
                    )
                }
                if (activeDraft.source != null) {
                    item { SliderPreference(title=stringResource(Res.string.media_host_zoom),value=activeDraft.zoom,valueRange=1f..4f,enabled=!session.writing,onValueChange={ activeDraft.zoom=it;session.dismissReview() }) }
                    item { SliderPreference(title=stringResource(Res.string.media_host_pan_x),value=activeDraft.panX,valueRange=-1f..1f,enabled=!session.writing,onValueChange={ activeDraft.panX=it;session.dismissReview() }) }
                    item { SliderPreference(title=stringResource(Res.string.media_host_pan_y),value=activeDraft.panY,valueRange=-1f..1f,enabled=!session.writing,onValueChange={ activeDraft.panY=it;session.dismissReview() }) }
                }
            }
        }
        item("actions_row") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (mainDraft != null && speedDraft != null) {
                    Button(
                        onClick = {
                            val (iw, ih) = mainImageSize
                            alignSpeedDraftToMain(mainDraft, speedDraft, effectiveCanvas, if (iw > 0) iw else effectiveCanvas.width, if (ih > 0) ih else effectiveCanvas.height)
                            session.dismissReview()
                        },
                        enabled = mainDraft.source != null && !session.writing,
                        modifier = Modifier.weight(1f),
                    ) { Text("一键对齐") }
                }
                Button(
                    onClick = {
                        session.launch {
                            val title=name.trim().ifBlank { kotlin.time.Clock.System.now().toEpochMilliseconds().toString().takeLast(13) }
                            require(title.length in 1..ANDROID_WALLPAPER_NAME_MAX)
                            // 主页大图是壁纸主体，必须选择；速度卡可留空。files/types 固定按 2、1 同序。
                            require(mainDraft?.source != null) { "WALLPAPER_MAIN_REQUIRED" }
                            val files=mutableListOf<AppFeatureUploadFile>();val types=mutableListOf<String>()
                            for (slot in slots) {
                                val draft=drafts[slot.type] ?: continue
                                if (draft.source == null) continue
                                val raster=slotRasters.getValue(slot.type)
                                val image=checkNotNull(draft.render(this,raster.width,raster.height,true))
                                files += AppFeatureUploadFile("files","wallpaper-"+slot.type+".png","image/png",image.bytes)
                                types += slot.type
                            }
                            require(files.isNotEmpty())
                            val held=uploadTicket("wallpaper_save",mapOf("wallpaperName" to title,"types" to types.joinToString(",")),files)
                            offer(review,title+"\n"+writeNote,listOf(held)) {
                                val accepted=send(held);val id=(accepted.data as? JsonPrimitive)?.content.orEmpty()
                                if(!accepted.ok || !id.matches(Regex("[0-9]+"))) false else {
                                    val back=read("wallpaper_detail",mapOf("wallpaperId" to id));val detail=mediaDetail(back.data)
                                    read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"))
                                    if(back.ok && mediaId(detail)==id && detail.text("state","auditState")!="1") feedback(Res.string.media_host_pending_audit)
                                    if(back.ok && mediaId(detail)==id) { onOpen("wallpaper_detail/"+id);true } else false
                                }
                            }
                        }
                    },
                    enabled = !session.busy && mainDraft?.source != null && state.vehicle?.shared == false,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(Res.string.media_host_wallpaper_submit)) }
            }
        }
    }
}

@Composable
internal fun AndroidMediaWallpaperDetailPage(wallpaperId:String,state:AppState,onBack:()->Unit,onOpen:(String)->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession()
    var detail by remember(session,wallpaperId) { mutableStateOf<JsonObject?>(null) }
    var loaded by remember(session,wallpaperId) { mutableStateOf(false) }
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val canvas=mediaWallpaperCanvas(home,state)
    val review=stringResource(Res.string.media_host_review)
    LaunchedEffect(session,wallpaperId) {
        session.launch("read") {
            try {
                if(state.vehicle!=null) read("vehicle_home")
                detail=mediaDetail(read("wallpaper_detail",mapOf("wallpaperId" to wallpaperId)).data)
            } finally { loaded=true }
        }
    }
    val row=detail
    val applicable=row!=null && row.text("state","auditState")=="1" && !androidMediaWallpaperRowInUse(row)
    val titleText=row?.let(::mediaName)?.ifBlank { null } ?: stringResource(Res.string.media_cw_unnamed)
    AndroidMediaFloatingPage(
        title="壁纸预览",
        modifier=modifier,
        onBack=onBack,
        floatingToolbarScrim=row!=null,
        floatingToolbar={
            if(row!=null) FloatingEditToolbar(visible=true,materialEffect=true,defaultWindowInsetsPadding=false) {
                FloatingEditToolbarItem(onClick={ onOpen("wallpaper_apply/"+wallpaperId) },icon=COUIIcons.Send,label=stringResource(Res.string.media_host_apply),enabled=!session.busy && applicable)
                FloatingEditToolbarItem(onClick={ session.launch { publishWallpaperToMarket(state,row,canvas,review) } },icon=COUIIcons.UploadCloud,label=stringResource(Res.string.media_host_publish),enabled=!session.busy && canvas!=null && state.vehicle?.shared==false && row.text("state","auditState")=="1")
                FloatingEditToolbarItem(onClick={ session.launch {
                    val id=mediaId(row).ifBlank { wallpaperId }
                    offerWrite(review,mediaName(row),"wallpaper_delete",mapOf("wallpaperId" to id)) { sent ->
                        val back=read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"))
                        val removed=mediaMutationAccepted(sent) && back.ok && androidMediaRows(back.data).none { mediaId(it)==id }
                        if(removed) onBack()
                        removed
                    }
                } },icon=COUIIcons.Delete,label=stringResource(Res.string.media_cm_delete),enabled=!session.busy && state.vehicle?.shared==false)
            }
        },
        overlays={ AndroidMediaSessionOverlays(session) },
        snackbarHostState=session.snackbar,
    ) {
        if(row==null) {
            item("loading") { if(!loaded || session.readBusy) LoadingPlaceholder(height=200.dp) else AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_cw_empty),onClick=onBack) } } }
        } else {
            val reason=row.text("reason")
            item("detail_header") {
                Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(titleText,style=COUITheme.textStyles.bodyL,color=COUITheme.colorScheme.labelPrimary,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(androidMediaWallpaperRowInUse(row)) TagView(text=stringResource(Res.string.media_cw_in_use))
                        if(reason.isNotBlank()) Text(reason,style=COUITheme.textStyles.bodyS,color=COUITheme.colorScheme.labelSecondary)
                    }
                }
            }
            item("detail_gallery") {
                AndroidMediaWallpaperPreviewGallery(
                    session = session,
                    mainUrl = mediaWallpaperMainUrl(row),
                    speedUrl = mediaWallpaperSpeedUrl(row),
                    canvas = canvas,
                    title = titleText,
                )
            }
        }
    }
}

private fun parseVehicleWifiCredentials(home: JsonObject, snapshot: JsonObject): Pair<String, String> {
    val raw = home.text("wifiAddress")
    fun param(vararg keys: String): String {
        for (k in keys) {
            val match = Regex("(?:^|[?&;])" + Regex.escape(k) + "=([^&;\\s]+)", RegexOption.IGNORE_CASE).find(raw)
            if (match != null && match.groupValues[1].isNotBlank()) return match.groupValues[1]
        }
        return ""
    }
    val ssid = snapshot.text("ssid", "wifiSsid").ifBlank { param("ssid", "name", "wifiSsid") }
    val password = snapshot.text("password").ifBlank { param("pwd", "password", "pass", "psk") }
    return ssid to password
}

@Composable
internal fun AndroidMediaWallpaperApplyPage(wallpaperId:String,state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    var detail by remember(session,wallpaperId) { mutableStateOf<JsonObject?>(null) }
    var loaded by remember(session,wallpaperId) { mutableStateOf(false) }
    var preparedSpec by remember(session,wallpaperId) { mutableStateOf<JsonObject?>(null) }
    var manual by remember { mutableStateOf(false) }
    var meterOverride by remember(wallpaperId) { mutableStateOf<Boolean?>(null) }
    var gen3State by remember(wallpaperId) { mutableStateOf(InstallLoadState.Idle) }
    var gen3Progress by remember(wallpaperId) { mutableFloatStateOf(0f) }
    var gen3Label by remember(wallpaperId) { mutableStateOf("应用壁纸") }
    var dlState by remember(wallpaperId) { mutableStateOf(InstallLoadState.Idle) }
    var dlFailed by remember(wallpaperId) { mutableStateOf(false) }
    val uiScope=rememberCoroutineScope()
    LaunchedEffect(session, snapshot.wallpaper.text("autoAvailable")) {
        if (snapshot.wallpaper.text("autoAvailable") == "false") manual = true
    }
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val canvas=mediaWallpaperCanvas(home,state)
    val effectiveCanvas=canvas ?: AndroidMediaWallpaperCanvas(1024, 600)
    val aspect=(effectiveCanvas.width.toFloat() / effectiveCanvas.height.toFloat()).coerceIn(1.2f, 2.4f)
    val speedBox=effectiveCanvas.speed
    val detectedGen3=meterInductiveGeneration(home,state.vehicle?.raw)==3
    val isGen3Meter=meterOverride ?: detectedGen3
    val review=stringResource(Res.string.media_host_review);val writeNote=stringResource(Res.string.media_host_write_note)
    val themeConflict=androidMediaWallpaperThemeConflict(home)
    val themeNote=if(themeConflict) stringResource(Res.string.media_host_wallpaper_theme_conflict) else ""
    LaunchedEffect(session,wallpaperId) {
        session.launch("read") {
            try {
                if(state.vehicle!=null) read("vehicle_home")
                detail=mediaDetail(read("wallpaper_detail",mapOf("wallpaperId" to wallpaperId)).data)
            } finally { loaded=true }
        }
    }
    DisposableEffect(session) { onDispose { session.host.cancel() } }
    val row=detail
    val applicable=row!=null && row.text("state","auditState")=="1" && !androidMediaWallpaperRowInUse(row)
    val unnamedLabel=stringResource(Res.string.media_cw_unnamed)
    AndroidMediaFloatingPage(
        title="应用壁纸",
        modifier=modifier,
        onBack=onBack,
        actions={
            IconButton(onClick={
                if (session.writing) return@IconButton
                session.dismissReview()
                val next = !isGen3Meter
                meterOverride = next
                uiScope.launch {
                    session.snackbar.showSnackbar(if (next) "已切换至新仪表版本" else "已切换至旧仪表版本")
                }
            }) { Icon(COUIIcons.Refresh, "切换仪表版本") }
        },
        overlays={ AndroidMediaSessionOverlays(session) },
        snackbarHostState=session.snackbar,
    ) {
        if(row==null) {
            item("loading") { if(!loaded || session.readBusy) LoadingPlaceholder(height=200.dp) else AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_cw_empty),onClick=onBack) } } }
        } else {
            val mainUrl=mediaWallpaperMainUrl(row)
            val speedUrl=mediaWallpaperSpeedUrl(row)
            val titleText=mediaName(row).ifBlank { unnamedLabel }
            if(themeConflict) item("theme_conflict") {
                Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
                    BasicComponent(title=stringResource(Res.string.media_host_wallpaper_theme_conflict_title),summary=themeNote)
                }
            }
            item("preview") {
                Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp),insideMargin=PaddingValues(0.dp)) {
                    Column(Modifier.fillMaxWidth()) {
                        BoxWithConstraints(
                            Modifier.fillMaxWidth().aspectRatio(aspect)
                                
                                .background(COUITheme.colorScheme.surfaceContainerHighest),
                        ) {
                            AndroidMediaRemoteImage(session,mainUrl,titleText,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                            if (speedUrl.isNotBlank()) {
                                val leftFraction=(speedBox.left / effectiveCanvas.width).toFloat().coerceIn(0f,0.9f)
                                val topFraction=(speedBox.top / effectiveCanvas.height).toFloat().coerceIn(0f,0.9f)
                                val widthFraction=(speedBox.width / effectiveCanvas.width).toFloat().coerceIn(0.1f,1f)
                                val heightFraction=(speedBox.height / effectiveCanvas.height).toFloat().coerceIn(0.1f,1f)
                                val cardShape=RoundedCornerShape(14.dp)
                                Box(
                                    Modifier
                                        .offset(x=maxWidth*leftFraction,y=maxHeight*topFraction)
                                        .size(width=maxWidth*widthFraction,height=maxHeight*heightFraction)
                                        .graphicsLayer { rotationZ=15f; scaleX=0.98f; scaleY=0.98f }
                                        .clip(cardShape),
                                ) {
                                    AndroidMediaRemoteImage(session,speedUrl,"$titleText · 背衬卡",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF00D6A3).copy(alpha=0.52f),Color(0xFF008F7A).copy(alpha=0.42f)))))
                                }
                                Box(
                                    Modifier
                                        .offset(x=maxWidth*leftFraction,y=maxHeight*topFraction)
                                        .size(width=maxWidth*widthFraction,height=maxHeight*heightFraction)
                                        .clip(cardShape)
                                        .border(1.dp,Color.White.copy(alpha=0.28f),cardShape),
                                ) {
                                    AndroidMediaRemoteImage(session,speedUrl,"$titleText · 速度卡",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF00E5B0).copy(alpha=0.16f),Color.Transparent,Color.Black.copy(alpha=0.22f)))))
                                }
                            }
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp)) {
                            Text(titleText,style=COUITheme.textStyles.bodyL,color=COUITheme.colorScheme.labelPrimary)
                        }
                    }
                }
            }
            if(isGen3Meter) {
                item("gen3_apply") {
                    Box(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
                        InstallLoadProgress(
                            text = gen3Label,
                            onClick = {
                                if (gen3State != InstallLoadState.Loading) {
                                    session.launch {
                                        offerWallpaperNetworkSend(
                                            review,
                                            (if (themeConflict) themeNote + "\n" else "") + titleText + "\n" + writeNote,
                                            mediaId(row).ifBlank { wallpaperId },
                                        ) { st, prog, txt ->
                                            gen3State = st
                                            gen3Progress = prog
                                            gen3Label = txt
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            state = gen3State,
                            progress = gen3Progress,
                            style = InstallLoadStyle.Large,
                            enabled = !session.busy && applicable && state.vehicle?.shared == false,
                        )
                    }
                }
            } else {
                item("prepare") {
                    val snapPct = snapshot.wallpaper.text("downloadProgress").toIntOrNull()?.coerceIn(0, 100) ?: 0
                    val readyNow = preparedSpec != null && snapshot.wallpaper.text("packageReady") == "true"
                    val effectiveState = when {
                        dlState == InstallLoadState.Loading -> InstallLoadState.Loading
                        dlFailed -> InstallLoadState.Failed
                        else -> InstallLoadState.Idle
                    }
                    val effectiveProgress = when {
                        dlState == InstallLoadState.Loading -> (snapPct / 100f).coerceIn(0.05f, 0.99f)
                        readyNow -> 1f
                        else -> 0f
                    }
                    val effectiveText = when {
                        dlState == InstallLoadState.Loading -> if (snapPct > 0) "下载中 $snapPct%" else "下载中…"
                        dlFailed -> "下载失败，点击重试"
                        readyNow -> "已下载"
                        else -> "下载"
                    }
                    Box(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
                        InstallLoadProgress(
                            text = effectiveText,
                            onClick = {
                                if (dlState != InstallLoadState.Loading) {
                                    dlFailed = false
                                    dlState = InstallLoadState.Loading
                                    session.launch {
                                        try {
                                            if (MediaCapability.WallpaperTransfer !in host.capabilities) {
                                                dlFailed = true
                                                feedback(Res.string.media_host_native_unsupported)
                                                return@launch
                                            }
                                            val latest = mediaDetail(read("wallpaper_detail", mapOf("wallpaperId" to wallpaperId)).data)
                                            val freshHome = read("vehicle_home").obj()
                                            val spec = mediaWallpaperSpec(latest, freshHome, state.selectedVin)
                                            host.wallpaper(checkNotNull(identity), "cancel", spec)
                                            val ok = prepareWallpaper(spec)
                                            if (ok) {
                                                preparedSpec = spec
                                                detail = latest
                                                dlFailed = false
                                            } else {
                                                dlFailed = true
                                            }
                                        } catch (e: Exception) {
                                            dlFailed = true
                                            throw e
                                        } finally {
                                            dlState = InstallLoadState.Idle
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            state = effectiveState,
                            progress = effectiveProgress,
                            style = InstallLoadStyle.Large,
                            enabled = !session.busy && applicable,
                        )
                    }
                }
                item("connection") {
                    val (wifiSsid, wifiPwd) = parseVehicleWifiCredentials(home, snapshot.wallpaper)
                    val id = session.identity
                    SegmentButton(
                        items = listOf(stringResource(Res.string.media_cwt_auto), stringResource(Res.string.media_cwt_manual)),
                        selectedIndex = if (manual) 1 else 0,
                        onSelectedIndexChange = { if (!session.writing) { manual = it == 1; session.dismissReview() } },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp),
                    )
                    if (manual) {
                        AndroidMediaCard {
                            item { BasicComponent(title = stringResource(Res.string.media_cwt_ssid), summary = wifiSsid.ifBlank { "—" }) }
                            item { BasicComponent(title = stringResource(Res.string.media_cwt_password), summary = wifiPwd.ifBlank { "—" }) }
                            item {
                                ArrowPreference(
                                    title = stringResource(Res.string.media_cwt_wifi_settings),
                                    onClick = {
                                        session.launch {
                                            check(host.wallpaper(checkNotNull(identity), "wifi-settings", preparedSpec ?: mediaWallpaperConnection(home, checkNotNull(id).vin)))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                item("send") {
                    AndroidMediaAction(
                        stringResource(if (manual) Res.string.media_cwt_send else Res.string.media_meter_connect_send),
                        {
                            session.launch {
                                offerWallpaperSend(review, (if (themeConflict) themeNote + "\n" else "") + titleText + "\n" + writeNote, checkNotNull(preparedSpec), mediaId(row).ifBlank { wallpaperId }, manual)
                            }
                        },
                        enabled = !session.busy && applicable && preparedSpec != null && snapshot.wallpaper.canSendWallpaper(manual),
                    )
                }
            }
            if (!isGen3Meter) item("log") { WallpaperTransferStatus(snapshot.wallpaper) }
        }
    }
}

/** 壁纸预览三图展示：1. 组合展示（背景卡 + 速度卡叠加） 2. 背景卡 3. 速度卡 */
@Composable
internal fun AndroidMediaWallpaperPreviewGallery(
    session: AndroidMediaSession,
    mainUrl: String,
    speedUrl: String,
    canvas: AndroidMediaWallpaperCanvas?,
    title: String,
) {
    val effectiveCanvas = canvas ?: AndroidMediaWallpaperCanvas(1024, 600)
    val aspect = (effectiveCanvas.width.toFloat() / effectiveCanvas.height.toFloat()).coerceIn(1.2f, 2.4f)
    val speed = effectiveCanvas.speed
    val speedAspect = (speed.width / speed.height).toFloat().coerceIn(0.45f, 1.2f)

    Column(Modifier.fillMaxWidth()) {
        PreferenceCategory(title = "组合展示")
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), insideMargin = PaddingValues(0.dp)) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().aspectRatio(aspect)
                    
                    .background(COUITheme.colorScheme.surfaceContainerHighest),
            ) {
                AndroidMediaRemoteImage(session, mainUrl, title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                if (speedUrl.isNotBlank()) {
                    val leftFraction = (speed.left / effectiveCanvas.width).toFloat().coerceIn(0f, 0.9f)
                    val topFraction = (speed.top / effectiveCanvas.height).toFloat().coerceIn(0f, 0.9f)
                    val widthFraction = (speed.width / effectiveCanvas.width).toFloat().coerceIn(0.1f, 1f)
                    val heightFraction = (speed.height / effectiveCanvas.height).toFloat().coerceIn(0.1f, 1f)
                    val cardShape = RoundedCornerShape(14.dp)
                    // 模拟实车仪表背衬叠卡：后置同尺寸速度卡倾斜 15° 并叠加 STREET 青绿滤镜
                    Box(
                        Modifier
                            .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                            .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                            .graphicsLayer {
                                rotationZ = 15f
                                scaleX = 0.98f
                                scaleY = 0.98f
                            }
                            .clip(cardShape),
                    ) {
                        AndroidMediaRemoteImage(session, speedUrl, "$title · 背衬卡", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color(0xFF00D6A3).copy(alpha = 0.52f),
                                        Color(0xFF008F7A).copy(alpha = 0.42f),
                                    ),
                                ),
                            ),
                        )
                    }
                    // 前置正向速度卡（还原实车微光与暗角层次）
                    Box(
                        Modifier
                            .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                            .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                            .clip(cardShape)
                            .border(1.dp, Color.White.copy(alpha = 0.28f), cardShape),
                    ) {
                        AndroidMediaRemoteImage(session, speedUrl, "$title · 速度卡", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color(0xFF00E5B0).copy(alpha = 0.16f),
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.22f),
                                    ),
                                ),
                            ),
                        )
                    }
                }
            }
        }

        PreferenceCategory(title = "背景卡")
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), insideMargin = PaddingValues(0.dp)) {
            AndroidMediaRemoteImage(
                session,
                mainUrl,
                "$title · 背景卡",
                Modifier.fillMaxWidth().aspectRatio(aspect),
                contentScale = ContentScale.Crop,
            )
        }

        PreferenceCategory(title = "速度卡")
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), insideMargin = PaddingValues(0.dp)) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().aspectRatio(aspect)
                    
                    .background(COUITheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (speedUrl.isNotBlank()) {
                    val widthFraction = (speed.width / effectiveCanvas.width).toFloat().coerceIn(0.15f, 0.9f)
                    val heightFraction = (speed.height / effectiveCanvas.height).toFloat().coerceIn(0.2f, 0.9f)
                    AndroidMediaRemoteImage(
                        session,
                        speedUrl,
                        "$title · 速度卡",
                        Modifier
                            .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                            .clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text("无独立速度卡", style = COUITheme.textStyles.bodyM, color = COUITheme.colorScheme.labelSecondary)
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
    selectedBadge:Boolean=false,
    solidBlackPreview:Boolean=false,
    metadata:@Composable ColumnScope.()->Unit = {},
) {
    Card(modifier=modifier.height(AndroidMediaWallpaperGridDefaults.PreviewHeight+footerHeight),insideMargin=PaddingValues(0.dp),onClick=onClick.takeIf { enabled }) {
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val previewHeight=AndroidMediaWallpaperGridDefaults.PreviewHeight
                Box(Modifier.fillMaxWidth().height(previewHeight)) {
                    if (solidBlackPreview) {
                        Box(Modifier.fillMaxSize().background(Color.Black))
                    } else {
                        AndroidMediaRemoteImage(session,url,title,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                    }
                    if (selectedBadge) {
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp)
                                .clip(CircleShape).background(COUITheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(COUIIcons.Ok, contentDescription = "当前应用", modifier = Modifier.size(13.dp), tint = Color.White)
                        }
                    }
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
private fun WallpaperTransferStatus(status: JsonObject) {
    val error = status.text("error")
    val message = when {
        error.isNotBlank() -> wallpaperTransferError(error)
        status.text("connecting") == "true" -> Res.string.media_cwt_connecting
        status.text("stage") == "apply" -> Res.string.media_cwt_log_send
        status.text("status") == "done" -> Res.string.media_meter_wallpaper_received
        status.text("autoAvailable") == "false" -> Res.string.media_cwt_auto_unavailable
        status.text("stage") == "download" -> Res.string.media_cwt_log_download
        status.text("stage") == "prepare" -> Res.string.media_cwt_log_build
        status.text("packageReady") == "true" -> Res.string.media_cwt_package_ready
        else -> return
    }
    AndroidMediaNote(stringResource(message))
}

private fun JsonObject.canSendWallpaper(manual: Boolean): Boolean =
    text("packageReady") == "true" && text("busy") != "true" && text("status") != "done" &&
        text("error") != "result_unknown" && (manual || text("autoAvailable") != "false")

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
    var activeLayer by remember { mutableIntStateOf(0) }
    var mainImageSize by remember { mutableStateOf(Pair(0, 0)) }
    var manual by remember(session) { mutableStateOf(false) }
    val prepared=preparation.prepared
    LaunchedEffect(session, snapshot.wallpaper.text("autoAvailable")) {
        if (snapshot.wallpaper.text("autoAvailable") == "false") manual = true
    }
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    val canvas=mediaWallpaperCanvas(home,state,true)
    val effectiveCanvas=canvas ?: AndroidMediaWallpaperCanvas(1024, 600)
    val aspect=(effectiveCanvas.width.toFloat() / effectiveCanvas.height.toFloat()).coerceIn(1.2f, 2.4f)
    val speedBox=effectiveCanvas.speed
    val isGen3Meter=meterInductiveGeneration(home,state.vehicle?.raw)==3
    val review=stringResource(Res.string.media_host_review);val note=stringResource(Res.string.media_host_write_note)
    fun refresh() { if(!session.busy) { invalidatePrepared();session.launch("read") { read("vehicle_home") } } }
    LaunchedEffect(session,home,canvas) { invalidatePrepared() }
    LaunchedEffect(session) { if(state.vehicle!=null) refresh() }
    CouiPage(
        title="本地应用壁纸",
        modifier=modifier,
        onBack=onBack,
        actions={ IconButton(onClick=::refresh,enabled=!session.busy) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cw_exp_refresh)) } },
        overlays={ AndroidMediaSessionOverlays(session) },
        snackbarHostState=session.snackbar,
    ) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        if(isGen3Meter) {
            item("gen3_notice") {
                Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
                    BasicComponent(
                        title="新仪表不支持离线下发，请新建壁纸",
                        summary="当前仅可预览本地合成效果，如需下发请返回新建壁纸走云端下发流程。",
                    )
                }
            }
        }
        item("preview") {
            PreferenceCategory(title="成品完整预览")
            Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp),insideMargin=PaddingValues(0.dp)) {
                BoxWithConstraints(
                    Modifier.fillMaxWidth().aspectRatio(aspect)
                        
                        .background(COUITheme.colorScheme.surfaceContainerHighest),
                ) {
                    if (main.source != null) {
                        AndroidMediaDraftLayerPreview(main.source, main.zoom, main.panX, main.panY, "背景卡", Modifier.fillMaxSize()) { w, h -> mainImageSize = w to h }
                    } else {
                        Box(Modifier.fillMaxSize().padding(14.dp), contentAlignment = Alignment.TopStart) {
                            Text("背景卡", style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary)
                        }
                    }
                    val leftFraction = (speedBox.left / effectiveCanvas.width).toFloat().coerceIn(0f, 0.9f)
                    val topFraction = (speedBox.top / effectiveCanvas.height).toFloat().coerceIn(0f, 0.9f)
                    val widthFraction = (speedBox.width / effectiveCanvas.width).toFloat().coerceIn(0.1f, 1f)
                    val heightFraction = (speedBox.height / effectiveCanvas.height).toFloat().coerceIn(0.1f, 1f)
                    val cardShape = RoundedCornerShape(14.dp)
                    if (speed.source != null) {
                        Box(
                            Modifier
                                .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                                .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                                .graphicsLayer { rotationZ = 15f; scaleX = 0.98f; scaleY = 0.98f }
                                .clip(cardShape),
                        ) {
                            AndroidMediaDraftLayerPreview(speed.source, speed.zoom, speed.panX, speed.panY, "背衬卡", Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF00D6A3).copy(alpha = 0.52f), Color(0xFF008F7A).copy(alpha = 0.42f)))))
                        }
                        Box(
                            Modifier
                                .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                                .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                                .clip(cardShape)
                                .border(1.dp, Color.White.copy(alpha = 0.28f), cardShape),
                        ) {
                            AndroidMediaDraftLayerPreview(speed.source, speed.zoom, speed.panX, speed.panY, "速度卡", Modifier.fillMaxSize())
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF00E5B0).copy(alpha = 0.16f), Color.Transparent, Color.Black.copy(alpha = 0.22f)))))
                        }
                    } else {
                        Box(
                            Modifier
                                .offset(x = maxWidth * leftFraction, y = maxHeight * topFraction)
                                .size(width = maxWidth * widthFraction, height = maxHeight * heightFraction)
                                .clip(cardShape)
                                .border(1.dp, Color.White.copy(alpha = 0.35f), cardShape)
                                .background(Color.Black.copy(alpha = 0.25f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("速度卡", style = COUITheme.textStyles.bodyS, color = Color.White.copy(alpha = 0.8f))
                        }
                    }
                }
            }
        }
        item("layer_adjust") {
            PreferenceCategory(title="图片位置调节")
            SegmentButton(
                items = listOf("背景卡", "速度卡"),
                selectedIndex = activeLayer,
                onSelectedIndexChange = { activeLayer = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),
            )
            val currentDraft = if (activeLayer == 0) main else speed
            AndroidMediaCard {
                item {
                    ArrowPreference(
                        title = if (currentDraft.source == null) "选择图片" else "重新选择图片",
                        summary = currentDraft.source?.name ?: "点击此处选择图片",
                        enabled = !session.busy,
                        onClick = {
                            session.launch {
                                if (MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported); return@launch }
                                host.pick(MediaAssetKind.Image)?.let {
                                    requireCurrent()
                                    currentDraft.source = it
                                    currentDraft.zoom = 1f
                                    currentDraft.panX = 0f
                                    currentDraft.panY = 0f
                                    invalidatePrepared()
                                }
                            }
                        },
                    )
                }
                if (currentDraft.source != null) {
                    item { SliderPreference(title=stringResource(Res.string.media_host_zoom),value=currentDraft.zoom,valueRange=1f..4f,enabled=!session.busy,onValueChange={ currentDraft.zoom=it;invalidatePrepared() }) }
                    item { SliderPreference(title=stringResource(Res.string.media_host_pan_x),value=currentDraft.panX,valueRange=-1f..1f,enabled=!session.busy,onValueChange={ currentDraft.panX=it;invalidatePrepared() }) }
                    item { SliderPreference(title=stringResource(Res.string.media_host_pan_y),value=currentDraft.panY,valueRange=-1f..1f,enabled=!session.busy,onValueChange={ currentDraft.panY=it;invalidatePrepared() }) }
                }
            }
        }
        if (!isGen3Meter) {
            item("local_actions_row") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            val (iw, ih) = mainImageSize
                            alignSpeedDraftToMain(main, speed, effectiveCanvas, if (iw > 0) iw else effectiveCanvas.width, if (ih > 0) ih else effectiveCanvas.height)
                        },
                        enabled = main.source != null && !session.busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("一键对齐") }
                    Button(
                        onClick = {
                            session.launch {
                                if(MediaCapability.WallpaperTransfer !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                                invalidatePrepared();val preparedRevision=preparation.revision
                                val size=checkNotNull(canvas);val a=main.render(this,size.width,size.height,true);val b=speed.render(this,size.speed.pixelWidth,size.speed.pixelHeight,true)
                                val spec=mediaWallpaperLocalSpec(home,state.selectedVin,a,b);host.wallpaper(checkNotNull(identity),"cancel",spec)
                                check(prepareWallpaper(spec,a,b));check(preparation.complete(preparedRevision,spec))
                            }
                        },
                        enabled = !session.busy && canvas != null && (main.source != null || speed.source != null),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    ) { Text("生成本地包") }
                }
            }
            item("vehicle_connection") {
                val (wifiSsid, wifiPwd) = parseVehicleWifiCredentials(home, snapshot.wallpaper)
                val id = session.identity
                SegmentButton(
                    items = listOf(stringResource(Res.string.media_cwt_auto), stringResource(Res.string.media_cwt_manual)),
                    selectedIndex = if (manual) 1 else 0,
                    onSelectedIndexChange = { if (!session.busy) { manual = it == 1; session.dismissReview() } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),
                )
                if (manual) {
                    AndroidMediaCard {
                        item { BasicComponent(title = stringResource(Res.string.media_cwt_ssid), summary = wifiSsid.ifBlank { "—" }) }
                        item { BasicComponent(title = stringResource(Res.string.media_cwt_password), summary = wifiPwd.ifBlank { "—" }) }
                        item {
                            ArrowPreference(
                                title = stringResource(Res.string.media_cwt_wifi_settings),
                                onClick = {
                                    session.launch {
                                        check(host.wallpaper(checkNotNull(identity), "wifi-settings", prepared?.spec ?: mediaWallpaperConnection(home, checkNotNull(id).vin)))
                                    }
                                },
                            )
                        }
                    }
                }
            }
            item("send") {
                AndroidMediaAction(
                    stringResource(if (manual) Res.string.media_cwt_send else Res.string.media_meter_connect_send),
                    {
                        session.launch {
                            val held = checkNotNull(preparation.prepared)
                            offerWallpaperSend(review, note, held.spec, manual = manual, stillPrepared = { preparation.current(held) })
                        }
                    },
                    enabled = !session.busy && prepared != null && snapshot.wallpaper.canSendWallpaper(manual),
                )
            }
            item("transfer_log") { WallpaperTransferStatus(snapshot.wallpaper) }
        } else {
            item("align_only") {
                AndroidMediaAction(
                    "一键对齐",
                    {
                        val (iw, ih) = mainImageSize
                        alignSpeedDraftToMain(main, speed, effectiveCanvas, if (iw > 0) iw else effectiveCanvas.width, if (ih > 0) ih else effectiveCanvas.height)
                    },
                    enabled = main.source != null && !session.busy,
                )
            }
        }
    }
}

@Composable
internal fun AndroidMediaHomeWallpaperPage(onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    val themePreferences = LocalCouiThemePreferences.current
    val updateThemePreferences = LocalCouiThemePreferencesUpdater.current
    var config by remember(session) { mutableStateOf(MediaHomeAppearance()) }
    LaunchedEffect(session) { session.host.loadAppearance(session.identity);config=session.host.snapshot.value.home }
    fun save(value:MediaHomeAppearance,image:MediaAsset?=null,remove:Boolean=false) { session.launch {
        if(MediaCapability.HomeWallpaper !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
        check(host.saveHomeAppearance(value,image,remove));requireCurrent();config=host.snapshot.value.home
    } }
    CouiPage(title=stringResource(Res.string.media_app_custom_wallpaper_title),modifier=modifier,onBack=onBack,overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        item("home_wallpaper_controls") { AndroidMediaCard {
            item { SwitchPreference(title=stringResource(Res.string.device_parity_cgs_media_artwork_background),summary=stringResource(Res.string.device_parity_cgs_media_artwork_background_summary),checked=themePreferences.currentMediaArtworkBackgroundEnabled,onCheckedChange={ updateThemePreferences(themePreferences.copy(currentMediaArtworkBackgroundEnabled=it)) }) }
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
        item("preview") { Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
            session.host.VehicleArtworkPreview(session.identity,Modifier.fillMaxWidth().height(220.dp)) { fallback ->
                Box(fallback) { Text(stringResource(Res.string.media_vm_no_image),modifier=Modifier.padding(16.dp)) }
            }
        } }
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
        if (downloadingKey.isNotEmpty()) {
            item("download-progress") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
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
                                                    RollingMetric("$pct%", style = COUITheme.textStyles.bodyS,
                                                        color = COUITheme.colorScheme.primary, rollOnesDigit = false)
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
