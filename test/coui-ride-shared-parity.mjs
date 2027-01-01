// Shared ride source contracts plus executable production helper fixtures. Synthetic inputs only.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const read = name => readFileSync(path.join(ui, name), 'utf8');
const names = ['AndroidRidePage.kt', 'AndroidRideHistory.kt', 'AndroidRideTrip.kt', 'AndroidRideCharge.kt', 'AndroidRideLocation.kt', 'AndroidRideTelemetry.kt', 'AndroidRideCharts.kt'];
const [core, history, trip, charge, location, telemetry, charts] = names.map(read);
const data = read('AndroidRideData.kt');
const daily = read('AndroidRideDaily.kt'), trackPage = read('AndroidRideTrack.kt');
const historyData = read('AndroidRideHistoryData.kt'), chartPolicy = read('RideTrackChartPolicy.kt');
const parking = read('ParkingLocation.kt'), chargeData = read('BatteryChargeData.kt');
const localDate = readFileSync(path.join(root, 'app-shell/composeApp/src/jvmMain/kotlin/io/github/lswlc33/zeehocoui/theme/JvmHomeLocalDateTime.kt'), 'utf8');
const source = [core, history, daily, trip, trackPage, charge, location, telemetry, charts].join('\n');
function slice(text, start, end) {
  const a = text.indexOf(start), b = end == null ? text.length : text.indexOf(end, a + start.length);
  assert.ok(a >= 0 && b > a, 'Missing production source: ' + start);
  return text.slice(a, b);
}
function ordered(text, labels) {
  let previous = -1;
  for (const label of labels) {
    const next = text.indexOf(label, previous + 1);
    assert.ok(next > previous, 'Missing/reordered section: ' + label);
    previous = next;
  }
}
assert.match(core, /internal fun AndroidRidePage\(\s*path: String,\s*state: AppState,\s*onBack: \(\) -> Unit,\s*onOpen: \(String\) -> Unit,\s*modifier: Modifier = Modifier,/);
for (const route of ['ride_day', 'ride_trip', 'charge', 'big_map', 'location', 'battery_telemetry_history']) assert.ok(core.includes('"' + route + '"'));
assert.match(core, /else -> AndroidRideHistoryPage/);
assert.match(core, /key\(path, state.currentAccountId, state.selectedVehicleAccountId, state.selectedVin,\s*state.accountEpoch, state.vehicleEpoch\)/);
assert.match(core, /CouiPage\(/);
assert.match(core, /rememberCouiPullRefresh\(feedback\.loading, feedback\.refresh\)/);
assert.match(core, /snackbar.showSnackbar\(message\)/);
assert.doesNotMatch(source, /CapabilitiesPage|UnknownPage|import android\.|LocalContext|NativeStore\.|Poller\.|MonitorService\.|RootSupervisor\.|AlarmScheduler\.|reverseGeocode|https?:\/\//);
ordered(history, ['item("ride_toolbar")', 'item("ride_month_summary")', 'item("ride_daily_records")', 'item("ride_year_hero")', 'item("ride_year_heat")', 'item("ride_year_bars")']);
ordered(daily, ['item("ride_day_primary")', 'item("ride_day_trips")', 'item("ride_day_hours")', 'item("ride_day_more")']);
assert.match(history, /AndroidRideMonthDots\(month, shown, today/);
assert.match(history, /month = androidRideShiftMonth\(month, -1\)/);
assert.match(history, /enabled = month < today.take\(7\)/);
assert.match(history, /androidRideVisibleDays\(shown, includeZeroDays\)/);
assert.match(history, /androidRideMonthKnown\(state, month, days\)/);
assert.match(history, /androidRideYearComplete\(state, today, days\)/);
assert.match(history, /if \(known\) androidRideSum\(shown.map \{ it.mileage \}\) else null/);
assert.match(daily, /onOpen\("ride_trip\/" \+ date \+ "\/" \+ androidRideEncode\(androidRideTripKey\(trip\)\)\)/);
ordered(trip, ['item("ride_stats")', 'item("ride_speed")', 'item("ride_track")', 'item("ride_more")']);
assert.match(trip, /var trackExpanded by remember \{ mutableStateOf\(false\) \}/);
// Ride visibility is explicit per expanded trip; the Home parking card does not control it.
    const trackDisplayStart = trip.indexOf('if (trackExpanded) {');
    assert.ok(trackDisplayStart >= 0);
    for (const sensitive of ['AndroidRideTripPreview(record.text("trajectory")', 'record.text("startAddr")', 'record.text("endAddr")']) assert.ok(trip.indexOf(sensitive) > trackDisplayStart, sensitive);
assert.match(trip, /onOpen\("ride_replay\/\$date\/\$rawKey"\)/);
assert.doesNotMatch(trip, /trackOpen/);
assert.match(trip, /AndroidRideReplayPage/);
ordered(trip, ['val moreExpanded = remember', 'val posterExpanded = remember', 'val listState = rememberLazyListState()', 'onOpen("ride_replay/$date/$rawKey")', 'expandedState = moreExpanded', 'expandedState = posterExpanded']);
assert.match(trackPage, /val active = rememberUpdatedState\(focused && identityCurrent.value\)/);
assert.match(trackPage, /if \(identity == null\) return@LaunchedEffect/);
assert.match(trackPage, /if \(identityCurrent.value\) track = parsed/);
assert.match(trackPage, /LaunchedEffect\(active\) \{ if \(!active\) \{ playing = false; epoch\+\+ \} \}/);
assert.ok(location.includes('repository.parkingMapVisit(identity) { scope.isActive }'));
assert.ok(location.includes('val displaySession = visit?.allows(identity) == true'));
assert.ok(location.includes('val requestActive = displaySession && window.isWindowFocused'));
assert.ok(location.includes('val position = parkingPositionForDisplay(displaySession,'));
assert.ok(location.includes('if (displaySession && identity != null && host != null)'));
assert.doesNotMatch(location + data, /[.]mapVisible|setMapVisible|parking_hidden/);
assert.ok(location.includes('refreshParkingPosition(identity, visit)'));
assert.ok(location.includes('parkingVisit = visit'));
assert.ok(parking.includes('val display = mapVisible && identityCurrent'));
assert.ok(parking.includes('requestsActive = display && windowFocused'));
assert.ok(parking.includes('if (!visible || home == null) return null'));
assert.ok(parking.includes('visibleSession && visit?.allows(identity) == true'));
assert.ok(read('HistoryHostPort.kt').includes('visible && (track.isEmpty() || rideVisible) && parkingVisit?.allows(identity) != false'));
const speedSource = slice(trip, 'internal fun androidRideUiSpeed', '@Composable');
assert.doesNotMatch(speedSource, /getOrNull\([01]\)|androidRideTrack|longitude|latitude|startAddr|endAddr/);
assert.match(trip, /androidRideHistory\(span\.state\).map/);
assert.match(trip, /androidRideChartEdgeSamples\(all, bounds\)/);
assert.match(data, /it.accountId == state.currentAccountId && it.ownerAccountId == vehicle.ownerAccountId/);
assert.match(data, /it.vin == vehicle.vin && it.timeMs > 0/);
assert.match(charts, /fun x\(timeMs: Long\).*size\.width/);
assert.match(charts, /val aSegments = remember\(a\) \{ androidRideChartSegments\(a\) \}/);
assert.match(charts, /val bSegments = remember\(b\) \{ androidRideChartSegments\(b\) \}/);
assert.match(charts, /androidRideChartSelectionTimeAt\(/);
assert.match(charts, /selected = null; return/);
assert.doesNotMatch(charts, /selected = times\.minByOrNull/);
assert.match(chartPolicy, /androidRideChartFitControlValue/);
assert.match(chartPolicy, /point.gapBefore \|\| \(current.lastOrNull\(\)\?\.let \{ point.timeMs - it.timeMs > maxGapMs \}/);
assert.match(charts, /if \(soc\) 0.0/);
assert.match(charts, /if \(soc\) 100.0/);
assert.match(charts, /unit == "%"\) androidRideNumber\(values\.max\(\)\) \+ "–" \+ androidRideNumber\(values\.min\(\)\)/);
ordered(charge, ['item("charge_summary")', 'item("charge_records")']);
for (const name of ['HomeChargePanels', 'BatteryChargeHistoryPanel', 'BatteryChargeRecords', 'BatteryChargeCurrent', 'BatteryChargeSessionContent', 'BatteryChargeCurve']) assert.ok(charge.includes('fun ' + name + '('), 'Missing charge flow: ' + name);
assert.match(charge, /CouiBottomSheet\(show = selectedKey != null/);
assert.match(charge, /batteryChargeSelected\(sessions, selectedKey\)/);
for (const metric of ['soc', 'w', 'v', 'a']) assert.ok(charge.includes('"' + metric + '"'));
assert.match(charge, /batteryChargeEnergy\(session\)/);
assert.ok(chargeData.includes('energy?.number("totalKwh") else session?.number("kwh")'));
assert.ok(chargeData.includes('androidRideNumber(value, 3)'));
for (const source of [charge, read('BatteryHistoryPage.kt')]) assert.ok(source.includes('batteryChargeEnergySummary(energy)'));
assert.ok(charge.includes('batteryChargeKwhText(energy.kwh)'));
assert.ok(read('BatteryChargeHomeRecent.kt').includes('batteryChargeKwhText(it)'));
assert.doesNotMatch(charge, /soc\s*[*/]\s*2|kwh\s*\?:\s*0/);
ordered(telemetry, ['item("hint")', 'item("chart")', 'item("stats")', 'item("samples")']);
assert.match(telemetry, /listOf\(1L, 3L, 7L\)\[range\]/);
assert.match(telemetry, /batteryTelemetryWindow\(state.history, listOf\(1L, 3L, 7L\)\[range\], now\)/);
assert.match(telemetry, /telemetryOnly = true/);
assert.match(chargeData, /it.timeMs in \(nowMs - days \* 86_400_000L\)\.\.nowMs/);
assert.match(telemetry, /rows.takeLast\(100\).asReversed\(\)/);
const resourceRoot = path.join(root, 'app-shell/composeApp/src/commonMain/composeResources');
const strings = language => {
  const xml = readFileSync(path.join(resourceRoot, language, 'strings_ride_parity.xml'), 'utf8');
  const result = new Map();
  for (const [, key, text] of xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)) {
    assert.ok(!result.has(key) && text.trim(), 'Duplicate/empty resource: ' + key);
    result.set(key, text);
  }
  return result;
};
const en = strings('values'), zh = strings('values-zh');
assert.deepEqual([...en.keys()].sort(), [...zh.keys()].sort());
const references = [...new Set([...source.matchAll(/Res\.string\.(ride_parity_\w+)/g)].map(m => m[1]))];
for (const key of references) assert.ok(en.has(key) && zh.has(key), 'Missing bilingual string: ' + key);
const helpers = [
  'package io.github.lswlc33.zeehocoui.ui', 'import kotlin.math.round', 'import kotlin.time.Clock', 'import kotlin.time.Instant',
  'import java.text.SimpleDateFormat', 'import java.util.Date', 'import java.util.Locale',
  slice(localDate, 'internal actual fun formatHomeLocalDateTime', null).replace('internal actual fun', 'internal fun'),
  'internal class AppState(val updatedAt: Long = 0L)',
  'internal class JsonObject(val fields: Map<String,String>)',
  'internal fun JsonObject.text(vararg keys: String): String = keys.firstNotNullOfOrNull { fields[it] }.orEmpty()',
  slice(data, 'internal data class AndroidRidePoint', 'internal data class AndroidRidePosition'),
  slice(data, 'internal fun androidRideTrack(text:', 'internal fun androidRideSpeed('),
  slice(data, 'internal fun androidRideEnergy(', 'internal fun androidRideSessions('),
  slice(data, 'internal fun androidRideSum(', null),
  slice(historyData, 'internal fun androidRideRecordedMillis(', 'internal fun androidRideWallTime('),
  speedSource, slice(history, 'internal fun androidRideEncode(', null),
  'fun main() {',
  '  check(androidRideDate("2024-02-29") == "2024-02-29")',
  '  check(androidRideDate("2025-02-29") == null && androidRideDate("2024-13-01") == null)',
  '  check(androidRideShiftDay("2024-03-01", -1) == "2024-02-29")',
  '  check(androidRideShiftDay("2025-01-01", -1) == "2024-12-31")',
  '  check(androidRideShiftMonth("2025-01", -1) == "2024-12")',
  '  check(androidRideYearMonths("2026-12-05").size == 13)',
  '  check(androidRideSum(listOf(0.0, 2.5)) == 2.5 && androidRideSum(listOf(2.5, null)) == null)',
  '  check(androidRideNumber(null) == "—" && androidRideNumber(Double.NaN) == "—")',
  '  check(androidRideNumber(1.234, 3) == "1.234" && androidRideNumber(0.0432, 3) == "0.043")',
  '  check(androidRideNumber(1.2, 3) == "1.200" && androidRideNumber(1.9999, 3) == "2.000")',
  '  check(androidRideMinutes(null) == "—" && androidRideMinutes(-1.0) == "—")',
  '  val t = 1_700_000_000_000L',
  '  check(androidRideMillis("1700000000") == t && androidRideMillis("NaN") == null)',
  '  val points = listOf(AndroidRidePoint(t, 82.0), AndroidRidePoint(t+1000, 80.5))',
  '  check(androidRideEnergy(points) == 1.5)',
  '  check(androidRideEnergy(listOf(points[0])) == null)',
  '  check(androidRideEnergy(listOf(points[0], AndroidRidePoint(t+1000, null))) == null)',
  '  check(androidRideEnergy(listOf(points[0], AndroidRidePoint(t+1000, 83.0))) == null)',
  '  check(androidRideEnergy(listOf(points[0], AndroidRidePoint(t+900001, 80.0))) == null)',
  '  val speed = androidRideUiSpeed(JsonObject(mapOf("trajectory" to ("x,y,12,"+t+"&bad,bad,18,"+(t+1000)+"&bad,bad,NaN,"+(t+2000)))))',
  '  check(speed.map { it.value } == listOf(12.0, 18.0, null)) // no coordinate reads needed',
  '  val traces = listOf(AndroidRideChartSelectionTrack(speed, 0.0, 18.0), AndroidRideChartSelectionTrack(points, 0.0, 100.0))',
  '  val cursor = checkNotNull(androidRideChartSelectionTimeAt(0.5, 0.9, t, t+1000, traces, wholePlot = true))',
  '  check(cursor == t+500 && androidRideChartProbeAt(speed, cursor)?.value == 15.0)',
  '  check(androidRideChartProbeAt(points, cursor)?.value == 81.25)',
  '  val route = RideTrackPolicy.parse("1,1,12,"+t+"&1.00001,1,18,"+(t+1000))',
  '  check(RideTrackPolicy.selectedFrame(route, cursor)?.speedKmh == 15.0)',
  '  val start = RideTrackPolicy.replayTime(route, cursor)',
  '  val played = RideTrackPolicy.advance(start, 500_000_000L, 1.0, route.endMs)',
  '  check(start == cursor && androidRideChartProbeAt(speed, played)?.value == 18.0)',
  '  check(androidRideChartProbeAt(points, RideTrackPolicy.seek(route, 0f))?.value == 82.0)',
  '  val missingSpeed = androidRideUiSpeed(JsonObject(mapOf("trajectory" to ("x,y,12,"+t+"&x,y,20,"+(t+300001)))))',
  '  check(androidRideChartProbeAt(missingSpeed, cursor) == null && androidRideChartProbeAt(points, cursor) != null)',
  '  for (badTime in listOf("not-a-clock", (t-1).toString(), t.toString())) {',
  '    val disconnected = androidRideUiSpeed(JsonObject(mapOf("trajectory" to ("x,y,12,"+t+"&x,y,8,"+badTime+"&x,y,20,"+(t+1000)))))',
  '    check(androidRideChartProbeAt(disconnected, cursor) == null)',
  '  }',
  '  val track = androidRideTrack("120,30,10,"+t+"&bad,30,12,"+(t+1000)+"&121,31,14,"+(t+2000))',
  '  check(track.size == 2 && track[1].gapBefore)',
  '  check(androidRideRecordedMillis("1700000000") == null && androidRideRecordedMillis(t.toString()) == t)',
  '  val broken = listOf(points[0], AndroidRidePoint(t+500, null), points[1])',
  '  check(androidRideChartSegments(broken).map { it.size } == listOf(1, 1))',
  '  check(androidRideChartSegments(listOf(points[0], AndroidRidePoint(t+1, 80.0, gapBefore=true))).size == 2)',
  '  check(androidRideChartSegments(listOf(points[0], AndroidRidePoint(t+600001, 80.0))).size == 2)',
  '  val interpolated = androidRideChartProbeAt(points, t+500)',
  '  check(interpolated?.interpolated == true && interpolated.value == 81.25)',
  '  check(androidRideChartProbeAt(broken, t+500) == null)',
  '  val fitRows = listOf(AndroidRidePoint(t, 0.0), AndroidRidePoint(t+60000, 100.0), AndroidRidePoint(t+120000, 80.0), AndroidRidePoint(t+180000, 250.0))',
  '  val fitted = androidRideChartProbeAt(fitRows, t+30000)',
  '  check(fitted?.interpolated == true && fitted.value in 57.49..57.51)',
  '  check(androidRideChartProbeAt(fitRows, t+60000)?.interpolated == false)',
  '  val opaque = "ride/日期:key +%?"',
  '  check(!androidRideEncode(opaque).contains("/") && androidRideDecode(androidRideEncode(opaque)) == opaque)',
  '  check(androidRideDecode("%GG") == "%GG")',
  '  println("PASS shared ride production helper fixtures: dates, cursor/seek/playback, null measurements, fitted chart probes, track/chart gaps, speed privacy, route encoding")',
  '}',
].join('\n');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing JDK 21: ' + java);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-ride-shared-parity-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const fixture = path.join(temp, 'RideSharedFixtures.kt'); writeFileSync(fixture, helpers);
  for (const args of [
    ['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [std, annotations, coroutines].join(path.delimiter), '-d', classes, fixture,
      path.join(ui, 'RideTrackChartPolicy.kt'), path.join(ui, 'RideTrackPolicy.kt')],
    ['-cp', [classes, std, coroutines].join(path.delimiter), 'io.github.lswlc33.zeehocoui.ui.RideSharedFixturesKt'],
  ]) {
    const result = spawnSync(java, ['-Dfile.encoding=UTF-8', ...args], { encoding: 'utf8', timeout: 60000, maxBuffer: 2*1024*1024 });
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Shared ride Kotlin production fixtures failed');
  }
} finally { rmSync(temp, { recursive: true, force: true }); }
console.log('PASS shared ride UI contracts: seven routes, MonthSummary/Daily/Track and charge section order, shared refresh wiring, independent ride/parking coordinate privacy, ' + references.length + ' bilingual references; source/fixture checks, not device acceptance');
