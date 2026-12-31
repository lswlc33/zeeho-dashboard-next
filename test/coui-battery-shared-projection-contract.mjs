// Synthetic execution of the unchanged battery projection effect and real JSON adapter.
// Real Dispatchers.Default and Kotlin models; fake Compose scheduling/org.json edges. No Gradle/device timing claim.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import jsonBoundary from './CouiMigrationJsonStubs.mjs';

const androidRoot = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const read = name => readFileSync(new URL(name, androidRoot), 'utf8').replace(/\r\n/g, '\n');
const page = read('CouiBatteryPage.kt'), store = read('CouiBatteryStore.kt'), charges = read('CouiChargeCards.kt');
function between(source, start, end) {
  assert.equal(source.split(start).length - 1, 1, 'Missing/ambiguous production start: ' + start);
  const offset = source.indexOf(start), finish = source.indexOf(end, offset + start.length);
  assert.ok(finish > offset, 'Missing production end: ' + end);
  return source.slice(offset, finish);
}
let effect = between(page, '    LaunchedEffect(identity, range, data) {', '    val pageLoading = ');
const mutation = process.argv[2] || '';
assert.ok(['', '--json-on-ui', '--without-identity-guard'].includes(mutation));
const adapterStart = 'internal fun CouiBatteryData.sharedBatteryAnalysis(): BatteryAnalysis {';
const adapter = between(page, adapterStart, '\n}\n') + '\n}\n';
const dataType = between(store, 'internal data class CouiBatteryData(', '/** 迁移保留');
const chargeType = between(charges, 'internal data class ChargeSession(', '/** 本机充电账本');
assert.match(page, /var analysis by remember\(identity, range, data\) \{ mutableStateOf<BatteryAnalysis\?>\(null\) \}/);
assert.match(page, /var projectionError by remember\(identity, range, data\) \{ mutableStateOf\(false\) \}/);
assert.doesNotMatch(page, /remember\(data\) \{ data\.sharedBatteryAnalysis\(\) \}/);
assert.equal(page.split('data.sharedBatteryAnalysis()').length - 1, 1, 'Adapter is invoked only by the background effect');
assert.match(effect, /withContext\(Dispatchers.Default\) \{ data.sharedBatteryAnalysis\(\) \}/);
assert.match(effect, /currentCoroutineContext\(\).ensureActive\(\)/);
assert.match(effect, /catch \(cancelled: CancellationException\) \{ throw cancelled \}/);
assert.match(page, /val pageLoading = loading \|\| analysis == null && !projectionError/);
assert.match(page, /loading = pageLoading/);
assert.match(page, /error = data.error \|\| projectionError, analysis = analysis \?: emptyAnalysis/);

// Negative controls mutate only the extracted copy, leaving production files untouched.
if (mutation === '--json-on-ui') effect = effect.replace('withContext(Dispatchers.Default)', 'withContext(currentCoroutineContext())');
if (mutation === '--without-identity-guard') effect = effect.replaceAll('couiBatteryIdentity(repository.state.value) == identity', 'true');
if (mutation) console.log('INFO extracted-copy sensitivity control (expected failure): ' + mutation);

const json = { ...jsonBoundary };
json['org/json/ContractJsonProbe.java'] = 'package org.json; public final class ContractJsonProbe { public static volatile java.util.function.Consumer<JSONObject> hook; public static void hit(JSONObject value) { java.util.function.Consumer<JSONObject> h=hook; if(h!=null) h.accept(value); } }';
assert.ok(json['org/json/JSONObject.java'].includes('public String toString() { return value.toString(); }'));
json['org/json/JSONObject.java'] = json['org/json/JSONObject.java']
  .replace('public String toString() { return value.toString(); }', 'public String toString() { ContractJsonProbe.hit(this); return value.toString(); }');
