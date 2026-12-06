// Synthetic data only. Executes production parsing/viewport/metric expressions without Android or Gradle.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const main = path.join(root, 'app-shell/webnext/src/main');
const javaRoot = path.join(main, 'java/io/github/lswlc33/zeehowebnext');
const detail = readFileSync(path.join(javaRoot, 'CouiRideDetailPage.kt'), 'utf8');
const history = readFileSync(path.join(javaRoot, 'CouiHistoryPage.kt'), 'utf8');
const chart = readFileSync(path.join(javaRoot, 'CouiRideCharts.kt'), 'utf8');
const sharedChart = readFileSync(path.join(javaRoot, 'CouiCharts.kt'), 'utf8');
const privacy = readFileSync(path.join(javaRoot, 'CouiHomePage.kt'), 'utf8');
const slice = (source, start, end) => {
  const from = source.indexOf(start), to = source.indexOf(end, from);
  assert.ok(from >= 0 && to > from, 'Missing production source ' + start);
  return source.slice(from, to);
};
// First slots exist before load. Destination keys exclude refresh; no loading effect scrolls the user.
assert.match(detail, /val listState = remember\(date, tripKey, page, identity, state.demo\) \{ LazyListState\(\) \}/);
assert.ok(detail.indexOf('item(key = "ride_stats")') < detail.indexOf('if (record != null) {'));
assert.match(history, /val listState = remember\(id, identity, state.demo, rideDate, rideView, rideMonth\)/);
assert.ok(history.includes('item(key = "ride_day_primary")'));
assert.ok(!history.includes('if (dayRow != null) item(key = "ride_day_primary")'));
assert.ok(!history.includes('item(key = "ride_day_secondary")'));
assert.match(history, /RideDaySummaryCard\(dayRow, segments, share, carbon\)/);
assert.doesNotMatch(detail + history, /(?:animateScrollToItem|scrollToItem)\(/);
assert.ok(detail.indexOf('item(key = "ride_speed")') < detail.indexOf('item(key = "ride_track")'));
assert.match(detail, /var trackExpanded[^\n]+mutableStateOf\(false\)/);
assert.match(detail, /if \(trackExpanded\) \{[\s\S]*?RideStaticTrackPreview\(/);
assert.doesNotMatch(detail, /rememberCouiMapVisibility|CouiMapPrivacyButton|mapVisibility/);
assert.match(detail, /val collapseTrack = \{ trackOpen = false; trackExpanded = false \}/);
assert.match(detail, /BackHandler\(onBack = collapseTrack\)/);
assert.match(detail, /onBack = collapseTrack/);
assert.match(detail, /isCurrent = \{ trackExpanded && !trackOpen &&[\s\S]*?rideDetailIdentity\(repository.state.value\) == identity/);
assert.match(detail, /CouiRideHistoryChart\(speed = speedPoints, soc = socPoints\)/);
assert.doesNotMatch(detail, /item\(key = "ride_soc"\)/);
assert.match(chart, /speedValues.isEmpty\(\) && socValues.isEmpty\(\)/);
assert.match(chart, /rideChartRows\(soc, 0.0, 100.0\)/);
assert.ok(chart.includes('drawChartFit(socPath, socColor)'));
assert.ok(chart.includes('drawChartFit(speedPath, speedColor)'));
assert.ok(!chart.includes('dashPathEffect'));
assert.ok(chart.includes('prepareHistoryChartFit(speedSegments, from, to, budget)'));
assert.ok(chart.includes('prepareHistoryChartFit(socSegments, from, to, budget)'));
assert.match(chart, /RideChartLegend\(speedLabel, speedUnit, speedColor\)/);
assert.ok(chart.includes('RideChartLegend(socLabel, socUnit, socColor)'));
const socProjection = slice(detail, 'private suspend fun rideDetailSocSpan(', '/** 原版 model.js trips()');
assert.ok(socProjection.includes('BatteryHistory.spanReport(context, session.vin, windowStartMs, windowEndMs)'));
assert.ok(socProjection.includes('tripStartMs - 10 * 60_000L'));
assert.ok(socProjection.includes('tripEndMs + 10 * 60_000L'));
assert.match(socProjection, /rideDetailMillis\(row\?\.opt\("t"\)\)/);
assert.ok(socProjection.includes('val charging = rideDetailNumber(row?.opt("state")) == 1.0'));
assert.ok(socProjection.includes('it in 0.0..100.0 && !charging'));
assert.ok(socProjection.includes('if (time in windowStartMs..windowEndMs) samples += CouiHistoryPoint(time, soc, gapBefore = gapBefore || charging)'));
assert.ok(socProjection.includes('rideChartEdgeSamples(rideChartRows(samples, 0.0, 100.0), bounds)'));
assert.doesNotMatch(socProjection, /val before|val after|inRange.size|soc \/ 2|soc \* 2/);
assert.match(privacy, /zeeho.map-visibility.v1/);
const preview = slice(detail, 'private fun RideStaticTrackPreview(', '/** 原版 ride-primary-grid');
for (const required of ['key(sessionKey, trajectory)', 'Lifecycle.State.RESUMED', 'track = null; generation++',
  'job.ensureActive()', 'capturedGeneration == generation', 'RideTrackPolicy.fit(ready,',
  'marker(ready.samples.first()', 'marker(ready.samples.last()', 'CouiRideTrackBasemap(']) assert.ok(preview.includes(required), required);
assert.doesNotMatch(preview, /cursorMs|withFrameNanos|RideTrackPolicy.frame|take\(1000\)|Color\(0x|Color\.(?:White|Black|Red|Blue|Green)|reverseGeocode/);
const telemetry = slice(detail, 'private fun rideDetailSpeedSamples(', 'private fun rideDetailTripKey(');
assert.doesNotMatch(telemetry, /getOrNull\([01]\)|RideTrackPolicy|CouiTrackPoint/);
const number = slice(detail, 'private fun rideDetailNumber(', '/** 接口给的是本地墙钟');
const avg = detail.match(/val avgSpeed = ([^\n]+)/)?.[1];
assert.ok(avg);
const resources = locale => readFileSync(path.join(main, 'res', locale, 'strings_coui_ride_detail.xml'), 'utf8');
const keys = xml => [...xml.matchAll(/name="(rdv_\w+)"/g)].map(m => m[1]).sort();
assert.deepEqual(keys(resources('values')), keys(resources('values-en')));
for (const key of [...(detail + chart).matchAll(/R.string.(rdv_\w+)/g)].map(m => m[1])) assert.ok(resources('values').includes('name="' + key + '"'));
const fixtures = [
  'package io.github.lswlc33.zeehowebnext',
  'import kotlin.math.*',
  'private class JSONObject { companion object { val NULL = Any() } }',
  slice(sharedChart, 'internal data class CouiHistoryPoint(', 'internal data class CouiTrackPoint('),
  telemetry, number,
  chart.slice(chart.indexOf('internal fun rideChartRows(')),
  slice(sharedChart, 'internal fun downsample(', '/** 平滑线段'),
  'private fun average(miles: Double?, minutes: Double?): Double? = ' + avg,
  'fun main() {',
  '  check(average(12.5, 30.0) == 25.0)',
  '  check(average(1500.0, 60.0) == 1500.0) // rideMileage is km regardless of magnitude',
  '  check(average(0.0, 30.0) == 0.0)',
  '  check(average(null, 30.0) == null && average(2.0, 0.0) == null && average(2.0, null) == null)',
  '  val epoch = 1_700_000_000_000L',
  '  val speed = rideDetailSpeedSamples("not-coordinates,not-coordinates,12," + epoch + "&12,8,25,1700000000&x,y,18," + (epoch + 1750))',
  '  check(speed.map { it.timeMs } == listOf(epoch, epoch + 1750))',
  '  check(speed.map { it.value } == listOf(12.0, 18.0) && speed.last().gapBefore)',
  '  check(rideDetailMillis(1700000000L) == null && rideDetailMillis(1700000000000.5) == null)',
  '  val battery = rideChartRows(listOf(CouiHistoryPoint(epoch + 500, 82.0), CouiHistoryPoint(epoch + 2500, 81.5),',
  '    CouiHistoryPoint(epoch + 3500, null), CouiHistoryPoint(epoch + 4500, 80.0), CouiHistoryPoint(epoch + 5500, 101.0)), 0.0, 100.0)',
  '  check(battery.map { it.value } == listOf(82.0, 81.5, null, 80.0, null)) // raw dual-battery SOC remains unchanged',
  '  val times = rideChartTimes(speed, battery)',
  '  val bounds = (epoch + 500)..(epoch + 2500)',
  '  val extended = listOf(5L, 10L, 15L).map { CouiHistoryPoint(epoch + it, 95.0) } + battery',
  '  val chartRows = rideChartEdgeSamples(extended, bounds)',
  '  check(chartRows.map { it.timeMs - epoch } == listOf(10L, 15L, 500L, 2500L, 3500L, 4500L))',
  '  check(rideChartEnergyUsed(chartRows, bounds) == 1.0) // 82.0-81.5 补间后取整',
  '  check(rideChartEnergyUsed(chartRows, (epoch + 500)..(epoch + 500)) == null)',
  '  val sparse = listOf(CouiHistoryPoint(epoch + 1, 84.0), CouiHistoryPoint(epoch + 2, 83.0), CouiHistoryPoint(epoch + 3, null)) + battery + CouiHistoryPoint(epoch + 6000, 79.0)',
  '  check(rideChartEdgeSamples(sparse, bounds).map { it.timeMs - epoch } == listOf(1L, 2L, 3L, 500L, 2500L, 3500L, 4500L, 5500L, 6000L))',
  '  check(rideChartEnergyUsed(sparse, (epoch + 500)..(epoch + 4500)) == 2.0) // 中间有洞也能算',
  '  check(rideChartEnergyUsed(chartRows, (epoch + 500)..(epoch + 400000)) == 2.0) // 端点在末次采样后 6.6 分钟内，取最近值',
  '  check(rideChartEnergyUsed(chartRows, (epoch + 500)..(epoch + 4_000_000)) == null) // 端点离最近采样超过 10 分钟',
  '  check(rideChartEnergyUsed(listOf(CouiHistoryPoint(epoch + 500, 80.0), CouiHistoryPoint(epoch + 2500, 82.0)), bounds) == null) // 回涨不报消耗',
  '  val bracket = listOf(CouiHistoryPoint(epoch, 90.0), CouiHistoryPoint(epoch + 600_000, 80.0))',
  '  check(rideChartSocAt(bracket, epoch + 300_000) == 85.0) // 两侧 10 分钟内线性补间',
  '  check(rideChartEnergyUsed(bracket, (epoch + 300_000)..(epoch + 600_000)) == 5.0)',
  '  check(rideChartSocAt(listOf(CouiHistoryPoint(epoch, 90.0), CouiHistoryPoint(epoch + 700_000, 80.0)), epoch + 300_000) == null) // 补间区间超 10 分钟',
  '  check(rideChartSocAt(listOf(CouiHistoryPoint(epoch, 90.0)), epoch + 300_000) == 90.0) // 单侧采样 10 分钟内',
  '  val chargingBreak = listOf(CouiHistoryPoint(epoch, 90.0), CouiHistoryPoint(epoch + 300_000, 80.0, gapBefore = true),',
  '    CouiHistoryPoint(epoch + 600_000, 70.0))',
  '  check(rideChartSocAt(chargingBreak, epoch + 150_000) == null) // 跨充电断点不补间',
  '  check(rideChartEnergyUsed(chargingBreak, epoch..(epoch + 600_000)) == 20.0) // 端点各有原值时不补间',
  '  check(times == listOf(epoch, epoch + 500, epoch + 1750, epoch + 2500, epoch + 3500, epoch + 4500, epoch + 5500))',
  '  check(rideChartTimeFraction(epoch + 1750, epoch, epoch + 5500) == 1750.0 / 5500.0)',
  '  check(rideChartTimeFraction(epoch, epoch, epoch) == 0.5)',
  '  check(rideChartTimes(speed, emptyList()) == speed.map { it.timeMs })',
  '  check(rideChartTimes(emptyList(), battery) == battery.map { it.timeMs })',
  '  check(rideChartValueAt(battery, epoch + 500) == 82.0)',
  '  check(rideChartValueAt(battery, epoch + 1750) == null && rideChartValueAt(battery, epoch + 3500) == null)',
  '  check(rideChartSegments(battery).map { it.map { point -> point.timeMs } } == listOf(listOf(epoch + 500, epoch + 2500), listOf(epoch + 4500)))',
  '  val explicitGaps = listOf(CouiHistoryPoint(epoch, 0.0), CouiHistoryPoint(epoch + 1000, 1.0, gapBefore = true),',
  '    CouiHistoryPoint(epoch + 602000, 2.0), CouiHistoryPoint(epoch + 603000, Double.NaN), CouiHistoryPoint(epoch + 604000, 3.0))',
  '  check(rideChartSegments(explicitGaps).map { it.size } == listOf(1, 1, 1, 1))',
  '  val dense = rideChartRows((0 until 30_000).map { CouiHistoryPoint(epoch + it, if (it == 10001) null else (it % 90).toDouble()) }, 0.0)',
  '  val plotted = rideChartSegments(dense).map { downsample(it, 320) }',
  '  check(plotted.size == 2 && plotted[0].last().timeMs == epoch + 10000 && plotted[1].first().timeMs == epoch + 10002)',
  '  check(plotted.flatten().all { dense.contains(it) }) // retain recorded timestamps/values, never generated points',
  '  check(rideChartSegments(rideChartRows(listOf(CouiHistoryPoint(epoch, 0.0)), 0.0)).single().single().value == 0.0)',
  '  val duplicates = rideChartRows(listOf(CouiHistoryPoint(epoch, 10.0), CouiHistoryPoint(epoch + 1000, null), CouiHistoryPoint(epoch + 1000, 12.0)), 0.0)',
  '  check(duplicates.last().value == 12.0 && duplicates.last().gapBefore && rideChartSegments(duplicates).size == 2)',
  '  val route = RideTrackPolicy.parse((0 until 30_000).joinToString("&") { i ->',
  '    (12.0 + i * 0.000004).toString() + "," + (8.0 + sin(i / 1000.0) * 0.004) + ",20," + (epoch + i * 1000L) + ",2"',
  '  } + "&12.3,8.08,20,,2")',
  '  check(route.samples.size == 30_001 && route.timeline.size == 30_000)',
  '  check(route.geometry.size <= RideTrackPolicy.MAX_GEOMETRY)',
  '  check(route.geometry.first().sourceIndex == 0 && route.geometry.last().sourceIndex == 30_000)',
  '  for ((width, height) in listOf(320 to 200, 1080 to 600)) {',
  '    val view = RideTrackPolicy.fit(route, width, height)',
  '    for (point in route.samples) {',
  '      val x = width / 2.0 + (point.x - view.x) * view.scale',
  '      val y = height / 2.0 + (point.y - view.y) * view.scale',
  '      check(x in width * 0.10..width * 0.90 && y in height * 0.13..height * 0.87) { "Full route sample outside padded preview: $x,$y" }',
  '    }',
  '  }',
  '  val cappedTiles = RideTrackPolicy.tiles(RideTrackViewport(0.54, 0.47, 20.0), 1080, 600, maxZoom = 17, minZoom = 3)',
  '  check(cappedTiles.isNotEmpty() && cappedTiles.all { it.key.z == 17 })',
  '  check(RideTrackPolicy.tiles(RideTrackViewport(0.54, 0.47, 1.0), 320, 200, 17, 3).all { it.key.z == 3 })',
  '  println("Ride detail production fixtures PASS: km average, ms telemetry without coordinates, shared true-ms speed/SOC axis, unchanged SOC, missing sections before downsample, exact-time probes, 30k full-route fit including untimed endpoint, provider zoom bounds")',
  '}',
].join('\n');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory,candidate))) {
      const file = path.join(directory,candidate,hash,artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1','bin',process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'),
  coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-ride-detail-contract-'));
try {
  const classes = path.join(temp,'classes'); mkdirSync(classes);
  const fixture = path.join(temp,'RideDetailFixtures.kt'); writeFileSync(fixture, fixtures);
  const commands = [
    ['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,path.join(javaRoot,'CouiRideTrackPolicy.kt'),fixture],
    ['-cp',[classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.RideDetailFixturesKt'],
  ];
  for (const args of commands) {
    const result = spawnSync(java,['-Dfile.encoding=UTF-8',...args],{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status,0,'Ride detail Kotlin production fixtures failed');
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
console.log('Ride detail scroll/privacy/lifecycle/semantic-color/bilingual wiring PASS (source contract; not device acceptance)');
