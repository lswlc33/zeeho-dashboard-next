package io.github.lswlc33.zeehowebnext

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.rememberCoroutineScope
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.LoadingButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 把一条已上传的音效真正写进车机：BLE 分包下发（[CouiSoundSession]）+ 车机 0x93 应答 +
 * 云端槽位绑定（propertyOne / commond=101）。三步各自独立报错，绝不把 HTTP 200 当车机已生效。
 * 写操作只在用户逐项确认、且身份/车辆/前台仍一致时发生；失败不自动重发。
 */
private data class SoundSlot(val code: Int, val name: String, val current: String, val audioId: String)
private data class SoundReview(val session: CouiSoundSession, val attempt: Long,
    val audio: CouiSoundResource, val slot: SoundSlot, val device: String, val payload: ByteArray)

/** Accepted uploads survive preparation failures and pause; recovery must never submit another POST. */
private data class PendingLocalSoundUpload(
    val picked: CouiAudioUpload.Picked, val name: String, val identity: List<String>,
    val previousIds: Set<String>, val accepted: Boolean, val registered: CouiSoundResource? = null,
)

@Composable
fun CouiSoundSendPage(
    repository: CouiRepository, onBack: () -> Unit, modifier: Modifier = Modifier,
    initialAudioId: String? = null, initialMode: String = "download", initialSlotCode: Int? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val state by repository.state.collectAsState()
    val identity = mediaIdentity(repository)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val main = remember { Handler(Looper.getMainLooper()) }
    val foreground = remember { AtomicBoolean(true) }
    val operation = remember { CouiSoundOperation() }

    var resumed by remember { mutableStateOf(true) }
    var slots by remember(identity) { mutableStateOf<List<SoundSlot>>(emptyList()) }
    var selectedAudio by remember(identity) { mutableStateOf<CouiSoundResource?>(null) }
    var selectedSlot by remember(identity) { mutableIntStateOf(0) }
    var selectedDevice by remember { mutableStateOf("") }
    var projection by remember(identity) { mutableStateOf<JSONObject?>(null) }
    var session by remember(identity) { mutableStateOf<CouiSoundSession?>(null) }
    var busy by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    var feedback by remember(identity) { mutableStateOf("") }
    var refresh by remember(identity) { mutableIntStateOf(0) }
    var attempt by remember { mutableLongStateOf(0L) }
    var review by remember { mutableStateOf<SoundReview?>(null) }
    var ackWait by remember { mutableStateOf<CompletableDeferred<Int>?>(null) }
    var environmentRevision by remember { mutableIntStateOf(0) }
    var prepared by remember(identity) { mutableStateOf(false) }
    var payload by remember(identity) { mutableStateOf<ByteArray?>(null) }
    var localName by remember(identity) { mutableStateOf("") }
    var localPick by remember(identity) { mutableStateOf<CouiAudioUpload.Picked?>(null) }
    var localPcm by remember(identity) { mutableStateOf<CouiAudioClip.Pcm?>(null) }
    var localPeaks by remember(identity) { mutableStateOf<List<Float>>(emptyList()) }
    var localStart by remember(identity) { mutableStateOf(0f) }
    var localEnd by remember(identity) { mutableStateOf(1f) }
    var localBusy by remember(identity) { mutableStateOf(false) }
    var localPickerIdentity by remember { mutableStateOf<List<String>?>(null) }
    var localUploadReview by remember(identity) { mutableStateOf<CouiAudioUpload.Picked?>(null) }
    var localUploadName by remember(identity) { mutableStateOf("") }
    var preparedLocal by remember(identity) { mutableStateOf<CouiSoundResource?>(null) }
    var pendingLocalUpload by remember(identity) { mutableStateOf<PendingLocalSoundUpload?>(null) }
    val localPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requested = localPickerIdentity
        localPickerIdentity = null
        if (requested == identity && mediaIdentity(repository) == identity && uri != null) {
            prepared = false; payload = null; preparedLocal = null
            pendingLocalUpload = null
            localPick = null
            localPcm = null; localPeaks = emptyList(); localStart = 0f; localEnd = 1f
            scope.launch {
                localBusy = true
                try {
                    val picked = withContext(Dispatchers.IO) {
                        runCatching { CouiAudioUpload.pick(context, uri, 10 * 1024 * 1024).getOrNull() }.getOrNull()
                    }
                    if (mediaIdentity(repository) != requested) return@launch
                    localPick = picked
                    localName = picked?.fileName?.substringBeforeLast('.')?.take(30)
                        ?.takeIf { it.isNotBlank() } ?: context.getString(R.string.cm_unnamed)
                    if (picked == null) feedback = context.getString(R.string.sa_source_invalid)
                } finally { localBusy = false }
            }
        }
    }
    LaunchedEffect(selectedAudio) {
        if (initialMode != "local") { prepared = false; payload = null }
    }
    LaunchedEffect(localName) {
        if (initialMode == "local") { prepared = false; payload = null; preparedLocal = null; pendingLocalUpload = null }
    }

    val requiredPermissions = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val scanPermission = environmentRevision.let {
        requiredPermissions.all { permission -> app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }
    }
    val connectPermission = environmentRevision.let {
        Build.VERSION.SDK_INT < 31 || app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }
    val bluetooth = environmentRevision.let {
        connectPermission && runCatching { app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true }.getOrDefault(false)
    }
    val location = environmentRevision.let {
        Build.VERSION.SDK_INT >= 31 || runCatching {
            val manager = app.getSystemService(LocationManager::class.java)
            if (Build.VERSION.SDK_INT >= 28) manager?.isLocationEnabled == true
            else manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true || manager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true
        }.getOrDefault(false)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { environmentRevision++ }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { environmentRevision++ }

    fun stop(clearPrepared: Boolean = true) {
        operation.invalidate()
        attempt++
        review = null
        localUploadReview = null
        session?.close(); session = null
        preparing = false
        ackWait?.takeIf { !it.isCompleted }?.cancel(); ackWait = null
        selectedDevice = ""
        projection = null
        if (clearPrepared) {
            prepared = false
            payload = null
            preparedLocal = null
        }
    }
    DisposableEffect(identity, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    foreground.set(true)
                    resumed = true
                    environmentRevision++
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    // Hardware sessions and pending writes must stop while backgrounded,
                    // but an activity-result/system dialog must not discard prepared audio.
                    foreground.set(false)
                    resumed = false
                    stop(clearPrepared = false)
                }
                Lifecycle.Event.ON_DESTROY -> {
                    foreground.set(false)
                    resumed = false
                    stop(clearPrepared = true)
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { foreground.set(false); lifecycle.removeObserver(observer); stop(clearPrepared = true) }
    }
    LaunchedEffect(identity, resumed) {
        while (resumed) { delay(1000); environmentRevision++ }
    }
    LaunchedEffect(identity, refresh, if (initialAudioId == "0") selectedSlot else 0) {
        if (state.vehicle == null) return@LaunchedEffect
        busy = true
        if (initialAudioId == "0") { selectedAudio = null; payload = null; prepared = false; review = null }
        try {
            val caps = repository.call("vehicle_set_items")
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            val flag = caps.data?.let { data ->
                soundFlag(data)
            } ?: "1"
            val reply = repository.call("custom_audio_list", mapOf("settingFlag" to flag))
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            val root = reply.data as? JSONObject
            if (!reply.ok || root == null) {
                feedback = reply.message.ifBlank { context.getString(R.string.cs_load_failed) }
            } else {
                slots = soundSlots(root)
                if (selectedSlot == 0 || slots.none { it.code == selectedSlot }) selectedSlot =
                    slots.firstOrNull { it.code == initialSlotCode }?.code ?: slots.firstOrNull()?.code ?: 0
                val rows = if (initialAudioId == "0" && selectedSlot in 1..4) {
                    // Default resources are supplied per action, not in the owned-sounds list.
                    val requestedSlot = selectedSlot
                    val detail = repository.call("custom_audio_list", mapOf("settingFlag" to flag, "vehicleAction" to requestedSlot.toString()))
                    if (mediaIdentity(repository) != identity || selectedSlot != requestedSlot) return@LaunchedEffect
                    if (detail.ok) soundRows(detail.data as? JSONObject, requestedSlot) else emptyList()
                } else soundRows(root)
                val nextAudio = CouiSoundResource.select(rows, initialAudioId, selectedSlot)
                if (nextAudio != selectedAudio) { payload = null; prepared = false; review = null }
                selectedAudio = nextAudio
                if (initialAudioId != null && selectedAudio == null) feedback = context.getString(R.string.cs_no_audio)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = context.getString(R.string.cs_load_failed) }
        finally { busy = false }
    }

    val phase = projection?.optString("state").orEmpty()
    val reason = projection?.optString("reason").orEmpty()
    val busyPhase = phase in setOf("scanning", "connecting", "discovering", "preparing", "sending", "ack")
    val working = busy || preparing || localBusy || busyPhase
    val canOperate = !state.demo && resumed && connectPermission && bluetooth && location && !working
    val devices: List<JSONObject> = projection?.optJSONArray("devices")?.let { array ->
        (0 until array.length()).mapNotNull(array::optJSONObject)
    }.orEmpty()

    fun offerWrite() {
        val held = session ?: return
        val slot = slots.firstOrNull { it.code == selectedSlot } ?: return
        if (!canOperate || selectedDevice.isBlank()) return
        val audio = if (initialMode == "local") preparedLocal else selectedAudio
        val data = payload
        if (!prepared || audio == null || !audio.appliesTo(slot.code) || data == null || data.isEmpty()) return
        review = SoundReview(held, attempt, audio, slot, selectedDevice, data)
    }
    fun withSession(action: (CouiSoundSession) -> Unit) {
        if (!canOperate) return
        session?.let { review = null; action(it); return }
        stop(clearPrepared = false); preparing = true
        val serial = attempt
        scope.launch {
            val frame = withContext(Dispatchers.IO) { runCatching { NativeStore.snapshot(app) }.getOrNull() }
            if (serial != attempt || !foreground.get() || mediaIdentity(repository) != identity) return@launch
            if (frame == null || !couiWidgetIdentityMatches(repository.state.value, frame) || NativeStore.receiptState(frame) != 1) {
                preparing = false
                feedback = context.getString(R.string.cs_stale)
                return@launch
            }
            val held = CouiSoundSession(app, frame, {
                foreground.get() && mediaIdentity(repository) == identity && couiWidgetIdentityMatches(repository.state.value, frame)
            }, { value ->
                main.post {
                    if (serial != attempt || !foreground.get() || mediaIdentity(repository) != identity) return@post
                    projection = value
                    val stateNow = value.optString("state")
                    if (stateNow == "done" || stateNow == "error") {
                        val waiter = ackWait
                        ackWait = null
                        if (waiter != null && !waiter.isCompleted) {
                            if (stateNow == "done" && value.optString("reason") == "vehicle_acked") waiter.complete(0)
                            else waiter.complete(-1)
                        }
                    }
                }
            })
            session = held
            preparing = false
            action(held)
        }
    }
    fun startScan() {
        when {
            !scanPermission -> permissionLauncher.launch(requiredPermissions)
            !bluetooth -> runCatching { bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
            !location -> runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            else -> withSession { it.scan() }
        }
    }

    LaunchedEffect(localPick?.sha256) {
        val picked = localPick ?: return@LaunchedEffect
        localBusy = true
        try {
            val pcm = withContext(Dispatchers.IO) { CouiAudioClip.decode(context, picked) }
            if (mediaIdentity(repository) != identity || localPick !== picked) return@LaunchedEffect
            localPcm = pcm
            localPeaks = pcm?.let { CouiAudioClip.peaks(it) }.orEmpty()
            localStart = 0f; localEnd = 1f
            if (pcm == null) feedback = context.getString(R.string.sa_decode_failed)
        } finally { localBusy = false }
    }
    val localFileName = localPick?.fileName.orEmpty()
    val localFileSize = localPick?.bytes?.size ?: 0
    val localPrepareTitle = stringResource(R.string.sa_local_prepare)
    val downloadPrepareTitle = stringResource(R.string.sa_download_prepare)
    val localChooseTitle = stringResource(R.string.sa_choose_audio)
    val localFileInfo = stringResource(R.string.sa_file_info, localFileSize)
    val localClipStartTitle = stringResource(R.string.sa_clip_start)
    val localClipEndTitle = stringResource(R.string.sa_clip_end)
    val localClipApplyTitle = stringResource(R.string.sa_clip_apply)
    val localPrepareBtn = stringResource(R.string.sa_prepare_local)
    val localPreparing = stringResource(R.string.sa_preparing)
    val localPreparedTitle = stringResource(R.string.sa_prepare_done)
    val downloadSelectedName = selectedAudio?.name.orEmpty()
    val downloadPrepareHint = stringResource(R.string.sa_prepare_hint)
    val downloadPrepareBtn = stringResource(R.string.sa_prepare_download)
    val noAudioText = stringResource(R.string.sa_no_audio)
    CouiPage(
        title = stringResource(R.string.cs_title),
        modifier = modifier,
        onBack = { stop(); onBack() },
        actions = {
            IconButton(onClick = { refresh++ }, enabled = !working) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cs_refresh))
            }
        },
        overlays = {
            val localReview = localUploadReview
            CouiOverlayDialog(
                show = localReview != null,
                title = stringResource(if (pendingLocalUpload?.accepted == true) R.string.sa_recover_title else R.string.sa_upload_title),
                summary = stringResource(if (pendingLocalUpload?.accepted == true) R.string.sa_recover_body else R.string.sa_upload_body, localUploadName),
                onDismissRequest = { localUploadReview = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel)) { localUploadReview = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cm_confirm),
                        enabled = localReview != null && !working && foreground.get(), recommended = true) {
                        val picked = localUploadReview ?: return@DialogButtonBarAction
                        val name = localUploadName
                        localUploadReview = null
                        if (picked !== localPick || picked.bytes.size !in 1..CouiAudioUpload.MAX_BYTES ||
                            name != localName.trim() || mediaIdentity(repository) != identity) return@DialogButtonBarAction
                        val uploadTicket = operation.capture()
                        scope.launch {
                            localBusy = true
                            prepared = false; payload = null; preparedLocal = null
                            fun current() = operation.isCurrent(uploadTicket, foreground.get()) && mediaIdentity(repository) == identity &&
                                localPick === picked && localName.trim() == name
                            try {
                                val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(app) }
                                if (!current() || !captured.vehicleReady() || !couiWidgetIdentityMatches(repository.state.value, captured)) return@launch
                                val accepted = pendingLocalUpload?.takeIf {
                                    it.accepted && it.identity == identity && it.picked === picked && it.name == name
                                } ?: run {
                                    val before = repository.call("custom_audio_list", mapOf("settingFlag" to "1"))
                                    if (!current()) return@launch
                                    val beforeRows = (before.data as? JSONObject)?.optJSONArray("audioList")
                                    if (!before.ok || beforeRows == null) { feedback = context.getString(R.string.cs_load_failed); return@launch }
                                    val previousIds = (0 until beforeRows.length()).mapNotNull { index ->
                                        beforeRows.optJSONObject(index)?.optString("id")
                                    }.toSet()
                                    val claimed = withContext(Dispatchers.IO) {
                                        if (!current() || !NativeStore.sameVehicle(app, captured)) false
                                        else CouiAudioUpload.claimAttempt(app, captured.vin, picked, name)
                                    }
                                    if (!current()) return@launch
                                    if (!claimed) { feedback = context.getString(R.string.cm_upload_unknown); return@launch }
                                    val uploaded = withContext(Dispatchers.IO) {
                                        if (!current() || !NativeStore.sameVehicle(app, captured)) null
                                        else CouiAudioUpload.upload(captured.vin, captured.vehicleToken, name, picked) {
                                            current() && NativeStore.sameVehicle(app, captured)
                                        }
                                    }
                                    // Retain an accepted result even if pause invalidated this operation's epoch.
                                    // It authorizes recovery only; every subsequent request still needs current().
                                    if (mediaIdentity(repository) != identity || localPick !== picked || localName.trim() != name) return@launch
                                    if (uploaded?.accepted == true) {
                                        PendingLocalSoundUpload(picked, name, identity, previousIds, accepted = true)
                                            .also { pendingLocalUpload = it }
                                    } else {
                                        if (current()) feedback = context.getString(if (uploaded?.unknown != false) R.string.cm_upload_unknown else R.string.cm_upload_failed)
                                        return@launch
                                    }
                                }
                                if (!current()) return@launch
                                val registered = accepted.registered ?: run {
                                    val result = repository.call("custom_audio_list", mapOf("settingFlag" to "1"))
                                    if (!current()) return@launch
                                    val candidates = if (result.ok) soundRows(result.data as? JSONObject) else emptyList()
                                    val matches = candidates.filter { it.id != "0" && it.id !in accepted.previousIds && it.name == name }
                                    val registered = matches.singleOrNull()
                                    if (registered == null) { feedback = context.getString(R.string.sa_recover_unconfirmed); return@launch }
                                    pendingLocalUpload = accepted.copy(registered = registered)
                                    registered
                                }
                                preparedLocal = registered
                                val bytes = withContext(Dispatchers.IO) { soundDownload(registered.url) }
                                if (!current()) return@launch
                                if (bytes == null) { feedback = context.getString(R.string.cs_download_failed); return@launch }
                                payload = bytes
                                prepared = true
                                feedback = context.getString(R.string.sa_prepared)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { if (current()) feedback = context.getString(
                                if (pendingLocalUpload?.accepted == true) R.string.sa_recover_unconfirmed else R.string.cm_upload_unknown) }
                            finally { localBusy = false }
                        }
                    },
                )
            }
            val pending = review
            val current = pending != null && pending.session === session && pending.attempt == attempt &&
                mediaIdentity(repository) == identity && foreground.get() && canOperate &&
                pending.slot.code == selectedSlot && pending.audio.appliesTo(selectedSlot) &&
                pending.audio == (if (initialMode == "local") preparedLocal else selectedAudio)
            CouiOverlayDialog(
                show = pending != null,
                title = stringResource(R.string.cs_confirm_title),
                summary = pending?.let {
                    context.getString(R.string.cs_confirm_body, it.audio.name, it.slot.name, it.device)
                },
                onDismissRequest = { review = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cs_cancel)) { review = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cs_write), enabled = current, recommended = true) {
                        val frozen = review ?: return@DialogButtonBarAction
                        review = null
                        if (!current || frozen.session !== session) return@DialogButtonBarAction
                        val sendTicket = operation.capture()
                        scope.launch {
                            fun currentSend() = operation.isCurrent(sendTicket, foreground.get()) &&
                                frozen.attempt == attempt && session === frozen.session && mediaIdentity(repository) == identity
                            busy = true; feedback = ""
                            try {
                                val bytes = frozen.payload
                                if (!currentSend()) return@launch
                                val waiter = CompletableDeferred<Int>()
                                ackWait = waiter
                                frozen.session.send(frozen.device, frozen.audio.audioNo, bytes)
                                val ack = withTimeout(CouiSoundSession.sendTimeoutMs(bytes.size)) { waiter.await() }
                                ackWait = null
                                if (ack != 0) {
                                    feedback = context.getString(R.string.cs_vehicle_rejected)
                                    return@launch
                                }
                                feedback = context.getString(R.string.cs_vehicle_acked)
                                // 车机收下了音频，再把槽位绑定写进云端；失败也必须如实分开说。
                                val parameter = JSONObject()
                                    .put("soundType", frozen.slot.code)
                                    .put("nr", frozen.audio.audioNo.toString())
                                    .toString()
                                val saved = repository.saveSetting("101", parameter) {
                                    currentSend()
                                }
                                if (!currentSend()) return@launch
                                if (!saved.ok) {
                                    feedback = context.getString(R.string.cs_cloud_failed)
                                    return@launch
                                }
                                val readback = repository.call("custom_audio_list", mapOf("settingFlag" to "1", "vehicleAction" to frozen.slot.code.toString()))
                                if (!currentSend()) return@launch
                                val confirmed = readback.ok && soundSlots(readback.data as? JSONObject)
                                    .firstOrNull { it.code == frozen.slot.code }?.audioId == frozen.audio.id
                                feedback = context.getString(if (confirmed) R.string.cs_verified else R.string.cs_unconfirmed)
                                refresh++
                            } catch (_: TimeoutCancellationException) {
                                feedback = context.getString(R.string.cs_ack_timeout)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { feedback = context.getString(R.string.cs_write_failed) }
                            finally {
                                busy = false; ackWait = null
                                if (session === frozen.session) stop(clearPrepared = false) else frozen.session.close()
                            }
                        }
                    },
                )
            }
        },
    ) {
        if (initialMode == "local") item(key = "local_prepare") {
            PreferenceCategory(title = localPrepareTitle)
            MediaCard {
                item { BasicComponent(title = localFileName.ifBlank { noAudioText },
                    summary = if (localPick != null) localFileInfo else localChooseTitle) }
                item { BasicComponent(summary = stringResource(R.string.sa_edit_limits)) }
                if (localPeaks.isNotEmpty()) {
                    item { ClipWaveformLocal(localPeaks, localStart, localEnd, localPcm?.durationMs ?: 0L) }
                    item { SliderPreference(value = localStart,
                        onValueChange = { localStart = it.coerceAtMost((localEnd - 0.02f).coerceAtLeast(0f)) },
                        title = localClipStartTitle, valueText = localTimeLabel(localPcm, localStart),
                        valueRange = 0f..1f, enabled = !working) }
                    item { SliderPreference(value = localEnd,
                        onValueChange = { localEnd = it.coerceAtLeast((localStart + 0.02f).coerceAtMost(1f)) },
                        title = localClipEndTitle, valueText = localTimeLabel(localPcm, localEnd),
                        valueRange = 0f..1f, enabled = !working) }
                }
                if (prepared) item { BasicComponent(title = localPreparedTitle, summary = localFileName) }
            }
            SoundStageAction(text = localChooseTitle, enabled = !working, onClick = {
                prepared = false; payload = null; preparedLocal = null
                localPickerIdentity = identity; localPicker.launch(arrayOf("audio/*"))
            })
            if (localPeaks.isNotEmpty()) SoundStageAction(
                text = localClipApplyTitle, enabled = !working && localPcm != null && localPick != null,
                isLoading = localBusy, loadingText = localPreparing,
                onClick = {
                    val picked = localPick ?: return@SoundStageAction
                    val pcm = localPcm ?: return@SoundStageAction
                    scope.launch {
                        localBusy = true
                        try {
                            val clipped = withContext(Dispatchers.IO) {
                                CouiAudioClip.clip(context, picked,
                                    (localStart * pcm.durationMs).toLong(), (localEnd * pcm.durationMs).toLong())
                            }
                            if (mediaIdentity(repository) != identity) return@launch
                            if (clipped != null) {
                                prepared = false; payload = null; preparedLocal = null; pendingLocalUpload = null
                                localPick = clipped
                            } else feedback = context.getString(R.string.sa_clip_failed)
                        } finally { localBusy = false }
                    }
                })
            SoundStageAction(text = if (pendingLocalUpload?.accepted == true) stringResource(R.string.sa_recover_title) else localPrepareBtn,
                enabled = !working && resumed && !state.demo && localPick != null && (localPick?.bytes?.size ?: Int.MAX_VALUE) <= CouiAudioUpload.MAX_BYTES,
                isLoading = localBusy, loadingText = localPreparing,
                onClick = {
                    val picked = localPick ?: return@SoundStageAction
                    localUploadName = localName.trim()
                    localUploadReview = picked
                })
        } else item(key = "download_prepare") {
            PreferenceCategory(title = downloadPrepareTitle)
            MediaCard {
                item { BasicComponent(title = downloadSelectedName.ifBlank { noAudioText }, summary = downloadPrepareHint) }
                if (prepared) item { BasicComponent(title = localPreparedTitle, summary = downloadSelectedName) }
            }
            SoundStageAction(text = downloadPrepareBtn, enabled = !working && selectedAudio?.appliesTo(selectedSlot) == true,
                isLoading = preparing, loadingText = localPreparing,
                onClick = {
                    val frozenAudio = selectedAudio ?: return@SoundStageAction
                    val frozenSlot = selectedSlot
                    if (!frozenAudio.appliesTo(frozenSlot)) return@SoundStageAction
                    scope.launch {
                        preparing = true
                        try {
                            val bytes = withContext(Dispatchers.IO) { soundDownload(frozenAudio.url) }
                            if (mediaIdentity(repository) != identity || !foreground.get() ||
                                selectedAudio != frozenAudio || selectedSlot != frozenSlot) return@launch
                            if (bytes != null) { payload = bytes; prepared = true; feedback = context.getString(R.string.sa_prepared) }
                            else feedback = context.getString(R.string.cs_download_failed)
                        } finally { preparing = false }
                    }
                })
        }
        item(key = "connection") {
            PreferenceCategory(title = stringResource(R.string.cs_connection))
            MediaCard {
                item { BasicComponent(
                    title = state.vehicle?.name ?: stringResource(R.string.cs_vehicle),
                    summary = stringResource(soundStatus(phase, reason, preparing)),
                ) }
                if (!state.demo && resumed && (!scanPermission || !bluetooth || !location)) item {
                    BasicComponent(title = stringResource(R.string.cs_environment), summary = stringResource(when {
                        !scanPermission -> R.string.cs_permission_note
                        !bluetooth -> R.string.cs_bluetooth_off
                        else -> R.string.cs_location_off
                    }))
                }
                if (session == null && projection != null) item {
                    BasicComponent(summary = stringResource(R.string.cs_session_hint))
                }
            }
            if (devices.isNotEmpty()) {
                val unnamed = stringResource(R.string.cs_unnamed_device)
                val selectedLabel = stringResource(R.string.cs_selected)
                val tapLabel = stringResource(R.string.cs_tap_select)
                MediaCard {
                    devices.forEach { device ->
                        val address = device.optString("address")
                        val label = device.optString("name").ifBlank { unnamed }
                        item(key = address) {
                            BasicComponent(title = label,
                                summary = if (address == selectedDevice) selectedLabel else tapLabel,
                                enabled = !working, onClick = { selectedDevice = address })
                        }
                    }
                }
            }
            SoundStageAction(text = stringResource(R.string.cs_scan), onClick = { startScan() },
                enabled = !state.demo && resumed && !working,
                isLoading = phase == "scanning", loadingText = stringResource(R.string.cs_scanning))
        }
        item(key = "write") {
            PreferenceCategory(title = stringResource(R.string.cs_write_title))
            MediaCard {
                item {
                    OverlayDropdownPreference(
                        title = stringResource(R.string.cs_slots),
                        items = slots.map { it.name },
                        selectedIndex = slots.indexOfFirst { it.code == selectedSlot }.coerceAtLeast(0),
                        enabled = !working && slots.isNotEmpty(),
                        onSelectedIndexChange = { index ->
                            slots.getOrNull(index)?.let { slot ->
                                if (initialAudioId == "0" && selectedSlot != slot.code) {
                                    selectedAudio = null; payload = null; prepared = false; review = null
                                }
                                selectedSlot = slot.code
                            }
                        },
                    )
                }
                if (slots.isEmpty()) item { BasicComponent(summary = stringResource(if (busy) R.string.cs_loading else R.string.cs_empty_slots)) }
                item { BasicComponent(title = if (initialMode == "local") localFileName.ifBlank { noAudioText }
                    else downloadSelectedName.ifBlank { noAudioText }, summary = stringResource(R.string.cs_write_note)) }
            }
            SoundStageAction(text = stringResource(R.string.cs_write), onClick = { offerWrite() },
                enabled = canOperate && prepared && selectedDevice.isNotBlank() && selectedSlot > 0 &&
                    (if (initialMode == "local") preparedLocal else selectedAudio)?.appliesTo(selectedSlot) == true,
                isLoading = phase == "sending" || phase == "ack", loadingText = stringResource(R.string.cs_sending))
        }
        if (feedback.isNotBlank()) item(key = "feedback") {
            Text(feedback, style = COUITheme.textStyles.bodyS, color = COUITheme.colorScheme.labelSecondary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp))
        }
    }
}

