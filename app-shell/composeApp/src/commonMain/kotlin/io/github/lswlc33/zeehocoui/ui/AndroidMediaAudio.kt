package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.*
import io.github.suqi8.coui.kmp.preference.*
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

private fun mediaAudioCapability(value:JsonElement?):JsonObject? = when(value) {
    is JsonObject -> if(value.text("commond","settingCode","code")=="101") value else value.values.firstNotNullOfOrNull(::mediaAudioCapability)
    is JsonArray -> value.firstNotNullOfOrNull(::mediaAudioCapability)
    else -> null
}
private fun audioActions(root: JsonObject): List<JsonObject> = (root["actions"] as? JsonArray).orEmpty()
    .filterIsInstance<JsonObject>().filter { it.text("code").toIntOrNull() in 1..4 }.distinctBy { it.text("code") }

internal suspend fun AndroidMediaSession.loadAudio():Map<String,List<JsonObject>> {
    val capability=mediaAudioCapability(read("vehicle_set_items").data)
    val flag=capability?.text("settingFlag")?.ifBlank { "1" } ?: "1"
    val root = read("custom_audio_list", mapOf("settingFlag" to flag)).takeIf { it.ok }?.obj() ?: return emptyMap()
    val choices = mutableMapOf<String, List<JsonObject>>()
    for (action in audioActions(root)) {
        val code = action.text("code")
        val options = read("custom_audio_list", mapOf("settingFlag" to flag, "vehicleAction" to code))
        if (options.ok) choices[code] = androidMediaRows(options.data)
    }
    return choices
}
internal suspend fun AndroidMediaSession.preview(row:JsonObject) {
    if(MediaCapability.Playback !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return }
    val cloud=checkNotNull(publicCloud);val url=cloud.authorize(row.text("audioUrl","url")) ?: error("INVALID_AUDIO_URL")
    val bytes=cloud.asset(url,8*1024*1024);requireCurrent()
    check(host.previewAudio(MediaAsset(mediaName(row),"audio/mpeg",bytes)))
}
internal suspend fun AndroidMediaSession.offerAudioUpload(asset:MediaAsset,name:String,title:String,onVerified:suspend(JsonObject)->Unit={}) {
    require(name.isNotBlank() && name.length<=30 && asset.bytes.size in 1..200_000)
    val ticket=uploadTicket("custom_audio_add",mapOf("name" to name),listOf(AppFeatureUploadFile("file","soundEffect.mp3","multipart/form-data",asset.bytes)))
    offer(title,name+" · "+asset.bytes.size+" B"+"\n"+getString(Res.string.media_host_write_note),listOf(ticket)) {
        val accepted=send(ticket);val id=accepted.obj().text("id","audioId")
        val readback=read("custom_audio_list",mapOf("settingFlag" to "1"))
        val row=androidMediaRows(readback.data).singleOrNull { it.text("id","audioId")==id && it.text("showName","audioName","name")==name }
        if(accepted.ok && id.isNotBlank() && row!=null) { onVerified(row);true } else false
    }
}

