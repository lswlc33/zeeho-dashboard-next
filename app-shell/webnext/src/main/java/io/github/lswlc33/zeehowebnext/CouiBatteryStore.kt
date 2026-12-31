package io.github.lswlc33.zeehowebnext

import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 所有计算读同一份原生历史，结果只属于捕获的账号、车主和车辆。 */
internal data class CouiBatteryData(
    val ledger: ChargeLedger = ChargeLedger(),
    val history: JSONObject = JSONObject(),
    val summaries: Map<String, JSONObject> = emptyMap(),
    val capacity: JSONObject? = null,
    val health: JSONObject? = null,
    val ocv: JSONObject? = null,
    val nominal: JSONObject = JSONObject(),
    val scale: Int = 1,
    val error: Boolean = false,
    val limited: Boolean = false,
    val displaySummaries: Map<String, JSONObject> = emptyMap(),
)

internal fun couiBatteryIdentity(state: CouiState): String = listOf(
    state.demo, state.currentAccountId, state.accountEpoch, state.vehicleEpoch,
    state.selectedVin, state.vehicle?.ownerAccountId,
).joinToString("|")

/** 迁移保留 PanelStore 的原键；CAPBOOK 的规格按 VIN，界面偏好按账号隔离。 */
internal object CouiBatteryStore {
    private data class CacheKey(val identity: String, val updatedAt: Long, val generation: Long,
        val panelRevision: Long, val nativeEpoch: Long, val nativeVehicleEpoch: Long)
    private data class Cached(val at: Long, val data: CouiBatteryData,
        val reports: MutableMap<String, JSONObject>)
    // 同时打开首页摘要与详情时只启动一个计算器；按身份分区，有界缓存不持有 Context/WebView。
    private val cacheLock = Mutex()
    private val cache = LinkedHashMap<CacheKey, Cached>()
    private const val CACHE_MS = 30_000L

    private fun objectValue(context: Context, key: String): JSONObject =
        runCatching { JSONObject(PanelStore.get(context, key) ?: "{}") }.getOrDefault(JSONObject())

    fun nominal(context: Context, vin: String): JSONObject {
        val key = CouiAccountRetention.vehicleKey(context, vin) ?: return JSONObject()
        val saved = objectValue(context, "zeeho.cap.v1.nominal").optJSONObject(key)
        val result = saved?.let { JSONObject(it.toString()).put("src", "manual") } ?: JSONObject()
        historyNumber(objectValue(context, "zeeho.cap.v1.series").opt(key))
            ?.takeIf { it in 1.0..40.0 && it % 1.0 == 0.0 }?.let { result.put("series", it.toInt()) }
        return result
    }

    fun saveNominal(context: Context, vin: String, voltage: Double?, ah: Double?, series: Int?, dual: Boolean): Boolean {
        if (vin.isBlank() || (voltage == null) != (ah == null) ||
            voltage != null && (!voltage.isFinite() || voltage !in 1.0..160.0) ||
            ah != null && (!ah.isFinite() || ah !in 0.1..5000.0) || series != null && series !in 1..40) return false
        return runCatching {
            val captured = NativeStore.snapshot(context)
            if (!captured.vehicleReady() || captured.vin != vin) return false
            val scope = CouiAccountRetention.vehicleKey(context, vin) ?: return false
            val revision = PanelStore.revision()
            val keys = listOf("zeeho.cap.v1.nominal", "zeeho.cap.v1.series", "zeeho.cap.v1.dual")
            val before = keys.associateWith { PanelStore.get(context, it) }
            // 读取失败不可退化成空库；三键共用 CAS，防止并行保存/清理后旧规格复活。
            val specs = JSONObject(before[keys[0]] ?: "{}")
            if (voltage != null && ah != null) specs.put(scope, JSONObject().put("v", voltage).put("ah", ah)
                .put("kwh", voltage * ah / 1000.0).put("at", System.currentTimeMillis())) else specs.remove(scope)
            val strings = JSONObject(before[keys[1]] ?: "{}")
            if (series != null) strings.put(scope, series) else strings.remove(scope)
            val doubles = JSONObject(before[keys[2]] ?: "{}").put(scope, dual)
            val expected = JSONObject()
            before.forEach { (key, value) -> expected.put(key, value ?: JSONObject.NULL) }
            var saved = false
            NativeStore.withVehicle(context, captured) {
                saved = PanelStore.commitConditional(context, JSONObject().put("puts", JSONObject()
                    .put(keys[0], specs.toString()).put(keys[1], strings.toString()).put(keys[2], doubles.toString()))
                    .put("removes", JSONArray()).put("expected", expected).toString(), revision)
            } && saved
        }.getOrDefault(false).also { saved ->
            if (saved) ShellBridge.refreshNativeBatteryDisplay(context)
        }
    }

