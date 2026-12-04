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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.LoadingButton
import androidx.compose.ui.text.style.TextOverflow
import io.github.suqi8.coui.kmp.icon.extended.Play
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.InputPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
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
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.icon.extended.Refresh
import io.github.suqi8.coui.kmp.icon.extended.Settings

private data class MediaAudio(val id: String, val name: String, val url: String)

private data class PendingAudioUpload(
    val picked: CouiAudioUpload.Picked,
    val name: String,
    val identity: List<String>,
    val accountEpoch: Long,
    val vehicleEpoch: Long,
    val sourceGeneration: Long,
    val sourceUri: Uri,
)

/** 原生媒体页；只显示 API 和设备的实际结果，写入之后重新读取。 */
@Composable
fun CouiMediaFeaturePage(
    id: String,
    repository: CouiRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenMarket: () -> Unit = {},
    onOpenInstrument: () -> Unit = {},
    onOpenSoundApply: (id: String, slotCode: Int) -> Unit = { _, _ -> },
    onOpenSoundApplyLocal: () -> Unit = {},
) {
    if (id == "cast" || id == "carlife") {
        val context = LocalContext.current
        LaunchedEffect(Unit) {
            val activity = if (id == "carlife") CouiCarLifeActivity::class.java else CouiCastActivity::class.java
            try { context.startActivity(Intent(context, activity)) }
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
    val uploadRequests = rememberCouiFeatureRequestScope(repository, state.accountEpoch, state.vehicleEpoch)
    val scope = rememberCoroutineScope()
    var uploadConfirmation by remember(identity, uploadRequests) { mutableStateOf<PendingAudioUpload?>(null) }
    var audioUploadBusy by remember(identity, uploadRequests) { mutableStateOf(false) }
    var selectedUri by remember(identity) { mutableStateOf<Uri?>(null) }
    var selectedFile by remember(identity) { mutableStateOf<CouiMediaTransfer.SelectedAudio?>(null) }
    var audioName by remember(identity) { mutableStateOf("") }
    var audioRows by remember(identity) { mutableStateOf<List<MediaAudio>>(emptyList()) }
    var slotAudioOptions by remember(identity) { mutableStateOf<Map<Int, List<MediaAudio>>>(emptyMap()) }
    var actions by remember(identity) { mutableStateOf<List<JSONObject>>(emptyList()) }
    var busy by remember(identity) { mutableStateOf(false) }
    var deleting by remember(identity) { mutableStateOf<MediaAudio?>(null) }
    var feedback by remember(identity) { mutableStateOf("") }
    var refresh by remember(identity) { mutableStateOf(0) }
    var capability by remember(identity) { mutableStateOf<JSONObject?>(null) }
    // 默认收起；展开按钮与实际提交按钮分开，选文件和裁剪后再上传。
    var uploadOpen by remember(identity) { mutableStateOf(false) }
    // 上传用：已校验的音频（与只做展示的 selectedFile 分开，后者只给时长/体积看板用）。
    var audioPick by remember(identity) { mutableStateOf<CouiAudioUpload.Picked?>(null) }
    var audioUploadError by remember(identity) { mutableStateOf("") }
    var audioSourceGeneration by remember(identity) { mutableStateOf(0L) }
    var audioSourceLoading by remember(identity) { mutableStateOf(false) }
    // 波形裁剪（原版「拖动选段」）：解一次 PCM 拿包络，拖两端定区间，再按区间重编码。
    var clipPcm by remember(identity) { mutableStateOf<CouiAudioClip.Pcm?>(null) }
    var clipPeaks by remember(identity) { mutableStateOf<List<Float>>(emptyList()) }
    var clipStart by remember(identity) { mutableStateOf(0f) }
    var clipEnd by remember(identity) { mutableStateOf(1f) }
    var clipBusy by remember(identity) { mutableStateOf(false) }
    var clipError by remember(identity) { mutableStateOf(0) }
    val player = remember(identity) { MediaPreviewPlayer() }
    val currentIdentity by rememberUpdatedState(identity)
    // 系统选择器会跨重组返回；只接收发起操作时同一账号、车辆的结果。
    var pickerIdentity by remember { mutableStateOf<List<String>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val requested = pickerIdentity
        pickerIdentity = null
        if (requested == identity && mediaIdentity(repository) == identity && uri != null) {
            // Invalidate bytes synchronously before the next source load can suspend.
            audioSourceGeneration++
            audioSourceLoading = true
            audioPick = null
            selectedFile = null
            uploadConfirmation = null
            clipPcm = null
            clipPeaks = emptyList()
            clipError = 0
            clipBusy = false
            selectedUri = uri
        }
    }
    DisposableEffect(player) { onDispose { player.stop() } }
    LaunchedEffect(identity, refresh) {
        if (state.vehicle == null) return@LaunchedEffect
        busy = true
        player.stop()
        try {
            val caps = repository.call("vehicle_set_items")
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            capability = if (caps.ok) findAudioCapability(caps.data) else null
            val flag = capability?.optString("settingFlag")?.takeIf { it.isNotBlank() } ?: "1"
            slotAudioOptions = emptyMap()
            val list = repository.call("custom_audio_list", mapOf("settingFlag" to flag))
            if (mediaIdentity(repository) != identity) return@LaunchedEffect
            val root = list.data as? JSONObject
            if (!list.ok) feedback = list.message.ifBlank { context.getString(R.string.cm_load_failed) }
            else if (root?.optJSONArray("audioList") == null) feedback = context.getString(R.string.cm_list_unrecognized)
            else {
                audioRows = mediaAudioRows(context, root)
                actions = root.optJSONArray("actions")?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()
                // The server includes built-in defaults only for a specific vehicle action.
                val choices = mutableMapOf<Int, List<MediaAudio>>()
                for (code in actions.map { it.optInt("code") }.filter { it in 1..4 }.distinct()) {
                    val detail = repository.call("custom_audio_list", mapOf("settingFlag" to flag, "vehicleAction" to code.toString()))
                    if (mediaIdentity(repository) != identity) return@LaunchedEffect
                    val detailRoot = detail.data as? JSONObject
                    val detailActions = detailRoot?.optJSONArray("actions")
                    val matchesSlot = detailActions?.length() == 1 && detailActions.optJSONObject(0)?.optInt("code") == code
                    if (detail.ok && detailRoot?.optJSONArray("audioList") != null && matchesSlot) {
                        choices[code] = (mediaAudioRows(context, detailRoot) + audioRows.filter { it.id != "0" }).distinctBy { it.id }
                    } else {
                        feedback = detail.message.ifBlank { context.getString(R.string.cm_load_failed) }
                    }
                }
                slotAudioOptions = choices
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { feedback = context.getString(R.string.cm_load_failed) }
        finally { busy = false }
    }
    LaunchedEffect(selectedUri, identity, audioSourceGeneration) {
        val uri = selectedUri ?: return@LaunchedEffect
        val generation = audioSourceGeneration
        fun sourceCurrent() = mediaIdentity(repository) == identity &&
            generation == audioSourceGeneration && selectedUri == uri
        audioSourceLoading = true
        audioPick = null
        selectedFile = null
        uploadConfirmation = null
        try {
            val read = CouiMediaTransfer.inspect(context, uri)
            if (!sourceCurrent()) return@LaunchedEffect
            // Source can be 10MiB for clipping; the upload cap stays 200KB.
            val pickedSource = withContext(Dispatchers.IO) { CouiAudioUpload.pick(context, uri, 10 * 1024 * 1024).getOrNull() }
            if (!sourceCurrent()) return@LaunchedEffect
            selectedFile = read
            audioPick = pickedSource
            audioUploadError = ""
            if (audioName.isBlank()) audioName = read.fileName.substringBeforeLast('.', read.fileName).take(30)
            clipError = 0
            clipPcm = null
            clipPeaks = emptyList()
            if (pickedSource != null) {
                val pcm = withContext(Dispatchers.IO) { CouiAudioClip.decode(context, pickedSource) }
                if (!sourceCurrent()) return@LaunchedEffect
                clipPcm = pcm
                if (pcm != null) {
                    clipPeaks = CouiAudioClip.peaks(pcm)
                    clipStart = 0f
                    clipEnd = 1f
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (sourceCurrent()) {
                audioPick = null
                selectedFile = null
            }
        } finally {
            if (sourceCurrent()) audioSourceLoading = false
        }
    }
    // End local audio source load.
    val (pullRefreshing, onPullRefresh) = rememberCouiPullRefresh(busy) { refresh++ }
    CouiPage(
        title = stringResource(R.string.cm_audio_title),
        onBack = onBack,
        modifier = modifier,
        actions = {
            IconButton(onClick = { refresh++ }, enabled = !busy) {
                Icon(COUIIcons.Refresh, stringResource(R.string.cm_refresh))
            }
            IconButton(onClick = onOpenSoundApplyLocal, enabled = !busy) {
                Icon(COUIIcons.Settings, stringResource(R.string.cm_sound_apply))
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
                                    slotAudioOptions = emptyMap()
                                    refresh++
                                    feedback = context.getString(if (rows.none { it.id == row.id }) R.string.cm_delete_verified else R.string.cm_delete_unconfirmed)
                                } else feedback = context.getString(R.string.cm_delete_unconfirmed)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { feedback = context.getString(R.string.cm_delete_unconfirmed) }
                            finally { busy = false }
                        }
                    },
                )
            }
            val pendingUpload = uploadConfirmation
            CouiOverlayDialog(
                show = pendingUpload != null,
                title = stringResource(R.string.cm_upload_confirm_title),
                summary = pendingUpload?.let { context.getString(R.string.cm_upload_confirm_body, it.name) },
                onDismissRequest = { if (!audioUploadBusy) uploadConfirmation = null },
            ) {
                DialogButtonBar(
                    negative = DialogButtonBarAction(stringResource(R.string.cm_cancel), enabled = !audioUploadBusy) { uploadConfirmation = null },
                    positive = DialogButtonBarAction(stringResource(R.string.coui_confirm), enabled = !audioUploadBusy && pendingUpload != null, recommended = true) {
                        val request = uploadConfirmation ?: return@DialogButtonBarAction
                        uploadConfirmation = null
                        audioUploadBusy = true
                        scope.launch {
                            try {
                                uploadRequests.checkCurrent()
                                val captured = withContext(Dispatchers.IO) { NativeStore.snapshot(context) }
                                val current = {
                                    uploadRequests.isActive && !audioSourceLoading &&
                                        request.sourceGeneration == audioSourceGeneration && request.sourceUri == selectedUri &&
                                        audioPick === request.picked &&
                                        repository.state.value.accountEpoch == request.accountEpoch &&
                                        repository.state.value.vehicleEpoch == request.vehicleEpoch &&
                                        request.identity == mediaIdentity(repository) &&
                                        couiWidgetIdentityMatches(repository.state.value, captured) &&
                                        NativeStore.sameVehicle(context, captured)
                                }
                                if (!captured.vehicleReady() || captured.vehicleToken.isBlank() || !current()) {
                                    feedback = context.getString(R.string.cm_upload_stale)
                                    return@launch
                                }
                                feedback = ""
                                audioUploadError = ""
                                // Capture both identities before claiming; uncertain uploads are never retried.
                                val claimed = withContext(Dispatchers.IO) {
                                    current() && CouiAudioUpload.claimAttempt(context, captured.vin, request.picked, request.name)
                                }
                                if (!current()) return@launch
                                if (!claimed) {
                                    feedback = context.getString(R.string.cm_upload_unknown)
                                    return@launch
                                }
                                val result = withContext(Dispatchers.IO) {
                                    CouiAudioUpload.upload(
                                        captured.vin, captured.vehicleToken, request.name, request.picked,
                                        requestScope = uploadRequests, isCurrent = current,
                                    )
                                }
                                if (!current()) return@launch
                                if (!result.accepted) {
                                    feedback = context.getString(if (result.unknown) R.string.cm_upload_unknown else R.string.cm_upload_failed)
                                    return@launch
                                }
                                val list = repository.call(
                                    "custom_audio_list",
                                    mapOf("settingFlag" to (capability?.optString("settingFlag")?.takeIf { it.isNotBlank() } ?: "1")),
                                    isCurrent = current,
                                )
                                if (!current()) return@launch
                                audioPick = null; audioName = ""
                                val rows = (list.data as? JSONObject)?.let { mediaAudioRows(context, it) }.orEmpty()
                                feedback = context.getString(
                                    if (list.ok && rows.any { it.id == result.receiptId }) R.string.cm_upload_verified
                                    else R.string.cm_upload_unconfirmed,
                                )
                                refresh++
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) {
                                if (uploadRequests.isActive && mediaIdentity(repository) == request.identity &&
                                    repository.state.value.accountEpoch == request.accountEpoch &&
                                    repository.state.value.vehicleEpoch == request.vehicleEpoch) {
                                    feedback = context.getString(R.string.cm_upload_unknown)
                                }
                            } finally { audioUploadBusy = false }
                        }
                    },
                )
            }

        },
    ) {
        item(key = "audio_market") {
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
                    if (ae5iMeterVehicle(state) || ae3MeterVehicle(state)) item {
                        ArrowPreference(
                            title = stringResource(R.string.ae5i_audio_send),
                            summary = stringResource(R.string.ae5i_connect),
                            onClick = onOpenInstrument,
                        )
                    }
                }
            }
        }
        item(key = "status") {
            MediaCard {
                // 刷新入口在顶栏（用户要求取消页内按钮式刷新）；这里只留状态行。
                if (busy) item { BasicComponent(title = stringResource(R.string.cm_loading)) }
                if (state.vehicle == null) item { BasicComponent(summary = stringResource(R.string.cm_need_vehicle)) }
                if (capability == null) item { BasicComponent(summary = stringResource(R.string.cm_no_capability)) }
                if (feedback.isNotBlank()) item { BasicComponent(summary = feedback) }
            }
        }
        item(key = "audio_upload") {
            PreferenceCategory(title = stringResource(R.string.cm_upload))
            TextButton(
                text = stringResource(if (uploadOpen) R.string.cm_upload_collapse else R.string.cm_upload_expand),
                onClick = { uploadOpen = !uploadOpen },
                enabled = !busy && !clipBusy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
            )
            if (uploadOpen) {
                MediaCard {
                    item { BasicComponent(summary = stringResource(R.string.cm_upload_hint)) }
                    item { BasicComponent(title = stringResource(R.string.cm_choose_audio), enabled = !busy, onClick = { pickerIdentity = identity; picker.launch(arrayOf("audio/*")) }) }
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
                                    val sourceGeneration = audioSourceGeneration
                                    val sourceUri = selectedUri
                                    scope.launch {
                                        clipBusy = true
                                        clipError = 0
                                        val clipped = withContext(Dispatchers.IO) {
                                            CouiAudioClip.clip(context, picked, startMs, endMs)
                                        }
                                        if (mediaIdentity(repository) != identity || sourceGeneration != audioSourceGeneration || selectedUri != sourceUri) return@launch
                                        clipBusy = false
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
                    item { BasicComponent(summary = stringResource(R.string.cm_upload_once_hint)) }
                    if (audioUploadError.isNotBlank()) item { BasicComponent(summary = audioUploadError) }
                }
                LoadingButton(
                    text = stringResource(R.string.cm_upload_send),
                    loadingText = stringResource(R.string.cm_loading),
                    isLoading = audioUploadBusy,
                    enabled = !busy && !audioUploadBusy && !audioSourceLoading && !clipBusy && audioPick != null && (audioPick?.bytes?.size ?: Int.MAX_VALUE) <= CouiAudioUpload.MAX_BYTES && audioName.isNotBlank() && selectedFile?.valid == true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    onClick = {
                        if (audioSourceLoading) return@LoadingButton
                        val picked = audioPick ?: return@LoadingButton
                        val sourceUri = selectedUri ?: return@LoadingButton
                        val name = audioName.trim()
                        if (!uploadRequests.isActive || name.isBlank()) {
                            feedback = context.getString(R.string.cm_upload_stale)
                        } else uploadConfirmation = PendingAudioUpload(
                            picked, name, identity, state.accountEpoch, state.vehicleEpoch, audioSourceGeneration, sourceUri,
                        )
                    },
                )
            }
        }
        if (actions.isNotEmpty()) item(key = "actions") {
            PreferenceCategory(title = stringResource(R.string.cm_vehicle_actions))
            MediaCard {
                actions.forEachIndexed { index, row -> item(key = index) {
                    val currentId = row.optString("audioId")
                    val currentLabel = row.optString("audioName").ifBlank { stringResource(R.string.cm_unavailable) }
                    val code = row.optInt("code", 0)
                    val options = slotAudioOptions[code] ?: audioRows.filter { it.id != "0" }
                    OverlayDropdownPreference(
                        title = row.optString("name").ifBlank { stringResource(R.string.cm_vehicle_actions) },
                        entry = DropdownEntry(
                            title = currentLabel,
                            items = options.map { audio ->
                                DropdownItem(text = audio.name, selected = audio.id == currentId,
                                    onClick = select@{
                                        if (busy || mediaIdentity(repository) != identity || code !in 1..4) return@select
                                        player.stop()
                                        onOpenSoundApply(audio.id, code)
                                    })
                            },
                        ),
                        enabled = !busy && state.vehicle != null && code in 1..4 && options.isNotEmpty(),
                    )
                } }
            }
        }
        // 内置默认只进入对应槽位选项，不属于可删除的「我的音效」。
        val myAudioRows = audioRows.filter { it.id != "0" }
        item(key = "audio_list") {
            PreferenceCategory(title = stringResource(R.string.cm_audio_list))
            if (myAudioRows.isEmpty()) MediaCard {
                item { BasicComponent(summary = stringResource(if (busy) R.string.cm_loading else R.string.cm_audio_empty)) }
            }
        }
        myAudioRows.forEach { audio -> item(key = "audio:" + audio.id) {
            MediaAudioCard(
                audio = audio,
                playing = player.playingId == audio.id && player.isPlaying,
                previewEnabled = !busy && audio.url.isNotBlank(),
                deleteEnabled = !busy && capability != null && audio.id.matches(Regex("[0-9]{1,30}")) && audio.id.any { it != '0' },
                onPreview = {
                    player.toggle(audio, onError = { if (currentIdentity == identity) feedback = context.getString(R.string.cm_preview_failed) })
                },
                onDelete = { deleting = audio },
            )
        } }

    }
}

/** 单行音效卡：名称与两个带无障碍描述的图标操作。 */
@Composable
private fun MediaAudioCard(
    audio: MediaAudio,
    playing: Boolean,
    previewEnabled: Boolean,
    deleteEnabled: Boolean,
    onPreview: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 10.dp)) {
        BasicComponent(
            content = {
                Text(audio.name, style = COUITheme.textStyles.bodyL,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            endActions = {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IconButton(onClick = onPreview, enabled = previewEnabled, modifier = Modifier.size(48.dp)) {
                        Icon(if (playing) COUIIcons.Pause else COUIIcons.Play,
                            stringResource(if (playing) R.string.cm_pause_audio else R.string.cm_play_audio, audio.name),
                            modifier = Modifier.size(24.dp))
                    }
                    IconButton(onClick = onDelete, enabled = deleteEnabled, modifier = Modifier.size(48.dp)) {
                        Icon(COUIIcons.Delete, stringResource(R.string.cm_delete_audio, audio.name),
                            modifier = Modifier.size(24.dp))
                    }
                }
            },
        )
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

internal fun mediaIdentity(repository: CouiRepository): List<String> {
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
    private var prepared = false
    var playingId by mutableStateOf("")
        private set
    // 准备期间也保存播放意图；暂停后准备完成不会擅自开播。
    var isPlaying by mutableStateOf(false)
        private set

    fun stop() {
        val previous = player
        player = null
        prepared = false
        playingId = ""
        isPlaying = false
        if (previous != null) {
            runCatching { previous.stop() }; runCatching { previous.release() }
            AppLog.networkPlatform(null, "audio_preview", "stop")
        }
    }

    fun toggle(audio: MediaAudio, onError: () -> Unit) {
        val current = player
        if (playingId != audio.id || current == null) {
            play(audio, onError)
            return
        }
        val resume = !isPlaying
        runCatching {
            if (prepared) {
                if (resume) current.start() else current.pause()
            }
            isPlaying = resume
        }.onFailure {
            AppLog.networkPlatform(null, "audio_preview", "error")
            stop(); onError()
        }
    }

    private fun play(audio: MediaAudio, onError: () -> Unit) {
        stop()
        val parsed = runCatching { URI(audio.url) }.getOrNull()
        if (parsed?.scheme != "https" || parsed.host.isNullOrBlank() || parsed.userInfo != null) { onError(); return }
        val next = MediaPlayer()
        player = next
        playingId = audio.id
        isPlaying = true
        AppLog.networkPlatform(null, "audio_preview", "start")
        next.setOnPreparedListener {
            if (player === next) runCatching {
                prepared = true
                if (isPlaying) next.start()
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
