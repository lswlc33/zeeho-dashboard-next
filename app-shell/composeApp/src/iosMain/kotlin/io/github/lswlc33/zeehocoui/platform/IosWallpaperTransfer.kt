@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package io.github.lswlc33.zeehocoui.platform

import io.github.lswlc33.zeehocoui.data.*
import io.ktor.client.HttpClient
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import platform.Foundation.*
import platform.NetworkExtension.*
import platform.UIKit.*
import kotlin.coroutines.resume

private suspend fun wallpaperSsid(): String? = suspendCancellableCoroutine { continuation ->
    NEHotspotNetwork.fetchCurrentWithCompletionHandler { network ->
        if (continuation.isActive) continuation.resume(network?.SSID)
    }
}

private suspend fun openWallpaperWifiSettings(): Boolean {
    val url = NSURL.URLWithString("App-Prefs:root=WIFI") ?: return false
    return suspendCancellableCoroutine { continuation ->
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = { opened ->
            if (continuation.isActive) continuation.resume(opened)
        })
    }
}

/** One in-memory ticket. Stages stay children of the confirmed UI operation, including socket I/O. */
internal class IosWallpaperTransfer(
    private val repository: AppRepository,
    private val client: HttpClient,
    private val wifiAddress: () -> String?,
    private val join: suspend (String, String) -> Boolean,
    private val publish: (JsonObject) -> Unit,
) {
    private class Ticket(val owner: AppFeatureIdentity, val spec: JsonObject, val profile: CastPairing, val local: Boolean) {
        val id = IosAppPlatform().randomId()
        var work: Job? = null
        var pack: IosWallpaperPackage? = null
        var confirmed = false
        var connected = false
        var status = ""
        var stage = ""
        var failure = ""
        var download = 0
        var sent = 0
        val terminal get() = status == "done" || failure == "result_unknown"
    }

    private var ticket: Ticket? = null

    fun discard() {
        val previous = ticket
        ticket = null
        previous?.work?.cancel()
        publish(JsonObject(emptyMap()))
    }

    private fun matches(owner: AppFeatureIdentity, spec: JsonObject): Boolean {
        if (!repository.featureIdentityCurrent(owner) || owner.accountId.isBlank() || owner.vin.isBlank()) return false
        val state = repository.state.value
        val vehicle = state.vehicle ?: return false
        if (vehicle.retained || vehicle.stale || state.vehicleListRefreshing || owner.ownerAccountId in state.failedAccountIds ||
            state.accounts.none { it.id == owner.ownerAccountId }) return false
        val home = state.responses["vehicle_home"]?.takeIf { it.live }?.obj() ?: return false
        return home.text("vinNo", "vin") == owner.vin && home.text("wifiAddress") == spec.text("wifiAddress") &&
            home.text("mmiWifiIp") == spec.text("carIp") && spec.text("carIp") in setOf("", "192.168.0.1")
    }

    private fun Ticket.current() = ticket === this && matches(owner, spec)

    private fun Ticket.snapshot(): Boolean {
        if (!current()) return false
        publish(buildJsonObject {
            put("ticket", id)
            put("status", status)
            put("stage", stage)
            put("busy", status == "running")
            put("error", failure)
            put("connected", connected)
            put("connecting", status == "running" && stage == "connect")
            put("autoAvailable", profile.p2pMac.isNotEmpty())
            put("local", local)
            put("preparationConfirmed", confirmed)
            put("packageReady", pack != null)
            put("downloadProgress", download)
            put("sendProgress", sent)
            put("fileSize", pack?.bytes?.size ?: 0)
        })
        return true
    }

    suspend fun action(
        owner: AppFeatureIdentity, action: String, spec: JsonObject, main: MediaAsset?, speed: MediaAsset?, manual: Boolean,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!repository.featureIdentityCurrent(owner)) return@withContext false
        if (action == "cancel") { discard(); return@withContext true }
        if (action !in setOf("prepare", "poll", "confirm-preparation", "connect", "apply", "wifi-settings")) return@withContext false
        if (action == "wifi-settings") {
            if (ticket?.work != null) return@withContext false
            return@withContext openWallpaperWifiSettings() && repository.featureIdentityCurrent(owner)
        }
        if (!matches(owner, spec)) return@withContext false
        // Both shared editors cancel their old generation before preparing another package.
        if (action == "prepare" && ticket != null) return@withContext false
        if (ticket == null && action in setOf("prepare", "connect")) {
            val profile = CastPairing.parseForWallpaper(spec.text("wifiAddress")) ?: return@withContext false
            if (profile.ssid.encodeToByteArray().size > 32 || profile.password.encodeToByteArray().size > 63) return@withContext false
            ticket = Ticket(owner, spec, profile, main != null || speed != null)
        }
        val held = ticket ?: return@withContext false
        if (held.owner != owner || held.spec != spec || (held.local && held.spec !== spec)) return@withContext false
        if (action == "poll") return@withContext held.snapshot()
        if (held.work != null || held.terminal) return@withContext false
        if (action == "confirm-preparation") {
            if (!held.local || held.pack == null) return@withContext false
            held.confirmed = true
            return@withContext held.snapshot()
        }
        if (action == "connect" && held.profile.p2pMac.isEmpty()) return@withContext false
        if (action == "apply" && (held.pack == null || (held.local && !held.confirmed) || (!manual && !held.connected))) {
            return@withContext false
        }
        held.runStage(action, main, speed)
    }

    private suspend fun Ticket.runStage(action: String, main: MediaAsset?, speed: MediaAsset?): Boolean {
        stage = if (action == "prepare" && !local) "download" else action
        status = "running"
        failure = ""
        if (action == "apply") sent = 0
        connected = false
        if (!snapshot()) return false
        var transfer: IosMeterOtaTransfer? = null
        var completed = false
        try {
            completed = withTimeoutOrNull(if (action == "connect") 35_000L else 120_000L) {
                work = coroutineContext.job
                if (action == "prepare") {
                    pack = prepareIosWallpaper(client, spec, main, speed) { percent ->
                        check(current())
                        if (percent != download) { download = percent; snapshot() }
                    }
                    download = 100
                    status = "downloaded"
                } else {
                    val request = coroutineContext
                    val guard = IosMeterOtaTransfer({ request.ensureActive(); check(current()) }) { percent ->
                        withContext(Dispatchers.Main.immediate) { sent = percent; check(snapshot()) }
                    }
                    transfer = guard
                    exchange(action == "apply", guard)
                    connected = true
                    status = if (action == "apply") "done" else "ready"
                }
                true
            } == true
            if (!completed) failure = "timeout"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = when (stage) {
                "prepare" -> "preparation_failed"
                "download" -> "download_failed"
                else -> "connection_failed"
            }
        } finally {
            work = null
            if (!completed) {
                if (action == "prepare") pack = null
                connected = false
                status = "error"
                if (!transfer?.result.isNullOrEmpty()) failure = "result_unknown"
                if (failure.isEmpty()) failure = "stale_session"
            }
            stage = status
            if (ticket === this && !snapshot()) discard()
        }
        return current()
    }

    private suspend fun Ticket.exchange(apply: Boolean, guard: IosMeterOtaTransfer) {
        if (!apply && wallpaperSsid() != profile.ssid) {
            guard.checkCurrent()
            check(join(profile.ssid, profile.password) || wallpaperSsid() == profile.ssid)
            // A successful NEHotspotConfiguration callback does not yet mean DHCP finished.
            var attempts = 20
            while (attempts-- > 0 && (wallpaperSsid() != profile.ssid || wifiAddress() == null)) delay(300)
        }
        check(wallpaperSsid() == profile.ssid)
        val phone = checkNotNull(wifiAddress())
        check(phone.startsWith("192.168.0.") && phone.substringAfterLast('.').toInt() in 2..254)
        guard.checkCurrent()
        check(UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive)
        val center = NSNotificationCenter.defaultCenter
        val activeWork = currentCoroutineContext().job
        val observer = center.addObserverForName(UIApplicationWillResignActiveNotification, null, NSOperationQueue.mainQueue) {
            activeWork.cancel()
        }
        try {
            withContext(Dispatchers.IO) {
                val tcp = IosMeterNetworkClient
                val fd = checkNotNull(tcp.openWallpaperSocket(phone, guard))
                try {
                    check(wallpaperSsid() == profile.ssid && wifiAddress() == phone)
                    guard.checkCurrent()
                    if (!apply) return@withContext
                    checkNotNull(pack).transferWallpaper(
                        send = { frame ->
                            check(wifiAddress() == phone && wallpaperSsid() == profile.ssid)
                            check(tcp.writeAllInternal(fd, frame, 15_000, guard, startsTransfer = true))
                        },
                        readExact = { count -> checkNotNull(tcp.readExactInternal(fd, count, 15_000, guard)) },
                        progress = guard::progress,
                    )
                    guard.checkCurrent()
                } finally { tcp.closeInternal(fd) }
            }
        } finally { center.removeObserver(observer) }
    }
}
