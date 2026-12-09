// Static Activity wiring only; production gate and service behavior have separate offline contracts.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(`../app-shell/webnext/src/main/${path}`, import.meta.url), 'utf8');
const page = read('java/io/github/lswlc33/zeehowebnext/CouiCastActivity.kt');
const carLifePage = read('java/io/github/lswlc33/zeehowebnext/CouiCarLifeActivity.kt');
function between(source, first, next) {
  const start = source.indexOf(first);
  const end = source.indexOf(next, start + first.length);
  assert.ok(start >= 0 && end > start, `${first} precedes ${next}`);
  return source.slice(start, end);
}

const wifi = between(page, 'item(key = "wifi")', 'item(key = "start")');
const start = between(page, 'item(key = "start")', 'item(key = "diagnostics")');
assert.doesNotMatch(page, /pairingText|InputPreference|cm_pairing_|cmc_load_profile|wifi-qr-profile-ready|forgetProfile/);
assert.match(page, /val listState = remember \{ LazyListState\(\) \}[\s\S]*?CouiPage\([\s\S]*?listState = listState/);
assert.match(carLifePage, /val listState = remember\(service != null\) \{ LazyListState\(\) \}[\s\S]*?CouiPage\([\s\S]*?listState = listState/);
assert.doesNotMatch(page, /item\(key = "projection"\)|cmc_step_projection|cmc_projection_allow|cmc_projection_needed/);
assert.match(wifi, /SegmentButton\([\s\S]+cmc_wifi_auto[\s\S]+cmc_wifi_manual/);
const automatic = between(wifi, 'if (!manualMode)', '} else {');
assert.equal((automatic.match(/LoadingButton\(/g) || []).length, 1);
assert.match(automatic, /cmc_wifi_connect_now[\s\S]+onClick = ::connectWifi[\s\S]+enabled = controlsEnabled/);
assert.match(wifi, /WifiCredentialRow\(R.string.cmc_wifi_ssid, R.string.cmc_copy_ssid, target.ssid\)/);
assert.match(wifi, /WifiCredentialRow\(R.string.cmc_wifi_password, R.string.cmc_copy_password, target.password\)/);
assert.match(wifi, /CastButton\(R.string.cmc_wifi_settings[\s\S]*Settings.ACTION_WIFI_SETTINGS/);
assert.match(page, /endActions = \{\s*IconButton\(onClick = copy\)[\s\S]+COUIIcons.Copy, stringResource\(copyLabel\)/);
assert.match(page, /ClipDescription.EXTRA_IS_SENSITIVE/);
assert.match(start, /LoadingButton\([\s\S]+onClick = \{ requestStart\(tier\) \}[\s\S]+enabled = controlsEnabled && !autoPending && autoAfterLookup == null[\s\S]+isLoading = startBusy \|\| pendingConsent/);
assert.match(start, /SegmentButton\([\s\S]+enabled = controlsEnabled/);
assert.match(start, /if \(startBusy && confirmation == null\) Button\([\s\S]+onClick = \{[\s\S]+cancelStart\(\)[\s\S]+Text\(stringResource\(R.string.cm_cancel\)/);
assert.match(page, /val controlsEnabled = !active && !startBusy && !pendingConsent/);
assert.match(page, /item\(key = "diagnostics"\)[\s\S]*SelectionContainer/);
assert.match(page, /CastProfile.redact\(it\)/);

const lookup = between(page, 'LaunchedEffect(owner, profileAttempt)', 'CouiPagePolling(1_000)');
assert.match(lookup, /ApiClient\(captured.vehicleToken\).vehicleHome\(captured.vin\)/);
assert.match(lookup, /it.requestVin == captured.vin[\s\S]+it.opt\("vinNo"\) == captured.vin/);
assert.match(lookup, /syncVehicle\(\)\s*if \(captured === vehicleScope\)/);
assert.match(lookup, /if \(autoAfterLookup === captured\)[\s\S]+if \(target != null\) connectWifi\(\)/);

const requestProjection = between(page, 'private fun requestProjection(', 'private fun checkStart(');
const resultProjection = between(page, 'private val projection =', 'override fun onCreate');
assert.match(requestProjection, /ownsProjection && NativeStore.sameVehicle\(this, projectionOwner\) && CastService.isProjectionReady\(projectionReceipt\)[\s\S]+continueStart\(\)/);
assert.match(requestProjection, /startFlow.awaitConsent\(request\)[\s\S]+consentRequest = request[\s\S]+pendingConsent = true[\s\S]+projection.launch/);
assert.match(requestProjection, /catch \(_:[\s\S]+pendingConsent = false[\s\S]+consentRequest = null[\s\S]+cancelStart\(request\)/);
assert.match(resultProjection, /val request = consentRequest[\s\S]+consentRequest = null[\s\S]+pendingConsent = false[\s\S]+syncVehicle\(\)[\s\S]+startFlow.isCurrent\(request\)[\s\S]+CastService.deliverProjectionResultWithReceipt/);
assert.match(resultProjection, /if \(receipt == 0L\)[\s\S]+cancelStart\(request\)[\s\S]+startFlow.delivered\(request\)[\s\S]+projectionReceipt = receipt[\s\S]+continueStart\(\)/);
const preflight = between(page, 'private fun checkStart(', 'private fun requestStart(');
assert.match(preflight, /!refreshWifi\(\)[\s\S]+cmc_wifi_unverified/);
assert.doesNotMatch(preflight, /ownsProjection|isProjectionReady|cmc_projection_needed/);
const requestStart = between(page, 'private fun requestStart(', 'private fun confirmStart(');
assert.match(requestStart, /startFlow.busy \|\| pendingConsent \|\| wifiRequest != null \|\| autoPending \|\| autoAfterLookup != null/);
assert.match(requestStart, /checkStart\(requestPermissions = true, tier = tier\)[\s\S]+startFlow.begin\(it, tier\)/);
const confirmStart = between(page, 'private fun confirmStart(', 'private fun continueStart(');
assert.match(confirmStart, /startFlow.confirm\(request\)[\s\S]+checkStart\(requestPermissions = false\)[\s\S]+requestProjection\(request\)/);
const continuation = between(page, 'private fun continueStart(', 'private fun cancelStart(');
assert.match(continuation, /startFlow.takeStart\(ownsProjection && CastService.isProjectionReady\(projectionReceipt\)\)[\s\S]+beginCast\(request\)/);
const cancellation = between(page, 'private fun cancelStart(', 'private fun beginCast(');
assert.match(cancellation, /startFlow.cancel\(request\)[\s\S]+CastService.stopSession/);
assert.doesNotMatch(cancellation, /pendingConsent = false/); // Old system callback must drain before another consent request.
const begin = between(page, 'private fun beginCast(', 'private fun copyCredential(');
assert.match(begin, /val captured = request.owner[\s\S]+startFlow.isCurrent\(request\)[\s\S]+checkStart\(requestPermissions = false\)/);
assert.match(begin, /"requireConnectedTarget", true[\s\S]+"tier", request.tier[\s\S]+NativeStore.receiptState\(captured\) == 1/);
assert.match(page, /confirmation\?\.let\(::confirmStart\)/);
assert.match(page, /onDismissRequest = \{ confirmation\?\.let\(::cancelStart\) \}/);
assert.match(page, /if \(ready\) \{\s*observedProjection = true\s*continueStart\(\)/);
assert.match(page, /SystemClock.elapsedRealtime\(\) - deliveredAt > 8_000[\s\S]+cancelStart\(\)/);
assert.match(page, /override fun onDestroy\(\) \{\s*startFlow.cancel\(\)[\s\S]+consentRequest = null/);
assert.match(page, /val hadPendingStart = startFlow.busy \|\| pendingConsent\s*startFlow.cancel\(\)/);
assert.match(page, /request.tier\?\.let\(::requestStart\)/);

const keys = xml => new Set([...xml.matchAll(/<string name="([\w_]+)"/g)].map(match => match[1]));
const zh = keys(read('res/values/strings_coui_cast.xml'));
assert.deepEqual(zh, keys(read('res/values-en/strings_coui_cast.xml')));
assert.deepEqual(zh, new Set([...page.matchAll(/R\.string\.(cmc_\w+)/g)].map(match => match[1])));
console.log('PASS COUI integrated cast start wiring and bilingual resources (static; no Android device or vehicle network)');
