package io.github.lswlc33.zeehocoui.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehocoui.data.*
import io.github.lswlc33.zeehocoui.platform.*
import io.github.lswlc33.zeehocoui.resources.*
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.preference.*
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AndroidMediaCastPage(state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState()
    var manualMode by remember { mutableStateOf(false) };var tier by remember { mutableStateOf(0) }
    val review=stringResource(Res.string.media_host_review);val startHint=stringResource(Res.string.media_cmc_start_hint)
    val home=session.obj("vehicle_home").ifEmpty { androidMediaVehicleHome(state) }
    LaunchedEffect(session) { if(state.vehicle!=null) session.launch { read("vehicle_home") } }
    LaunchedEffect(session,home) { val id=session.identity ?: return@LaunchedEffect
        while(true) { if(MediaCapability.ScreenCast in session.host.capabilities) session.host.cast(id,"status",home);delay(1_000) }
    }
    fun native(action:String) { session.launch {
        if(MediaCapability.ScreenCast !in host.capabilities) { feedback=Res.string.media_host_native_unsupported;return@launch }
        check(host.cast(checkNotNull(identity),action,home,listOf("auto","compatibility","performance","safe")[tier]))
    } }
    CouiPage(title=stringResource(Res.string.media_cm_cast_title),modifier=modifier,onBack=onBack,overlays={ AndroidMediaSessionOverlays(session) }) {
        item("feedback") { AndroidMediaSessionNote(session) }
        item("wifi") { PreferenceCategory(title=stringResource(Res.string.media_cmc_step_wifi))
            SegmentButton(items=listOf(stringResource(Res.string.media_cmc_wifi_auto),stringResource(Res.string.media_cmc_wifi_manual)),selectedIndex=if(manualMode) 1 else 0,onSelectedIndexChange={ manualMode=it==1 },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=8.dp))
            if(!manualMode) AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_connect_now),{ native("connect") },enabled=!session.busy && state.vehicle!=null)
            else { AndroidMediaCard {
                item { BasicComponent(title=stringResource(Res.string.media_cwt_ssid),summary=snapshot.cast.text("ssid").ifBlank { stringResource(Res.string.media_cmc_profile_unavailable) },onClick={ session.launch { host.copyText(snapshot.cast.text("ssid")) } }) }
                item { BasicComponent(title=stringResource(Res.string.media_cwt_password),summary=snapshot.cast.text("password").ifBlank { stringResource(Res.string.media_cmc_profile_unavailable) },onClick={ session.launch { host.copyText(snapshot.cast.text("password")) } }) }
            };AndroidMediaAction(stringResource(Res.string.media_cmc_wifi_settings),{ native("wifi-settings") }) }
        }
        item("start") { PreferenceCategory(title=stringResource(Res.string.media_cmc_step_cast))
            SegmentButton(items=listOf(stringResource(Res.string.media_cm_quality_auto),stringResource(Res.string.media_cm_quality_compatibility),stringResource(Res.string.media_cm_quality_performance),stringResource(Res.string.media_cm_quality_safe)),selectedIndex=tier,onSelectedIndexChange={ tier=it;session.dismissReview() },modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=12.dp))
            AndroidMediaCard { item { BasicComponent(summary=startHint) } }
            AndroidMediaAction(stringResource(Res.string.media_cm_start),{ session.offer(review,startHint) {
                if(MediaCapability.ScreenCast !in session.host.capabilities) { session.feedback=Res.string.media_host_native_unsupported;false }
                else session.host.cast(checkNotNull(session.identity),"start",home,listOf("auto","compatibility","performance","safe")[tier])
            } },enabled=!session.busy && state.vehicle!=null)
            if(snapshot.cast.text("sessionActive")=="true") AndroidMediaAction(stringResource(Res.string.media_host_stop),{ native("stop") })
        }
        item("diagnostics") { PreferenceCategory(title=stringResource(Res.string.media_cmc_log_title));AndroidMediaCard { item { BasicComponent(summary=snapshot.cast.text("phase","reason").ifBlank { stringResource(Res.string.media_cmc_log_empty) }) } } }
    }
}

