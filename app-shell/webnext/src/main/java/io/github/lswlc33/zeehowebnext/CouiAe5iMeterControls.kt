package io.github.lswlc33.zeehowebnext

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lswlc33.zeehowebnext.CouiWallpaperManualRoute.WifiRouteCompatibility.localAddress
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.DropdownEntry
import io.github.suqi8.coui.kmp.basic.DropdownItem
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.SliderPreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import kotlin.math.roundToInt

private const val METER_HOST = "192.168.0.1"

internal fun meterVehicleModel(state: CouiState): String {
    val vehicle = state.vehicle ?: return ""
    val home = state.obj("vehicle_home")
    return (home.optString("vehicleType").takeIf { home.optString("vinNo") == vehicle.vin && it.isNotBlank() }
        ?: vehicle.raw.optString("vehicleType")).filterNot(Char::isWhitespace).uppercase(java.util.Locale.ROOT)
}

internal fun ae3MeterModel(state: CouiState): Boolean = meterVehicleModel(state) in setOf("AE3", "AE3PRO", "AE3I", "AE3IPRO")

internal fun ae3MeterVehicle(state: CouiState): Boolean =
    !state.demo && state.vehicle?.isSharedVehicle() == false && ae3MeterModel(state)

internal fun ae5iMeterVehicle(state: CouiState): Boolean = MeterOtaPolicy.ae5iOnly(state)

internal fun meterOtaVehicle(state: CouiState): Boolean = MeterOtaPolicy.available(state)

internal fun meterHotspot(context: Context, host: String = METER_HOST): Network? {
    if (host == METER_HOST) return findMeterHotspotRoute(context)?.network
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val address = InetAddress.getByName(host)
    return manager.allNetworks.singleOrNull { network ->
        val caps = manager.getNetworkCapabilities(network)
        val link = manager.getLinkProperties(network)
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) && link != null &&
            link.linkAddresses.any { localAddress(it.address, it.prefixLength, address) } &&
            link.routes.any { it.isDefaultRoute && it.gateway == address }
    }
}

@Composable
internal fun observeMeterHotspot(context: Context, enabled: Boolean, host: String = METER_HOST): Network? {
    var hotspot by remember(context, enabled, host) { mutableStateOf<Network?>(null) }
    if (enabled) DisposableEffect(context, host) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                hotspot = meterHotspot(context, host)
            }
            override fun onLost(network: Network) {
                hotspot = meterHotspot(context, host)?.takeUnless { it == network }
            }
        }
        manager?.registerNetworkCallback(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback, Handler(Looper.getMainLooper()))
        hotspot = meterHotspot(context, host)
        onDispose { manager?.unregisterNetworkCallback(callback) }
    }
    return hotspot
}

internal fun openMeterSocket(
    context: Context, owner: String, groupInterface: String, port: Int = 10086,
    expectedHotspot: Network? = null, host: String = METER_HOST,
): Socket {
    if (host == METER_HOST) {
        val route = meterRoute(context, owner, groupInterface)
        if (owner.isEmpty() && expectedHotspot != null && route.network != expectedHotspot)
            throw IOException("Instrument hotspot changed")
        return route.connect(port)
    }
    val address = InetAddress.getByName(host)
    val socket = if (owner.isNotEmpty()) {
        if (owner != host || groupInterface.isEmpty()) throw IOException("Unexpected group")
        val local = NetworkInterface.getByName(groupInterface)?.interfaceAddresses?.singleOrNull {
            localAddress(it.address, it.networkPrefixLength.toInt(), address)
        } ?: throw IOException("No instrument group address")
        Socket().apply { bind(InetSocketAddress(local.address, 0)) }
    } else {
        val network = meterHotspot(context, host) ?: throw IOException("No matching instrument hotspot")
        if (expectedHotspot != null && network != expectedHotspot) throw IOException("Instrument hotspot changed")
        network.socketFactory.createSocket()
    }
    try { socket.connect(InetSocketAddress(address, port), 3000) }
    catch (e: Exception) { socket.close(); throw e }
    return socket
}

private fun readMeterAudio(context: Context, uri: Uri): ByteArray {
    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No audio file")
    return input.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MeterDisplayWire.AUDIO_LIMIT) throw IOException("Audio is too large")
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
}

