// Offline replay-map contract: runs the real playback publication policy and pins the wiring.
// Synthetic input only; MapKit gesture behaviour itself still needs a device.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  const versions = version ? [version] : readdirSync(directory).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }));
  for (const candidate of versions) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || '/usr/lib/jvm/java-21-openjdk-arm64', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);

const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);

const temp = mkdtempSync(path.join(tmpdir(), 'coui-ride-replay-map-contract-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
const policy = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/RideTrackPolicy.kt');
const contract = path.join(root, 'test/CouiRideReplayMapContract.kt');
const encoding = ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8'];
const commands = [
  { command: java, args: [...encoding, '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
      '-classpath', [std, annotations, coroutines].join(path.delimiter), '-d', classes, policy, contract] },
  { command: java, args: [...encoding, '-cp', [classes, std, coroutines].join(path.delimiter),
      'io.github.lswlc33.zeehocoui.ui.CouiRideReplayMapContractKt'] },
];
try {
  for (const { command, args } of commands) {
    const result = spawnSync(command, args, { encoding: 'utf8', timeout: 120000, maxBuffer: 4 * 1024 * 1024 });
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Kotlin ride replay map contract failed: ' + command + ' ' + args.slice(-2).join(' '));
  }
} finally { rmSync(temp, { recursive: true, force: true }); }

const read = (...parts) => readFileSync(path.join(root, ...parts), 'utf8');
const player = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidRideTrack.kt');
const preview = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidRideTrip.kt');
const host = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosHistoryHostPort.kt');
const chart = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidRideCharts.kt');
assert.match(chart, /var selected by \(cursor \?: remember/, 'only charts without a shared cursor use local state');
assert.match(chart, /detectHorizontalDragGestures\([\s\S]*?select\(change.position\)/, 'direct horizontal drag selects a timestamp');
assert.match(chart, /detectTapGestures \{ select\(it\) \}/);
for (const locale of ['values', 'values-zh']) {
  assert.match(read('app-shell/composeApp/src/commonMain/composeResources', locale, 'strings_ride_cursor.xml'),
    /<string name="ride_cursor_hint">[^<]+<\/string>/);
}

// The page's map must be the interactive map, and replay publication must go through the tested policy.
const mapSlot = player.slice(player.indexOf('AndroidRideTrackLayout(side, map ='), player.indexOf('}, panel ='));
assert.ok(mapSlot.length > 0, 'Replay page keeps its map slot');
assert.match(mapSlot, /interactive = true/, 'Replay map requests the interactive surface');
assert.match(mapSlot, /rideVisible = true/, 'Replay map carries the per-ride consent flag');
assert.match(mapSlot, /HistoryMapRequest\(identity, visible = true/, 'Replay map is visible without touching the home privacy switch');
assert.doesNotMatch(mapSlot, /Card\(/, 'No COUI Card underneath the UIKitView (black layer on iOS)');
assert.match(player, /if \(!RideTrackPolicy\.publishDue\(now, lastFrame\)\) continue/, 'Playback publishes through RideTrackPolicy.publishDue');
assert.doesNotMatch(player, /32_000_000L/, 'No second copy of the publication budget in the page');
assert.match(player, /mapHost\.MapSurface\(HistoryMapRequest\([\s\S]*?track = points, playhead = playhead, viewportAction/, 'Replay keeps passing the playhead to MapSurface');
assert.match(preview, /if \(trackExpanded\) \{\s*AndroidRideTripPreview\(record.text\("trajectory"\), state, selection.value,/,
  'preview and vehicle marker require explicitly expanded route');
assert.match(preview, /RideTrackPolicy\.selectedFrame\(track, selectedMs\)\?\.mapPlayhead\(\)/, 'preview uses the gap-safe timed frame');
assert.match(preview, /track = points, interactive = false, playhead = playhead/, 'preview remains non-interactive while showing the marker');
assert.match(preview, /AndroidRideTrackOffline\(track, playhead,/, 'offline preview follows the same selection');

// iOS: only non-interactive cards snapshot; replay reaches MKMapView with gestures and one moving pin.
const mapSurface = host.slice(host.indexOf('override fun MapSurface'), host.indexOf('private fun IosStaticSnapshotMap'));
const updateMapView = host.slice(host.indexOf('fun updateMapView'), host.indexOf('fun startLocationUpdates'));
assert.match(mapSurface, /if \(!request\.interactive\) \{\s*IosStaticSnapshotMap\(request, modifier\)/, 'Interactive playback never falls back to a snapshot');
assert.match(mapSurface, /UIKitView\(/, 'Interactive playback is a real MapKit view');
const snapshot = host.slice(host.indexOf('private fun IosStaticSnapshotMap'), host.indexOf('private class IosMapHolder'));
assert.match(snapshot, /request.playhead \?: return@Box[\s\S]*?projection.pointForCoordinate/, 'the moving pin uses the static route projection');
assert.doesNotMatch(snapshot, /LaunchedEffect\([^)]*playhead/, 'cursor movement must not restart snapshot rendering');
assert.doesNotMatch(updateMapView, /renderTrack\(/, 'No per-frame snapshot renderer for playback');
assert.match(host, /mapView\.zoomEnabled = interactive/, 'Pinch zoom is enabled by request.interactive');
assert.match(host, /mapView\.scrollEnabled = interactive/, 'Panning is enabled by request.interactive');
assert.match(updateMapView, /if \(request\.track !== lastTrack\)/, 'Route polylines rebuild only for a new point list');
assert.doesNotMatch(updateMapView, /track\.hashCode\(\)/, 'No full-route hash walk per replay tick');
assert.match(updateMapView, /val existing = playheadAnnotation[\s\S]*?existing\.setCoordinate/, 'The moving pin is reused instead of re-added every tick');
assert.doesNotMatch(host, /playheadKey/, 'No per-frame snapshot key remains');

console.log('PASS iOS replay map: interactive MapKit surface, jank-free publication, wiring pinned (gesture feel still needs a device)');