/** Stage actions sit below their information card and span the available content width. */
@Composable
private fun SoundStageAction(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    loadingText: String = text,
) {
    LoadingButton(
        text = text, onClick = onClick, enabled = enabled,
        isLoading = isLoading, loadingText = loadingText,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        minWidth = 0.dp, minHeight = 48.dp,
        colors = ButtonDefaults.textButtonColorsPrimary(),
    )
}

/** 只接受安全 HTTPS 直链（与音效预览、市场下载同一口径）。 */
private fun soundDownload(url: String): ByteArray? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.userInfo != null || uri.host == null) return null
    var connection: HttpURLConnection? = null
    return try {
        connection = NetworkHttp.open(URL(uri.toString()), "sound_download")
        connection.apply {
            connectTimeout = 8000
            readTimeout = 15000
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "okhttp/4.9.2")
        }
        if (connection.responseCode != 200) return null
        if (connection.contentLengthLong > CouiSoundFrame.MAX_PAYLOAD) return null
        val bytes = connection.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (out.size() + count > CouiSoundFrame.MAX_PAYLOAD) return null
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        if (bytes.isEmpty()) return null
        bytes
    } catch (_: Exception) { null } finally { connection?.disconnect() }
}

private fun soundFlag(data: Any?): String {
    fun search(value: Any?, depth: Int): String? {
        if (depth > 6) return null
        if (value is JSONObject) {
            val flag = value.optString("settingFlag")
            if (flag.isNotBlank() && value.optString("functionCode") == "CUSTOM_AUDIO") return flag
            for (key in value.keys()) search(value.opt(key), depth + 1)?.let { return it }
        } else if (value is JSONArray) {
            for (index in 0 until value.length()) search(value.opt(index), depth + 1)?.let { return it }
        }
        return null
    }
    return search(data, 0) ?: "1"
}