    suspend fun load(context: Context, state: CouiState, range: String, force: Boolean = false): CouiBatteryData {
        if (state.demo || state.selectedVin.isBlank()) return CouiBatteryData()
        return cacheLock.withLock {
            val captured = withContext(Dispatchers.IO) {
                PanelStore.warmBatteryDisplay(context)
                NativeStore.snapshot(context)
            }
            if (!captured.vehicleReady() || captured.vin != state.selectedVin || captured.accountId != state.currentAccountId ||
                captured.vehicleAccountId != state.vehicle?.ownerAccountId || NativeStore.receiptState(captured) != 1)
                return@withLock CouiBatteryData(error = true)
            val key = CacheKey(couiBatteryIdentity(state), state.updatedAt, BatteryHistory.generation(),
                PanelStore.revision(), captured.epoch, captured.vehicleEpoch)
            if (force) cache.keys.removeAll { it.identity == key.identity }
            val now = android.os.SystemClock.elapsedRealtime()
            cache.entries.removeAll { now - it.value.at >= CACHE_MS }
            val existing = cache[key]
            if (existing != null) {
                val history = existing.reports[range] ?: withContext(Dispatchers.IO) {
                    JSONObject(BatteryHistory.report(context, captured.vin, range))
                }
                currentCoroutineContext().ensureActive()
                if (NativeStore.receiptState(captured) != 1 || key.generation != BatteryHistory.generation() ||
                    key.panelRevision != PanelStore.revision()) return@withLock CouiBatteryData(error = true)
                existing.reports[range] = history
                return@withLock existing.data.copy(history = history,
                    error = existing.data.error || !history.optBoolean("ok", true))
            }
            val input = withContext(Dispatchers.IO) {
                val history = JSONObject(BatteryHistory.report(context, captured.vin, range))
                val rawOcv = JSONObject(BatteryHistory.ocvReport(context, captured.vin))
                val ledger = readChargeLedger(context)
                val nominal = nominal(context, captured.vin)
                val scale = PanelStore.batteryDisplayScale(context, captured.vin)
                arrayOf(history, rawOcv, ledger, nominal, scale)
            }
            currentCoroutineContext().ensureActive()
            if (NativeStore.receiptState(captured) != 1 || key.generation != BatteryHistory.generation() ||
                key.panelRevision != PanelStore.revision()) return@withLock CouiBatteryData(error = true)
            val history = input[0] as JSONObject
            val rawOcv = input[1] as JSONObject
            val ledger = input[2] as ChargeLedger
            val nominal = input[3] as JSONObject
            val scale = input[4] as Int
            val metadata = rawOcv.optJSONObject("metadata")
            val limited = rawOcv.optBoolean("truncated") || rawOcv.optString("degraded").isNotBlank() ||
                metadata?.optString("degraded").orEmpty().isNotBlank()
            // 计算器仅消费 JSON；沿用原版有限补算、离群筛选与静置证据，避免 UI 另造 SOH 算法。
            val calculated = withTimeoutOrNull(20_000) {
                CouiBatteryCalculator.calculate(context, ledger, rawOcv, nominal, scale)
            } ?: JSONObject().put("error", true)
            currentCoroutineContext().ensureActive()
            if (NativeStore.receiptState(captured) != 1 || key.generation != BatteryHistory.generation() ||
                key.panelRevision != PanelStore.revision()) return@withLock CouiBatteryData(error = true)
            val rows = calculated.optJSONObject("summaries") ?: JSONObject()
            val displayRows = calculated.optJSONObject("displaySummaries") ?: JSONObject()
            val data = CouiBatteryData(ledger, history, rows.keys().asSequence().associateWith { rows.getJSONObject(it) },
                calculated.optJSONObject("capacity"), calculated.optJSONObject("health"), calculated.optJSONObject("ocv"),
                nominal, scale, !history.optBoolean("ok", true) || !rawOcv.optBoolean("ok", true) || calculated.optBoolean("error"), limited,
                displayRows.keys().asSequence().associateWith { displayRows.getJSONObject(it) })
            if (!data.error) {
                // 失败不入缓存；换范围只读相应时间桶，不重建健康/OCV与每场摘要。
                cache.keys.removeAll { it.identity == key.identity }
                cache[key] = Cached(android.os.SystemClock.elapsedRealtime(), data, mutableMapOf(range to history))
                while (cache.size > 4) cache.remove(cache.keys.first())
            }
            data
        }
    }

}

