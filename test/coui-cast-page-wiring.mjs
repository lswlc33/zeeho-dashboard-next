// Unified projection workspace wiring contract.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../', import.meta.url);
const read = relative => readFileSync(new URL(relative, root), 'utf8');
const workspace = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionWorkspacePage.kt');
const navigation = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationPage.kt');
const settings = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionSettingsPage.kt');
const routes = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedAndroidRoutes.kt');
const adapter = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt');
const host = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/ProjectionHostPort.kt');
const media = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const zh = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_projection.xml');
const en = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_projection.xml');

for (const title of ['projection_mirror_title', 'projection_car_link_title', 'projection_navigation_title']) {
  assert.match(zh, new RegExp(`name="${title}"`));
  assert.match(en, new RegExp(`name="${title}"`));
}
for (const token of ['ProjectionMode.Mirror', 'ProjectionMode.CarLink', 'ProjectionHeroCard', 'ProjectionPreviewCard', 'ProjectionLogCard', 'FloatingEditToolbar', 'floatingToolbarScrim = true', 'defaultWindowInsetsPadding = false', 'projection_one_tap']) {
  assert.ok(workspace.includes(token), `workspace missing ${token}`);
}
// The navigation workspace is its own page and must carry the same shell pieces.
for (const token of ['ProjectionMode', 'navigationTabLabels', 'SegmentButton', 'ProjectionMap3D', 'floatingToolbar', 'FloatingEditToolbar', 'floatingToolbarScrim = true', 'defaultWindowInsetsPadding = false']) {
  assert.ok(navigation.includes(token), `navigation missing ${token}`);
}
for (const route of ['projection_mirror', 'projection_car_link', 'projection_navigation', 'projection_settings']) assert.match(routes, new RegExp(route));
for (const method of ['requestScreenCapturePermission', 'start', 'runDynamicTest', 'stop', 'copyLogs', 'copyLogsToClipboard', 'enterLandscapeViewer', 'exitLandscapeViewer', 'connectVehicle', 'catalog']) {
  assert.match(host, new RegExp(method), `host missing ${method}`);
}
// One engine entry for every mode; no page calls the old page-only seam.
for (const method of ['project', 'connectProjection', 'configureProjection', 'openProjectionWifiSettings']) {
  assert.match(media, new RegExp(method), `media host missing ${method}`);
}
assert.match(adapter, /media\.project\(/);
assert.match(adapter, /media\.connectProjection\(/);
assert.doesNotMatch(adapter, /media\.cast\(/);
assert.doesNotMatch(adapter, /media\.carLife\(/);
assert.match(adapter, /carPlay\.start\(/);
assert.match(adapter, /identityCurrent/);
assert.match(workspace, /takeLast\(20\)/);

// The mirror / car link workspace never falls back to a navigation placeholder preview.
assert.doesNotMatch(workspace, /ProjectionMapPreview/);
assert.doesNotMatch(workspace, /ProjectionLandscapeViewer/);
assert.match(workspace, /host\.Preview\(modifier\)/);
assert.match(workspace, /Res\.string\.projection_preview_empty/);

// Settings page: COUI preference groups only, no hand-built rows and no dead click handlers.
for (const component of ['PreferenceCategory', 'CardListGroup', 'OverlayDropdownPreference', 'SwitchPreference', 'BasicComponent']) {
  assert.ok(settings.includes(component), `settings missing ${component}`);
}
assert.match(settings, /PreferenceCategory\(title = stringResource\(Res\.string\.projection_connection_category\)\)/);
assert.match(settings, /OverlayDropdownPreference\(/);
assert.match(settings, /SwitchPreference\(/);
assert.doesNotMatch(settings, /onClick = \{\s*\}/, 'settings page must not contain a dead click handler');
assert.doesNotMatch(settings, /onClick = \{[^}]*onClick = \{\s*\}/);
assert.doesNotMatch(settings, /FloatingEditToolbar/, 'settings page has no floating action bar');
assert.match(settings, /media\.connectProjection\(/);
assert.match(settings, /media\.openProjectionWifiSettings\(/);
assert.match(settings, /host\.runDynamicTest\(/);
assert.match(settings, /host\.saveSettings\(/);
for (const key of ['projection_settings_vehicle_target', 'projection_settings_wifi_name', 'projection_settings_wifi_password',
  'projection_settings_connect_mode', 'projection_settings_dynamic_test', 'projection_settings_nav_map_kind',
  'projection_settings_ios_no_p2p']) {
  assert.ok(zh.includes(key), `zh missing ${key}`);
  assert.ok(en.includes(key), `en missing ${key}`);
}
console.log('PASS unified projection workspace, settings, host and bilingual resource wiring');
