package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.ExpandMore
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import io.github.suqi8.coui.kmp.preference.SliderPreference
import androidx.compose.foundation.layout.Box
import io.github.suqi8.coui.kmp.basic.Text
import androidx.core.content.ContextCompat
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.extended.Refresh

private data class MediaAudio(val id: String, val name: String, val url: String)
private data class MediaVolumeChange(val before: Int, val after: Int)

/** 原生媒体页；只显示 API 和设备的实际结果，写入之后重新读取。 */
@Composable
fun CouiMediaFeaturePage(
    id: String,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenMarket: () -> Unit = {},
    onOpenInstrument: () -> Unit = {},
) {
    if (id == "cast") {
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            try { context.startActivity(Intent(context, CouiCastActivity::class.java)) }
            catch (_: RuntimeException) {
                android.widget.Toast.makeText(context, R.string.cm_cast_open_failed, android.widget.Toast.LENGTH_SHORT).show()
            }
            // 入口只负责交接，不保留一层需要再次返回的中转页面。
            onBack()
        }
        return
    }
    val context = LocalContext.current
    val state by repository.state.collectAsState()
    val identity = mediaIdentity(repository)
    val scope = rememberCoroutineScope()
    var selectedUri by remember(identity) { mutableStateOf<Uri?>(null) }
    var selectedFile by remember(identity) { mutableStateOf<CouiMediaTransfer.SelectedAudio?>(null) }
    var audioName by remember(identity) { mutableStateOf("") }
    var audioRows by remember(identity) { mutableStateOf<List<MediaAudio>>(emptyList()) }
    var actions by remember(identity) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var busy by remember(identity) { mutableStateOf(false) }
    var volume by remember(identity) { mutableStateOf<Int?>(null) }
    var volumeInput by remember(identity) { mutableStateOf("") }
    var deleting by remember(identity) { mutableStateOf<MediaAudio?>(null) }
    var managingAudio by remember(identity) { mutableStateOf(false) }
    var volumeChange by remember(identity) { mutableStateOf<MediaVolumeChange?>(null) }
    var feedback by remember(identity) { mutableStateOf("") }
    var refresh by remember(identity) { mutableStateOf(0) }
    var capability by remember(identity) { mutableStateOf<JSONObject?>(null) }
    // 上传入口、来源选择、录音与剪辑分别呈现，录音和剪辑状态留在当前账号/车辆上下文。
    var uploadOpen by remember(identity) { mutableStateOf(false) }
    var uploadStep by remember(identity) { mutableStateOf("main") }
    // 上传用：已校验的音频（与只做展示的 selectedFile 分开，后者只给时长/体积看板用）。
    var audioPick by remember(identity) { mutableStateOf<CouiAudioUpload.Picked?>(null) }
    var audioUploadError by remember(identity) { mutableStateOf("") }
    // 波形裁剪（原版「拖动选段」）：解一次 PCM 拿包络，拖两端定区间，再按区间重编码。
    var clipPcm by remember(identity) { mutableStateOf<CouiAudioClip.Pcm?>(null) }
    var clipPeaks by remember(identity) { mutableStateOf<List<Float>>(emptyList()) }
    var clipStart by remember(identity) { mutableStateOf(0f) }
    var clipEnd by remember(identity) { mutableStateOf(1f) }
    var clipBusy by remember(identity) { mutableStateOf(false) }
    var clipError by remember(identity) { mutableStateOf(0) }
    // 现场录音（原版「现场录音」）：录完当成本机文件走同一条上传链路。
    var recording by remember(identity) { mutableStateOf(false) }
    var recordingSeconds by remember(identity) { mutableIntStateOf(0) }
    var recorder by remember(identity) { mutableStateOf<CouiAudioClip.Recorder?>(null) }
    val player = remember(identity) { MediaPreviewPlayer() }
    val currentIdentity by rememberUpdatedState(identity)
    // 系统选择器与权限窗口会跨重组返回；只接收发起操作时同一账号、车辆的结果。
    var pickerIdentity by remember { mutableStateOf<List<String>?>(null) }
    var recordRequestIdentity by remember { mutableStateOf<List<String>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requested = pickerIdentity
        pickerIdentity = null
        if (requested == identity && mediaIdentity(repository) == identity && uri != null) selectedUri = uri
        else if (requested == identity && uri == null) uploadStep = "source"
    }
    // 录音授权回调：授权成功立刻开录（用户点的是「现场录音」，不该再点第二次）。
    val recordPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val requested = recordRequestIdentity
        recordRequestIdentity = null
        if (requested != identity || mediaIdentity(repository) != identity || recording || uploadStep != "record") return@rememberLauncherForActivityResult
        if (!granted) {
            feedback = context.getString(R.string.cm_record_failed)
        } else {
            val file = java.io.File(context.cacheDir, "audio-record/" + System.nanoTime() + ".m4a")
            file.parentFile?.mkdirs()
            val started = CouiAudioClip.Recorder(context, file)
            if (!started.start()) feedback = context.getString(R.string.cm_record_failed)
            else { recorder = started; recording = true }
        }
    }

    DisposableEffect(player) { onDispose { player.stop() } }
    LaunchedEffect(recording) {
        recordingSeconds = 0
        while (recording) { delay(1000); recordingSeconds++ }
    }
    // 录音属于发起时的账号、车辆；身份切换与离页都须释放旧会话的麦克风。
    DisposableEffect(identity) { onDispose { recorder?.cancel(); recorder = null } }
    LaunchedEffect(identity, refresh) {
        if (state.vehicle == null) return@LaunchedEffect
        busy = true
        player.stop()
        try {
            val caps = repository.call("vehicle_set_items")
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            capability = if (caps.ok) findAudioCapability(caps.data) else null
            val flag = capability?.optString("settingFlag")?.takeIf { it.isNotBlank() } ?: "1"
            val list = repository.call("custom_audio_list", mapOf("settingFlag" to (capability?.optString("settingFlag")?.takeIf { it.isNotBlank() } ?: "1")))
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            val root = list.data as? JSONObject
            if (!list.ok) feedback = list.message.ifBlank { context.getString(R.string.cm_load_failed) }
            else if (root?.optJSONArray("audioList") == null) feedback = context.getString(R.string.cm_list_unrecognized)
            else {
                audioRows = mediaAudioRows(context, root)
                actions = root.optJSONArray("actions")?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()
            }
            val settings = repository.call("vehicle_set_info")
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            volume = if (settings.ok) mediaVolume(settings.data) else null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = context.getString(R.string.cm_load_failed) }
        finally { busy = false }
    }
    LaunchedEffect(selectedUri, identity) {
        val uri = selectedUri ?: return@LaunchedEffect
        val read = CouiMediaTransfer.inspect(context, uri)
        if (mediaIdentity(repository) != identity) return@LaunchedEffect
        selectedFile = read
        uploadStep = "editor"
        audioUploadError = ""
        // 上传走独立的校验通道（大小上限 200KB、类型白名单），与展示层分开：
        // 展示层允许更大文件以便试听，但上传必须守住服务端契约。
        audioPick = withContext(Dispatchers.IO) { CouiAudioUpload.pick(context, uri, 10 * 1024 * 1024).getOrNull() }
        if (audioName.isBlank()) audioName = read.fileName.substringBeforeLast('.', read.fileName).take(30)
        // 波形：解一次 PCM 拿包络（原版 AUDIO_CODEC.peaks 96 段同口径），失败就只当作没有波形，
        // 不影响上传（有些容器的音频 MediaCodec 解不了，但服务端自己能收）。
        clipError = 0
        clipPcm = null
        clipPeaks = emptyList()
        val picked = audioPick
        if (picked != null) {
            val pcm = withContext(Dispatchers.IO) { CouiAudioClip.decode(context, picked) }
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            clipPcm = pcm
            if (pcm != null) {
                clipPeaks = CouiAudioClip.peaks(pcm)
                clipStart = 0f
                clipEnd = 1f
            }
        }
    }
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(busy) { refresh++ }
    CouiPage(
        title = stringResource(when (uploadStep) {
            "source" -> R.string.cm_upload
            "record" -> R.string.cm_record_start
            "editor" -> R.string.cm_audio_name
            else -> R.string.cm_audio_title
        }),
        onBack = {
            when (uploadStep) {
                "main" -> onBack()
                "source" -> { uploadStep = "main"; uploadOpen = false }
                "record" -> { recordRequestIdentity = null; recorder?.cancel(); recorder = null; recording = false; uploadStep = "source" }
                else -> uploadStep = "source"
            }
        },
        modifier = modifier,
        actions = {
            IconButton(onClick = { refresh++ }, enabled = !busy) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cm_refresh))
            }
        },
        refreshing = pullRefreshing,
        onRefresh = onPullRefresh,
        overlays = {
            CouiOverlayDialog(
                show = deleting != null,
                title = stringResource(R.string.cm_delete_title),
                summary = deleting?.let { context.getString(R.string.cm_delete_body, it.name) },
                onDismissRequest = { if (!busy) deleting = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cm_cancel), enabled = !busy) { deleting = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cm_delete), recommended = true, enabled = !busy && deleting != null) {
                        val row = deleting ?: return@DialogButtonBarAction
                        deleting = null
                        player.stop()
                        scope.launch {
                            busy = true
                            feedback = ""
                            try {
                                if (mediaIdentity(repository) != identity) return@launch
                                val reply = CouiMediaTransfer.delete(repository, row.id, state.selectedVin)
                                if (mediaIdentity(repository) != identity) return@launch
                                if (!reply.ok || reply.data == false) {
                                    feedback = reply.message.ifBlank { context.getString(R.string.cm_delete_failed) }
                                    return@launch
                                }
                                val readback = repository.call("custom_audio_list", mapOf("settingFlag" to (capability?.optString("settingFlag") ?: "1")))
                                if (mediaIdentity(repository) != identity) return@launch
                                val objectData = readback.data as? JSONObject
                                val rows = objectData?.let { mediaAudioRows(context, it) }
                                if (readback.ok && objectData?.optJSONArray("audioList") != null && rows != null) {
                                    audioRows = rows
                                    feedback = context.getString(if (rows.none { it.id == row.id }) R.string.cm_delete_verified else R.string.cm_delete_unconfirmed)
                                } else feedback = context.getString(R.string.cm_delete_unconfirmed)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { feedback = context.getString(R.string.cm_delete_unconfirmed) }
                            finally { busy = false }
                        }
                    },
                )
            }
            val change = volumeChange
            CouiOverlayDialog(
                show = change != null,
                title = stringResource(R.string.cm_volume_confirm_title),
                summary = change?.let { context.getString(R.string.cm_volume_confirm_body, it.before, it.after) },
                onDismissRequest = { if (!busy) volumeChange = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cm_cancel), enabled = !busy) { volumeChange = null },
                    positive = DialogButtonBarAction(stringResource(R.string.cm_confirm), recommended = true, enabled = !busy && change != null) {
                        val frozen = volumeChange ?: return@DialogButtonBarAction
                        volumeChange = null
                        scope.launch {
                            busy = true
                            feedback = ""
                            try {
                                if (mediaIdentity(repository) != identity) return@launch
                                val before = repository.call("vehicle_set_info")
                                if (mediaIdentity(repository) != identity) return@launch
                                if (!before.ok) { feedback = context.getString(R.string.cm_load_failed); return@launch }
                                if (mediaVolume(before.data) != frozen.before) {
                                    volume = mediaVolume(before.data)
                                    feedback = context.getString(R.string.cm_volume_changed)
                                    return@launch
                                }
                                val sent = repository.call("set_sound_size", body = JSONObject().put("size", frozen.after).put("vcu", state.selectedVin))
                                if (mediaIdentity(repository) != identity) return@launch
                                if (!sent.ok || sent.data == false) {
                                    feedback = sent.message.ifBlank { context.getString(R.string.cm_volume_failed) }
                                    return@launch
                                }
                                feedback = context.getString(R.string.cm_volume_unconfirmed)
                                for (attempt in 0 until 3) {
                                    delay(600)
                                    val readback = repository.call("vehicle_set_info")
                                    if (mediaIdentity(repository) != identity) return@launch
                                    if (readback.ok) {
                                        volume = mediaVolume(readback.data)
                                        if (volume == frozen.after) { feedback = context.getString(R.string.cm_volume_verified); break }
                                    }
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { feedback = context.getString(R.string.cm_volume_unconfirmed) }
                            finally { busy = false }
                        }
                    },
                )
            }
        },
    ) {
        if (uploadStep == "main") item(key = "audio_market") {
            // 原版音效页顶端有「我的音效 / 音效市场」两个分段；这里用一行入口接到市场页。
            Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(R.string.am_title),
                            summary = stringResource(R.string.am_entry_hint),
                            onClick = onOpenMarket,
                        )
                    }
                    if (ae5iMeterVehicle(state)) item {
                        ArrowPreference(
                            title = stringResource(R.string.ae5i_audio_send),
                            summary = stringResource(R.string.ae5i_connect),
                            onClick = onOpenInstrument,
                        )
                    }
                }
            }
        }
        if (uploadStep == "main") item(key = "status") {
            MediaCard {
                // 刷新入口在顶栏（用户要求取消页内按钮式刷新）；这里只留状态行。
                if (busy) item { BasicComponent(title = stringResource(R.string.cm_loading)) }
                if (state.vehicle == null) item { BasicComponent(summary = stringResource(R.string.cm_need_vehicle)) }
                if (capability == null) item { BasicComponent(summary = stringResource(R.string.cm_no_capability)) }
                if (feedback.isNotBlank()) item { BasicComponent(summary = feedback) }
            }
        }
        if (uploadStep == "main") item(key = "volume") {
            PreferenceCategory(title = stringResource(R.string.cm_volume))
            MediaCard {
                item { BasicComponent(title = stringResource(R.string.cm_current_volume), summary = volume?.toString() ?: stringResource(R.string.cm_unavailable)) }
                item { InputPreference(value = volumeInput, onValueChange = { value -> volumeInput = value.filter { it in '0'..'9' }.take(3) },
                    title = stringResource(R.string.cm_volume_value), hint = stringResource(R.string.cm_volume_hint), enabled = !busy && volume != null, maxCount = 3) }
                item { BasicComponent(title = stringResource(R.string.cm_volume_apply),
                    enabled = !busy && volume != null && volumeInput.toIntOrNull()?.let { it in 0..100 } == true,
                    onClick = { val before = volume; val after = volumeInput.toIntOrNull(); if (before != null && after != null && after in 0..100) volumeChange = MediaVolumeChange(before, after) }) }
                item { BasicComponent(summary = stringResource(R.string.cm_volume_contract)) }
            }
        }
        item(key = "audio_upload") {
            if (uploadStep == "main") PreferenceCategory(title = stringResource(R.string.cm_upload))
            MediaCard {
                // 上传链路沿用原版 multipart 字段；写入前仍保留名称、车辆和重复提交校验。
                if (uploadStep == "main") item {
                    BasicComponent(
                        title = stringResource(R.string.cm_upload),
                        summary = stringResource(R.string.cm_upload_hint),
                        onClick = { if (!busy) { uploadOpen = true; uploadStep = "source" } },
                    )
                }
                if (uploadOpen && uploadStep == "source") {
                    item { BasicComponent(title = stringResource(R.string.cm_choose_audio), enabled = !busy, onClick = { pickerIdentity = identity; picker.launch(arrayOf("audio/*")) }) }
                    item { BasicComponent(title = stringResource(R.string.cm_record_start), summary = stringResource(R.string.cm_record_hint), enabled = !busy, onClick = { uploadStep = "record" }) }
                }
                if (uploadOpen && uploadStep == "record") {
                    item { BasicComponent(title = stringResource(if (recording) R.string.cm_record_stop else R.string.cm_record_start), summary = if (recording) stringResource(R.string.cm_recording_time, recordingSeconds / 60, recordingSeconds % 60) else stringResource(R.string.cm_record_hint), enabled = !busy, onClick = {
                        if (recording) {
                            val active = recorder; recorder = null; recording = false
                            scope.launch {
                                val done = withContext(Dispatchers.IO) { if (active == null) null else { val size = active.stop(); if (size <= 0L) null else CouiMediaTransfer.inspectFile(context, active.file) } }
                                if (mediaIdentity(repository) == identity && done != null) { selectedFile = done.first; audioPick = done.second; uploadStep = "editor"; if (audioName.isBlank()) audioName = done.first.fileName.take(30) }
                                else feedback = context.getString(R.string.cm_record_failed)
                            }
                        } else if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            recordRequestIdentity = identity
                            recordPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                        } else {
                            val file = java.io.File(context.cacheDir, "audio-record/" + System.nanoTime() + ".m4a")
                            file.parentFile?.mkdirs()
                            val started = CouiAudioClip.Recorder(context, file)
                            if (!started.start()) feedback = context.getString(R.string.cm_record_failed)
                            else { recorder = started; recording = true }
                        }
                    }) }
                }
                if (uploadOpen && uploadStep == "editor") {
                    selectedFile?.let { file -> item {
                        // 无效文件把原因换行追加在后面；用字符串拼接而不是模板里的 \n 转义。
                        val invalidSuffix = if (file.valid) "" else "\n" + stringResource(R.string.cm_file_invalid)
                        BasicComponent(title = file.fileName.ifBlank { stringResource(R.string.cm_unnamed) },
                            summary = stringResource(R.string.cm_file_info, file.bytes, file.durationMs / 1000) + invalidSuffix)
                    } }
                    item { InputPreference(value = audioName, onValueChange = { audioName = it.take(30) }, title = stringResource(R.string.cm_audio_name),
                        hint = stringResource(R.string.cm_audio_name_hint), enabled = !busy && selectedFile != null, maxCount = 30) }
                    // 波形裁剪：原版拖动两端选 0–60 秒片段，这里用两条滑杆代替拖拽手柄
                    //（触屏上拖波形两端的命中区域太小，滑杆更稳且可键盘/无障碍操作）。
                    if (clipPeaks.isNotEmpty()) {
                        item {
                            ClipWaveform(
                                peaks = clipPeaks,
                                start = clipStart,
                                end = clipEnd,
                                durationMs = clipPcm?.durationMs ?: 0L,
                            )
                        }
                        item {
                            SliderPreference(
                                value = clipStart,
                                onValueChange = { value ->
                                    clipStart = value.coerceAtMost((clipEnd - 0.02f).coerceAtLeast(0f))
                                },
                                title = stringResource(R.string.cm_clip_start),
                                valueText = clipTimeLabel(clipPcm, clipStart),
                                valueRange = 0f..1f,
                                enabled = !busy && !clipBusy,
                            )
                        }
                        item {
                            SliderPreference(
                                value = clipEnd,
                                onValueChange = { value ->
                                    clipEnd = value.coerceAtLeast((clipStart + 0.02f).coerceAtMost(1f))
                                },
                                title = stringResource(R.string.cm_clip_end),
                                valueText = clipTimeLabel(clipPcm, clipEnd),
                                valueRange = 0f..1f,
                                enabled = !busy && !clipBusy,
                            )
                        }
                        item {
                            BasicComponent(
                                title = stringResource(R.string.cm_clip_apply),
                                summary = stringResource(R.string.cm_clip_hint, CouiAudioClip.MAX_SECONDS),
                                enabled = !busy && !clipBusy && audioPick != null,
                                onClick = {
                                    val picked = audioPick ?: return@BasicComponent
                                    val pcm = clipPcm ?: return@BasicComponent
                                    val startMs = (clipStart * pcm.durationMs).toLong()
                                    val endMs = (clipEnd * pcm.durationMs).toLong()
                                    scope.launch {
                                        clipBusy = true
                                        clipError = 0
                                        val clipped = withContext(Dispatchers.IO) {
                                            CouiAudioClip.clip(context, picked, startMs, endMs)
                                        }
                                        clipBusy = false
                                        if (mediaIdentity(repository) != identity) return@launch
                                        if (clipped == null) {
                                            clipError = R.string.cm_clip_failed
                                        } else {
                                            // 裁完就当成本次上传的文件：名称沿用用户输入，票据随之重算。
                                            audioPick = clipped
                                            selectedFile = selectedFile
                                        }
                                    }
                                },
                            )
                        }
                        if (clipError != 0) item { BasicComponent(summary = stringResource(clipError)) }
                    }
                    item {
                        BasicComponent(
                            title = stringResource(R.string.cm_upload_send),
                            summary = stringResource(R.string.cm_upload_once_hint),
                            enabled = !busy && audioName.isNotBlank() && selectedFile?.valid == true && (audioPick?.bytes?.size ?: Int.MAX_VALUE) <= CouiAudioUpload.MAX_BYTES,
                            onClick = {
                                val picked = audioPick ?: return@BasicComponent
                                val name = audioName.trim()
                                scope.launch {
                                    busy = true
                                    try {
                                        val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                                        if (!captured.vehicleReady() || captured.vin != state.selectedVin ||
                                            captured.vehicleAccountId != state.vehicle?.ownerAccountId) {
                                            feedback = context.getString(R.string.cm_upload_stale); return@launch
                                        }
                                        // 同一 VIN + 文件 + 名称只提交一次；结果未知不得重发（上传无幂等键）。
                                        val claimed = withContext(Dispatchers.IO) {
                                            CouiAudioUpload.claimAttempt(context, captured.vin, picked, name)
                                        }
                                        if (!claimed) { feedback = context.getString(R.string.cm_upload_unknown); return@launch }
                                        val result = withContext(Dispatchers.IO) {
                                            CouiAudioUpload.upload(captured.vin, captured.vehicleToken, name, picked)
                                        }
                                        if (!result.accepted) {
                                            feedback = context.getString(if (result.unknown) R.string.cm_upload_unknown else R.string.cm_upload_failed)
                                            if (result.message.isNotBlank()) audioUploadError = result.message
                                            return@launch
                                        }
                                        audioPick = null; audioName = ""
                                        // 写后回读：列表里真的出现同名条目才算成功，不拿 HTTP 200 当成功。
                                        val list = repository.call("custom_audio_list", mapOf("settingFlag" to
                                            (capability?.optString("settingFlag")?.takeIf { it.isNotBlank() } ?: "1")))
                                        val names = (list.data as? JSONObject)?.optJSONArray("audioList")?.let { array ->
                                            (0 until array.length()).mapNotNull(array::optJSONObject).map { it.optString("showName") }
                                        }.orEmpty()
                                        feedback = context.getString(
                                            if (list.ok && names.any { it == name }) R.string.cm_upload_verified
                                            else R.string.cm_upload_unconfirmed,
                                        )
                                        refresh++
                                    } catch (cancelled: CancellationException) { throw cancelled }
                                    catch (_: Exception) { feedback = context.getString(R.string.cm_upload_unknown) }
                                    finally { busy = false }
                                }
                            },
                        )
                    }
                    if (audioUploadError.isNotBlank()) item { BasicComponent(summary = audioUploadError) }
                }
            }
        }
        if (uploadStep == "main" && actions.isNotEmpty()) item(key = "actions") {
            PreferenceCategory(title = stringResource(R.string.cm_vehicle_actions))
            MediaCard {
                actions.forEachIndexed { index, row -> item(key = index) {
                    BasicComponent(title = row.optString("name").ifBlank { stringResource(R.string.cm_vehicle_actions) },
                        summary = row.optString("audioName").ifBlank { stringResource(R.string.cm_unavailable) })
                } }
                item { BasicComponent(summary = stringResource(R.string.cm_actions_official)) }
            }
        }
        if (uploadStep == "main") item(key = "audio_list") {
            PreferenceCategory(title = stringResource(R.string.cm_audio_list))
            MediaCard {
                if (audioRows.isEmpty()) item { BasicComponent(summary = stringResource(if (busy) R.string.cm_loading else R.string.cm_audio_empty)) }
                if (audioRows.isNotEmpty()) item {
                    BasicComponent(title = stringResource(if (managingAudio) R.string.cm_manage_done else R.string.cm_manage),
                        enabled = !busy, onClick = { managingAudio = !managingAudio })
                }
                audioRows.forEach { audio ->
                    item(key = audio.id) {
                        BasicComponent(
                            title = if (managingAudio) stringResource(R.string.cm_delete_audio, audio.name) else audio.name,
                            summary = if (managingAudio) stringResource(R.string.cm_delete) else stringResource(if (player.playingId == audio.id) R.string.cm_stop_preview else R.string.cm_preview),
                            enabled = !busy && if (managingAudio) capability != null && audio.id.matches(Regex("[0-9]{1,30}")) && audio.id.any { it != '0' } else audio.url.isNotBlank(),
                            onClick = {
                                if (managingAudio) deleting = audio
                                else if (player.playingId == audio.id) player.stop()
                                else player.play(audio, onError = { if (currentIdentity == identity) feedback = context.getString(R.string.cm_preview_failed) })
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 两个媒体页面共享真实 COUI card/group，不复刻行样式。 */
@Composable
internal fun MediaCard(content: CardListGroupScope.() -> Unit) {
    Card(modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) { CardListGroup(content = content) }
}

/** 波形（原版拖动选段那块）：底部对齐的竖条包络，区间外压暗。 */
@Composable
private fun ClipWaveform(peaks: List<Float>, start: Float, end: Float, durationMs: Long) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            peaks.forEachIndexed { index, peak ->
                val position = index.toFloat() / (peaks.size - 1).coerceAtLeast(1)
                val inside = position in start..end
                Box(
                    Modifier.weight(1f)
                        .fillMaxHeight(peak.coerceAtLeast(0.06f))
                        .clip(RoundedCornerShape(topStart = 1.dp, topEnd = 1.dp))
                        .background(
                            if (inside) COUITheme.colorScheme.primary
                            else COUITheme.colorScheme.labelTertiary.copy(alpha = 0.35f),
                        ),
                )
            }
        }
        Text(
            text = stringResource(R.string.cm_clip_range, clipTimeText(durationMs, start), clipTimeText(durationMs, end)),
            style = COUITheme.textStyles.bodyXS,
            color = COUITheme.colorScheme.labelSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** 滑杆位置 → 时间文本（`0:03.4`），用于裁剪两端读数。 */
private fun clipTimeText(durationMs: Long, fraction: Float): String {
    val total = (durationMs * fraction.coerceIn(0f, 1f)).toLong().coerceAtLeast(0L)
    val seconds = total / 1000
    val tenth = total % 1000 / 100
    return "%d:%02d.%d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60, tenth)
}

private fun clipTimeLabel(pcm: CouiAudioClip.Pcm?, fraction: Float): String =
    clipTimeText(pcm?.durationMs ?: 0L, fraction)

private fun mediaIdentity(repository: CouiRepository): List<String> {
    val state = repository.state.value
    val owner = state.accounts.firstOrNull { it.id == state.vehicle?.ownerAccountId }
    return listOf(state.currentAccountId, state.account?.token.orEmpty(), state.selectedVin, state.vehicle?.ownerAccountId.orEmpty(), owner?.token.orEmpty())
}

private fun mediaAudioRows(context: Context, root: JSONObject): List<MediaAudio> {
    val rows = root.optJSONArray("audioList") ?: return emptyList()
    return (0 until minOf(rows.length(), 200)).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = row.opt("id")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
        if (id.isBlank()) null else MediaAudio(id, row.optString("showName").ifBlank { context.getString(R.string.cm_unnamed) }, row.optString("audioUrl"))
    }.distinctBy { it.id }
}

private fun mediaVolume(data: Any?): Int? {
    val root = data as? JSONObject ?: return null
    val current = root.optJSONObject("soundEffectSetting")?.opt("soundSize") ?: root.opt("soundSize")
    return current?.toString()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 && it % 1 == 0.0 }?.toInt()
}

private fun findAudioCapability(data: Any?): JSONObject? {
    fun search(value: Any?, depth: Int): JSONObject? {
        if (depth > 6) return null
        if (value is JSONObject) {
            if (value.optString("functionCode") == "CUSTOM_AUDIO") {
                fun refused(key: String) = value.opt(key)?.toString()?.lowercase() in setOf("false", "0")
                return value.takeUnless { refused("isSupport") || refused("isSupportSetting") }
            }
            val iterator = value.keys()
            while (iterator.hasNext()) search(value.opt(iterator.next()), depth + 1)?.let { return it }
        } else if (value is JSONArray) for (index in 0 until minOf(value.length(), 300)) search(value.opt(index), depth + 1)?.let { return it }
        return null
    }
    return search(data, 0)
}

private class MediaPreviewPlayer {
    private var player: MediaPlayer? = null
    var playingId by mutableStateOf("")
        private set
    fun stop() {
        val previous = player
        player = null
        playingId = ""
        if (previous != null) {
            runCatching { previous.stop() }; runCatching { previous.release() }
            AppLog.networkPlatform(null, "audio_preview", "stop")
        }
    }
    fun play(audio: MediaAudio, onError: () -> Unit) {
        stop()
        val parsed = runCatching { URI(audio.url) }.getOrNull()
        if (parsed?.scheme != "https" || parsed.host.isNullOrBlank() || parsed.userInfo != null) { onError(); return }
        val next = MediaPlayer()
        player = next
        playingId = audio.id
        AppLog.networkPlatform(null, "audio_preview", "start")
        next.setOnPreparedListener {
            if (player === next) runCatching {
                next.start()
                AppLog.networkPlatform(null, "audio_preview", "ready")
            }.onFailure {
                AppLog.networkPlatform(null, "audio_preview", "error")
                stop(); onError()
            }
        }
        next.setOnCompletionListener { if (player === next) stop() }
        next.setOnErrorListener { _, _, _ ->
            if (player === next) {
                AppLog.networkPlatform(null, "audio_preview", "error")
                stop(); onError()
            }
            true
        }
        try { next.setDataSource(audio.url); next.prepareAsync() }
        catch (_: Exception) {
            if (player === next) {
                AppLog.networkPlatform(null, "audio_preview", "error")
                stop()
            }
            onError()
        }
    }
}
