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
const navPage = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationPage.kt');
const androidHost = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidMediaHostPort.kt');
const media = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const zh = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_projection.xml');
const en = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_projection.xml');

for (const title of ['projection_mirror_title', 'projection_car_link_title', 'projection_navigation_title']) {
  assert.match(zh, new RegExp(`name="${title}"`));
  assert.match(en, new RegExp(`name="${title}"`));
}
for (const token of ['ProjectionMode.Mirror', 'ProjectionMode.CarLink', 'ProjectionStepCard', 'ProjectionPreviewCard', 'ProjectionLogCard', 'FloatingEditToolbar', 'floatingToolbarScrim = true', 'defaultWindowInsetsPadding = false', 'projection_one_tap']) {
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
// 投送日志是 COUI 列表卡：正文作标题、时间在行尾，最多 12 行，末行复制。
// 默认只露最近 4 条，可展开到 12 条；页面事件码翻译成用户能读懂的文案。
assert.match(workspace, /if \(expanded\) lines\.takeLast\(12\) else lines\.takeLast\(4\)/);
assert.match(workspace, /title = projectionLogText\(line, time\)/);
assert.match(workspace, /"cast-connect · ready" -> Res\.string\.proj_log_connect_ready/);
assert.match(workspace, /Res\.string\.projection_logs_expand, lines\.size/);
assert.match(workspace, /RowsCard\(modifier\) \{/);
assert.match(workspace, /endActions = \{\n\s+Text\(time\?\.substring\(5\)/);
assert.match(workspace, /title = stringResource\(Res\.string\.projection_copy_logs\)/);
assert.doesNotMatch(workspace, /takeLast\(20\)/);

// The mirror / car link workspace never falls back to a navigation placeholder preview.
assert.doesNotMatch(workspace, /ProjectionMapPreview/);
assert.doesNotMatch(workspace, /ProjectionLandscapeViewer/);
assert.ok(workspace.includes('host.PreviewWithFrameState(modifier) { actualPreviewFrame = it }'));
assert.ok(workspace.includes('host.Preview(Modifier.fillMaxSize())'));
assert.match(workspace, /Res\.string\.projection_preview_empty/);
// 占位与画面共用同一圆角：未出帧（或未启动）时用占位盖住黑色 Surface，出帧后原位替换。
assert.match(host, /PREVIEW_CORNER_RADIUS: androidx\.compose\.ui\.unit\.Dp = 22\.dp/);
assert.match(workspace, /cornerRadius = PREVIEW_CORNER_RADIUS/);
assert.match(workspace, /clip\(RoundedCornerShape\(PREVIEW_CORNER_RADIUS\)\)/);
assert.match(workspace, /if \(!previewAvailable \|\| !frameReady\)/);
assert.ok(workspace.includes('val frameReady = if (iosOutput) previewReady else pageSnapshot?.firstFrame == true || actualPreviewFrame'));
assert.ok(workspace.includes('frameReady = frameReady,'));
assert.match(workspace, /labelPrimary\.copy\(alpha = 0\.05f\)/);
assert.doesNotMatch(workspace, /backgroundWithCard/);
assert.match(androidHost, /clipToOutline = true/);
assert.match(androidHost, /PREVIEW_CORNER_RADIUS\.toPx\(\)/);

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
assert.ok(settings.includes('it.requestId == testId && it.identity == identity'));
assert.ok(settings.includes('testSession && snapshot.active || mediaSnapshot.carLife.text("testPattern") == "true"'));
assert.ok(settings.includes('if (testing) Res.string.projection_stop else Res.string.projection_settings_dynamic_test'));
assert.ok(settings.includes('val canStartTest = !snapshot.active && mediaSnapshot.carLife.text("navigationRunning") != "true"'));
assert.ok(settings.includes('onClick = ::toggleDynamicTest'));
assert.ok(settings.includes('if (testSession) host.stop() else media.project(identity, "stop")'));
assert.match(settings, /host\.saveSettings\(/);
for (const page of [workspace, settings]) assert.ok(page.includes('catalog.protocolHosts('));
assert.ok(workspace.includes('settings.protocol.takeIf { value -> protocolHosts.any { it.id == value } }'));
assert.match(workspace, /copy\(protocol = protocolHosts\[index\]\.id\)\s+host\.saveSettings\(settings\)/);
assert.ok(settings.includes('settings.protocol.takeUnless { it.isAmapProtocol } ?: "AUTO"'));
for (const key of ['projection_settings_vehicle_target', 'projection_settings_wifi_name', 'projection_settings_wifi_password',
  'projection_settings_connect_mode', 'projection_settings_dynamic_test', 'projection_settings_nav_map_kind',
  'projection_settings_ios_no_p2p']) {
  assert.ok(zh.includes(key), `zh missing ${key}`);
  assert.ok(en.includes(key), `en missing ${key}`);
}
console.log('PASS unified projection workspace, settings, host and bilingual resource wiring');

// 页面日志必须是一行一条：曾经写成 list + stamp + " " + event，把时间、事件、分隔符、结果拆成了 4 个列表项。
assert.ok(navPage.includes('pageLogs = (pageLogs + "$stamp ${event.take(40)} · ${result.take(40)}").takeLast(30)'));