const fixture = [
  '@file:OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)',
  'package io.github.lswlc33.zeehowebnext',
  'import io.github.lswlc33.zeehoshared.*',
  'import kotlinx.serialization.json.*',
  'import kotlinx.coroutines.*',
  'import kotlinx.coroutines.flow.MutableStateFlow',
  'import org.json.*',
  'import java.util.concurrent.CountDownLatch',
  'import java.util.concurrent.TimeUnit',
  'import java.util.concurrent.atomic.AtomicInteger',
  'internal data class Vehicle(val ownerAccountId: String = "fixture-owner")',
  'internal data class CouiState(val demo: Boolean = false, val currentAccountId: String = "fixture-account", val accountEpoch: Long = 1, val vehicleEpoch: Long = 1, val selectedVin: String = "fixture-vin", val vehicle: Vehicle? = Vehicle())',
  'internal class CouiRangeCycle',
  chargeType,
  'internal data class ChargeLedger(val sessions: List<ChargeSession> = emptyList())',
  dataType,
  adapter,
  'private suspend fun CoroutineScope.LaunchedEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) { block() }',
  'private class Repository(initial: CouiState) { val state = MutableStateFlow(initial) }',
  'private class Harness(val repository: Repository, val data: CouiBatteryData, val range: String = "24h") {',
  '    val identity = couiBatteryIdentity(repository.state.value)',
  '    var analysis: BatteryAnalysis? = null',
  '    var projectionError = false',
  '    val pageLoading get() = analysis == null && !projectionError',
  '    fun start(scope: CoroutineScope) = scope.launch(start = CoroutineStart.UNDISPATCHED) {',
  effect,
  '    }',
  '}',
  'private fun data(soc: Int = 51) = CouiBatteryData(',
  '    ledger = ChargeLedger(listOf(ChargeSession("fixture-session", 1, 2, true, 20, 50, 6.0, emptyList(), hidden = true, truncated = true))),',
  '    history = JSONObject().put("points", JSONArray().put(JSONObject().put("t", 1000).put("soc", soc))),',
  '    summaries = mapOf("fixture-session" to JSONObject().put("kwh", 0.1)),',
  '    displaySummaries = mapOf("fixture-session" to JSONObject().put("kwh", 0.2)),',
  '    capacity = JSONObject().put("ah", 32), health = JSONObject().put("reason", "estimate").put("percent", 80),',
  '    ocv = JSONObject().put("samples", 4), nominal = JSONObject().put("ah", 40), scale = 2, limited = true)',
  'private class Gate(val source: JSONObject, val fail: Boolean = false) {',
  '    val entered = CompletableDeferred<Unit>(); val release = CountDownLatch(1)',
  '    fun install() { ContractJsonProbe.hook = java.util.function.Consumer { value ->',
  '        check(Thread.currentThread().name != "battery-projection-ui") { "JSON conversion ran on the UI thread" }',
  '        if (value === source) { entered.complete(Unit); check(release.await(5, TimeUnit.SECONDS)) { "Fixture gate timeout" }; if (fail) error("fixture JSON failure") }',
  '    } }',
  '}',
  'fun main() {',
  '  newSingleThreadContext("battery-projection-ui").use { ui -> runBlocking(ui) {',
  '    val original = CouiState()',
  '    run {',
  '      val calls = AtomicInteger(); val h = Harness(Repository(original), data())',
  '      ContractJsonProbe.hook = java.util.function.Consumer {',
  '        check(Thread.currentThread().name != "battery-projection-ui"); calls.incrementAndGet()',
  '      }',
  '      check(h.pageLoading); h.start(this).join()',
  '      val result = checkNotNull(h.analysis)',
  '      check(calls.get() == 7) { "All JSON payloads must be converted in Default: " + calls.get() }',
  '      check(!h.pageLoading && !h.projectionError && result.capacityAh == 32.0 && result.healthPercent == 80.0)',
  '      check(result.historyPoints("soc").single().value == 51.0 && result.scale == 2 && result.limited)',
  '      check(result.summaries["fixture-session"]?.batteryNumber("kwh") == 0.1)',
  '      check(result.displaySummaries["fixture-session"]?.batteryNumber("kwh") == 0.2)',
  '      check(result.sessions.single().hidden && result.sessions.single().truncated)',
  '    }',
  '    for (replacement in listOf(',
  '      original.copy(currentAccountId = "fixture-other-account"), original.copy(vehicle = Vehicle("fixture-other-owner")),',
  '      original.copy(selectedVin = "fixture-other-vin"), original.copy(accountEpoch = 2),',
  '      original.copy(vehicleEpoch = 2), original.copy(demo = true), original.copy(vehicle = null))) {',
  '      for (fail in listOf(false, true)) {',
  '        val h = Harness(Repository(original), data()); val gate = Gate(h.data.history, fail); gate.install()',
  '        val job = h.start(this); withTimeout(5_000) { gate.entered.await() }',
  '        h.repository.state.value = replacement; gate.release.countDown(); job.join()',
  '        check(h.analysis == null && !h.projectionError) { "Late result/failure survived an identity change: " + replacement }',
  '      }',
  '    }',
  '    run {',
  '      val repository = Repository(original); val h = Harness(repository, data()); val gate = Gate(h.data.history); gate.install()',
  '      val job = h.start(this); withTimeout(5_000) { gate.entered.await() }; job.cancel()',
  '      val replacement = Harness(repository, data(75), range = "7d")',
  '      check(replacement.analysis == null && replacement.pageLoading) { "Replacement holders start empty before launching" }',
  '      gate.release.countDown(); job.join(); replacement.start(this).join()',
  '      check(job.isCancelled && h.analysis == null && !h.projectionError)',
  '      check(replacement.analysis?.historyPoints("soc")?.single()?.value == 75.0 && !replacement.pageLoading)',
  '    }',
  '    run {',
  '      val h = Harness(Repository(original), data()); val gate = Gate(h.data.history, fail = true); gate.install()',
  '      val job = h.start(this); withTimeout(5_000) { gate.entered.await() }; gate.release.countDown(); job.join()',
  '      check(h.analysis == null && h.projectionError && !h.pageLoading) { "Current projection failure must finish loading without data" }',
  '    }',
  '    ContractJsonProbe.hook = null',
  '    println("PASS production battery projection: 7 JSON payloads off UI; account/owner/VIN/epochs/demo guards, stale failure, cancellation, empty replacement and ordinary failure")',
  '  } }',
  '}',
].join('\n');
const runner = compileKotlinOffline({
  sources: [fileURLToPath(new URL('../native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysis.kt', import.meta.url))],
  generated: { 'BatteryProjectionContract.kt': fixture }, javaSources: json,
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehowebnext.BatteryProjectionContractKt', prefix: 'coui-battery-projection-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
