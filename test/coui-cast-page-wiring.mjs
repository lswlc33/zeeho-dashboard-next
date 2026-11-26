// Checks the Activity's UI/lifecycle wiring; native service behavior is covered by coui-cast-parity-regression.mjs.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(`../app-shell/webnext/src/main/${path}`, import.meta.url), 'utf8');
const page = read('java/io/github/lswlc33/zeehowebnext/CouiCastActivity.kt');
function between(source, first, next) {
  const start = source.indexOf(first);
  const end = source.indexOf(next, start + first.length);
  assert.ok(start >= 0 && end > start, `${first} precedes ${next}`);
  return source.slice(start, end);
}

const wifi = between(page, 'item(key = "wifi")', 'item(key = "projection")');
const auth = between(page, 'item(key = "projection")', 'item(key = "start")');
const start = between(page, 'item(key = "start")', 'item(key = "diagnostics")');
assert.doesNotMatch(page, /pairingText|InputPreference|cm_pairing_|cmc_load_profile|wifi-qr-profile-ready|forgetProfile/);
assert.match(wifi, /SegmentButton\([\s\S]+cmc_wifi_auto[\s\S]+cmc_wifi_manual/);
const automatic = between(wifi, 'if (!manualMode)', '} else {');
assert.equal((automatic.match(/LoadingButton\(/g) || []).length, 1);
assert.match(automatic, /cmc_wifi_connect_now[\s\S]+onClick = ::connectWifi/);
assert.match(wifi, /WifiCredentialRow\(R.string.cmc_wifi_ssid, R.string.cmc_copy_ssid, target.ssid\)/);
assert.match(wifi, /WifiCredentialRow\(R.string.cmc_wifi_password, R.string.cmc_copy_password, target.password\)/);
assert.match(wifi, /CastButton\(R.string.cmc_wifi_settings[\s\S]*Settings.ACTION_WIFI_SETTINGS/);
assert.match(page, /endActions = \{\s*IconButton\(onClick = copy\)[\s\S]+COUIIcons.Copy, stringResource\(copyLabel\)/);
assert.match(page, /ClipDescription.EXTRA_IS_SENSITIVE/);
assert.match(auth, /enabled = !active && !pendingConsent && !ownsProjection, onClick = ::requestProjection/);
assert.match(start, /else CastButton\(R.string.cm_start, primary = true, onClick = ::requestStart\)/);
assert.match(start, /SegmentButton\(/);
assert.match(page, /item\(key = "diagnostics"\)[\s\S]*SelectionContainer/);
assert.match(page, /CastProfile.redact\(it\)/);

const lookup = between(page, 'LaunchedEffect(owner, profileAttempt)', 'LaunchedEffect(Unit)');
assert.match(lookup, /ApiClient\(captured.vehicleToken\).vehicleHome\(captured.vin\)/);
assert.match(lookup, /it.requestVin == captured.vin[\s\S]+it.opt\("vinNo"\) == captured.vin/);
assert.match(lookup, /syncVehicle\(\)\s*if \(captured === vehicleScope\)/);
assert.match(lookup, /if \(autoAfterLookup === captured\)[\s\S]+if \(target != null\) connectWifi\(\)/);

const requestProjection = between(page, 'private fun requestProjection()', 'private fun checkStart(');
const resultProjection = between(page, 'private val projection =', 'override fun onCreate');
for (const method of [requestProjection, resultProjection]) {
  assert.doesNotMatch(method, /refreshWifi|wifiReady|hasPermissions|profileLoading/);
}
assert.match(resultProjection, /sameVehicle\(this, projectionOwner\)[\s\S]*CastService.deliverProjectionResult/);
const startCheck = between(page, 'private fun checkStart(', 'private fun copyCredential(');
assert.match(startCheck, /!refreshWifi\(\)[\s\S]+cmc_wifi_unverified/);
assert.match(startCheck, /!ownsProjection \|\| !CastService.isProjectionReady\(\)[\s\S]+cmc_projection_needed/);
assert.match(startCheck, /checkStart\(requestPermissions = false\)[\s\S]*"requireConnectedTarget", true[\s\S]*NativeStore.receiptState\(captured\) == 1/);
assert.match(page, /confirmation\?\.let \{ beginCast\(tier, it\) \}/);

const keys = xml => new Set([...xml.matchAll(/<string name="([\w_]+)"/g)].map(match => match[1]));
const zh = keys(read('res/values/strings_coui_cast.xml'));
assert.deepEqual(zh, keys(read('res/values-en/strings_coui_cast.xml')));
assert.deepEqual(zh, new Set([...page.matchAll(/R\.string\.(cmc_\w+)/g)].map(match => match[1])));
console.log('PASS COUI cast page wiring and bilingual resource coverage (static; no Android device or vehicle network)');