@Composable
internal fun AndroidMediaAudioPage(state:AppState,repository:AppRepository,onBack:()->Unit,onOpen:(String)->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession(repository)
    var uploadOpen by remember { mutableStateOf(false) };var audioName by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<MediaAsset?>(null) };var start by remember { mutableStateOf(0f) };var end by remember { mutableStateOf(1f) }
    var options by remember { mutableStateOf<Map<String,List<JsonObject>>>(emptyMap()) }
    val catalog = session.records["custom_audio_list"]
    val rows = if (catalog == null) androidMediaAudioRows(state) else androidMediaRows(catalog)
    val actions = if (catalog == null) androidMediaAudioActions(state) else audioActions(session.obj("custom_audio_list"))
    val review=stringResource(Res.string.media_host_review)
    fun refresh() { session.launch("audio-refresh") { options=loadAudio() } }
    LaunchedEffect(session) { if(state.vehicle!=null) refresh() }
    CouiPage(title=stringResource(Res.string.media_cm_audio_title),modifier=modifier,onBack=onBack,
        actions={ IconButton(onClick=::refresh,enabled=!session.isBusy("audio-refresh")) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cm_refresh)) } },
        overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        item("market") { AndroidMediaCard { item { ArrowPreference(title=stringResource(Res.string.media_am_title),summary=stringResource(Res.string.media_am_entry_hint),onClick={ onOpen("audio_market") }) } } }
        item("instrument") { AndroidMediaCard { item { ArrowPreference(title=stringResource(Res.string.media_cm_sound_apply),onClick={ onOpen("sound_apply/0/0") }) } } }
        if(state.vehicle==null) item("status") { AndroidMediaCard { item { BasicComponent(summary=stringResource(Res.string.media_cm_need_vehicle)) } } }
        item("upload_toggle") { PreferenceCategory(title=stringResource(Res.string.media_cm_upload));TextButton(text=stringResource(if(uploadOpen) Res.string.media_cm_upload_collapse else Res.string.media_cm_upload_expand),onClick={ uploadOpen=!uploadOpen },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=8.dp)) }
        if(uploadOpen) {
            item("upload") { AndroidMediaCard {
                item { BasicComponent(summary=stringResource(Res.string.media_cm_upload_hint)) }
                item { ArrowPreference(title=stringResource(Res.string.media_cm_choose_audio),summary=picked?.name,enabled=!session.isBusy("audio-pick"),onClick={ session.launch("audio-pick") {
                    if(MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                    host.pick(MediaAssetKind.Audio)?.let { requireCurrent();picked=it;start=0f;end=1f;audioName=it.name.substringBeforeLast('.').take(30) }
                } }) }
                item { InputPreference(value=audioName,onValueChange={ audioName=it.take(30);session.dismissReview() },title=stringResource(Res.string.media_cm_audio_name),hint=stringResource(Res.string.media_cm_audio_name_hint)) }
                item { BasicComponent(summary=stringResource(Res.string.media_sa_edit_limits)) }
                if(picked!=null) {
                    item { SliderPreference(title=stringResource(Res.string.media_host_edit_start),value=start,valueRange=0f..1f,onValueChange={ start=it.coerceAtMost((end-0.01f).coerceAtLeast(0f));session.dismissReview() }) }
                    item { SliderPreference(title=stringResource(Res.string.media_host_edit_end),value=end,valueRange=0f..1f,onValueChange={ end=it.coerceAtLeast((start+0.01f).coerceAtMost(1f));session.dismissReview() }) }
                }
            } }
            item("upload_once") { AndroidMediaNote(stringResource(Res.string.media_cm_upload_once_hint)) }
            item("upload_send") { AndroidMediaAction(stringResource(Res.string.media_cm_upload_send),{ session.launch("audio-upload") {
                val source=checkNotNull(picked);val name=audioName.trim();val asset=checkNotNull(host.prepareAudio(source,(start*source.durationMs).toLong(),(end*source.durationMs).toLong()));requireCurrent()
                offerAudioUpload(asset,name,review) { picked=null;audioName="";options=loadAudio() }
            } },enabled=!session.isBusy("audio-upload") && picked!=null && audioName.isNotBlank() && state.vehicle?.shared==false) }
        }
        if(actions.isNotEmpty()) item("vehicle_actions") { PreferenceCategory(title=stringResource(Res.string.media_cm_vehicle_actions));AndroidMediaCard {
            actions.forEach { action -> item(key=action.text("code")) {
                val code=action.text("code");val choices=options[code].orEmpty().ifEmpty { rows }
                CouiOverlayLifetime { OverlayDropdownPreference(title=action.text("name").ifBlank { stringResource(Res.string.media_cm_vehicle_actions) },
                    entry=DropdownEntry(title=action.text("audioName").ifBlank { stringResource(Res.string.media_cm_unavailable) },items=choices.map { audio -> DropdownItem(text=mediaName(audio).ifBlank { stringResource(Res.string.media_cm_unnamed) },selected=audio.text("id","audioId")==action.text("audioId"),onClick={ onOpen("sound_apply/" + audio.text("id", "audioId") + "/" + code) }) }),enabled=!session.isBusy("audio-refresh") && choices.isNotEmpty()) }
            } }
        } }
        item("audio_list") { PreferenceCategory(title=stringResource(Res.string.media_cm_audio_list));if(rows.none { it.text("id","audioId")!="0" }) AndroidMediaCard { item { BasicComponent(summary=stringResource(Res.string.media_cm_audio_empty)) } } }
        rows.filter { it.text("id","audioId")!="0" }.distinctBy { it.text("id","audioId") }.forEach { audio -> item("audio:"+audio.text("id","audioId")) { Box(Modifier.animateItem()) { AndroidMediaCard { item { BasicComponent(title=mediaName(audio).ifBlank { stringResource(Res.string.media_cm_unnamed) },endActions={ Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            IconButton(onClick={ session.launch("audio-preview:"+audio.text("id","audioId")) { preview(audio) } },enabled=!session.isBusy("audio-preview:"+audio.text("id","audioId"))) { Icon(COUIIcons.Play,stringResource(Res.string.media_cm_preview)) }
            IconButton(onClick={ session.launch("audio-delete:"+audio.text("id","audioId")) { val id=audio.text("id","audioId");offerWrite(review,mediaName(audio),"custom_audio_delete",body=mediaJson("vinNo" to state.selectedVin,"audioId" to id,"cacheAudioId" to "")) { result -> val after=read("custom_audio_list",mapOf("settingFlag" to "1"));mediaMutationAccepted(result) && after.ok && androidMediaRows(after.data).none { it.text("id","audioId")==id } } } },enabled=!session.isBusy("audio-delete:"+audio.text("id","audioId")) && state.vehicle?.shared==false) { Icon(COUIIcons.Delete,stringResource(Res.string.media_cm_delete)) }
        } }) } } } } }
    }
}

