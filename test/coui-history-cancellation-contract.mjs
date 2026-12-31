// Synthetic JVM fixtures execute the unmodified production month/year effect bodies.
// LaunchedEffect scheduling is driven explicitly: this is not Compose runtime or device acceptance.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const history = readFileSync(path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHistoryPage.kt'), 'utf8').replace(/\r\n/g, '\n');
function effect(start, end) {
  const from = history.indexOf(start), to = history.indexOf(end, from);
  assert.ok(from >= 0 && to > from, 'Missing production effect: ' + start);
  return history.slice(from, to).trim();
}
const monthEffect = effect('    LaunchedEffect(id, identity, rideMonth, rideView, rideRefresh) {', '    // 年：');
const yearEffect = effect('    LaunchedEffect(id, identity, rideView, rideRefresh) {', '    // 日：');
const fixture = [
  'package io.github.lswlc33.zeehowebnext',
  'import kotlinx.coroutines.*',
  'private class Json { fun optJSONArray(key: String): Any? = Any() }',
  'private data class Reply(val ok: Boolean = true, val message: String = "", val code: String = "synthetic-error") { fun obj() = Json() }',
  'private class State(val vehicle: Any? = Any(), var identity: String = "synthetic-identity")',
  'private class StateBox(val value: State = State())',
  'private class Repository {',
  '  val state = StateBox(); val entered = CompletableDeferred<Unit>()',
  '  val calls = mutableListOf<Pair<String, Map<String, String>>>()',
  '  var onCall: suspend (String, Map<String, String>) -> Reply = { _, _ -> Reply() }',
  '  suspend fun call(op: String, values: Map<String, String>): Reply { calls += op to values; entered.complete(Unit); return onCall(op, values) }',
  '}',
  'private class Context { fun getString(key: Int) = "synthetic-error-" + key }',
  'private object R { object string { const val ch_ride_read_failed = 1; const val ch_ride_analyse_partial = 2; const val ch_ride_year_partial = 3 } }',
  'private fun historyIdentity(state: State) = state.identity',
  'private fun rideMonthModel(record: Json, analyse: Json?): Any = Any()',
  'private class YearRange(val months: List<String> = listOf("2026-10", "2026-11"))',
  'private fun rideYearRange() = YearRange()',
  'private fun rideYearModel(records: List<Json>, range: YearRange): Any = Any()',
  'private suspend fun CoroutineScope.LaunchedEffect(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) { block() }',
  'private class Harness(val mode: String) {',
  '  val repository = Repository(); val state = repository.state.value; val context = Context()',
  '  val id = "ride"; val identity = state.identity',
  '  var rideView = mode; var rideMonth = "2026-11"; var rideRefresh = 0',
  '  var rideMonthLoaded = ""; var rideMonthRefreshed = -1; var rideYearRefreshed = -1',
  '  var rideMonthLoading = false; var rideMonthReady = false; var rideMonthError = ""; var rideMonthData: Any? = null',
  '  var rideYearLoading = false; var rideYearReady = false; var rideYearError = ""; var rideYearData: Any? = null; var rideYearOk = false',
  '  fun start(scope: CoroutineScope): Job = if (mode == "month") startMonth(scope) else startYear(scope)',
  '  fun loading() = if (mode == "month") rideMonthLoading else rideYearLoading',
  '  fun ready() = if (mode == "month") rideMonthReady else rideYearReady',
  '  fun error() = if (mode == "month") rideMonthError else rideYearError',
  '  fun marked() = if (mode == "month") rideMonthRefreshed else rideYearRefreshed',
  '  private fun startMonth(scope: CoroutineScope): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {',
  monthEffect,
  '  }',
  '  private fun startYear(scope: CoroutineScope): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {',
  yearEffect,
  '  }',
  '}',
  'fun main() = runBlocking {',
  '  for (mode in listOf("month", "year")) {',
  '    suspend fun suspendedHarness(): Pair<Harness, Job> {',
  '      val h = Harness(mode); val gate = CompletableDeferred<Reply>()',
  '      h.repository.onCall = { _, _ -> gate.await() }',
  '      val job = h.start(this@runBlocking)',
  '      withTimeout(5_000) { h.repository.entered.await() }',
  '      check(h.loading() && !h.ready() && h.repository.calls.isNotEmpty()) { mode + ": request did not reach deterministic suspension" }',
  '      return h to job',
  '    }',
  '    for (refreshChanged in listOf(false, true)) {',
  '      val (h, job) = suspendedHarness()',
  '      h.rideView = if (mode == "month") "year" else "month"',
  '      if (refreshChanged) h.rideRefresh++',
  '      job.cancelAndJoin()',
  '      check(job.isCancelled && !h.loading()) { mode + ": cancellation must clear busy and propagate" }',
  '      check(h.marked() == -1 && h.rideMonthLoaded.isEmpty()) { mode + ": cancelled request must not mark the selected period/refresh loaded" }',
  '      check(!h.ready()) { mode + ": cancellation is not a completed response" }',
  '      h.rideView = mode; h.repository.onCall = { _, _ -> Reply() }',
  '      val before = h.repository.calls.size; h.start(this@runBlocking).join()',
  '      check(h.repository.calls.size > before && h.ready() && !h.loading() && h.marked() == h.rideRefresh) { mode + ": re-entering the view must retry the cancelled request" }',
  '      if (mode == "month") check(h.rideMonthLoaded == "2026-11")',
  '      val completed = h.repository.calls.size; h.start(this@runBlocking).join()',
  '      check(h.repository.calls.size == completed) { mode + ": completed request must remain memoized" }',
  '    }',
  '    run {',
  '      val h = Harness(mode); val gate = CompletableDeferred<Reply>()',
  '      h.repository.onCall = { _, _ -> gate.await() }',
  '      val job = h.start(this@runBlocking)',
  '      check(h.loading())',
  '      h.rideMonth = "2026-12"; h.rideRefresh = 7; gate.complete(Reply()); job.join()',
  '      check(h.ready() && h.marked() == 0) { mode + ": completion must record the captured refresh, not a newer selection" }',
  '      if (mode == "month") {',
  '        check(h.rideMonthLoaded == "2026-11") { "Month completion must record the captured month" }',
  '        check(h.repository.calls.all { it.second["month"] == "2026-11" })',
  '      }',
  '    }',
  '    for (throws in listOf(false, true)) {',
  '      val h = Harness(mode)',
  '      h.repository.onCall = { _, _ -> if (throws) throw IllegalStateException("synthetic-failure") else Reply(ok = false) }',
  '      val job = h.start(this@runBlocking); job.join()',
  '      check(!job.isCancelled && h.ready() && !h.loading() && h.error().isNotEmpty() && h.marked() == 0) { mode + ": ordinary failure must complete the captured attempt" }',
  '      val before = h.repository.calls.size; h.start(this@runBlocking).join()',
  '      check(h.repository.calls.size == before) { mode + ": failed attempt must wait for explicit retry" }',
  '      h.rideRefresh++; h.repository.onCall = { _, _ -> Reply() }; h.start(this@runBlocking).join()',
  '      check(h.repository.calls.size > before && h.marked() == 1 && h.error().isEmpty()) { mode + ": refresh must retry ordinary failure" }',
  '    }',
  '    for (throws in listOf(false, true)) {',
  '      val h = Harness(mode); val gate = CompletableDeferred<Unit>()',
  '      h.repository.onCall = { _, _ -> gate.await(); if (throws) throw IllegalStateException("synthetic-stale") else Reply() }',
  '      val job = h.start(this@runBlocking)',
  '      h.state.identity = "synthetic-replaced-identity"; gate.complete(Unit); job.join()',
  '      check(!h.loading() && !h.ready() && h.marked() == -1) { mode + ": stale identity must not complete an abandoned attempt" }',
  '    }',
  '  }',
  '  println("History effect coroutine fixtures PASS: month/year cancel-reenter, refresh cancellation, captured keys, ordinary failure/retry and stale identity; not Compose runtime acceptance")',
  '}',
].join('\n');

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-history-cancellation-contract-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const source = path.join(temp, 'HistoryCancellationFixture.kt'); writeFileSync(source, fixture);
  const commands = [
    ['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [std, annotations, coroutines].join(path.delimiter), '-d', classes, source],
    ['-cp', [classes, std, coroutines].join(path.delimiter), 'io.github.lswlc33.zeehowebnext.HistoryCancellationFixtureKt'],
  ];
  for (const args of commands) {
    const result = spawnSync(java, ['-Dfile.encoding=UTF-8', ...args], { encoding: 'utf8', timeout: 60000, maxBuffer: 2 * 1024 * 1024 });
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'History cancellation production-body JVM fixture failed');
  }
} finally { rmSync(temp, { recursive: true, force: true }); }
