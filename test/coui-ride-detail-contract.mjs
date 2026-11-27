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
for (const slot of ['ride_day_primary', 'ride_day_secondary']) {
  assert.ok(history.includes('item(key = "' + slot + '")'));
  assert.ok(!history.includes('if (dayRow != null) item(key = "' + slot + '")'));
}
assert.doesNotMatch(detail + history, /(?:animateScrollToItem|scrollToItem)\(/);
assert.ok(detail.indexOf('item(key = "ride_speed")') < detail.indexOf('item(key = "ride_track")'));
assert.match(detail, /var trackExpanded[^\n]+mutableStateOf\(false\)/);
assert.match(detail, /if \(mapVisibility.shown && trackExpanded\) \{[\s\S]*?RideStaticTrackPreview\(/);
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
for (const key of [...detail.matchAll(/R.string.(rdv_\w+)/g)].map(m => m[1])) assert.ok(resources('values').includes('name="' + key + '"'));
const fixtures = [
  'package io.github.lswlc33.zeehowebnext',
  'import kotlin.math.*',
  'private class JSONObject { companion object { val NULL = Any() } }',
  'private data class CouiHistoryPoint(val timeMs: Long, val value: Double?, val gapBefore: Boolean = false)',
  telemetry, number,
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
  '  println("Ride detail production fixtures PASS: km average, ms telemetry without coordinates, 30k full-route fit including untimed endpoint, provider zoom bounds")',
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
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'),
  jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-ride-detail-contract-'));
try {
  const classes = path.join(temp,'classes'); mkdirSync(classes);
  const fixture = path.join(temp,'RideDetailFixtures.kt'); writeFileSync(fixture, fixtures);
  const commands = [
    ['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations].join(path.delimiter),'-d',classes,path.join(javaRoot,'CouiRideTrackPolicy.kt'),fixture],
    ['-cp',[classes,std].join(path.delimiter),'io.github.lswlc33.zeehowebnext.RideDetailFixturesKt'],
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
