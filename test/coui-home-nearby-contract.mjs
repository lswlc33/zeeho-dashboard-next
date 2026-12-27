// Source contract for the hidden-location head-unit Bluetooth nearby hint; no device or UI runtime acceptance.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const read = path => readFileSync(new URL('../' + path, import.meta.url), 'utf8').replaceAll('\r\n', '\n');
const shared = path => read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/' + path);
const android = path => read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/' + path);
function between(source, start, end) {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, 'missing source section ' + start);
  return source.slice(from, to);
}

test('shared home asks the platform for RSSI only while the real location is hidden', () => {
  const port = shared('platform/SystemHostPort.kt');
  assert.match(port, /@Composable public fun nearbyVehicleRssi\(identity: AppFeatureIdentity\?, hidden: Boolean\): Int\? = null/);
  assert.doesNotMatch(port, /^\s*import android\./m);
  const host = shared('ui/HomePageHost.kt');
  const gate = between(host, 'val nearbyRssi = LocalSystemHostPort.current.nearbyVehicleRssi(', 'var nowMs');
  assert.match(gate, /parkingIdentity,/);
  assert.match(gate, /hidden = !readOnlyPreview && !state\.mapVisible && pageActive && homeWindowFocused/);
  const display = between(host, 'val nearbyText =', 'val locationMeta =');
  assert.match(display, /nearbyRssi != null && !readOnlyPreview && parkingIdentity != null &&/);
  assert.match(display, /!state\.mapVisible && pageActive && homeWindowFocused/);
  assert.match(display, /stringResource\(Res\.string\.home_dashboard_nearby_present, nearbyRssi\)/);
  assert.match(display, /val locationText = if \(!parkingDisplay\) "" else/);
  assert.match(host, /locationText = nearbyText \?: locationText, locationMeta = locationMeta,\s*nearbyPresent = nearbyText != null,/);
  assert.doesNotMatch(display, /MapSurface|CouiAmapRegeo|historyHost|HistoryMapRequest/);
});

