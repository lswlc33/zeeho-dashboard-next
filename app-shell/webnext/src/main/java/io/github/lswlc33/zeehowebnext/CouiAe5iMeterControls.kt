package io.github.lswlc33.zeehowebnext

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

internal fun ae5iMeterVehicle(state: CouiState): Boolean {
    val vehicle = state.vehicle ?: return false
    val home = state.obj("vehicle_home")
    val model = home.optString("vehicleType").takeIf { home.optString("vinNo") == vehicle.vin && it.isNotBlank() }
        ?: vehicle.raw.optString("vehicleType")
    return !state.demo && !vehicle.isSharedVehicle() && model.trim().equals("AE5I", ignoreCase = true)
}

internal fun meterHotspot(context: Context): Network? {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val address = InetAddress.getByName(METER_HOST)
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
internal fun observeMeterHotspot(context: Context, enabled: Boolean): Network? {
    var hotspot by remember(context, enabled) { mutableStateOf<Network?>(null) }
    if (enabled) DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                hotspot = meterHotspot(context)
            }
            override fun onLost(network: Network) {
                hotspot = meterHotspot(context)?.takeUnless { it == network }
            }
        }
        manager?.registerNetworkCallback(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), callback, Handler(Looper.getMainLooper()))
        hotspot = meterHotspot(context)
        onDispose { manager?.unregisterNetworkCallback(callback) }
    }
    return hotspot
}

