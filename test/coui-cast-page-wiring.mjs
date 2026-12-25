// Unified projection workspace wiring contract.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../', import.meta.url);
const read = relative => readFileSync(new URL(relative, root), 'utf8');
const workspace = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionWorkspacePage.kt');
const settings = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionSettingsPage.kt');
const routes = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedAndroidRoutes.kt');
const adapter = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt');
const host = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/ProjectionHostPort.kt');
const zh = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_projection.xml');
const en = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_projection.xml');

for (const title of ['projection_mirror_title', 'projection_car_link_title', 'projection_navigation_title']) {
  assert.match(zh, new RegExp(`name="${title}"`));
  assert.match(en, new RegExp(`name="${title}"`));
}
for (const token of ['ProjectionMode.Mirror', 'ProjectionMode.CarLink', 'ProjectionMode.Navigation', 'ProjectionHeroCard', 'ProjectionPreview', 'ProjectionLogCard', 'FloatingEditToolbar', 'projection_one_tap', 'ProjectionLandscapeViewer']) {
  assert.match(workspace, new RegExp(token.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')), `workspace missing ${token}`);
}
for (const token of ['ProjectionCapability', 'ProjectionSettings', 'ProjectionMapKind']) assert.match(settings, new RegExp(token), `settings missing ${token}`);
assert.match(workspace, /copyLogs/);
for (const route of ['projection_mirror', 'projection_car_link', 'projection_navigation', 'projection_settings']) assert.match(routes, new RegExp(route));
for (const method of ['requestScreenCapturePermission', 'start', 'runDynamicTest', 'stop', 'copyLogs', 'copyLogsToClipboard', 'enterLandscapeViewer', 'exitLandscapeViewer']) assert.match(host, new RegExp(method));
assert.match(adapter, /media\.cast\(/);
assert.match(adapter, /media\.carLife\(/);
assert.match(adapter, /carPlay\.start\(/);
assert.match(adapter, /identityCurrent/);
assert.match(workspace, /takeLast\(20\)/);
console.log('PASS unified projection workspace, settings, host and bilingual resource wiring');