test('hidden location card shows only nearby signal or the hidden label; map and address stay absent', () => {
  const card = between(shared('ui/HomeDashboardSections.kt'), 'fun HomeDashboardLocationCard(', 'private fun HomeDashboardTrailingAddress');
  const hidden = between(card, 'if (!model.vehicle.locationVisible) {', '} else if (mapPreview != null)');
  assert.match(hidden, /val nearby = model\.nearbyPresent && model\.locationText\.isNotBlank\(\)/);
  assert.match(hidden, /Text\(if \(nearby\) model\.locationText else stringResource\(Res\.string\.home_dashboard_location_hidden\)/);
  assert.match(hidden, /color = if \(nearby\) COUITheme\.colorScheme\.primary else COUITheme\.colorScheme\.labelSecondary/);
  assert.doesNotMatch(hidden, /mapPreview\(|locationMeta|HomeDashboardTrailingAddress/);
  const visible = between(card, 'if (model.vehicle.locationVisible) {', 'HomeDashboardTrailingAddress(model.locationText)');
  assert.match(visible, /Column\(Modifier\.fillMaxWidth\(\), verticalArrangement = Arrangement\.spacedBy\(HomeDashboardLayout\.locationTextGap\.dp\)\)/);
});

test('nearby strings keep both languages and the dBm value placeholder', () => {
  const en = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_home_dashboard.xml');
  const zh = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_home_dashboard.xml');
  for (const xml of [en, zh]) {
    assert.match(xml, /<string name="home_dashboard_nearby_present">[^<]*%1\$d dBm<\/string>/);
    assert.match(xml, /<string name="home_dashboard_location_hidden">/);
  }
  assert.ok(zh.includes('<string name="home_dashboard_nearby_present">车辆正在附近\\n%1$d dBm</string>'));
  assert.ok(en.includes('<string name="home_dashboard_nearby_present">Your vehicle is nearby\\n%1$d dBm</string>'));
});

test('Android RSSI helper scans only for the current real hidden vehicle and drops stale results', () => {
  const helper = android('AndroidNearbyVehicle.kt');
  const host = android('AndroidSystemHostPort.kt');
  assert.match(host, /override fun nearbyVehicleRssi\(identity: AppFeatureIdentity\?, hidden: Boolean\): Int\? =\s*rememberAndroidNearbyVehicleRssi\(repository, identity, hidden\)/);
  const real = between(helper, 'internal fun nearbyRealVehicle(', '@Composable');
  for (const token of ['state.account ?: return false', 'state.vehicle ?: return false', 'state.accounts.firstOrNull { it.id == vehicle.ownerAccountId } ?: return false',
    'state.selectedVin.isNotBlank() && vehicle.vin == state.selectedVin', 'vehicle.ownerAccountId == state.selectedVehicleAccountId',
    'account.id, account.token, account.userid, owner.id, owner.token, owner.userid', '.all { it.isNotBlank() }']) assert.ok(real.includes(token), token);
  assert.match(helper, /val available = identity != null && nearbyRealVehicle\(state\) && home != null && \(mac\.isNotEmpty\(\) \|\| name\.isNotEmpty\(\)\)/);
  assert.match(helper, /if \(hidden && resumed && available && eligible\(repository\.state\.value\) && missingPermissions\(\)\.isEmpty\(\)\) \{\s*scanner\.resume\(\)\s*scanner\.begin\("shared-home"/);
  const eligible = between(helper, 'fun eligible(now: AppState): Boolean {', 'val permission = rememberLauncherForActivityResult');
  for (const token of ['latestHidden.value && latestResumed.value', 'lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)',
    'repository.featureIdentityCurrent(target) && nearbyRealVehicle(now)', 'nowAccount.id == account?.id && nowAccount.token == account?.token && nowAccount.userid == account?.userid',
    'nowOwner.id == owner?.id && nowOwner.token == owner?.token && nowOwner.userid == owner?.userid',
    'now.accountEpoch == state.accountEpoch && now.vehicleEpoch == state.vehicleEpoch',
    'now.selectedVin == state.selectedVin', 'NearbyVehicle.address(nowHome.text("bluetoothAddress")) == mac',
    'NearbyVehicle.broadcastName(nowHome.text("multimediaBluetoothName")) == name']) assert.ok(eligible.includes(token), token);
  assert.equal((helper.match(/ticket\.active && eligible\(repository\.state\.value\) && missingPermissions\(\)\.isEmpty\(\)/g) || []).length, 2);
  assert.match(helper, /if \(!resumed\) \{\s*leases\.invalidate\(\)\s*scanner\.stop\(\)\s*clearResult\.value\(\)/);
  assert.match(helper, /else if \(event == Lifecycle\.Event\.ON_RESUME\) \{\s*revision\+\+/);
  assert.match(helper, /onDispose \{ ticket\.close\(\); scanner\.stop\(\) \}/);
  assert.match(helper, /repository\.state\.collect \{\s*scanner\.recheck\(\)\s*if \(!eligible\(it\) \|\| missingPermissions\(\)\.isNotEmpty\(\)\) \{\s*leases\.invalidate\(\)\s*scanner\.stop\(\)\s*rssi = null/);
  assert.match(helper, /if \(rssi != null\) \{ delay\(60_000\); rssi = null \}/);
  assert.match(helper, /return rssi\?\.takeIf \{ hidden && resumed && available && eligible\(repository\.state\.value\) && missingPermissions\(\)\.isEmpty\(\) \}/);
});

test('Android asks for nearby permissions once after an explicit hidden-state predicate and never stores RSSI', () => {
  const helper = android('AndroidNearbyVehicle.kt');
  assert.match(helper, /rememberLauncherForActivityResult\(ActivityResultContracts\.RequestMultiplePermissions\(\)\)/);
  assert.ok(helper.includes("val permissionKey = if (Build.VERSION.SDK_INT >= 31) \"nearby-v1\" else \"location-v1\""));
  const request = between(helper, 'LaunchedEffect(scanner, lifecycle, key, hidden, resumed, revision, available) {', 'LaunchedEffect(successSequence, key, hidden, resumed)');
  assert.match(request, /hidden && resumed && available && eligible\(repository\.state\.value\) && missing\.isNotEmpty\(\) &&\s*!permissionPending && !preferences\.getBoolean\(permissionKey, false\)/);
  assert.match(request, /preferences\.edit\(\)\.putBoolean\(permissionKey, true\)\.commit\(\)/);
  assert.match(request, /permission\.launch\(missing\.toTypedArray\(\)\)/);
  assert.doesNotMatch(helper, /HttpURLConnection|OkHttp|java\.net\.|writeText|writeBytes|FileOutputStream|rssi\.toString|putInt\(/);
});
