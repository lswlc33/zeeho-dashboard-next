// Fixed-alias wiring audit plus production audio HTTP execution with synthetic connections; no Gradle/network.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const expected = new Map([
  ['CouiAmapRegeo.kt', ['map_regeo', 'map_tiles']],
  ['CouiAudioMarketPage.kt', ['audio_market', 'audio_market_hidden']],
  ['CouiAudioUpload.kt', ['audio_upload']],
  ['CouiHomePage.kt', ['vehicle_art']],
  ['CouiMapTileSource.kt', ['map_tiles']],
  ['CouiPhoneLoginPage.kt', ['captcha_image']],
  ['CouiVehicleRepo.kt', ['vehicle_art_probe', 'vehicle_catalog']],
  ['CouiWallpaperMarket.kt', ['wallpaper_market', 'wallpaper_market']],
  ['CouiWallpaperPage.kt', ['wallpaper_original']],
  ['CouiWallpaperUpload.kt', ['wallpaper_upload']],
  ['CouiWallpaperPublish.kt', ['wallpaper_publish']],
]);
let entries = 0;
for (const [name, aliases] of expected) {
  const text = readFileSync(path.join(source, name), 'utf8');
  const opens = [...text.matchAll(/NetworkHttp\.open\s*\(/g)];
  const fixed = [...text.matchAll(/NetworkHttp\.open\([\s\S]*?,\s*"([a-z_]+)"\s*,?\s*\)/g)].map(match => match[1]);
  assert.equal(opens.length, aliases.length, name + ': every HTTP entry has one observer');
  assert.deepEqual(fixed, aliases, name + ': observers only receive literal approved aliases');
  assert.doesNotMatch(text, /\.openConnection\s*\(/, name + ': uncovered raw HTTP entry');
  assert.doesNotMatch(text, /NetworkHttp\.start|AppLog\.startNetwork/, name + ': no second request lifecycle');
  entries += opens.length;
}
const audio = readFileSync(path.join(source, 'CouiAudioMarketPage.kt'), 'utf8');
const platformStages = [...audio.matchAll(/AppLog\.networkPlatform\(logScope, "audio_market_preview", "([a-z]+)"\)/g)].map(match => match[1]);
assert.deepEqual(platformStages, ['start', 'ready', 'error', 'stop'], 'preview journal accepts only fixed platform lifecycle stages');
assert.ok(audio.includes('setOnPreparedListener { sessionLog.ready();') &&
  audio.includes('setOnCompletionListener { sessionLog.stop();') &&
  audio.includes('setOnErrorListener { mp, _, _ -> sessionLog.error();'), 'platform stages remain wired to actual player callbacks');
assert.equal((audio.match(/previewLog\?\.stop\(\)/g) || []).length, 2, 'dispose and replacing/stopping a preview end the platform log');
const repo = readFileSync(path.join(source, 'CouiVehicleRepo.kt'), 'utf8');
assert.doesNotMatch(repo, /android\.util\.Log|println\s*\(/, 'vehicle probe must not print complete resource URLs');
const page = readFileSync(path.join(source, 'CouiWallpaperPage.kt'), 'utf8');
assert.ok(page.includes('AppLog.event(publishLog, "network"'), 'scoped safe publishing diagnostics stay connected');
const publish = readFileSync(path.join(source, 'CouiWallpaperPublish.kt'), 'utf8');
assert.ok(publish.includes('control.attach(connection)') && publish.includes('control.release(connection)'), 'publishing cancellation retains connection ownership');
const tiles = readFileSync(path.join(source, 'CouiMapTileSource.kt'), 'utf8');
assert.ok(tiles.includes('continuation.invokeOnCancellation { connection?.disconnect() }'), 'map tile cancellation retains disconnect');
console.log('PASS Kotlin HTTP wiring: ' + entries + ' fixed-alias entries in ' + expected.size + ' production files; scoped publish diagnostics retained (static coverage).');

const result = spawnSync(process.execPath, [path.join(root, 'test/coui-audio-market-http-contract.mjs')], {
  cwd: root, encoding: 'utf8', timeout: 120000, maxBuffer: 4 * 1024 * 1024, windowsHide: true,
});
if (result.error) throw result.error;
if (result.stdout) process.stdout.write(result.stdout);
if (result.stderr) process.stderr.write(result.stderr);
assert.equal(result.status, 0, 'Production audio HTTP lifecycle contract failed');