private fun soundRows(root: JSONObject?, defaultSlot: Int? = null): List<CouiSoundResource> {
    if (defaultSlot != null) {
        val actions = root?.optJSONArray("actions") ?: return emptyList()
        if (defaultSlot !in 1..4 || actions.length() != 1 || actions.optJSONObject(0)?.optInt("code") != defaultSlot) return emptyList()
    }
    val array = root?.optJSONArray("audioList") ?: return emptyList()
    return (0 until minOf(array.length(), 200)).mapNotNull { index ->
        val row = array.optJSONObject(index) ?: return@mapNotNull null
        val id = row.opt("id")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
        val audioNo = row.opt("audioNo")?.toString()?.toIntOrNull() ?: return@mapNotNull null
        if (id.isBlank() || audioNo !in 1..CouiSoundFrame.MAX_AUDIO_NO || (id == "0" && defaultSlot == null)) return@mapNotNull null
        CouiSoundResource(id, row.optString("showName").ifBlank { id }, row.optString("audioUrl"),
            audioNo, defaultSlot = defaultSlot.takeIf { id == "0" })
    }.distinctBy { it.id }
}

private fun soundSlots(root: JSONObject?): List<SoundSlot> {
    val array = root?.optJSONArray("actions") ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        val row = array.optJSONObject(index) ?: return@mapNotNull null
        val code = row.opt("code")?.toString()?.toIntOrNull() ?: return@mapNotNull null
        if (code !in 1..4) return@mapNotNull null
        SoundSlot(code, row.optString("name").ifBlank { code.toString() },
            row.optString("audioName").ifBlank { "—" },
            row.opt("audioId")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty())
    }.distinctBy { it.code }.sortedBy { it.code }
}