/** 纯计算脚本在独立空白 WebView 中运行；禁用网络/文件访问，不注入 Android 桥或持久存储。 */
private object CouiBatteryCalculator {
    @Suppress("SetJavaScriptEnabled")
    suspend fun calculate(context: Context, ledger: ChargeLedger, ocv: JSONObject, nominal: JSONObject, scale: Int): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            val view = WebView(context.applicationContext)
            try {
                view.settings.apply {
                    javaScriptEnabled = true
                    blockNetworkLoads = true
                    allowFileAccess = false
                    allowContentAccess = false
                    domStorageEnabled = false
                }
                suspendCancellableCoroutine<Unit> { continuation ->
                    view.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(webView: WebView?, url: String?) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }
                    }
                    view.loadDataWithBaseURL(null, "<html></html>", "text/html", "UTF-8", null)
                }
                view.batteryEvaluate(couiBatteryAlgorithmSource + ";window.__batterySummaries={};true")
                for (session in ledger.sessions) {
                    val preparedTask = withContext(Dispatchers.Default) {
                        val raw = JSONObject().put("id", session.id).put("ended", session.ended).put("truncated", session.truncated).put("pts", JSONArray(session.points))
                        val literal = raw.toString()
                        // 每场单独构造/传输，避免整月脚本同时驻留或占用主线程做 JSON。
                        val task = "(function(s){let r=CHG.summarize(s.pts,s.pts.at(-1)?.t);if(!r)return true;" +
                            "r.id=s.id;r.ended=s.ended;r.truncated=s.truncated;if(!s.ended||s.truncated)r.health=null;" +
                            "r.energy=CHG.energyOf({pts:s.pts,n:r.n,truncated:s.truncated});" +
                            "if(!r.energy)r.kwh=r.totalKwh=r.energyRepair=r.estimatedKwh=null;" +
                            "delete r.curveRepair;__batterySummaries[s.id]=r;return true;})($literal)"
                        task
                    }
                    view.batteryEvaluate(preparedTask)
                }
                val preparedSource = withContext(Dispatchers.Default) {
                    val samples = ocv.optJSONArray("samples") ?: JSONArray()
                    val opts = JSONObject().put("truncated", ocv.optBoolean("truncated")).put("degraded", ocv.optString("degraded").isNotBlank())
                    val source = "(function(){const all=Object.values(__batterySummaries), ended=all.filter(s=>s.ended);" +
                        "const capacity=CHG.projectDisplay(CHG.aggregateHealth(ended),$scale);" +
                        "const displaySummaries=Object.fromEntries(Object.entries(__batterySummaries).map(([id,s])=>[id,CHG.projectDisplay(s,$scale)]));" +
                        "const nominal=${nominal};const points=${samples}.map(p=>({t:p[0],soc:p[1],v:p[2],a:p[3],state:p[4],pwr:p[5]}));" +
                        "return JSON.stringify({summaries:__batterySummaries,displaySummaries,capacity,health:CAPBOOK.healthEstimate(capacity,nominal)," +
                        "ocv:OCV.estimate(points,nominal.series||null,${opts})});})()"
                    source
                }
                val encoded = view.batteryEvaluate(preparedSource)
                withContext(Dispatchers.Default) {
                    val decoded = JSONArray("[$encoded]").optString(0, "{}")
                    JSONObject(decoded)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                JSONObject().put("error", true)
            } finally {
                view.stopLoading()
                view.destroy()
            }
        }

    private suspend fun WebView.batteryEvaluate(source: String): String = suspendCancellableCoroutine { continuation ->
        try {
            evaluateJavascript(source) { result ->
                if (continuation.isActive) {
                    if (result == null || result == "null") continuation.resumeWithException(IllegalStateException("battery_calculation_failed"))
                    else continuation.resume(result)
                }
            }
        } catch (failure: Exception) { if (continuation.isActive) continuation.resumeWithException(failure) }
    }
}

@Composable
internal fun rememberCouiBatteryData(repository: CouiRepository, state: CouiState, range: String = "24h", refresh: Int = 0): Pair<CouiBatteryData, Boolean> {
    val context = LocalContext.current
    val identity = couiBatteryIdentity(state)
    val displayScale = rememberCouiBatteryScale(state)
    val configRevision = rememberCouiBatteryConfigRevision(state)
    var data by remember(identity, range, displayScale, configRevision) { mutableStateOf(CouiBatteryData()) }
    var loading by remember(identity, range) { mutableStateOf(false) }
    var handledRefresh by remember(identity) { mutableIntStateOf(0) }
    LaunchedEffect(identity, range, refresh, state.updatedAt, displayScale, configRevision) {
        loading = true
        try {
            val force = refresh != handledRefresh
            handledRefresh = refresh
            val next = CouiBatteryStore.load(context, state, range, force)
            if (couiBatteryIdentity(repository.state.value) == identity) data = next
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { data = CouiBatteryData(error = true) }
        finally { loading = false }
    }
    return data to loading
}
