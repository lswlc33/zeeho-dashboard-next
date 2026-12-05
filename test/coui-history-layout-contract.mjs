// Synthetic fixtures only: compiles the production energy policy and IO loader; no Android device, network or Gradle.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const javaRoot = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const history = readFileSync(path.join(javaRoot, 'CouiHistoryPage.kt'), 'utf8').replace(/\r\n/g, '\n');
const chart = readFileSync(path.join(javaRoot, 'CouiRideCharts.kt'), 'utf8');
const detail = readFileSync(path.join(javaRoot, 'CouiRideDetailPage.kt'), 'utf8');
const slice = (source, start, end) => {
  const from = source.indexOf(start), to = source.indexOf(end, from);
  assert.ok(from >= 0 && to > from, 'Missing production boundary: ' + start);
  return source.slice(from, to);
};
const hero = slice(history, 'private fun RideDaySummaryCard(', '/** 行内小指标');
assert.equal((hero.match(/\bCard\(/g) || []).length, 1);
assert.equal((hero.match(/RideMetricCell\(/g) || []).length, 6);
assert.equal((hero.match(/big = true/g) || []).length, 0, 'All six daily values use the existing maximum-speed headlineS size');
for (const key of ['ch_ride_minutes_short', 'ch_max_speed', 'ch_trip_segments', 'ch_share_month', 'ch_ride_carbon']) {
  assert.ok(hero.includes('R.string.' + key), key);
}
assert.ok(!history.includes('item(key = "ride_day_secondary")'));
const more = slice(history, 'private fun RideMoreStats(', '/** 年视图摘要');
for (const key of ['ch_accel_short', 'ch_brake_short', 'ch_bend_short']) assert.ok(more.includes(key));
assert.ok(!more.includes('ch_share_month') && !more.includes('ch_ride_carbon'));
assert.match(history, /var rideTrips by remember\(id, identity, rideDay\)/);
assert.match(history, /var rideTripEnergy by remember\(id, identity, rideDay, rideTrips\)/);
assert.ok(history.includes('LaunchedEffect(id, identity, rideDay, rideTrips, rideTripsRefresh, state.updatedAt)'));
assert.ok(history.includes('if (historyIdentity(repository.state.value) == identity) rideTripEnergy = energy'));
assert.ok(history.includes('rideTripsReady && (!rideTripsFailed || rideTrips.isNotEmpty())'));
const trips = slice(history, 'private fun RideTripsBlock(', '/** 折叠块');
assert.ok(trips.includes('stringResource(R.string.rd_time_range, rideClock(start), rideClock(end))'));
assert.ok(trips.includes('historyNumber(trip.opt("ridingTimeUnitMinute"))'));
assert.ok(trips.includes('if (energy == null) stringResource(R.string.ch_ride_trip_meta,'));
assert.ok(trips.includes('else stringResource(R.string.ch_ride_trip_meta_energy'));
assert.ok(!trips.includes('end - start'), 'Recorded duration is not the wall-clock span');
assert.ok(detail.includes('CouiRideEnergyPolicy.used(socPoints, it)'));
const month = slice(history, 'private fun RideMonthSummaryCard(', 'private fun RideMonthDots(');
assert.match(month, /Row\(Modifier.fillMaxWidth\(\), verticalAlignment = Alignment.CenterVertically/);
const heat = slice(history, 'private fun RideYearHeatmap(', ' * 每月里程柱状图');
assert.ok(heat.includes('val rows = 9'));
assert.ok(heat.includes('val columns = (totalDays + rows - 1) / rows'));
assert.ok(heat.includes('val gridHeight = (maxWidth / columns) * rows'));
assert.ok(heat.includes('Size(side, side)') && heat.includes('CornerRadius(side * 0.32f)'));
assert.ok(heat.includes('val column = index / rows') && heat.includes('val row = index % rows'));
assert.ok(!heat.includes('dayOfWeek') && !heat.includes('height(96.dp)'));
for (const language of ['values', 'values-en']) {
  const xml = readFileSync(path.join(root, 'app-shell/webnext/src/main/res', language, 'strings_coui_ride.xml'), 'utf8');
  const text = key => {
    const match = xml.match(new RegExp('<string name="' + key + '">([^<]*)</string>'));
    assert.ok(match, key + ' in ' + language); return match[1];
  };
  assert.equal(text('rd_time_range'), '%1$s - %2$s');
  const minutes = text('ch_ride_trip_duration_compact').replace('%1$s', '17');
  assert.equal(text('ch_ride_trip_meta').replace('%1$s', minutes).replace('%2$s', '98'), '17min · 98km/h');
  assert.equal(text('ch_ride_trip_meta_energy').replace('%1$s', minutes).replace('%2$s', '98').replace('%3$s', '24%'), '17min · 98km/h · 24%');
}
const loader = slice(history, 'private suspend fun rideDayTripEnergy(', 'private fun historyIdentity(');
const detailLoader = slice(detail, 'private suspend fun rideDetailSocSpan(', '/** 原版 model.js trips()');
const detailHelpers = slice(detail, 'private fun rideDetailNumber(', '/** 原版 hmShort');
for (const source of [loader, detailLoader]) {
  assert.ok(source.includes('row?.opt("state")') && source.includes('== 1.0'));
  assert.ok(source.includes('0.0..100.0 && !charging') && source.includes('gapBefore || charging'));
  assert.ok(source.includes('session.token == state.account?.token && session.uid == state.account?.userid'));
  assert.ok(source.includes('session.vehicleToken == owner?.token && session.vehicleUid == owner?.userid'));
  assert.equal((source.match(/NativeStore.sameVehicle/g) || []).length, 2);
  assert.ok(source.includes('report.optBoolean("truncated", false)') && source.includes('rows.length() > 10_000'));
  assert.ok(source.includes('currentCoroutineContext().ensureActive()'));
}
assert.ok(loader.includes('withContext(Dispatchers.IO)'));
assert.ok(loader.includes('session.vehicleToken == owner?.token && session.vehicleUid == owner?.userid'));
assert.equal((loader.match(/NativeStore.sameVehicle/g) || []).length, 2);
assert.ok(loader.includes('report.optBoolean("truncated", false)'));
assert.ok(loader.includes('currentCoroutineContext().ensureActive()'));
assert.ok(!loader.includes('repository.call') && !loader.includes('setBattery') && !loader.includes('combineDualSoc'));
const helpers = ['private fun tripKey(', 'private fun historyText(', 'private fun rideText('].map(start => {
  const from = history.indexOf(start); assert.ok(from >= 0, start);
  const end = history.indexOf('\n\n', from); assert.ok(end > from, start);
  // Single-line helpers can be adjacent. Select only the requested declaration.
  return history.slice(from, end).split('\nprivate fun ')[0];
}).join('\n');
const fixture = [
  'package io.github.lswlc33.zeehowebnext',
  'import kotlinx.coroutines.*',
  'import java.time.LocalDateTime',
  'import java.time.ZoneId',
  'import java.time.format.DateTimeFormatter',
  'import org.json.JSONObject',
  'import org.json.JSONArray',
  'data class CouiHistoryPoint(val timeMs: Long, val value: Double?, val gapBefore: Boolean = false)',
  'data class Account(val id: String, val token: String, val userid: String)',
  'data class Vehicle(val ownerAccountId: String)',
  'data class CouiState(val selectedVin: String, val currentAccountId: String, val account: Account?, val accounts: List<Account>, val vehicle: Vehicle?)',
  'object NativeStore {',
  '  data class Session(val vin: String = "synthetic-vin", val accountId: String = "synthetic-viewer", val token: String = "synthetic-token", val uid: String = "synthetic-uid", val vehicleAccountId: String = "synthetic-owner", val vehicleToken: String = "synthetic-owner-token", val vehicleUid: String = "synthetic-owner-uid") {',
  '    fun vehicleReady() = vin.isNotEmpty() && vehicleAccountId.isNotEmpty() && vehicleToken.isNotEmpty()',
  '  }',
  '  var current = Session(); var permitted = true',
  '  fun snapshot(context: android.content.Context) = current',
  '  fun sameVehicle(context: android.content.Context, captured: Session) = permitted && current == captured',
  '}',
  'object BatteryHistory {',
  '  var reads = 0; var thread = ""; var onRead: () -> Unit = {}',
  '  fun spanReport(context: android.content.Context, vin: String, from: Long, to: Long): String {',
  '    check(vin == "synthetic-vin" && to > from); reads++; thread = Thread.currentThread().name; onRead(); return "synthetic-report"',
  '  }',
  '}',
  chart.slice(chart.indexOf('internal fun rideChartRows(')),
  slice(history, 'internal fun historyNumber(', '/** 本机/轨迹时间'),
  helpers,
  loader,
  detailLoader,
  detailHelpers,
  'fun main() = runBlocking {',
  '  val epoch = 1795305600000L; val minute = 60_000L; val span = epoch..(epoch + 17 * minute)',
  '  fun sample(offset: Long, soc: Double?, gap: Boolean = false) = CouiHistoryPoint(epoch + offset * minute, soc, gap)',
  '  val valid = listOf(sample(0, 90.0), sample(4, 84.0), sample(8, 78.0), sample(12, 72.0), sample(16, 66.0), sample(17, 66.0))',
  '  val policy = CouiRideEnergyPolicy',
  '  check(policy.used(valid, span) == 24.0)',
  '  check(policy.used(valid.reversed(), span) == 24.0)',
  '  check(policy.used(emptyList(), span) == null && policy.used(valid.take(1), span) == null)',
  '  check(policy.used(valid.filter { it.timeMs >= epoch + 8 * minute }, span) == 12.0) // 端点由最近采样补间（10 分钟内）',
  '  check(policy.used(valid.filter { it.timeMs <= epoch + 8 * minute }, span) == 12.0)',
  '  check(policy.used(listOf(valid.first(), valid.last()), span) == 24.0) // 端点正好落在采样上',
  '  check(policy.used(valid.mapIndexed { i, row -> if (i == 2) row.copy(gapBefore = true) else row }, span) == null) // 窗口内已知断点（充电/无时间戳）不报消耗',
  '  check(policy.used(valid.mapIndexed { i, row -> if (i == 2) row.copy(value = null) else row }, span) == 24.0)',
  '  check(policy.used(valid.mapIndexed { i, row -> if (i == 2) row.copy(value = 101.0) else row }, span) == 24.0)',
  '  check(policy.used(valid.mapIndexed { i, row -> if (i == 2) row.copy(value = Double.NaN) else row }, span) == 24.0)',
  '  check(policy.used(valid.mapIndexed { i, row -> if (i == 2) row.copy(value = 89.0) else row }, span) == 24.0) // 中间回涨不参与',
  '  check(policy.used(listOf(sample(0, 0.0), sample(4, 0.0)), epoch..(epoch + 4 * minute)) == 0.0)',
  '  check(policy.used(listOf(sample(0, 81.0), sample(4, 57.0)), epoch..(epoch + 4 * minute)) == 24.0)',
  '  check(policy.used(valid + sample(8, null) + sample(8, 78.0), span) == null) // 合并出 gapBefore 即视为已知断点',
  '  check(policy.used(valid.mapIndexed { i, row -> if (i == 0) row.copy(gapBefore = true) else row }, span) == null) // 端点若被标记断点也不报消耗',
  '  check(policy.used(listOf(sample(0, null, true)) + valid, span) == null)',
  '  check(policy.used(listOf(CouiHistoryPoint(epoch - 1, 90.0), CouiHistoryPoint(span.last + 1, 66.0)), span) == null)',
  '  for (bad in listOf(null, 1795305600L, -1L, Double.NaN, epoch + 0.5, "bad")) check(policy.millis(bad) == null)',
  '  check(policy.millis(epoch.toString()) == epoch && policy.millis(epoch.toDouble()) == epoch)',
  '  check(policy.compact(98.0) == "98" && policy.compact(0.5) == "0.5" && policy.compact(null) == "—")',
  '  check(policy.percent(24.0) == "24" && policy.percent(24.4) == "24" && policy.percent(24.6) == "25" && policy.percent(null) == "—")',
  '  check(policy.minutes(17.0) == "17" && policy.minutes(17.6) == "18" && policy.minutes(-1.0) == "—")',
  '  val wall = policy.bounds("2026.11.22 10:00:00", "2026.11.22 10:40:00", "")!!',
  '  check(wall.last - wall.first == 40 * minute && policy.minutes(17.0) == "17")',
  '  fun trajectory(from: Long, to: Long) = "unknown,unknown,98," + from + ",0&unknown,unknown,30," + to + ",0"',
  '  check(policy.bounds(null, null, trajectory(epoch, span.last)) == span)',
  '  check(policy.bounds("2026.11.22 10:00:00", null, trajectory(wall.first + 8 * minute, wall.last)) == wall)',
  '  check(policy.bounds(null, "2026.11.22 10:40:00", trajectory(wall.first, wall.last - 8 * minute)) == wall)',
  '  check(policy.bounds("2026.11.22 10:40:00", "2026.11.22 10:00:00", trajectory(epoch, span.last)) == null)',
  '  check(policy.bounds(null, null, "0,0,20,1795305600,0") == null)',
  '  val owner = Account("synthetic-owner", "synthetic-owner-token", "synthetic-owner-uid")',
  '  val viewer = Account("synthetic-viewer", "synthetic-token", "synthetic-uid")',
  '  val state = CouiState("synthetic-vin", viewer.id, viewer, listOf(viewer, owner), Vehicle(owner.id))',
  '  val context = android.content.Context(); val good = NativeStore.Session()',
  '  fun record(key: String, from: Long, to: Long) = JSONObject(mapOf("rideId" to key, "trajectory" to trajectory(from, to)))',
  '  val trips = listOf(record("synthetic-with-energy", epoch, span.last), record("synthetic-without-energy", epoch + 180 * minute, epoch + 197 * minute))',
  '  fun report(points: List<CouiHistoryPoint> = valid, extra: Map<String, Any?> = emptyMap(), chargingIndices: Set<Int> = emptySet()) {',
  '    JSONObject.payload = mapOf("ok" to true, "points" to JSONArray(points.mapIndexed { i, row -> JSONObject(mapOf("t" to row.timeMs, "soc" to row.value, "state" to if (i in chargingIndices) 1 else 0)) })) + extra',
  '  }',
  '  report(); val caller = Thread.currentThread().name',
  '  val result = rideDayTripEnergy(context, state, trips)',
  '  check(result == mapOf("synthetic-with-energy" to 24.0) && !result.containsKey("synthetic-without-energy"))',
  '  check(BatteryHistory.reads == 1 && BatteryHistory.thread != caller) { "Local history must run off caller/UI thread" }',
  '  report(); check(policy.used(rideDetailSocSpan(context, state, trips.first(), valid)!!, span) == 24.0)',
  '  val tooLong = (0..100_000).joinToString("&") { "unknown,unknown,98," + (epoch + it) + ",0" }',
  '  check(policy.bounds(null, null, tooLong) == null)',
  '  check(policy.bounds("2026.11.22 10:00:00", null, tooLong) == null)',
  '  check(policy.bounds("2026.11.22 10:00:00", "2026.11.22 10:40:00", tooLong) == wall)',
  '  fun clock(time: Long) = java.time.Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm:ss"))',
  '  val cappedDetail = tooLong.splitToSequence("&").take(20_001).joinToString("&")',
  '  val beforeCap = BatteryHistory.reads',
  '  check(rideDayTripEnergy(context, state, listOf(JSONObject(mapOf("rideId" to "synthetic-capped", "trajectory" to tooLong)))).isEmpty())',
  '  for (clockFields in listOf(emptyMap<String, Any?>(), mapOf("startTime" to clock(span.first)), mapOf("endTime" to clock(span.last)))) {',
  '    val clipped = JSONObject(mapOf("rideId" to "synthetic-clipped", "trajectory" to cappedDetail) + clockFields)',
  '    check(rideDetailSocSpan(context, state, clipped, valid) == null)',
  '  }',
  '  check(BatteryHistory.reads == beforeCap) { "A capped fallback must not read an invented prefix time window" }',
  '  val completeClock = JSONObject(mapOf("rideId" to "synthetic-complete-clock", "trajectory" to tooLong, "startTime" to clock(span.first), "endTime" to clock(span.last)))',
  '  report(); check(rideDayTripEnergy(context, state, listOf(completeClock)) == mapOf("synthetic-complete-clock" to 24.0))',
  '  check(policy.used(rideDetailSocSpan(context, state, completeClock, valid)!!, span) == 24.0) { "Known wall-clock endpoints must remain usable with a long trajectory" }',
  '  for (points in listOf(valid, valid.map { it.copy(value = 90.0) })) {',
  '    for (chargingIndex in listOf(0, 2, points.lastIndex)) {',
  '      report(points = points, chargingIndices = setOf(chargingIndex))',
  '      check(rideDayTripEnergy(context, state, trips).isEmpty()) { "Charging state with flat/falling SOC must hide daily consumption" }',
  '      val detailSoc = rideDetailSocSpan(context, state, trips.first(), valid)!!',
  '      check(detailSoc.any { it.value == null || it.gapBefore } && policy.used(detailSoc, span) == null) { "Detail charging break must survive normalization" }',
  '    }',
  '  }',
  '  report(points = valid + valid.first(), chargingIndices = setOf(0))',
  '  check(rideDayTripEnergy(context, state, trips).isEmpty())',
  '  check(policy.used(rideDetailSocSpan(context, state, trips.first(), valid)!!, span) == null) { "First-timestamp duplicate must not erase a charging observation" }',
  '  report(points = valid.mapIndexed { i, row -> if (i == 2) row.copy(value = null) else row })',
  '  check(rideDayTripEnergy(context, state, trips) == mapOf("synthetic-with-energy" to 24.0)) { "Interior unknown SOC without charging keeps both endpoints" }',
  '  check(policy.used(rideDetailSocSpan(context, state, trips.first(), valid)!!, span) == 24.0) { "Interior unknown SOC is not a charging break" }',
  '  for (broken in listOf(mapOf("truncated" to true), mapOf("ok" to false))) {',
  '    report(extra = broken); check(rideDayTripEnergy(context, state, trips).isEmpty())',
  '    check(rideDetailSocSpan(context, state, trips.first(), valid) == null)',
  '  }',
  '  report(points = List(10_001) { valid[it % valid.size] })',
  '  check(rideDayTripEnergy(context, state, trips).isEmpty())',
  '  check(rideDetailSocSpan(context, state, trips.first(), valid) == null) { "An over-cap prefix is not a complete detail history" }',
  '  report(points = emptyList()); check(rideDayTripEnergy(context, state, trips).isEmpty())',
  '  check(rideDetailSocSpan(context, state, trips.first(), valid).isNullOrEmpty())',
  '  for (late in listOf(good.copy(vin = "synthetic-other-model-vin"), good.copy(uid = "synthetic-late-viewer"), good.copy(vehicleToken = "synthetic-late-owner-token"), good.copy(vehicleUid = "synthetic-late-owner-uid"))) {',
  '    report(); NativeStore.current = good; BatteryHistory.onRead = { NativeStore.current = late }',
  '    check(rideDayTripEnergy(context, state, trips).isEmpty()) { "Late daily results must be tied to the captured viewer/owner/VIN" }',
  '    NativeStore.current = good',
  '    check(rideDetailSocSpan(context, state, trips.first(), valid) == null) { "Late detail results must be tied to the captured viewer/owner/VIN" }',
  '  }',
  '  NativeStore.current = good; BatteryHistory.onRead = {}; val before = BatteryHistory.reads',
  '  val mismatched = listOf(state.copy(selectedVin = "synthetic-other-model-vin"), state.copy(currentAccountId = "synthetic-other-account"),',
  '    state.copy(account = viewer.copy(token = "synthetic-other-token")), state.copy(account = viewer.copy(userid = "synthetic-other-uid")),',
  '    state.copy(vehicle = Vehicle("synthetic-other-owner")), state.copy(accounts = listOf(viewer, owner.copy(token = "synthetic-changed-token"))),',
  '    state.copy(accounts = listOf(viewer, owner.copy(userid = "synthetic-changed-uid"))))',
  '  for (wrong in mismatched) {',
  '    check(rideDayTripEnergy(context, wrong, trips).isEmpty())',
  '    check(rideDetailSocSpan(context, wrong, trips.first(), valid) == null)',
  '  }',
  '  NativeStore.permitted = false',
  '  check(rideDayTripEnergy(context, state, trips).isEmpty())',
  '  check(rideDetailSocSpan(context, state, trips.first(), valid) == null)',
  '  NativeStore.permitted = true',
  '  check(BatteryHistory.reads == before) { "Wrong or invalidated viewer/owner/vehicle must not read local history" }',
  '  val readsToCancel = listOf<suspend () -> Unit>({ rideDayTripEnergy(context, state, trips); Unit }, { rideDetailSocSpan(context, state, trips.first(), valid); Unit })',
  '  for (read in readsToCancel) {',
  '    val entered = CompletableDeferred<Unit>(); val release = java.util.concurrent.CountDownLatch(1)',
  '    var delivered = false; report()',
  '    BatteryHistory.onRead = { entered.complete(Unit); check(release.await(5, java.util.concurrent.TimeUnit.SECONDS)) }',
  '    val readJob = launch { read(); delivered = true }',
  '    withTimeout(5_000) { entered.await() }; check(readJob.isActive)',
  '    readJob.cancel(); release.countDown(); readJob.join(); check(!delivered)',
  '    BatteryHistory.onRead = {}',
  '  }',
  '  println("Ride history production fixtures PASS: 24%/missing, endpoints, charge state=1 flat/falling daily+detail, gaps, raw SOC, strict ms, real span vs recorded duration, single IO read, bounded reports, capped fallback, full identity guards and cancelled daily+detail IO")',
  '}',
].join('\n');
const contextStub = 'package android.content\nclass Context';
const jsonStub = [
  'package org.json',
  'class JSONObject(private val values: Map<String, Any?> = emptyMap()) {',
  '  constructor(text: String): this(payload)',
  '  fun opt(key: String): Any? = values[key] ?: NULL',
  '  fun optString(key: String): String = values[key]?.toString().orEmpty()',
  '  fun optBoolean(key: String, fallback: Boolean = false): Boolean = values[key] as? Boolean ?: fallback',
  '  fun optJSONArray(key: String): JSONArray? = values[key] as? JSONArray',
  '  companion object { val NULL = Any(); var payload: Map<String, Any?> = emptyMap() }',
  '}',
  'class JSONArray(private val rows: List<JSONObject?>) {',
  '  fun length() = rows.size',
  '  fun optJSONObject(index: Int) = rows.getOrNull(index)',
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
const temp = mkdtempSync(path.join(tmpdir(), 'coui-history-layout-contract-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const sources = [['HistoryFixtures.kt', fixture], ['Context.kt', contextStub], ['Json.kt', jsonStub]].map(([name, source]) => {
    const file = path.join(temp, name); writeFileSync(file, source); return file;
  });
  const commands = [
    ['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [std, annotations, coroutines].join(path.delimiter), '-d', classes, path.join(javaRoot, 'CouiRideEnergyPolicy.kt'), ...sources],
    ['-cp', [classes, std, coroutines].join(path.delimiter), 'io.github.lswlc33.zeehowebnext.HistoryFixturesKt'],
  ];
  for (const args of commands) {
    const result = spawnSync(java, ['-Dfile.encoding=UTF-8', ...args], { encoding: 'utf8', timeout: 60000, maxBuffer: 2 * 1024 * 1024 });
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Ride history production Kotlin fixtures failed');
  }
} finally { rmSync(temp, { recursive: true, force: true }); }
console.log('Daily single-card/bilingual compact rows/month-center/nine-square-row geometry wiring PASS (source + synthetic JVM contract; not device acceptance)');