@Composable
internal fun CouiAe5iMeterControls(
    repository: CouiRepository, identity: CouiState, owner: String, groupInterface: String,
    hotspot: Network?, enabled: Boolean, autoRead: Boolean, onBusy: (Boolean) -> Unit,
    audioOnly: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permitted by rememberUpdatedState(enabled)
    var speed by remember { mutableStateOf<MeterDisplayWire.Speed?>(null) }
    var card by remember { mutableStateOf<MeterDisplayWire.Card?>(null) }
    var opacity by remember { mutableIntStateOf(100) }
    var storedKey by remember { mutableStateOf<MeterDisplayWire.KeySettings?>(null) }
    var draftKey by remember { mutableStateOf<MeterDisplayWire.KeySettings?>(null) }
    val model = meterVehicleModel(identity)
    val host = if (audioOnly) MeterDisplayWire.audioHost(model) else METER_HOST
    var audioVersion by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var slot by remember { mutableIntStateOf(1) }
    var audio by remember { mutableStateOf<Uri?>(null) }
    var pending by remember { mutableStateOf<Pair<Int, suspend () -> Unit>?>(null) }
    var feedback by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { audio = it }

    fun requireCurrent() {
        val state = repository.state.value
        val currentVehicle = if (audioOnly) ae3MeterVehicle(state) else ae5iMeterVehicle(state)
        if (!scope.isActive || !permitted || state.accountEpoch != identity.accountEpoch ||
            state.vehicleEpoch != identity.vehicleEpoch || !currentVehicle || meterVehicleModel(state) != model)
            throw IOException("Instrument context changed")
    }
    fun <T> exchange(block: (Socket) -> T): T {
        requireCurrent()
        if (owner.isEmpty() && meterHotspot(context, host) != hotspot) throw IOException("Instrument hotspot changed")
        return openMeterSocket(context, owner, groupInterface, expectedHotspot = hotspot, host = host).use {
            requireCurrent()
            block(it)
        }
    }
    fun perform(operation: suspend () -> Unit) {
        if (busy || !enabled) return
        busy = true
        onBusy(true)
        feedback = 0
        scope.launch {
            try { operation() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                speed = null; card = null; audioVersion = null; storedKey = null; draftKey = null
                feedback = R.string.ae5i_unconfirmed
            } finally { busy = false; onBusy(false) }
        }
    }
    fun setCard(title: Int, kind: Char, setting: Int) {
        val version = speed?.version() ?: return
        pending = title to suspend {
            val reply = withContext(Dispatchers.IO) {
                val detected = exchange { MeterDisplayWire.exchange(it, model, null) }
                if (detected.version() != version) throw IOException("Version changed")
                exchange { MeterDisplayWire.exchangeCard(it, model, version, MeterDisplayWire.CardRequest(kind, setting)) }
            }
            requireCurrent()
            card = reply; opacity = reply.opacity()
        }
    }

    suspend fun detect() {
        if (audioOnly) {
            val (detected, audioDetected, key) = withContext(Dispatchers.IO) {
                val detected = try { exchange { MeterDisplayWire.exchange(it, model, null) } }
                    catch (_: IOException) { null }
                val audioDetected = try { exchange { MeterDisplayWire.probeAudio(it, model) } }
                    catch (_: IOException) { null }
                val version = detected?.version() ?: audioDetected
                    ?: throw IOException("仪表未确认支持表显或离线音效")
                val key = if (MeterDisplayWire.supportsKey(version)) try {
                    exchange { MeterDisplayWire.exchangeKey(it, model, version, null) }
                } catch (_: IOException) { null } else null
                Triple(detected ?: audioDetected?.let { MeterDisplayWire.Speed(it, false) }, audioDetected, key)
            }
            requireCurrent()
            speed = detected
            card = null
            storedKey = key
            draftKey = key
            audioVersion = audioDetected
            return
        }
        val (detected, settings, available) = withContext(Dispatchers.IO) {
            val detected = exchange { MeterDisplayWire.exchange(it, model, null) }
            val settings = if (MeterDisplayWire.supportsCards(detected.version())) runCatching {
                exchange { MeterDisplayWire.exchangeCard(it, model, detected.version(), MeterDisplayWire.CardRequest('?', 0)) }
            }.getOrNull() else null
            // 离线音效自 WS.2.02 起可用，WS.2.33 及以后同样可用；AUDIO_VERSION 只作引入版本记录。
            val audio = MeterDisplayWire.supportsAudio(detected.version()) &&
                runCatching { exchange { MeterDisplayWire.probeAudio(it, model) == detected.version() } }.getOrDefault(false)
            Triple(detected, settings, audio)
        }
        val key = if (MeterDisplayWire.supportsKey(detected.version())) withContext(Dispatchers.IO) {
            runCatching { exchange { MeterDisplayWire.exchangeKey(it, model, detected.version(), null) } }.getOrNull()
        } else null
        requireCurrent()
        storedKey = key; draftKey = key
        speed = detected; card = settings; opacity = settings?.opacity() ?: 100; audioVersion = detected.version().takeIf { available }
    }
    var autoReadStarted by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, autoRead) {
        if (enabled && autoRead && !autoReadStarted) {
            autoReadStarted = true
            perform(::detect)
        }
    }

    val ws = MeterDisplayWire.atLeast(speed?.version(), 0, 0)
    val cardReady = enabled && !busy && card != null
    val audioReady = enabled && !busy && audioVersion != null
    PreferenceCategory(title = stringResource(if (audioOnly) R.string.ae5i_audio_send else R.string.ae5i_instrument))
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        CardListGroup {
            item {
                BasicComponent(title = stringResource(if (audioOnly) R.string.cmota_ae3_audio_detect else R.string.ae5i_detect),
                    summary = if (feedback != 0) stringResource(feedback)
                        else (if (audioOnly) audioVersion ?: speed?.version() else speed?.version())
                            ?: stringResource(R.string.ae5i_connect),
                    enabled = enabled && !busy,
                    onClick = { perform(::detect) })
            }
            if (!audioOnly) item {
                BasicComponent(title = stringResource(R.string.ae5i_carplay_log_copy), enabled = enabled && !busy,
                    onClick = {
                        perform {
                            val log = withContext(Dispatchers.IO) { exchange(MeterDisplayWire::carplayLog) }
                            requireCurrent()
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("CarPlay", log))
                                ?: throw IOException("Clipboard unavailable")
                            feedback = R.string.ccap_diag_copied
                        }
                    })
            }
            if (!audioOnly) speed?.let { detected -> item {
                val title = if (detected.actual()) R.string.ae5i_restore_speed else R.string.ae5i_actual_speed
                BasicComponent(title = stringResource(title),
                    enabled = enabled && !busy && MeterDisplayWire.supportsSpeed(detected.version()),
                    onClick = { pending = title to suspend {
                        val reply = withContext(Dispatchers.IO) {
                            val checked = exchange { MeterDisplayWire.exchange(it, model, null) }
                            if (checked.version() != detected.version()) throw IOException("Version changed")
                            exchange { MeterDisplayWire.exchange(it, model, !detected.actual()) }
                        }
                        requireCurrent()
                        if (reply.version() != detected.version()) throw IOException("Version changed")
                        speed = reply
                    } })
            } }
            if (!audioOnly && ws) {
                val current = card
                item {
                    val title = if (current?.count() == 1) R.string.ae5i_two_cards else R.string.ae5i_one_card
                    BasicComponent(title = stringResource(title), enabled = cardReady,
                        onClick = { setCard(title, 'C', if (current?.count() == 1) 2 else 1) })
                }
                item { SliderPreference(title = stringResource(R.string.ae5i_opacity), value = opacity.toFloat(),
                    onValueChange = { opacity = it.roundToInt() }, valueRange = 0f..100f, valueText = if (current != null) "$opacity%" else "", enabled = cardReady) }
                item { BasicComponent(title = stringResource(R.string.ae5i_apply_opacity),
                    enabled = cardReady && opacity != current?.opacity(), onClick = { setCard(R.string.ae5i_apply_opacity, 'O', opacity) }) }
            }
            if (ws || audioVersion != null) {
                item { SliderPreference(title = stringResource(R.string.ae5i_slot), value = slot.toFloat(),
                    onValueChange = { slot = it.roundToInt() }, valueRange = 1f..5f, valueText = "000$slot", enabled = audioReady) }
                item { BasicComponent(title = stringResource(R.string.ae5i_choose_audio), enabled = audioReady,
                    onClick = { picker.launch("audio/mpeg") }) }
            }
        }
    }
    if (ws) PreferenceCategory(title = stringResource(R.string.meter_key_title))
    if (ws && draftKey == null) Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        CardListGroup { item {
            BasicComponent(title = stringResource(R.string.meter_key_enable), enabled = false)
        } }
    }
    draftKey?.let { draft ->
        val editable = enabled && !busy
        fun setDraft(active: Boolean = draft.enabled(), single: Int = draft.single(), twice: Int = draft.twice(),
                     hold: Int = draft.hold(), gapMs: Int = draft.gapMs(), holdMs: Int = draft.holdMs()) {
            draftKey = MeterDisplayWire.KeySettings(active, single, twice, hold, gapMs, holdMs)
        }
        val actions = listOf(R.string.meter_key_none, R.string.meter_key_group, R.string.meter_key_mute,
            R.string.meter_key_quieter, R.string.meter_key_speed, R.string.meter_key_hello, R.string.meter_key_unlock_seat)
            .map { stringResource(it) }
        val advanced = MeterDisplayWire.supportsSpeedGesture(speed?.version())
        fun choices(selected: Int, onSelect: (Int) -> Unit) = DropdownEntry(actions.mapIndexed { index, label ->
            DropdownItem(text = label, selected = index == selected, enabled = index < 4 || advanced,
                onClick = { onSelect(index) })
        })
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                item { SwitchPreference(title = stringResource(R.string.meter_key_enable),
                    checked = draft.enabled(),
                    enabled = editable, onCheckedChange = { setDraft(active = it) }) }
                item { OverlayDropdownPreference(title = stringResource(R.string.meter_key_single), enabled = editable,
                    entry = choices(draft.single()) { setDraft(single = it) }) }
                item { OverlayDropdownPreference(title = stringResource(R.string.meter_key_double), enabled = editable,
                    entry = choices(draft.twice()) { setDraft(twice = it) }) }
                item { OverlayDropdownPreference(title = stringResource(R.string.meter_key_long), enabled = editable,
                    entry = choices(draft.hold()) { setDraft(hold = it) }) }
                item { SliderPreference(title = stringResource(R.string.meter_key_gap), value = draft.gapMs().toFloat(),
                    valueRange = 150f..700f, valueText = "${draft.gapMs()} ms", enabled = editable,
                    onValueChange = { setDraft(gapMs = it.roundToInt()) }) }
                item { SliderPreference(title = stringResource(R.string.meter_key_hold), value = draft.holdMs().toFloat(),
                    valueRange = 400f..4000f, valueText = "${draft.holdMs()} ms", enabled = editable,
                    onValueChange = { setDraft(holdMs = it.roundToInt()) }) }
                item { BasicComponent(title = stringResource(R.string.meter_key_save), enabled = editable && draft != storedKey,
                    onClick = {
                        val version = speed?.version()
                        if (version != null) pending = R.string.meter_key_save to suspend {
                            val reply = withContext(Dispatchers.IO) {
                                exchange { MeterDisplayWire.exchangeKey(it, model, version, draft) }
                            }
                            requireCurrent()
                            draftKey = reply; storedKey = reply; feedback = R.string.meter_key_saved
                        }
                    }) }
            }
        }
    }
    val picked = audio
    val change = pending
    fun dismiss() { audio = null; pending = null }
    CouiOverlayDialog(show = picked != null || change != null,
        title = stringResource(change?.first ?: R.string.ae5i_audio_send),
        summary = when (change?.first) {
            R.string.meter_key_save -> stringResource(R.string.meter_key_confirm)
            null -> stringResource(R.string.ae5i_audio_confirm, slot)
            else -> stringResource(R.string.ae5i_confirm_display)
        }, onDismissRequest = ::dismiss) {
        DialogButtonBar(
            negative = DialogButtonBarAction(stringResource(R.string.cs_cancel), onClick = ::dismiss),
            positive = DialogButtonBarAction(stringResource(R.string.cm_confirm), enabled = enabled && !busy,
                recommended = true) {
                dismiss()
                if (change != null) {
                    perform(change.second)
                    return@DialogButtonBarAction
                }
                if (picked == null) return@DialogButtonBarAction
                val destination = slot
                val version = audioVersion ?: return@DialogButtonBarAction
                perform {
                    val accepted = withContext(Dispatchers.IO) {
                        val body = readMeterAudio(context, picked)
                        val ready = if (audioOnly) exchange { MeterDisplayWire.probeAudio(it, model) == version }
                            else exchange { MeterDisplayWire.audioReady(it, version) }
                        if (!ready) throw IOException("Audio unavailable")
                        exchange { MeterDisplayWire.sendAudio(it, model, version, destination, body) }
                    }
                    requireCurrent()
                    feedback = if (accepted) R.string.ae5i_audio_queued else R.string.ae5i_audio_rejected
                }
            },
        )
    }
}
