// Offline source wiring regressions. The synthetic commonTest cases exercise the actual UI predicates.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const read = file => readFileSync(new URL('../app-shell/' + file + '.kt', import.meta.url), 'utf8').replaceAll('\r\n', '\n');
const shared = file => read('composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/' + file);
const android = file => read('webnext/src/main/java/io/github/lswlc33/zeehowebnext/' + file);
const home = shared('ui/HomePageHost');
const host = android('AndroidDeviceHostPort');
const link = android('ExternalDeviceLink');
const controller = android('ExternalDeviceController');

function between(source, start, end) {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, 'missing source section ' + start);
  return source.slice(from, to);
}

test('home waits for the settled foreground page, completed initial load and a full rendered frame', () => {
  assert.match(shared('ui/DashboardPages'), /pageActive = tab == 0 && pagerState.currentPage == 0 && pagerState.settledPage == 0 && !pagerState.isScrollInProgress/);
  assert.match(home, /active = pageActive && homeWindowFocused && !readOnlyPreview && !busy && !selectionTask.busy/);
  const gate = between(home, 'private fun rememberHomeExternal(', '/** Shared host wiring');
  assert.match(gate, /!initialTask.busy && state.externalHomeReady\(identity\)/);
  assert.match(gate, /if \(!ready \|\| feed != null\) return@LaunchedEffect[\s\S]*withFrameNanos \{ \}\s*withFrameNanos \{ \}[\s\S]*!initialTask.busy && repository.featureIdentityCurrent\(identity\)[\s\S]*current.externalHomeReady\(identity\)[\s\S]*port.homeExternal\(identity\)/);
  assert.doesNotMatch(gate, /\.open\(|ExternalScan|ExternalRetry|\.perform\(|delay\(/);
  const start = between(host, 'override fun homeExternal(', 'fun discover(');
  assert.match(start, /!foreground \|\| now.busy \|\| now.vehicleListRefreshing/);
  assert.doesNotMatch(start + link, /permissions\(|\.launch\(Intent|ExternalScan|\.startScan\(|\.retry\(/);
  assert.match(shared('platform/DeviceHostPort'), /homeExternal\(identity: AppFeatureIdentity\).*\? = null/);
});

test('one identity-scoped controller outlives pages and retires on either identity changing', () => {
  assert.match(host, /previous.identity == identity && previous.current\(\)\) return previous\s*previous.close\(\)/);
  assert.match(host, /externalLink\?\.foreground\(value\)/);
  assert.match(host, /route in setOf\("external_devices", "gauge"\)[\s\S]*?host.external\(identity\).*observeExternal/);
  assert.doesNotMatch(host, /ExternalDeviceController\(|external\?\.(?:close|setForeground)\(/);
  assert.match(link, /repository.state.collect \{ if \(!current\(\)\) close\(\) \}/);
  for (const token of ['repository.featureIdentityCurrent(identity)', 'active.token == account?.token', 'selected.token == owner?.token',
    'controller?.let { return it }', 'reconnectEnabled = false', 'ownerCurrent = ::current', 'controller?.close()',
    'mutable.value = DeviceExternalSnapshot()', 'ExternalDeviceStore(app, externalVehicleSlot(identity.vin)).read() == null']) assert.ok(link.includes(token), token);
  assert.equal(link.match(/ExternalDeviceController\(/g)?.length, 1);
  assert.match(host, /discoveryOwner === session[\s\S]*?externalLink\?\.endDiscovery\(\)/);
});

test('only an explicit scan can omit address filtering, with callback and GATT guards', () => {
  const scan = between(controller, 'private fun startScanner()', 'private fun stopScanner()');
  assert.match(scan, /scanCallback != null \|\| !foreground \|\| !wantsScanner\(\) \|\| !canScan\(\)/);
  assert.match(scan, /if \(pageVisible && pageScanRequested\) null else state.value.remembered\?\.id \?: return/);
  assert.match(scan, /target\?\.let \{ listOf\(ScanFilter.Builder\(\).setDeviceAddress\(it\).build\(\)\) \}[\s\S]*?scanner.startScan\(filters,/);
  assert.match(scan, /scanCallback !== callback[\s\S]*?id != scanTarget \|\| id != state.value.remembered\?\.id[\s\S]*?val record = result.scanRecord/);
  assert.match(controller, /canScan\(\) = canConnect\(\) && state.value.locationEnabled/);
  assert.match(controller, /val discovered = externalFreshDiscovery\(records\[device.id\][\s\S]*?if \(discovered == null\)[\s\S]*?return\s+\}[\s\S]*?remote.connectGatt/);
  assert.match(controller, /nextScanAt = maxOf\(nextScanAt, scanStartedAt \+ ExternalScanPolicy.COOLDOWN_MS\)/);
});

test('manual disconnect survives home re-entry, permission changes and resume until explicit retry', () => {
  const enable = between(controller, 'fun enableRememberedReconnect()', 'fun setForeground(');
  assert.match(enable, /if \(!current\(\) \|\| reconnectEnabled\) return/);
  assert.doesNotMatch(enable, /manuallyDisconnected = false|\.retry\(/);
  const disconnect = between(controller, 'fun disconnect()', 'fun retry()');
  assert.match(disconnect, /manuallyDisconnected = true; reconnectAt = 0; pageScanRequested = false\s*stopScanner\(\); closeGatt\(\)/);
  assert.match(disconnect, /fun forget\(\)[\s\S]*?disconnect\(\)[\s\S]*?store.clear\(\)[\s\S]*?remembered = null/);
  assert.match(controller, /canReconnect\(\) = reconnectEnabled && scanWanted && !manuallyDisconnected && gatt == null &&\s*state.value.remembered\?\.family\?\.supportsConnection == true/);
  assert.match(controller, /if \(!value\) \{\s*reconnectAt = 0; pageScanRequested = false\s*stopScanner\(\)\s*records.clear\(\); publishDevices\(\)\s*closeGatt\(\)/);
  assert.equal(controller.match(/manuallyDisconnected = false; scanWanted = true/g)?.length, 2);
});

test('home places one live, read-only telemetry card after controls and opens device details', () => {
  const slot = home.slice(home.indexOf('afterControls = {'));
  assert.equal(home.match(/item\(key = "external_device"\)/g)?.length, 1);
  assert.match(slot, /!readOnlyPreview[\s\S]*snapshot.hasHomeTelemetry[\s\S]*AndroidDeviceExternalTelemetry[\s\S]*repository.featureIdentityCurrent\(parkingIdentity\)[\s\S]*onOpen\(AppRoute.ExternalDevices\)/);
  const form = shared('ui/AndroidDeviceExternalForms');
  assert.match(form, /telemetryDevice.id == remembered\?\.id/);
  assert.match(form, /Modifier.clickable\(onClick = onClick\)/);
  assert.match(link, /val valid = value.telemetryDevice != null && foreground/);
});
