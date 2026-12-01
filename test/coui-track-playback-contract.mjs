// Offline production track policy and privacy/UI contracts; synthetic data only, no Gradle.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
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
  jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-track-playback-contract-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const source = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRideTrackPolicy.kt');
const contract = path.join(root,'test/CouiRideTrackContract.kt');
const followSource = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRideTrackFollowPolicy.kt');
const followContract = path.join(root,'test/CouiRideTrackFollowContract.kt');
const commands = [
  { command:java, args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,source,followSource,contract,followContract] },
  { command:java, args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiRideTrackContractKt'] },
  { command:java, args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiRideTrackFollowContractKt'] },
];
if (process.argv[2] === '--prepare') {
  assert.ok(process.argv[3], 'Provide the command manifest path');
  writeFileSync(process.argv[3],JSON.stringify(commands,null,2));
  console.log('Prepared offline compiler commands:',process.argv[3]);
} else {
  try {
    for (const {command,args} of commands) {
      const result = spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
      if (result.error) throw result.error;
      if (result.stdout) process.stdout.write(result.stdout);
      if (result.stderr) process.stderr.write(result.stderr);
      assert.equal(result.status,0,'Kotlin track playback contract failed');
    }
  } finally { rmSync(temp,{recursive:true,force:true}); }
}
const javaRoot = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const detail = readFileSync(path.join(javaRoot,'CouiRideDetailPage.kt'),'utf8');
const player = readFileSync(path.join(javaRoot,'CouiRideTrackPlayer.kt'),'utf8');
const map = readFileSync(path.join(javaRoot,'CouiRideTrackMap.kt'),'utf8');
const mapSource = readFileSync(path.join(javaRoot,'CouiMapTileSource.kt'),'utf8');
assert.match(detail,/val collapseTrack = \{ trackOpen = false; trackExpanded = false \}/);
assert.match(detail,/if \(trackOpen && trackExpanded && record != null\) \{\s*BackHandler\(onBack = collapseTrack\)\s*val trajectory = record\.optString\("trajectory"\)\s*CouiRideTrackPreview\(/);
assert.match(detail,/isCurrent = \{ trackOpen && trackExpanded && rideDetailIdentity\(repository\.state\.value\) == identity &&\s*repository\.state\.value\.demo == state\.demo/);
assert.match(detail,/if \(trackExpanded\) \{[\s\S]*?RideStaticTrackPreview\([\s\S]*?\.clickable \{ trackOpen = true \}/);
assert.doesNotMatch(detail,/rdv_fullscreen|mapVisibility\.shown/);
const metricLabels = [...player.matchAll(/RideTrackMetric\(stringResource\(R\.string\.(ctr_\w+_label)\)/g)].map(match => match[1]);
assert.deepEqual(metricLabels, ['ctr_speed_label', 'ctr_time_label', 'ctr_distance_label',
  'ctr_acceleration_label', 'ctr_longitude_label', 'ctr_latitude_label'], 'Playback keeps the requested six-cell order');
assert.doesNotMatch(player,/ctr_deceleration_label|ctr_source_label|dynamics\?\.source|speed < (?:10|30|60|90)/);
assert.match(player,/frame\?\.x\?\.let\s*\{\s*couiHistoryNumber\(RideTrackPolicy\.longitude\(it\), 5\)/);
assert.match(player,/frame\?\.y\?\.let\s*\{\s*couiHistoryNumber\(RideTrackPolicy\.latitude\(it\), 5\)/);
assert.match(player,/String\.format\(Locale\.getDefault\(\), "%\+\.2f", it\)/, 'Acceleration always shows its sign');
assert.match(player,/val edge = RideTrackPolicy\.speedEdge\(track, a, b\)/);
assert.match(player,/RideTrackPolicy\.speedColorStops\(edge\)[\s\S]*?Color\.hsv\(hue, saturation = 0\.48f, value = 0\.94f[\s\S]*?Brush\.linearGradient\(\*stops,/, 'Replay map draws the soft palette using all crossed speed anchors');
assert.doesNotMatch(player,/ctr_speed_legend|RideTrackSeekSlider|material = false/, 'Speed colors do not replace the native slider or take up map space');
assert.match(player,/if \(edge == null\) \{\s*drawLine\(palette\.labelSecondary,[\s\S]*?pathEffect = dashed/);
assert.match(player,/strokeWidth = 5\.dp\.toPx\(\)/, 'Replay route stroke is visibly thicker');
assert.match(player,/SliderPreference\([\s\S]*?value = progress[\s\S]*?valueRange = 0f\.\.1f[\s\S]*?enabled = track\.playable && resumed/, 'Replay uses the original COUI SliderPreference styling and behavior');
assert.doesNotMatch(player,/track\.samples\.(?:forEach|first|last)/, 'No static sample or endpoint markers remain in replay');
assert.doesNotMatch(player,/Color\(0x|Color\.(?:Red|Blue|Green|Gray)|reverseGeocode/);
assert.match(player,/RideTrackButton\([\s\S]*?ctr_rate_value[\s\S]*?ratePicker = true/);
assert.match(player,/Box\(Modifier\.weight\(1f\)\) \{\s*CouiOverlayLifetime \{[\s\S]*?RideTrackButton\([\s\S]*?OverlayDropdownPopup\([\s\S]*?selected = rate == option[\s\S]*?replayEpoch\+\+[\s\S]*?ratePicker = false/);
assert.doesNotMatch(player,/CouiBottomSheet|RadioButtonPreference|OverlayDropdownPreference/);
const speedOnly = detail.slice(detail.indexOf('private fun rideDetailSpeedSamples'),detail.indexOf('private fun rideDetailTripKey'));
assert.doesNotMatch(speedOnly,/getOrNull\([01]\)|RideTrackPolicy|CouiTrackPoint/);
assert.match(player,/key\(sessionKey, trajectory\)/);
assert.match(player,/if \(!resumed \|\| !current\.value\(\)\) return@LaunchedEffect/);
assert.match(player,/job\.ensureActive\(\)/);
assert.match(player,/generation != capturedGeneration/);
assert.match(player,/if \(!resumed\) stopped\.value\(\)/);
assert.match(player,/rememberRideTrackResumed \{ playing = false \}/);
assert.match(player,/Lifecycle\.State\.RESUMED/);
assert.match(player,/if \(!resumed\) playing = false/);
assert.match(player,/RideTrackPolicy\.advance\(startMs, now - started, activeRate, track\.endMs\)/);
assert.match(player,/playing = false\s*cursorMs = RideTrackPolicy\.seek/);
const seekChange = player.slice(player.indexOf('SliderPreference('),player.indexOf('title = stringResource(R.string.ctr_progress)'));
assert.match(seekChange,/onValueChange = \{\s*if \(track\.playable && resumed && current\.value\(\)\)/);
assert.match(seekChange,/replayEpoch\+\+\s*playing = false\s*cursorMs = RideTrackPolicy\.seek[\s\S]*?viewport = RideTrackFollowPolicy\.onSeek\(view, RideTrackPolicy\.frame\(track, cursorMs\),\s*size\.width, size\.height\)/);
assert.doesNotMatch(seekChange,/onValueChangeFinished|LaunchedEffect|mapGestureActive|followAfterMs|RideTrackPolicy\.(?:parse|fit|bounds)/);
assert.match(map,/LaunchedEffect\(provider, dark, retry\) \{[\s\S]*?collectTileRequests\(snapshotFlow \{ requestedKeys\.value \}\)/);
assert.doesNotMatch(map,/LaunchedEffect\(view|collectLatest/);
assert.doesNotMatch(map,/cursorMs|withFrameNanos/);
assert.match(mapSource,/invokeOnCancellation \{ connection\?\.disconnect\(\) \}/);
for (const locale of ['values','values-en']) {
  const xml = readFileSync(path.join(root,'app-shell/webnext/src/main/res',locale,'strings_coui_track.xml'),'utf8');
  assert.doesNotMatch(xml,/name="ctr_(?:deceleration|source)_label"/);
  for (const key of [...player.matchAll(/R\.string\.(ctr_\w+)/g),...map.matchAll(/R\.string\.(ctr_\w+)/g)].map(m=>m[1])) assert.ok(xml.includes('name="'+key+'"'),locale+' missing '+key);
}
console.log('COUI track gradient/six-cell metrics/privacy/lifecycle/basemap/bilingual wiring: PASS (source contract; not device acceptance)');
