// Offline production-helper execution with real MutableStateFlow; no Android/Compose/device claim.
// --without-epochs removes only the two epoch expressions from extracted map/ride/history copies as a
// sensitivity control. It never edits production sources; a successful regression must then fail.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const read = file => readFileSync(path.join(source, file), 'utf8').replace(/\r\n/g, '\n');
const map = read('CouiBigMapPage.kt');
const ride = read('CouiRideDetailPage.kt');
const history = read('CouiHistoryPage.kt');
const home = read('CouiHomePage.kt');
const player = read('CouiRideTrackPlayer.kt');
assert.ok(process.argv.slice(2).every(arg => arg === '--without-epochs'), 'Unknown contract option');
const withoutEpochs = process.argv.includes('--without-epochs');

function wired(text, pattern) { assert.ok(pattern.test(text), "Missing source wiring: " + pattern); }
// Supplemental wiring assertions: key consumers are source-checked, not Compose-executed.
wired(map, /val identity = mapIdentity\(state\)/);
wired(map, /val latestIdentity by rememberUpdatedState\(identity\)/);
wired(map, /remember\(identity, visibility\.shown, car\)/);
wired(map, /LaunchedEffect\(identity, visibility\.shown, car\)/);
wired(map, /LaunchedEffect\(identity, visibility\.shown, me\)/);
wired(map, /LaunchedEffect\(identity, visibility\.shown, locateToken\)/);
assert.ok((map.match(/remember\(identity, visibility\.shown\)/g) || []).length >= 8);
wired(map, /latestShown && requestedIdentity == latestIdentity/);
wired(map, /target\.identity != mapIdentity\(repository\.state\.value\)/);
wired(history, /val identity = historyIdentity\(state\)/);
wired(history, /historyIdentity\(repository\.state\.value\) != identity/);
wired(ride, /val identity = rideDetailIdentity\(state\)/);
assert.ok((ride.match(/remember\(date, tripKey, page, identity, state\.demo\)/g) || []).length >= 3);
wired(ride, /LaunchedEffect\(date, tripKey, refresh, identity, page\)/);
wired(ride, /rideDetailIdentity\(repository\.state\.value\) != identity/);
wired(ride, /if \(trackOpen && trackExpanded && record != null\)/);
wired(ride, /sessionKey = identity \+ listOf\(date, tripKey, page\.toString\(\)\)/);
wired(ride, /isCurrent = \{ trackOpen && trackExpanded && rideDetailIdentity\(repository\.state\.value\) == identity/);
wired(ride, /if \(trackExpanded\)/);
wired(ride, /sessionKey = identity \+ listOf\(date, tripKey, page\.toString\(\), state\.demo\.toString\(\)\)/);
wired(ride, /isCurrent = \{ trackExpanded && !trackOpen &&\s*rideDetailIdentity\(repository\.state\.value\) == identity/);
for (const preview of [ride, player]) {
  wired(preview, /key\(sessionKey, trajectory\)/);
  wired(preview, /val current = rememberUpdatedState\(isCurrent\)/);
}
console.log('PASS supplemental source wiring: remember/effect/preview/current; authorized visibility and expansion gates retained');

function helper(text, name, stripEpochs = false) {
  const start = text.indexOf('private fun ' + name + '(state: CouiState): List<String> {');
  assert.ok(start >= 0, 'Missing production helper: ' + name);
  assert.equal(text.indexOf('private fun ' + name + '(', start + 1), -1, 'Ambiguous production helper: ' + name);
  const end = text.indexOf('\n}', start);
  assert.ok(end > start, 'Missing helper boundary: ' + name);
  let extracted = text.slice(start, end + 2);
  if (stripEpochs) {
    const epoch = /state\.(?:accountEpoch|vehicleEpoch)\.toString\(\),\s*/g;
    assert.equal((extracted.match(epoch) || []).length, 2, 'Sensitivity control requires both epochs: ' + name);
    extracted = extracted.replace(epoch, '');
  }
  return extracted;
}
const extracted = [helper(map, 'mapIdentity', withoutEpochs), helper(ride, 'rideDetailIdentity', withoutEpochs),
  helper(history, 'historyIdentity', withoutEpochs), helper(home, 'homeIdentity')];
const generated = 'package io.github.lswlc33.zeehowebnext\n\n' + extracted.join('\n\n') + '\n\n' +
  'internal fun mapSessionIdentity(state: CouiState) = mapIdentity(state)\n' +
  'internal fun rideSessionIdentity(state: CouiState) = rideDetailIdentity(state)\n' +
  'internal fun historySessionIdentity(state: CouiState) = historyIdentity(state)\n' +
  'internal fun homeSessionIdentity(state: CouiState) = homeIdentity(state)\n';
if (withoutEpochs) console.log('INFO sensitivity control: epoch expressions removed from extracted map/ride/history copies only');

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(dir).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(dir, candidate))) {
      const file = path.join(dir, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing local jar: ' + artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java = path.join(javaHome, 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
const prefix = 'coui-map-session-identity-';
const temp = mkdtempSync(path.join(tmpdir(), prefix));
try {
  const classes = path.join(temp, 'classes');
  mkdirSync(classes);
  const helpers = path.join(temp, 'ExtractedIdentities.kt');
  writeFileSync(helpers, generated);
  // Empty JSON boundary for production CouiModels; no JSON input or account data is loaded.
  const json = path.join(temp, 'EmptyJsonBoundary.kt');
  writeFileSync(json, 'package org.json\n' +
    'class JSONObject { companion object { val NULL: Any = Any() }\n' +
    ' fun optString(key: String): String = ""\n fun optBoolean(key: String, fallback: Boolean): Boolean = fallback\n' +
    ' fun opt(key: String): Any? = null\n}\n' +
    'class JSONArray { fun length(): Int = 0; fun optJSONObject(index: Int): JSONObject? = null }\n');
  // Register history in a temporary fixture copy; keep repository fixtures read-only.
  const fixture = path.join(temp, 'CouiMapSessionIdentityContract.kt');
  const fixtureText = readFileSync(path.join(root, 'test/CouiMapSessionIdentityContract.kt'), 'utf8').replace(/\r\n/g, '\n');
  const fixtureAnchor = '        "rideDetailIdentity" to ::rideSessionIdentity,';
  assert.equal(fixtureText.split(fixtureAnchor).length - 1, 1, 'Ambiguous fixture helper registration');
  writeFileSync(fixture, fixtureText.replace(fixtureAnchor, fixtureAnchor + '\n        "historyIdentity" to ::historySessionIdentity,'));
  const runtime = [classes, std, coroutines, annotations].join(path.delimiter);
  const compile = spawnSync(java, ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', runtime, '-d', classes,
    path.join(source, 'CouiModels.kt'), path.join(source, 'CouiRangePolicy.kt'), helpers, json, fixture],
    { encoding: 'utf8', timeout: 120000, maxBuffer: 2 * 1024 * 1024 });
  if (compile.error || compile.status !== 0) throw Error(compile.error?.message || compile.stderr || 'Identity compilation failed: ' + compile.status);
  const run = spawnSync(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
    '-cp', runtime, 'io.github.lswlc33.zeehowebnext.CouiMapSessionIdentityContractKt'],
    { encoding: 'utf8', timeout: 30000, maxBuffer: 2 * 1024 * 1024 });
  if (run.stdout) process.stdout.write(run.stdout);
  if (run.error || run.status !== 0) throw Error(run.error?.message || run.stderr || 'Identity contract failed: ' + run.status);
} finally {
  const resolved = path.resolve(temp);
  assert.equal(path.dirname(resolved), path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith(prefix));
  rmSync(resolved, { recursive: true, force: true });
}
