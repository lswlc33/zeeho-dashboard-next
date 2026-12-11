package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.ktor.http.HttpMethod
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Clock
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

private suspend fun AndroidMediaSession.reserveMarket(key:String):Boolean {
    requireCurrent();val repo=checkNotNull(repository);return repo.reserveFeatureAttempt(checkNotNull(identity),"wallpaper_market",repo.featureSha256(key.encodeToByteArray())).also { requireCurrent() }
}
private fun marketRoot(value:JsonElement?):JsonObject=(value as? JsonObject)?.let { it["wallpaper"] as? JsonObject ?: it["data"] as? JsonObject ?: it } ?: JsonObject(emptyMap())
private fun marketAssetUrl(raw:String)=if(raw.startsWith('/')) AndroidMediaPublicCloud.MARKET+raw else raw

internal fun androidMediaMarketPreview(row:JsonObject):String {
    val previews=row["previews"] as? JsonObject;val images=row["images"] as? JsonObject
    val raw=row.text("thumbnail").ifBlank { row.text("preview") }
        .ifBlank { previews?.text("main").orEmpty() }.ifBlank { images?.text("main").orEmpty() }
        .ifBlank { mediaWallpaperThumbnail(row) }
    return marketAssetUrl(raw)
}

internal fun androidMediaMarketCount(row:JsonObject,key:String):String {
    val number=(row[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.toLongOrNull()
        ?.takeIf { it in 0L..9_999_999_999L } ?: return "\u2014"
    return number.toString()
}

@Composable
private fun AndroidMediaMarketCount(row:JsonObject,key:String,label:StringResource,icon:ImageVector,modifier:Modifier=Modifier) {
    val count=androidMediaMarketCount(row,key);val description=stringResource(label,count)
    Row(modifier.semantics(mergeDescendants=true) { contentDescription=description },verticalAlignment=Alignment.CenterVertically) {
        Icon(icon,null,Modifier.size(12.dp),tint=COUITheme.colorScheme.labelTertiary)
        Text(count,Modifier.padding(start=4.dp),style=COUITheme.textStyles.bodyXS,maxLines=1,softWrap=false,overflow=TextOverflow.Clip)
    }
}

@Composable
private fun AndroidMediaMarketCounts(row:JsonObject) {
    Row(Modifier.fillMaxWidth().height(18.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        AndroidMediaMarketCount(row,"favorites_count",Res.string.media_mk_stat_favorites,COUIIcons.Favorites,Modifier.weight(1f))
        AndroidMediaMarketCount(row,"dislikes_count",Res.string.media_mk_stat_dislikes,COUIIcons.Close,Modifier.weight(1f))
    }
}

internal fun LazyListScope.androidMediaWallpaperMarketItems(session:AndroidMediaSession,state:AppState,canvas:AndroidMediaWallpaperCanvas?) {
    item("market-content") { AndroidMediaWallpaperMarketContent(session,state,canvas) }
}
@Composable
private fun AndroidMediaWallpaperMarketContent(session:AndroidMediaSession,state:AppState,canvas:AndroidMediaWallpaperCanvas?) {
    var rows by remember(session) { mutableStateOf<List<JsonObject>>(emptyList()) };var selected by remember(session) { mutableStateOf<JsonObject?>(null) }
    var comments by remember(session) { mutableStateOf<List<JsonObject>>(emptyList()) };var comment by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(0) };var cursor by remember { mutableStateOf("") };var next by remember { mutableStateOf("") }
    val review=stringResource(Res.string.media_host_review);val note=stringResource(Res.string.media_host_write_note)
    suspend fun load(more:Boolean=false) {
        val token=session.marketToken();val cloud=checkNotNull(session.publicCloud)
        val path=when(filter) { 1->"/wallpapers?sort=hot";2->"/me/favorites";else->"/wallpapers" }
        val value=cloud.json(path+(if(more && cursor.isNotBlank()) (if(path.contains('?')) "&" else "?")+"before="+cursor else ""),marketToken=token).jsonObject
        session.requireCurrent();val loaded=androidMediaRows(value)
        rows=(if(more) rows+loaded else loaded).distinctBy { mediaId(it) };next=value.text("next").takeIf { it.matches(Regex("[0-9:]{1,64}")) }.orEmpty()
    }
    LaunchedEffect(session,filter) { while(session.busy) delay(50);session.launch { load() } }
    Column(Modifier.fillMaxWidth()) {
        SegmentButton(items=listOf(stringResource(Res.string.media_host_all),stringResource(Res.string.media_cw_tab_market),stringResource(Res.string.media_host_favorite)),selectedIndex=filter,onSelectedIndexChange={ filter=it;cursor="";selected=null },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp))
        if(selected==null) {
            if(rows.isEmpty()) AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_mk_empty_shared),enabled=!session.busy,onClick={ session.launch { load() } }) } }
            rows.chunked(3).forEach { group -> key("market-grid:"+mediaId(group.first())) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    group.forEach { row -> AndroidMediaWallpaperGridTile(
                        session,androidMediaMarketPreview(row),mediaName(row),onClick={ session.launch {
                            val id=mediaId(row);require(id.matches(Regex("[a-f0-9]{64}")))
                            val cloud=checkNotNull(publicCloud);val token=marketToken()
                            selected=marketRoot(cloud.json("/wallpapers/"+id,marketToken=token))
                            comments=androidMediaRows(cloud.json("/wallpapers/"+id+"/comments",marketToken=token))
                            session.requireCurrent()
                        } },modifier=Modifier.weight(1f),enabled=!session.busy,footerHeight=AndroidMediaWallpaperGridDefaults.MarketFooterHeight) {
                            AndroidMediaMarketCounts(row)
                        } }
                    repeat(3-group.size) { Spacer(Modifier.weight(1f)) }
                }
            } }
            if(next.isNotBlank()) AndroidMediaAction(stringResource(Res.string.media_host_next),{ cursor=next;session.launch { load(true) } },enabled=!session.busy)
        } else {
            val row=checkNotNull(selected);val id=mediaId(row)
            AndroidMediaCard {
                item { AndroidMediaRemoteImage(session,androidMediaMarketPreview(row),mediaName(row),Modifier.padding(12.dp).fillMaxWidth().height(180.dp).clip(RoundedCornerShape(CardDefaults.CornerRadius)),contentScale=ContentScale.Crop) }
                item { BasicComponent(title=mediaName(row),summary=row.text("author_name","authorName")) }
                item { AndroidMediaMarketCounts(row) }
                item { BasicComponent(title=stringResource(Res.string.media_host_favorite),onClick={ session.offer(review,mediaName(row)) {
                    val cloud=checkNotNull(session.publicCloud);val token=session.marketToken();val target=row.text("favorited","favorite")!="true"
                    cloud.json("/wallpapers/"+id+"/favorite",if(target) HttpMethod.Put else HttpMethod.Delete,marketToken=token)
                    selected=marketRoot(cloud.json("/wallpapers/"+id,marketToken=token));true
                } }) }
                item { BasicComponent(title=stringResource(Res.string.media_host_dislike),onClick={ session.offer(review,mediaName(row)) {
                    val cloud=checkNotNull(session.publicCloud);val token=session.marketToken();val target=row.text("disliked")!="true"
                    cloud.json("/wallpapers/"+id+"/dislike",if(target) HttpMethod.Put else HttpMethod.Delete,marketToken=token)
                    selected=marketRoot(cloud.json("/wallpapers/"+id,marketToken=token));true
                } }) }
            }
            AndroidMediaAction(stringResource(Res.string.media_host_apply),{ session.launch {
                if(MediaCapability.WallpaperRendering !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                val size=checkNotNull(canvas);val cloud=checkNotNull(publicCloud);val token=marketToken()
                val bundle=cloud.json("/wallpapers/"+id+"/bundle?download=1",marketToken=token).jsonObject
                val (main,speed)=mediaMarketImages(this,bundle,size,state.vehicle?.shared==true)
                if(state.vehicle?.shared==true) {
                    val home=read("vehicle_home").obj();val spec=mediaWallpaperLocalSpec(home,state.selectedVin,main,speed)
                    host.wallpaper(checkNotNull(identity),"cancel",spec);check(prepareWallpaper(spec,main,speed));offerWallpaperSend(review,note,spec)
                } else {
                    val files=listOf(AppFeatureUploadFile("files","wallpaper-main.jpg","image/jpeg",main.bytes))+listOfNotNull(speed?.let { AppFeatureUploadFile("files","wallpaper-speed.jpg","image/jpeg",it.bytes) })
                    val held=uploadTicket("wallpaper_save",mapOf("wallpaperName" to mediaName(row).take(30)),files)
                    offer(review,mediaName(row)+"\n"+note,listOf(held)) {
                        val saved=send(held);val official=(saved.data as? JsonPrimitive)?.content.orEmpty()
                        if(!saved.ok || !official.matches(Regex("[0-9]+"))) false else { val back=read("wallpaper_detail",mapOf("wallpaperId" to official));val detail=mediaDetail(back.data)
                            read("wallpaper_page",mapOf("pageNum" to "1","pageSize" to "50"));if(back.ok && mediaId(detail)==official && detail.text("state","auditState")!="1") feedback(Res.string.media_host_pending_audit)
                            back.ok && mediaId(detail)==official }
                    }
                }
            } },enabled=!session.busy && canvas!=null)
            AndroidMediaCard {
                item { InputPreference(title=stringResource(Res.string.media_host_comment),value=comment,onValueChange={ comment=it.take(1000);session.dismissReview() }) }
                item { BasicComponent(title=stringResource(Res.string.media_host_save),enabled=comment.isNotBlank() && !session.busy,onClick={ val text=comment.trim();session.offer(review,text) {
                    val cloud=checkNotNull(session.publicCloud);val token=session.marketToken();check(session.reserveMarket("comment\n"+id+"\n"+text))
                    cloud.json("/wallpapers/"+id+"/comments",HttpMethod.Post,mediaJson("content" to text,"author_name" to (state.account?.name ?: "")),marketToken=token)
                    comments=androidMediaRows(cloud.json("/wallpapers/"+id+"/comments",marketToken=token));comment="";comments.any { it.text("content")==text }
                } }) }
                comments.forEach { entry -> item(key=mediaId(entry)) { BasicComponent(title=entry.text("author_name","authorName"),summary=entry.text("content")) } }
            }
            AndroidMediaAction(stringResource(Res.string.media_cm_cancel),{ selected=null;session.dismissReview() })
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
internal suspend fun mediaMarketImages(session:AndroidMediaSession,bundle:JsonObject,canvas:AndroidMediaWallpaperCanvas,png:Boolean):Pair<MediaAsset,MediaAsset?> {
    val root=marketRoot(bundle);val manifest=mediaDetail(root["manifest"]);val version=manifest.text("v").toIntOrNull() ?: error("MANIFEST_VERSION");require(version in 1..3)
    val dimensions=manifest["canvas"] as? JsonObject ?: error("MANIFEST_CANVAS");val speedBox=manifest["speedBox"] as? JsonObject ?: error("MANIFEST_SPEED")
    fun dimension(row:JsonObject,key:String)=(row.text(key).toDoubleOrNull()?.takeIf { it.isFinite() && it in 1.0..4096.0 }?.roundToInt() ?: error("MANIFEST_DIMENSION"))
    val canvasW=dimension(dimensions,"w");val canvasH=dimension(dimensions,"h");val speedW=dimension(speedBox,"w");val speedH=dimension(speedBox,"h")
    val files=root["files"] as? JsonObject ?: error("BUNDLE_FILES");val layers=(manifest["layers"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty();require(layers.size in 1..2)
    suspend fun layer(index:Int,key:String,w:Int,h:Int,targetW:Int,targetH:Int):MediaAsset {
        val row=layers[index];require(row.text("key")==key);val source=row.text("source").ifBlank { key };require(source==key || key=="speed" && source=="main")
        val file=if(version==1) key+".jpg" else source+"-source."+if(version>=3) "png" else "jpg"
        val encoded=(files[file] as? JsonPrimitive)?.content ?: error("BUNDLE_SOURCE");require(encoded.length in 8..(12*1024*1024))
        val bytes=Base64.Default.decode(encoded);require(bytes.size in 1..8*1024*1024)
        val sourceW=dimension(row,"width");val sourceH=dimension(row,"height");val zoom=row.text("zoom").toFloatOrNull()?.takeIf { it.isFinite() && it in 1f..128f } ?: error("MANIFEST_ZOOM")
        val scale=max(w.toFloat()/sourceW,h.toFloat()/sourceH)*zoom
        fun pan(axis:String,room:Float):Float { val value=row.text(axis).toFloatOrNull()?.takeIf { it.isFinite() } ?: error("MANIFEST_PAN");return if(room>0) (value/room).coerceIn(-1f,1f) else 0f }
        val rendered=checkNotNull(session.host.renderWallpaper(MediaAsset(file,"image/jpeg",bytes,width=sourceW,height=sourceH),MediaRasterSpec(w,h,png,zoom,pan("panX",(sourceW*scale-w)/2),pan("panY",(sourceH*scale-h)/2))))
        session.requireCurrent();return if(w==targetW && h==targetH) rendered else checkNotNull(session.host.renderWallpaper(rendered,MediaRasterSpec(targetW,targetH,png)))
    }
    val main=layer(0,"main",canvasW,canvasH,canvas.width,canvas.height)
    val speed=if(layers.size==2) layer(1,"speed",speedW,speedH,canvas.speed.pixelWidth,canvas.speed.pixelHeight) else null
    return main to speed
}

@Composable
internal fun AndroidMediaWallpaperPublishAction(session:AndroidMediaSession,state:AppState,row:JsonObject,canvas:AndroidMediaWallpaperCanvas?) {
    val review=stringResource(Res.string.media_host_review)
    AndroidMediaAction(stringResource(Res.string.media_host_publish),{ session.launch {
        val size=checkNotNull(canvas);val id=mediaId(row);val detail=mediaDetail(read("wallpaper_detail",mapOf("wallpaperId" to id)).data)
        require(mediaId(detail)==id && detail.text("state","auditState")=="1")
        val cloud=checkNotNull(publicCloud);val token=marketToken();val config=cloud.json("/config").jsonObject
        val siteKey=config.text("siteKey");require(config.text("localTest")=="true" || siteKey.matches(Regex("0x[A-Za-z0-9_-]{8,64}")))
        val areas=mediaWallpaperAreas(detail)
        suspend fun image(type:String,w:Int,h:Int):MediaAsset? { val area=areas.firstOrNull { it.text("type","areaType")==type } ?: return null;val url=checkNotNull(cloud.authorize(area.text("url","subjectUrl")));val bytes=cloud.asset(url,8*1024*1024);return host.renderWallpaper(MediaAsset("source.jpg","image/jpeg",bytes),MediaRasterSpec(w,h)) }
        val main=checkNotNull(image("2",size.width,size.height));val speed=image("1",size.speed.pixelWidth,size.speed.pixelHeight)
        val layers=listOf(mediaJson("key" to "main","source" to "main","width" to size.width,"height" to size.height,"zoom" to 1,"panX" to 0,"panY" to 0))+listOfNotNull(speed?.let { mediaJson("key" to "speed","source" to "speed","width" to it.width,"height" to it.height,"zoom" to 1,"panX" to 0,"panY" to 0) })
        val manifest=mediaJson("v" to 2,"name" to mediaName(detail).trim().take(24),"canvas" to mediaJson("w" to size.width,"h" to size.height),"speedBox" to mediaJson("w" to size.speed.width,"h" to size.speed.height,"left" to size.speed.left,"top" to size.speed.top),"layers" to JsonArray(layers),"order" to JsonArray(listOf(JsonPrimitive("main"))+listOfNotNull(speed?.let { JsonPrimitive("speed") })))
        val files=listOf(AppFeatureUploadFile("main-source.jpg","main-source.jpg","image/jpeg",main.bytes))+listOfNotNull(speed?.let { AppFeatureUploadFile("speed-source.jpg","speed-source.jpg","image/jpeg",it.bytes) })
        offer(review,mediaName(detail)) {
            val challenge=if(config.text("localTest")=="true") "" else checkNotNull(host.marketChallenge(siteKey));requireCurrent()
            check(reserveMarket("publish\n"+id+"\n"+manifest.toString()))
            val response=cloud.publish(linkedMapOf("manifest" to manifest.toString(),"challenge" to challenge,"author_name" to state.account?.name.orEmpty(),"official_id" to id,"created_day" to mediaChinaDay(Clock.System.now().toEpochMilliseconds())),files,token)
            val marketId=response.text("id","wallpaperId").ifBlank { (response["data"] as? JsonObject)?.text("id").orEmpty() }
            if(!marketId.matches(Regex("[a-f0-9]{64}"))) false else mediaId(marketRoot(cloud.json("/wallpapers/"+marketId,marketToken=token)))==marketId
        }
    } },enabled=!session.busy && canvas!=null && state.vehicle?.shared==false && row.text("state","auditState")=="1")
}

internal fun mediaChinaDay(nowMillis:Long):String {
    val z=MathFloorDiv(nowMillis+8*60*60*1000,86_400_000)+719468
    val era=(if(z>=0) z else z-146096)/146097;val doe=z-era*146097
    val yoe=(doe-doe/1460+doe/36524-doe/146096)/365;var year=yoe+era*400
    val doy=doe-(365*yoe+yoe/4-yoe/100);val mp=(5*doy+2)/153;val day=doy-(153*mp+2)/5+1
    val month=mp+(if(mp<10) 3 else -9);if(month<=2) year++
    return year.toString().padStart(4,'0')+"-"+month.toString().padStart(2,'0')+"-"+day.toString().padStart(2,'0')
}
private fun MathFloorDiv(value:Long,divisor:Long):Long { val q=value/divisor;return if(value%divisor<0) q-1 else q }
