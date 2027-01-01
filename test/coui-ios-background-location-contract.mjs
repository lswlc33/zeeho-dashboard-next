import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFileSync(path.join(root, relative), 'utf8');
const bridge = read('ios-shell/ZeehoCouiApp/SystemSurfacesBridge.swift');
const controller = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt');
const page = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SystemSurfacesPage.kt');
const plist = read('ios-shell/ZeehoCouiApp/Info.plist');

function block(source, start, end, label) {
  const from = source.indexOf(start);
  assert.notEqual(from, -1, label + ' start not found');
  const to = source.indexOf(end, from + start.length);
  assert.notEqual(to, -1, label + ' end not found');
  return source.slice(from, to);
}

// Native authorization is opt-in, and only Always permission starts updates.
assert.match(bridge, /IosKeepAliveMode\(rawValue: saved\) \?\? \.off/, 'persisted default remains off');
const reconcile = block(bridge, 'private func reconcileOnMain(', 'private func startOnMain(', 'location reconcile');
assert.match(reconcile, /requestPermission/, 'only an explicit mode selection can request location permission');
assert.match(reconcile, /status == \.authorizedAlways/, 'background location requires Always authorization');
assert.doesNotMatch(reconcile, /status == \.authorizedWhenInUse \|\|/, 'While Using authorization cannot start background updates');
assert.ok(reconcile.indexOf('permission_required') < reconcile.indexOf('waiting_for_charge'), 'permission denial takes priority over waiting');
assert.match(bridge, /requestPermission: mode != \.off, observedAt: vehicle\?\.chargingUpdatedAt/);
const authorization = block(bridge, 'func locationManagerDidChangeAuthorization(', 'func locationManager(_ manager: CLLocationManager, didUpdateLocations', 'authorization callback');
assert.match(authorization, /permissionUpgradeRequested/, 'Always escalation is tied to the explicit permission flow');
const locationCallback = block(bridge, 'func locationManager(_ manager: CLLocationManager, didUpdateLocations', 'func locationManager(_ manager: CLLocationManager, didFailWithError', 'location callback');
assert.doesNotMatch(locationCallback, /UserDefaults|URLSession|repository|locations\.last|locations\.first/, 'coordinates are discarded, not saved or transmitted');
assert.match(bridge, /desiredAccuracy = kCLLocationAccuracyThreeKilometers/);
assert.match(bridge, /distanceFilter = CLLocationDistanceMax/);

// Status is read from the native manager; failed CoreLocation updates remain visible.
assert.match(bridge, /var runtimeStatus: String/, 'native manager exposes its current runtime state');
assert.match(bridge, /runtimeError/);
assert.match(bridge, /"keepAliveStatus": IosLocationKeepAliveManager\.shared\.runtimeStatus/);
assert.match(bridge, /func locationManager\(_ manager: CLLocationManager, didFailWithError error: Error\)/);
assert.match(bridge, /keepAliveStatus/);
assert.match(page, /state\.keepAliveStatus/);
for (const status of ['off', 'permission_required', 'waiting_for_charge', 'running', 'system_error']) {
  assert.ok(page.includes(status), 'UI must distinguish native state ' + status);
}

// Background refresh ticks are unique, tied to an anonymous owner, and revalidated before refresh.
const poll = block(bridge, 'func pollAction() -> String?', 'func handleOpenURL(', 'native poll action');
assert.match(poll, /owner.ownerIdentifierString/);
assert.match(poll, /UUID\(\)\.uuidString/, 'each timer tick receives a unique id');
assert.doesNotMatch(poll, /"ownerID": ""/, 'background tick cannot bypass owner identity checks');
const consume = block(controller, 'private suspend fun consumeActionLocked()', 'public companion object', 'controller action consumer');
const refreshBranch = block(consume, 'if (action=="background_refresh")', 'if (!state.value.enabled)', 'background refresh branch');
assert.match(refreshBranch, /ownerID\(f\)/, 'tick owner must match the active account/vehicle identity');
assert.match(refreshBranch, /identity!=f|identity != f/, 'tick identity epoch is checked');
assert.match(refreshBranch, /expiresAt/);
assert.match(refreshBranch, /repository\.refreshBackground\(\)/);
assert.doesNotMatch(refreshBranch, /(?:refresh|synchronize)\(\)/, 'no full refresh or duplicate publish');
assert.match(refreshBranch, /lastBackgroundSampleAt = sampledAt/);
assert.match(page, /state\.lastBackgroundSampleAt/);
const repo = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppRepository.kt');
const sampling = block(repo, 'public suspend fun refreshBackground()', 'public suspend fun refreshForeground()', 'lock screen poll');
assert.match(sampling, /listOf\("vehicle_home", "battery_info"\)/);
assert.doesNotMatch(sampling, /ensureLoaded\(|commit\(|appendHistory\(|store\./);
assert.match(sampling, /guard\(\)[\s\S]*freshObservation[\s\S]*mutableState.value = before.copy/);
assert.match(bridge, /BGAppRefreshTaskRequest[\s\S]*WidgetDataSource.load\(force: true, coreOnly: true\)/);
assert.match(bridge, /register\(forTaskWithIdentifier:[\s\S]*task.expirationHandler = \{ work.cancel\(\) \}/);
assert.match(bridge, /guard !Task.isCancelled[\s\S]*WidgetCredentialStore.permitsDelivery/);
assert.match(bridge, /createdAt - lastChargeObservation >= 15 \* 60_000/);
assert.match(bridge, /guard UIApplication.shared.applicationState == \.background/);
assert.match(bridge, /guard !pendingRefreshTicks.isEmpty else \{ return nil \}/);
assert.match(bridge, /if code == \.denied [\s\S]*?stopOnMain\(status: "permission_required"\)/);
assert.match(bridge, /guard force \|\| changed \|\| .*lastWidgetReload/);
assert.match(refreshBranch, /current\(f\)/, 'identity is checked again after asynchronous refresh');

// The runtime model has an off default and distinguishes denied, waiting, running and errors.
assert.match(controller, /keepAliveStatus: String = "off"/);
assert.match(controller, /keepAliveStatus/);
assert.match(controller, /keepAliveActive=keepAliveActive/);

// Remove old EasyConn/CarPlay-specific local-network and capture/voice usage strings.
for (const key of ['NSBonjourServices', 'NSCameraUsageDescription', 'NSMicrophoneUsageDescription', 'NSSpeechRecognitionUsageDescription']) {
  assert.doesNotMatch(plist, new RegExp('<key>' + key + '</key>'), 'obsolete CarPlay-only Info.plist key removed: ' + key);
}
assert.match(plist, /<key>UIBackgroundModes<\/key>[\s\S]*?<string>bluetooth-central<\/string>[\s\S]*?<string>audio<\/string>[\s\S]*?<string>location<\/string>/, 'shared Bluetooth/audio and location background modes remain');
assert.match(plist, /<key>NSBluetoothAlwaysUsageDescription<\/key>/, 'shared paired Bluetooth permission remains');
assert.match(plist, /<key>NSLocalNetworkUsageDescription<\/key>/, 'ReplayKit sender local-network purpose remains declared');
assert.match(plist, /<key>NSLocationWhenInUseUsageDescription<\/key>/, 'foreground map/location usage remains declared');
assert.match(plist, /<key>NSLocationAlwaysAndWhenInUseUsageDescription<\/key>/, 'opt-in background location purpose remains declared');

console.log('PASS iOS location opt-in, native status, owner-bound tick, privacy, and Info.plist contracts (static source checks; no iOS device/runtime scheduling verified)');
