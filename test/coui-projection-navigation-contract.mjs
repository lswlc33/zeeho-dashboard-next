// The navigation workspace owns the map preview and projects through the unified engine.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFileSync(path.join(root, relative), 'utf8');

const page = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationPage.kt');
const workspace = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionWorkspacePage.kt');
const settings = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionSettingsPage.kt');
const routes = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedAndroidRoutes.kt');
const mediaPort = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const adapter = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt');
const engine = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionService.kt');
const renderer = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionNavigationRenderer.kt');

// Routing: the navigation entry has its own workspace; mirror and car link share the other.
assert.match(routes, /root == "projection_navigation" -> ProjectionNavigationPage\(repository, state, onBack, onOpen\)/);
assert.match(routes, /root == "projection_mirror" -> ProjectionWorkspacePage\(ProjectionMode\.Mirror/);
assert.match(routes, /root == "projection_car_link" -> ProjectionWorkspacePage\(ProjectionMode\.CarLink/);
assert.match(routes, /root == "projection_settings" -> ProjectionSettingsPage\(state, onBack\)/);

// Destination navigation and cruise are separate tabs on one segment switch.
assert.match(page, /navigationTabLabels/);
assert.match(page, /SegmentButton\([\s\S]*selectedIndex\s*=\s*navigationTab/);
assert.match(page, /val destinationMode = navigationTab == 0/);
assert.match(page, /ProjectionContent\.NavigationMap\(/);

// The map preview comes from the shared 3D map surface and never opens a fullscreen HUD.
assert.match(page, /historyHost\.ProjectionMap3D\(/);
assert.match(page, /ProjectionMapHeadingMode\.Route/);
assert.match(page, /ProjectionMapCameraAction\.None/);
assert.doesNotMatch(page, /openFullscreen|setProjectionFullscreen|ProjectionHud/);
assert.match(page, /searchProjectionPlaces\(/);
assert.match(page, /planProjectionRoute\(/);

// Search and route controls sit below the preview; selecting a destination starts projection.
assert.match(page, /SearchBar\(/);
assert.match(page, /pendingAutoStart/);
assert.match(page, /ProjectionLogCard\(/);

// Navigation projects through the one engine entry and never claims a frame from a command.
assert.match(page, /host\.connectProjection\(currentIdentity, manual = false\)/);
assert.match(page, /host\.project\(currentIdentity, "start", content, args\)/);
assert.match(page, /host\.project\(currentIdentity, "stop"\)/);
assert.match(mediaPort, /suspend fun project\(/);
assert.match(mediaPort, /suspend fun connectProjection\(/);
assert.match(adapter, /media\.project\(/);

// The engine owns the frame producer and refuses to build map geometry while the map is hidden.
assert.match(engine, /internal suspend fun project\(content: ProjectionContent\): Boolean/);
assert.match(engine, /ProjectionContent\.Navigation/);
assert.match(engine, /val mapVisible = \(args\["mapVisible"\] as\? JsonPrimitive\)/);
assert.match(renderer, /MapSnapshotter/);
assert.match(renderer, /useFallback/);

// The mirror workspace must not draw a navigation placeholder for its own preview.
assert.doesNotMatch(workspace, /ProjectionMapPreview/);
assert.match(workspace, /ProjectionPreviewCard/);
assert.match(workspace, /host\.Preview\(modifier\)/);

// Shared settings: target class, Wi-Fi, connection mode, dynamic test and per-mode options.
for (const token of [
  'projection_settings_vehicle_target', 'projection_settings_wifi_name', 'projection_settings_wifi_password',
  'projection_settings_connect_mode', 'projection_settings_dynamic_test', 'projection_settings_nav_map_kind',
]) assert.ok(settings.includes(token), token);
console.log('projection navigation contract: ok');