private fun soundStatus(phase: String, reason: String, preparing: Boolean): Int = when {
    preparing -> R.string.cs_preparing
    phase == "scanning" -> R.string.cs_scanning
    phase == "connecting" || phase == "discovering" -> R.string.cs_connecting
    phase == "preparing" -> R.string.cs_preparing
    phase == "sending" -> R.string.cs_sending
    phase == "ack" -> R.string.cs_waiting_ack
    phase == "done" -> R.string.cs_vehicle_acked
    phase == "error" -> when (reason) {
        "permission_required" -> R.string.cs_permission_note
        "bluetooth_disabled", "bluetooth_unavailable" -> R.string.cs_bluetooth_off
        "transport_busy" -> R.string.cs_transport_busy
        "stale_session", "auth_expired", "identity_unavailable" -> R.string.cs_stale
        "no_devices" -> R.string.cs_no_devices
        "notify_unavailable", "notify_ambiguous", "no_writable_characteristic" -> R.string.cs_no_channel
        else -> R.string.cs_ble_failed
    }
    else -> R.string.cs_idle
}

@Composable
private fun ClipWaveformLocal(peaks: List<Float>, start: Float, end: Float, durationMs: Long) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            peaks.forEachIndexed { index, peak ->
                val position = index.toFloat() / (peaks.size - 1).coerceAtLeast(1)
                val inside = position in start..end
                Box(Modifier.weight(1f).fillMaxHeight(peak.coerceAtLeast(0.06f))
                    .clip(RoundedCornerShape(topStart = 1.dp, topEnd = 1.dp))
                    .background(if (inside) COUITheme.colorScheme.primary else COUITheme.colorScheme.labelTertiary.copy(alpha = 0.35f)))
            }
        }
        Text(stringResource(R.string.sa_clip_range, localTimeText(durationMs, start), localTimeText(durationMs, end)),
            style = COUITheme.textStyles.bodyXS, color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(top = 4.dp))
    }
}
private fun localTimeText(durationMs: Long, fraction: Float): String {
    val total = (durationMs * fraction.coerceIn(0f, 1f)).toLong().coerceAtLeast(0L)
    val seconds = total / 1000
    return "%d:%02d.%d".format(Locale.ROOT, seconds / 60, seconds % 60, total % 1000 / 100)
}
private fun localTimeLabel(pcm: CouiAudioClip.Pcm?, fraction: Float): String = localTimeText(pcm?.durationMs ?: 0L, fraction)