@Composable
internal fun AndroidMediaCarLifePage(state:AppState,onBack:()->Unit,modifier:Modifier) {
    val session=rememberAndroidMediaSession();val snapshot by session.host.snapshot.collectAsState();val scope=rememberCoroutineScope()
    val status=snapshot.carLife
    var left by remember { mutableStateOf(0f) };var right by remember { mutableStateOf(0f) };var top by remember { mutableStateOf(0f) };var bottom by remember { mutableStateOf(0f) }
    val previewColor=COUITheme.colorScheme.primary
    val review=stringResource(Res.string.media_host_review);val writeHint=stringResource(Res.string.media_host_write_note)
    fun native(action:String,args:JsonObject=mediaJson()) { session.launch {
        if(MediaCapability.CarLife !in host.capabilities) { feedback=Res.string.media_host_native_unsupported;return@launch }
        check(host.carLife(checkNotNull(identity),action,args))
    } }
    fun area() { val id=session.identity ?: return;val args=mediaJson("left" to left,"right" to right,"top" to top,"bottom" to bottom)
        scope.launch { if(session.current() && MediaCapability.CarLife in session.host.capabilities) session.host.carLife(id,"area",args) }
    }
    CouiPage(title=stringResource(Res.string.media_cl_title),modifier=modifier,onBack=onBack,overlays={ AndroidMediaSessionOverlays(session) }) {
        item("feedback") { AndroidMediaSessionNote(session) }
        item("connection") { PreferenceCategory(title=stringResource(Res.string.media_cl_instrument));AndroidMediaCard {
            item { BasicComponent(title=state.vehicle?.name ?: stringResource(Res.string.media_cs_vehicle),summary=status.text("connection").ifBlank { stringResource(Res.string.media_connection_unknown) }) }
            item { BasicComponent(title=stringResource(if(status.text("connected")=="true") Res.string.media_cl_disconnect else Res.string.media_cl_connect),onClick={ native(if(status.text("connected")=="true") "disconnect" else "scan") }) }
            androidMediaRows(status["peers"]).forEach { peer -> item(key=peer.text("address")) { BasicComponent(title=peer.text("name"),enabled=!session.busy,onClick={ native("connect",mediaJson("address" to peer.text("address"))) }) } }
        } }
        item("source") { AndroidMediaCard {
            item { BasicComponent(title=stringResource(if(status.text("carLifeRunning")=="true") Res.string.media_cl_stop_source else Res.string.media_cl_start_source),summary=status.text("source"),onClick={ native(if(status.text("carLifeRunning")=="true") "stop-source" else "source") }) }
            item { BasicComponent(title=stringResource(if(status.text("outputRunning")=="true") Res.string.media_cl_stop_output else Res.string.media_cl_send_output),summary=status.text("output"),onClick={ session.offer(review,writeHint) { session.host.carLife(checkNotNull(session.identity),if(status.text("outputRunning")=="true") "stop-output" else "output") } }) }
            item { BasicComponent(title=stringResource(Res.string.media_cl_test_pattern),onClick={ session.offer(review,writeHint) { session.host.carLife(checkNotNull(session.identity),"test") } }) }
            if(status.text("highRateSupported")=="true") item { CouiOverlayLifetime { OverlayDropdownPreference(title=stringResource(Res.string.media_host_status),items=listOf("20 FPS","30 FPS","60 FPS"),selectedIndex=listOf("20","30","60").indexOf(status.text("fps")).coerceAtLeast(0),onSelectedIndexChange={ native("fps",mediaJson("fps" to listOf(20,30,60)[it])) }) } }
        } }
        item("display-area") { PreferenceCategory(title=stringResource(Res.string.media_cl_display));Card(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=16.dp)) {
            Canvas(Modifier.fillMaxWidth().padding(16.dp).aspectRatio(16f/9f).clip(RoundedCornerShape(12.dp)).background(COUITheme.colorScheme.backgroundWithCard)) {
                drawRect(previewColor,Offset(size.width*left,size.height*top),Size(size.width*(1f-left-right),size.height*(1f-top-bottom)))
            }
            CardListGroup {
                item { SliderPreference(title=stringResource(Res.string.media_cl_left),value=left,valueRange=0f..0.4f,onValueChange={ left=it;area() }) }
                item { SliderPreference(title=stringResource(Res.string.media_cl_right),value=right,valueRange=0f..0.4f,onValueChange={ right=it;area() }) }
                item { SliderPreference(title=stringResource(Res.string.media_cl_top),value=top,valueRange=0f..0.4f,onValueChange={ top=it;area() }) }
                item { SliderPreference(title=stringResource(Res.string.media_cl_bottom),value=bottom,valueRange=0f..0.4f,onValueChange={ bottom=it;area() }) }
                item { BasicComponent(title=stringResource(Res.string.media_cl_reset),onClick={ left=0f;right=0f;top=0f;bottom=0f;area() }) }
            }
        } }
        item("logs") { AndroidMediaNote((status["logs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.joinToString("\n").orEmpty()) }
    }
}