@Composable
internal fun AndroidMediaAudioMarketPage(onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession()
    var catalog by remember { mutableStateOf<List<JsonObject>>(emptyList()) };var hidden by remember { mutableStateOf<Set<String>?>(null) }
    var category by remember { mutableStateOf(0) };var query by remember { mutableStateOf("") };var page by remember { mutableStateOf(1) }
    val review=stringResource(Res.string.media_host_review)
    fun refresh() { session.launch("market-refresh") {
        hidden=null
        val root=Json.parseToJsonElement(Res.readBytes("files/coui_audio_market.json").decodeToString()).jsonObject
        val loaded=(root["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val blocked=checkNotNull(publicCloud).audioHidden();requireCurrent();catalog=loaded;hidden=blocked;page=1
    } }
    LaunchedEffect(session) { refresh() }
    val categories=listOf("")+catalog.map { it.text("category") }.filter(String::isNotBlank).distinct()
    val visible=if(hidden==null) emptyList() else catalog.filter { mediaId(it).isNotBlank() && mediaId(it) !in hidden.orEmpty() &&
        (category==0 || it.text("category")==categories.getOrNull(category)) && (query.isBlank() || (mediaName(it)+it.text("tags")).contains(query,true)) }
    CouiPage(title=stringResource(Res.string.media_am_title),modifier=modifier,onBack=onBack,
        actions={ IconButton(onClick=::refresh,enabled=!session.isBusy("market-refresh")) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cm_refresh)) } },
        overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        if(hidden==null) item("status") { AndroidMediaNote(stringResource(Res.string.media_am_unavailable_hint)) }
        item("filter") { ChipTabRow(tabs=categories.map { it.ifBlank { stringResource(Res.string.media_host_all) } },selectedTabIndex=category.coerceAtMost(categories.lastIndex),onTabSelected={ category=it;page=1 },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=10.dp))
            AndroidMediaCard { item { InputPreference(value=query,onValueChange={ query=it;page=1 },title=stringResource(Res.string.media_host_search)) } } }
        visible.drop((page-1)*12).take(12).forEach { row -> item("sound:"+mediaId(row)) { Box(Modifier.animateItem()) { AndroidMediaCard { item {
            BasicComponent(title=mediaName(row),summary=row.text("author"),endActions={ Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                IconButton(onClick={ session.launch("market-preview:"+mediaId(row)) { preview(row) } },enabled=!session.isBusy("market-preview:"+mediaId(row))) { Icon(COUIIcons.Play,stringResource(Res.string.media_cm_preview)) }
                TextButton(text=stringResource(Res.string.media_host_apply),enabled=!session.isBusy("market-apply:"+mediaId(row)),onClick={ session.launch("market-apply:"+mediaId(row)) {
                    if(MediaCapability.AudioEditing !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                    val cloud=checkNotNull(publicCloud);val url=cloud.authorize(row.text("url")) ?: error("INVALID_AUDIO_URL")
                    val source=MediaAsset(mediaName(row),"audio/mpeg",cloud.asset(url,8*1024*1024),durationMs=row.text("duration_ms").toLongOrNull() ?: 0)
                    val duration=source.durationMs.coerceAtMost(60_000);val prepared=checkNotNull(host.prepareAudio(source,0,duration));requireCurrent()
                    offerAudioUpload(prepared,mediaName(row).take(30),review)
                } })
            } })
        } } } } }
        item("pagination") { Row(Modifier.fillMaxWidth().padding(16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(text=stringResource(Res.string.media_am_prev),enabled=page>1,onClick={ page-- },modifier=Modifier.weight(1f))
            Text(stringResource(Res.string.media_am_page,page))
            TextButton(text=stringResource(Res.string.media_am_next),enabled=page*12<visible.size,onClick={ page++ },modifier=Modifier.weight(1f))
        } }
        if(visible.isEmpty()) item("empty") { AndroidMediaCard { item { BasicComponent(title=stringResource(Res.string.media_am_unavailable),summary=stringResource(Res.string.media_am_retry_hint),onClick=::refresh) } } }
    }
}

