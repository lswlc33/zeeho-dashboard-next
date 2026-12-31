// Offline JVM logic plus Compose source/resource contracts, not device or backend acceptance.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const main = path.join(root, 'app-shell/webnext/src/main');
const code = path.join(main, 'java/io/github/lswlc33/zeehowebnext');
const source = (name) => readFileSync(path.join(code, name + '.kt'), 'utf8').replace(/\r\n/g, '\n');
const section = (text, start, end) => {
  const low = text.indexOf(start);
  const high = text.indexOf(end, low + start.length);
  assert.ok(low >= 0 && high > low, `Missing section ${start}`);
  return text.slice(low, high);
};

const phone = source('CouiPhoneLoginPage');
const slider = section(phone, 'private fun PhoneCaptchaSlider(', 'private fun decodePhoneCaptcha(');
const sms = section(phone, 'fun sendSms(', '    Column(Modifier.fillMaxWidth())');
assert.match(slider, /progressBarRangeInfo\s*=/);
assert.match(slider, /setProgress \{ moveTo\(it\) \}/);
assert.match(slider, /CustomAccessibilityAction\(stepLeft\)/);
assert.match(slider, /focusRequester\(sliderFocus\)[\s\S]*?onPreviewKeyEvent[\s\S]*?Key\.DirectionLeft[\s\S]*?Key\.DirectionRight[\s\S]*?focusable\(\)/);
assert.match(slider, /adjustment = null\s+canSubmit = false\s+left = 0f/);
assert.match(slider, /current\.finish\(SystemClock\.uptimeMillis\(\)\)[\s\S]*?latestSubmit\(track, current.startTime,/);
assert.match(sms, /captcha = null[\s\S]*?imageCaptchaId[\s\S]*?imageCaptchaTrackBO[\s\S]*?repository\.call\("auth_sms", body = body\)[\s\S]*?smsReady = reply\.ok/);

const map = source('CouiBigMapPage');
const marker = section(map, 'private fun MapMarker(', 'private fun MapVehicleCard(');
assert.match(marker, /Modifier\.clickable\(\s*role = Role\.Button,\s*onClickLabel = actionLabel,\s*onClick = onClick/);
assert.match(map, /onCarTap = \{ recenter\(car\) \}/);
assert.doesNotMatch(map, /actionsSheet|MapActionGrid|repository\.control\(/);
assert.match(map, /BigMapTileCache\.clearFailures\(tileRequests\)\s+retry\+\+/);
assert.match(map, /failedAt\.put\(request,[\s\S]*?revision\.intValue\+\+/);
assert.match(map, /infoMaxHeight = \(maxHeight \/ 2\)\.coerceAtMost\(280.dp\)/);
assert.match(map, /Modifier\.weight\(1f\)\.fillMaxWidth\(\)\.clip\(RoundedCornerShape\(20.dp\)\)[\s\S]*?\.onSizeChanged \{ viewport = it \}/);
assert.match(map, /heightIn\(max = infoMaxHeight\)[\s\S]*?verticalScroll/);
const cards = section(map, 'private fun MapVehicleCard(', 'private fun MapNoticeCard(');
assert.match(cards, /detail = stringResource\(R.string.map_coordinates, longitude, latitude\)/);
assert.match(cards, /Icon\(COUIIcons.Location, locateDescription[\s\S]*?Icon\(COUIIcons.Send, stringResource\(R.string.map_nav_title\)/);
assert.match(cards, /Text\(detail,[\s\S]*?maxLines = 1/);
const here = section(cards, 'private fun MapHereCard(', 'private fun MapPositionCard(');
assert.match(here, /detail = distance/);
assert.doesNotMatch(here, /latitude|longitude|map_coordinates/);
assert.match(map, /navigation = MapNavigationTarget\(point, address, identity\)/);
assert.match(map, /target.identity != mapIdentity\(repository.state.value\)/);
assert.match(map, /mapLaunchNavigation\(context, provider, target.point, target.address\)/);
assert.match(map, /rememberCouiMapVisibility\("home", listOf\("home"\)\)/);
assert.match(map, /CouiMapPrivacyButton\(visibility, track = false, compact = true\)/);
assert.match(map, /if \(!visibility.shown\) return@LaunchedEffect/);

const settings = section(source('CouiAppSettings'), 'stringResource(R.string.home_settings_map_amap)', '                        },\n                    )');
assert.match(settings, /R.string.home_settings_map_amap2/);
assert.doesNotMatch(settings, /tianditu/i);
for (const locale of ['values', 'values-en']) {
  for (const [file, keys] of Object.entries({
    auth_tasks: ['cat_captcha_hint', 'cat_captcha_position', 'cat_captcha_position_value', 'cat_captcha_step_left', 'cat_captcha_step_right', 'cat_captcha_adjust', 'cat_captcha_submit'],
    map: ['map_vehicle_actions', 'map_basemap_unavailable', 'map_basemap_retry'],
  })) {
    const xml = readFileSync(path.join(main, 'res', locale, `strings_coui_${file}.xml`), 'utf8');
    for (const key of keys) assert.match(xml, new RegExp(`<string name="${key}">[^<]+</string>`));
  }
}
console.log('PASS Compose source and bilingual resources: UI-01 through UI-05');

const provider = section(source('CouiMapTiles'), 'object CouiMapProvider {', '/**\n * 读取并订阅地图源');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, name, version) {
  const folder = path.join(cache, group, name);
  for (const v of version ? [version] : readdirSync(folder).sort((a, b) => b.localeCompare(a, 'en', {numeric: true}))) {
    for (const hash of readdirSync(path.join(folder, v))) {
      const file = path.join(folder, v, hash, `${name}-${v}.jar`);
      if (existsSync(file)) return file;
    }
  }
  throw new Error(`Missing cached jar: ${name}`);
}
const version = '2.4.20';
const kotlin = 'org.jetbrains.kotlin';
const stdlib = jar(kotlin, 'kotlin-stdlib', version);
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar(kotlin, 'kotlin-compiler-embeddable', version), stdlib, annotations,
  jar(kotlin, 'kotlin-script-runtime', version), jar(kotlin, 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
function run(args) {
  const result = spawnSync(java, args, {encoding: 'utf8', windowsHide: true, timeout: 60000});
  if (result.error) throw result.error;
  assert.equal(result.status, 0, result.stderr || result.stdout);
  if (result.stdout) process.stdout.write(result.stdout);
}
const temp = mkdtempSync(path.join(tmpdir(), 'coui-map-login-ui-'));
try {
  const providerFile = path.join(temp, 'Provider.kt');
  const jarFile = path.join(temp, 'contract.jar');
  writeFileSync(providerFile, `package io.github.lswlc33.zeehowebnext\n${provider}`);
  run(['-Dfile.encoding=UTF-8', '-cp', compiler, `${kotlin}.cli.jvm.K2JVMCompiler`, '-no-stdlib', '-no-reflect',
    '-classpath', [stdlib, annotations].join(path.delimiter), '-d', jarFile, providerFile,
    path.join(code, 'CouiCaptchaAdjustment.kt'), path.join(code, 'CouiBasemapAvailability.kt'),
    path.join(root, 'test/CouiMapLoginUiContract.kt')]);
  run(['-cp', [jarFile, stdlib].join(path.delimiter), 'io.github.lswlc33.zeehowebnext.CouiMapLoginUiContractKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)), path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-map-login-ui-'));
  rmSync(temp, {recursive: true, force: true});
}
