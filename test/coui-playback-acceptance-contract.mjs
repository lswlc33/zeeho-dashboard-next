// Task-5 acceptance regressions. Synthetic data only; no device, network, or Gradle.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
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
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'), coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-playback-acceptance-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const javaRoot = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source = path.join(javaRoot,'CouiRideTrackPolicy.kt');
const contract = path.join(root,'test/CouiPlaybackAcceptanceContract.kt');
const commands = [
  ['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,source,contract],
  ['-cp',[classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiPlaybackAcceptanceContractKt'],
];
try {
  for (const args of commands) {
    const result = spawnSync(java,['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8',...args],{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status,0,'Playback acceptance policy failed');
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
const player = readFileSync(path.join(javaRoot,'CouiRideTrackPlayer.kt'),'utf8');
const map = readFileSync(path.join(javaRoot,'CouiRideTrackMap.kt'),'utf8');
assert.match(player,/val trackBounds = remember\(track\) \{ RideTrackPolicy\.bounds\(track\) \}/);
assert.match(player,/viewport = RideTrackPolicy\.follow[\s\S]*?enabled = !mapGestureActive && SystemClock\.uptimeMillis\(\) >= followAfterMs/);
assert.match(player,/awaitPointerEvent\(PointerEventPass\.Initial\)[\s\S]*?followAfterMs = SystemClock\.uptimeMillis\(\) \+ 1_500L/);
assert.doesNotMatch(player,/\.consume\(/);
assert.match(player,/Box\(Modifier\.weight\(1f\)\) \{\s*CouiOverlayLifetime \{[\s\S]*?OverlayDropdownPopup\(/);
assert.match(player,/selected = rate == option[\s\S]*?current\.value\(\)[\s\S]*?rate = option\s*replayEpoch\+\+/);
assert.match(player,/onDismiss = \{ ratePicker = false \}/);
assert.doesNotMatch(player,/CouiBottomSheet|RadioButtonPreference/);
assert.match(map,/LaunchedEffect\(provider, dark, retry\) \{[\s\S]*?collectTileRequests\(snapshotFlow \{ requestedKeys\.value \}\)/);
assert.doesNotMatch(map,/LaunchedEffect\(view|collectLatest/);
assert.match(map,/if \(!current\.value\(\)\) return@collectTileRequests/);
assert.match(map,/ensureActive\(\)\s*if \(!current\.value\(\)\) return@coroutineScope/);
assert.match(map,/LruCache<RideTrackTileKey, Bitmap>\(16 \* 1024 \* 1024\)/);
console.log('COUI playback acceptance wiring: PASS (source contract; screenshot acceptance remains separate)');