@Composable
internal fun AndroidMediaSoundApplyPage(route:String,state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    val parts=route.split('/');val id=parts.getOrNull(1).orEmpty();val local=id in setOf("","0","local") && parts.getOrNull(2).orEmpty() in setOf("","0")
    var slot by remember { mutableStateOf(parts.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..4 } ?: 1) }
    var options by remember { mutableStateOf<Map<String,List<JsonObject>>>(emptyMap()) };var selected by remember { mutableStateOf<JsonObject?>(null) }
    var picked by remember { mutableStateOf<MediaAsset?>(null) };var payload by remember { mutableStateOf<ByteArray?>(null) }
    var start by remember { mutableStateOf(0f) };var end by remember { mutableStateOf(1f) };var device by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    val review=stringResource(Res.string.media_host_review);val writeNote=stringResource(Res.string.media_cs_write_note)
    fun refresh() { session.launch("sound-refresh") {
        options=loadAudio();selected=options[slot.toString()]?.firstOrNull { it.text("id","audioId")==id }
            ?: options.values.asSequence().flatten().firstOrNull { it.text("id","audioId")==id }
            ?: rows("custom_audio_list").firstOrNull { it.text("id","audioId")==id };payload=null
    } }
    LaunchedEffect(session,slot) { if(state.vehicle!=null) refresh() }
    val actions = audioActions(session.obj("custom_audio_list"))
    val devices=androidMediaRows(snapshot.sound["devices"])
    val directSound=MediaCapability.SoundDirect in session.host.capabilities
    val soundHome=if(directSound) androidMediaVehicleHome(state) else JsonObject(emptyMap())
    val soundAddress=soundHome.text("bluetoothAddress")
    val soundName=soundHome.text("multimediaBluetoothName")
    val homeTargetReady=soundAddress.isNotBlank() && soundName.isNotBlank()
    val selectedDevice=devices.firstOrNull { it.text("address")==device }
    val soundTarget=if(directSound) soundAddress.takeIf { homeTargetReady }.orEmpty() else selectedDevice?.text("address").orEmpty()
    val soundTargetName=if(directSound) soundName else selectedDevice?.text("name").orEmpty()
    val connectionSummary=if(directSound) snapshot.sound.text("reason").ifBlank {
        if(!homeTargetReady) stringResource(Res.string.media_cs_target_missing)
        else listOf(soundName,soundAddress).filter { it.isNotBlank() }.joinToString(" · ")
    } else snapshot.sound.text("reason","state").ifBlank { stringResource(Res.string.media_cs_idle) }
    CouiPage(title=stringResource(Res.string.media_cs_title),modifier=modifier,onBack=onBack,
        actions={ IconButton(onClick=::refresh,enabled=!session.isBusy("sound-refresh")) { Icon(COUIIcons.Refresh,stringResource(Res.string.media_cm_refresh)) } },
        overlays={ AndroidMediaSessionOverlays(session) },snackbarHostState=session.snackbar) {
        if(session.unconfirmed) item("unconfirmed") { AndroidMediaNote(stringResource(Res.string.media_host_unconfirmed)) }
        item(if(local) "local_prepare" else "download_prepare") { PreferenceCategory(title=stringResource(if(local) Res.string.media_sa_local_prepare else Res.string.media_sa_download_prepare));AndroidMediaCard {
            item { BasicComponent(title=selected?.let(::mediaName) ?: picked?.name ?: stringResource(Res.string.media_sa_no_audio),summary=stringResource(if(local) Res.string.media_sa_edit_limits else Res.string.media_sa_prepare_hint)) }
            if(local) { item { InputPreference(value=name,onValueChange={ name=it.take(30);session.dismissReview() },title=stringResource(Res.string.media_cm_audio_name)) }
                item { SliderPreference(title=stringResource(Res.string.media_host_edit_start),value=start,valueRange=0f..1f,onValueChange={ start=it.coerceAtMost((end-0.01f).coerceAtLeast(0f));payload=null;session.dismissReview() }) }
                item { SliderPreference(title=stringResource(Res.string.media_host_edit_end),value=end,valueRange=0f..1f,onValueChange={ end=it.coerceAtLeast((start+0.01f).coerceAtMost(1f));payload=null;session.dismissReview() }) }
            }
            if(payload!=null) item { BasicComponent(summary=stringResource(Res.string.media_host_verified)) }
        }
            if(local) AndroidMediaAction(stringResource(Res.string.media_sa_choose_audio),{ session.launch("sound-pick") {
                if(MediaCapability.Files !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
                host.pick(MediaAssetKind.Audio)?.let { requireCurrent();picked=it;name=it.name.substringBeforeLast('.').take(30);payload=null;selected=null;start=0f;end=1f }
            } },enabled=!session.isBusy("sound-pick"))
            AndroidMediaAction(stringResource(if(local) Res.string.media_sa_prepare_local else Res.string.media_sa_prepare_download),{ session.launch(if(local) "sound-prepare-local" else "sound-prepare-download") {
                if(local) { val source=checkNotNull(picked);val prepared=checkNotNull(host.prepareAudio(source,(source.durationMs*start).toLong(),(source.durationMs*end).toLong()));requireCurrent()
                    offerAudioUpload(prepared,name.trim(),review) { row -> selected=row;payload=null }
                } else {
                    val row=checkNotNull(selected);val cloud=checkNotNull(publicCloud);val url=cloud.authorize(row.text("audioUrl","url")) ?: error("INVALID_AUDIO_URL")
                    payload=cloud.asset(url,200_000);requireCurrent()
                }
            } },enabled=!session.isBusy(if(local) "sound-prepare-local" else "sound-prepare-download") && (if(local) picked!=null && name.isNotBlank() else selected!=null))
            if(local && selected!=null) AndroidMediaAction(stringResource(Res.string.media_sa_prepare_download),{ session.launch("sound-prepare-download") { val row=checkNotNull(selected);val cloud=checkNotNull(publicCloud);val url=checkNotNull(cloud.authorize(row.text("audioUrl","url")));payload=cloud.asset(url,200_000) } },enabled=!session.isBusy("sound-prepare-download"))
        }
        item("connection") { PreferenceCategory(title=stringResource(Res.string.media_cs_connection));AndroidMediaCard {
            item { BasicComponent(title=state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle),summary=connectionSummary) }
            if(!directSound) devices.forEach { row -> item(key=row.text("address")) { BasicComponent(title=row.text("name"),summary=if(device==row.text("address")) stringResource(Res.string.media_host_selected) else "",onClick={ device=row.text("address");session.dismissReview() }) } }
        };if(!directSound) AndroidMediaAction(stringResource(Res.string.media_cs_scan),{ session.launch("sound-scan") {
            if(MediaCapability.SoundTransfer !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch };check(host.scanSound(checkNotNull(identity)))
        } },enabled=!session.isBusy("sound-scan")) }
        item("write") { PreferenceCategory(title=stringResource(Res.string.media_cs_write_title));AndroidMediaCard {
            item { CouiOverlayLifetime { OverlayDropdownPreference(title=stringResource(Res.string.media_cs_slots),items=actions.map { it.text("name","code") },selectedIndex=actions.indexOfFirst { it.text("code").toIntOrNull()==slot }.coerceAtLeast(0),onSelectedIndexChange={ index -> actions.getOrNull(index)?.text("code")?.toIntOrNull()?.let { slot=it;payload=null;session.dismissReview() } },enabled=actions.isNotEmpty() && !session.isBusy("sound-write")) } }
            if(actions.isEmpty()) item { BasicComponent(summary=stringResource(Res.string.media_cs_empty_slots)) }
            item { BasicComponent(title=selected?.let(::mediaName) ?: stringResource(Res.string.media_sa_no_audio),summary=writeNote) }
        };AndroidMediaAction(stringResource(Res.string.media_cs_write),{ session.launch("sound-write") {
            if(MediaCapability.SoundTransfer !in host.capabilities) { feedback(Res.string.media_host_native_unsupported);return@launch }
            val captured=checkNotNull(identity);val audio=checkNotNull(selected);val bytes=checkNotNull(payload).copyOf();val target=soundTarget;val targetName=soundTargetName;val targetSlot=slot
            val number=audio.text("audioNo").toIntOrNull() ?: error("NO_AUDIO_NUMBER")
            val held=ticket("set_property",body=mediaJson("commond" to "101","commondParam" to mediaJson("soundType" to targetSlot,"nr" to number.toString()).toString(),"relatedFunctions" to null,"vcu" to captured.vin,"version" to "v2"))
            offer(review,mediaName(audio)+"\n"+writeNote,listOf(held)) {
                if(!host.sendSound(captured,target,targetName,number,bytes)) false else {
                    val saved=send(held);val back=read("custom_audio_list",mapOf("settingFlag" to "1","vehicleAction" to targetSlot.toString()))
                    val bound=(back.obj()["actions"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.singleOrNull { it.text("code").toIntOrNull()==targetSlot }
                    payload=null;saved.ok && back.ok && bound?.text("audioId")==audio.text("id","audioId")
                }
            }
        } },enabled=!session.isBusy("sound-write") && payload!=null && selected!=null && soundTarget.isNotBlank() && actions.any { it.text("code").toIntOrNull()==slot }) }
    }
}
