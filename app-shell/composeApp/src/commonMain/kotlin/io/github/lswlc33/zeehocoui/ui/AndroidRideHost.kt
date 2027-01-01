package io.github.lswlc33.zeehocoui.ui

import androidx.compose.runtime.*
import io.github.lswlc33.zeehocoui.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal val LocalAndroidRideRepository = staticCompositionLocalOf<AppRepository?> { null }

internal data class AndroidRideLoad(
    val state: AppState, val loading: Boolean, val error: Boolean, val refresh: () -> Unit,
    val hasSnapshot: Boolean,
    val socBreaks: Set<Long> = emptySet(),
)

/** All page state is ephemeral and partitioned by active account, membership owner, VIN and BOTH epochs. */
@Composable
internal fun rememberAndroidRideLoad(
    source: AppState,
    requests: List<AndroidRideRequest> = emptyList(),
    range: String? = null,
    fromMs: Long? = null,
    toMs: Long? = null,
    includeAnalysis: Boolean = false,
    telemetryOnly: Boolean = false,
): AndroidRideLoad {
    val repository = LocalAndroidRideRepository.current
    val host = LocalHistoryHostPort.current
    val identity = source.historyIdentity()
    var replies by remember(repository, identity) { mutableStateOf<Map<String, AppReply>>(emptyMap()) }
    var local by remember(repository, host, identity, range, fromMs, toMs, includeAnalysis, telemetryOnly) { mutableStateOf<HistoryHostReadout?>(null) }
    var loading by remember(repository, identity) { mutableStateOf(false) }
    var failed by remember(repository, identity) { mutableStateOf(false) }
    var completedKey by remember(repository, host, identity) { mutableStateOf<List<Any?>?>(null) }
    var generation by remember(repository, identity) { mutableIntStateOf(0) }
    val currentSource = rememberUpdatedState(source)
    val requestKey = listOf(requests, range, fromMs, toMs, includeAnalysis, telemetryOnly, generation)
    val currentKey = rememberUpdatedState(requestKey)
    LaunchedEffect(repository, host, identity, requests, range, fromMs, toMs, includeAnalysis, telemetryOnly, generation) {
        if (repository == null || identity == null || !repository.featureIdentityCurrent(identity)) return@LaunchedEffect
        val capture = repository.captureFeatureIdentity()
        if (capture != identity) return@LaunchedEffect
        loading = true
        failed = false
        val current = { repository.featureIdentityCurrent(identity) && currentSource.value.matchesHistory(identity) && currentKey.value == requestKey }
        try {
            val next = loadAndroidRideRequests(capture, requests, current, onResult = { key, reply ->
                if (current()) {
                    replies = retainAndroidRideReplies(replies, mapOf(key to reply))
                    failed = failed || !reply.ok
                }
            }) { capture, endpoint, params ->
                repository.callFeature(capture, endpoint, params)
            }
            if (!current()) return@LaunchedEffect
            replies = retainAndroidRideReplies(replies, next)
            failed = next.values.any { !it.ok }
            if (range != null && host != null) {
                val result = host.read(HistoryReadRequest(identity, range, fromMs, toMs, includeAnalysis, generation > 0, telemetryOnly))
                currentCoroutineContext().ensureActive()
                if (current() && result?.identity == identity) {
                    if (!result.error || local?.error != false) local = result
                    failed = failed || result.error
                } else if (current()) failed = true
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (current()) failed = true }
        finally { if (current()) { completedKey = requestKey; loading = false } }
    }
    // Endpoint-only global caches cannot identify a selected month/day. Only this session's query replies qualify.
    val responses = if (repository == null) source.responses else source.responses.filterKeys {
        it != "ride_month" && !it.startsWith("ride_month/") && !it.startsWith("ride_month:") &&
            it != "ride_track" && !it.startsWith("ride_track/") && !it.startsWith("analyse/") && it != "charge_history"
    } + replies
    val readout = local?.takeIf { it.identity == identity }
    val charge = readout?.chargeHistory?.let { mapOf("charge_history" to AppReply(ok = true, data = it)) }.orEmpty()
    val history = remember(
        source.currentAccountId, source.selectedVehicleAccountId, source.selectedVin, source.accountEpoch, source.vehicleEpoch,
        telemetryOnly, if (telemetryOnly) null else source.history, readout?.samples,
    ) {
        (if (telemetryOnly) readout?.samples.orEmpty().filter { it.voltage != null || it.temperatureC != null }
            else source.history + readout?.samples.orEmpty()).groupBy { it.timeMs }.map { (_, rows) ->
            // Merge only measurements from the same identity; missing temperature/voltage/SOC stay unknown.
            val scoped = rows.filter { it.accountId == source.currentAccountId && it.ownerAccountId == source.selectedVehicleAccountId && it.vin == source.selectedVin }
            scoped.lastOrNull()?.copy(voltage = scoped.asReversed().firstNotNullOfOrNull { it.voltage },
                temperatureC = scoped.asReversed().firstNotNullOfOrNull { it.temperatureC })
        }.filterNotNull().sortedBy { it.timeMs }
    }
    val pending = repository != null && identity != null && repository.featureIdentityCurrent(identity) && completedKey != requestKey
    val hasSnapshot = when {
        repository == null -> true
        range != null && host != null -> readout != null && (!readout.error || readout.chargeHistory != null || readout.samples.isNotEmpty())
        else -> requests.all { replies[it.key]?.ok == true }
    }
    return AndroidRideLoad(source.copy(responses = responses + charge, history = history), loading || pending, failed, refresh = {
        if (repository != null && identity != null && repository.featureIdentityCurrent(identity) && !loading) generation++
    }, hasSnapshot = hasSnapshot, socBreaks = readout?.socBreaks.orEmpty())
}