internal fun openMeterSocket(
    context: Context, owner: String, groupInterface: String, port: Int = 10086, expectedHotspot: Network? = null,
): Socket {
    val address = InetAddress.getByName(METER_HOST)
    val socket = if (owner.isNotEmpty()) {
        if (owner != METER_HOST || groupInterface.isEmpty()) throw IOException("Unexpected group")
        val local = NetworkInterface.getByName(groupInterface)?.interfaceAddresses?.singleOrNull {
            localAddress(it.address, it.networkPrefixLength.toInt(), address)
        } ?: throw IOException("No instrument group address")
        Socket().apply { bind(InetSocketAddress(local.address, 0)) }
    } else {
        val network = meterHotspot(context) ?: throw IOException("No matching instrument hotspot")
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
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permitted by rememberUpdatedState(enabled)
    var speed by remember { mutableStateOf<MeterDisplayWire.Speed?>(null) }
    var card by remember { mutableStateOf<MeterDisplayWire.Card?>(null) }
    var opacity by remember { mutableIntStateOf(100) }
    var storedKey by remember { mutableStateOf<MeterDisplayWire.KeySettings?>(null) }
    var draftKey by remember { mutableStateOf<MeterDisplayWire.KeySettings?>(null) }
    var audioReady by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var slot by remember { mutableIntStateOf(1) }
    var audio by remember { mutableStateOf<Uri?>(null) }
    var pending by remember { mutableStateOf<Pair<Int, suspend () -> Unit>?>(null) }
    var feedback by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { audio = it }

    fun requireCurrent() {
        val state = repository.state.value
        if (!scope.isActive || !permitted || state.accountEpoch != identity.accountEpoch || state.vehicleEpoch != identity.vehicleEpoch || !ae5iMeterVehicle(state))
            throw IOException("Instrument context changed")
    }
    fun <T> exchange(block: (Socket) -> T): T {
        requireCurrent()
        if (owner.isEmpty() && meterHotspot(context) != hotspot) throw IOException("Instrument hotspot changed")
        return openMeterSocket(context, owner, groupInterface).use {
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
                speed = null; card = null; audioReady = false; storedKey = null; draftKey = null
                feedback = R.string.ae5i_unconfirmed
            } finally { busy = false; onBusy(false) }
        }
    }
    fun setCard(title: Int, kind: Char, setting: Int) {
        val version = speed?.version() ?: return
        pending = title to suspend {
            val reply = withContext(Dispatchers.IO) {
                val detected = exchange { MeterDisplayWire.exchange(it, null) }
                if (detected.version() != version) throw IOException("Version changed")
                exchange { MeterDisplayWire.exchangeCard(it, version, MeterDisplayWire.CardRequest(kind, setting)) }
            }
            requireCurrent()
            card = reply; opacity = reply.opacity()
        }
    }

    suspend fun detect() {
        val (detected, settings, available) = withContext(Dispatchers.IO) {
            val detected = exchange { MeterDisplayWire.exchange(it, null) }
            val settings = if (MeterDisplayWire.supportsCards(detected.version())) runCatching {
                exchange { MeterDisplayWire.exchangeCard(it, detected.version(), MeterDisplayWire.CardRequest('?', 0)) }
            }.getOrNull() else null
            val audio = (detected.version() == MeterDisplayWire.AUDIO_VERSION || MeterDisplayWire.supportsKey(detected.version())) &&
                runCatching { exchange { MeterDisplayWire.audioReady(it, detected.version()) } }.getOrDefault(false)
            Triple(detected, settings, audio)
        }
        val key = if (MeterDisplayWire.supportsKey(detected.version())) withContext(Dispatchers.IO) {
            runCatching { exchange { MeterDisplayWire.exchangeKey(it, detected.version(), null) } }.getOrNull()
        } else null
        requireCurrent()
        storedKey = key; draftKey = key
        speed = detected; card = settings; opacity = settings?.opacity() ?: 100; audioReady = available
    }
    var autoReadStarted by remember { mutableStateOf(false) }
    LaunchedEffect(enabled, autoRead) {
        if (enabled && autoRead && !autoReadStarted) {
            autoReadStarted = true
            perform(::detect)
        }
    }

    PreferenceCategory(title = stringResource(R.string.ae5i_instrument))
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        CardListGroup {
            item {
                BasicComponent(title = stringResource(R.string.ae5i_detect),
                    summary = if (feedback != 0) stringResource(feedback) else speed?.version() ?: stringResource(R.string.ae5i_connect),
                    enabled = enabled && !busy,
                    onClick = { perform(::detect) })
            }
            speed?.let { detected -> item {
                val title = if (detected.actual()) R.string.ae5i_restore_speed else R.string.ae5i_actual_speed
                BasicComponent(title = stringResource(title),
                    enabled = enabled && !busy,
                    onClick = { pending = title to suspend {
                        val reply = withContext(Dispatchers.IO) {
                            val checked = exchange { MeterDisplayWire.exchange(it, null) }
                            if (checked.version() != detected.version()) throw IOException("Version changed")
                            exchange { MeterDisplayWire.exchange(it, !detected.actual()) }
                        }
                        requireCurrent()
                        if (reply.version() != detected.version()) throw IOException("Version changed")
                        speed = reply
                    } })
            } }
            card?.let { current ->
                item {
                    val title = if (current.count() == 1) R.string.ae5i_two_cards else R.string.ae5i_one_card
                    BasicComponent(title = stringResource(title), enabled = enabled && !busy,
                        onClick = { setCard(title, 'C', if (current.count() == 1) 2 else 1) })
                }
                item { SliderPreference(title = stringResource(R.string.ae5i_opacity), value = opacity.toFloat(),
                    onValueChange = { opacity = it.roundToInt() }, valueRange = 0f..100f, valueText = "$opacity%", enabled = enabled && !busy) }
                item { BasicComponent(title = stringResource(R.string.ae5i_apply_opacity),
                    enabled = enabled && !busy && opacity != current.opacity(), onClick = { setCard(R.string.ae5i_apply_opacity, 'O', opacity) }) }
            }
            if (audioReady) {
                item { SliderPreference(title = stringResource(R.string.ae5i_slot), value = slot.toFloat(),
                    onValueChange = { slot = it.roundToInt() }, valueRange = 1f..5f, valueText = "000$slot", enabled = enabled && !busy) }
                item { BasicComponent(title = stringResource(R.string.ae5i_choose_audio), enabled = enabled && !busy,
                    onClick = { picker.launch("audio/mpeg") }) }
            }
        }
    }
    draftKey?.let { draft ->
        val editable = enabled && !busy
        fun setDraft(active: Boolean = draft.enabled(), single: Int = draft.single(), twice: Int = draft.twice(),
                     hold: Int = draft.hold(), gapMs: Int = draft.gapMs(), holdMs: Int = draft.holdMs()) {
            draftKey = MeterDisplayWire.KeySettings(active, single, twice, hold, gapMs, holdMs)
        }
        val actions = buildList {
            addAll(listOf(R.string.meter_key_none, R.string.meter_key_group, R.string.meter_key_mute, R.string.meter_key_quieter))
            if (MeterDisplayWire.supportsSpeedGesture(speed?.version())) {
                addAll(listOf(R.string.meter_key_speed, R.string.meter_key_hello, R.string.meter_key_unlock_seat))
            }
        }.map { stringResource(it) }
        PreferenceCategory(title = stringResource(R.string.meter_key_title))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            CardListGroup {
                item { SwitchPreference(title = stringResource(R.string.meter_key_enable),
                    checked = draft.enabled(),
                    enabled = editable, onCheckedChange = { setDraft(active = it) }) }
                item { OverlayDropdownPreference(title = stringResource(R.string.meter_key_single), items = actions,
                    selectedIndex = draft.single(), enabled = editable, onSelectedIndexChange = { setDraft(single = it) }) }
                item { OverlayDropdownPreference(title = stringResource(R.string.meter_key_double), items = actions,
                    selectedIndex = draft.twice(), enabled = editable, onSelectedIndexChange = { setDraft(twice = it) }) }
                item { OverlayDropdownPreference(title = stringResource(R.string.meter_key_long), items = actions,
                    selectedIndex = draft.hold(), enabled = editable, onSelectedIndexChange = { setDraft(hold = it) }) }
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
                                exchange { MeterDisplayWire.exchangeKey(it, version, draft) }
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
                if (picked == null || !audioReady) return@DialogButtonBarAction
                val destination = slot
                val version = speed?.version() ?: return@DialogButtonBarAction
                perform {
                    val accepted = withContext(Dispatchers.IO) {
                        val body = readMeterAudio(context, picked)
                        if (!exchange { MeterDisplayWire.audioReady(it, version) }) throw IOException("Audio unavailable")
                        exchange { MeterDisplayWire.sendAudio(it, version, destination, body) }
                    }
                    requireCurrent()
                    feedback = if (accepted) R.string.ae5i_audio_queued else R.string.ae5i_audio_rejected
                }
            },
        )
    }
}
