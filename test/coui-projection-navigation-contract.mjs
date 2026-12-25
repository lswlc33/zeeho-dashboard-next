import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFileSync(path.join(root, relative), 'utf8');

const page = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationPage.kt');
const castPage = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaProjection.kt');
const entry = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleLinkEntry.kt');
const settings = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleProjectionSettingsPage.kt');
const settingsStrings = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_vehicle_projection.xml');
const vehicleStrings = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_vehicle_settings.xml');
const metadata = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/navigation/CouiRouteMetadata.kt');
const host = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidMediaHostPort.kt');
const mediaPort = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const service = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionService.kt');
const wifi = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/cast/CastP2pLink.java');

assert.match(metadata, /CouiRouteMetadata\("projection_navigation",\s*isAndroidOnly\s*=\s*true\)/);
assert.match(page, /selectedPlace != null && route != null && !routeLoading/,
  'full screen and projection actions require a planned route');
assert.match(page, /cameraAction = ProjectionMapCameraAction\.Overview/,
  'opening full screen starts with a route overview');
assert.match(page, /unifiedProjection\(currentIdentity, UnifiedProjectionTarget\.Navigation, "connect"\)/,
  'navigation uses the one click connection action');
assert.match(host, /"navigation-connect"/);
assert.match(host, /withTimeoutOrNull\(45_000\)/,
  'connection orchestration has a bounded timeout');
assert.match(host, /var nextScanAt = 0L/,
  'navigation keeps a throttled P2P fallback scan after the initial Wi-Fi attempt');
assert.match(host, /if \(!held\.state\.value\.connecting && now >= nextScanAt\)/,
  'fallback scanning waits for the current attempt before retrying');
assert.match(service, /ensureNavigationConnection\(canReconnect: Boolean\)/);
assert.match(service, /startCarLife\(withInstrument = true, canReconnect = canReconnect\)/);
assert.match(wifi, /public static boolean hasConnectedVehicleWifi\(Context context\)/,
  'navigation can detect a validated vehicle Wi-Fi route');
assert.match(host, /connectedVehicleWifi\(\)/);
assert.match(mediaPort, /enum class UnifiedProjectionTarget \{ Screen, CarLife, Navigation \}/,
  'screen cast, CarLife and navigation share one projection target contract');
assert.match(mediaPort, /suspend fun unifiedProjection\(/,
  'shared media host exposes one projection operation');
assert.match(host, /override suspend fun unifiedProjection\(/,
  'Android host implements the shared projection boundary');
assert.match(host, /UnifiedProjectionTarget\.Navigation -> carLife\(identity, when \(action\)/,
  'navigation uses the same native CarLife transport boundary');

assert.match(page, /navigationTabLabels/,
  'navigation exposes destination and cruise entry labels');
assert.match(page, /SegmentButton\([\s\S]*selectedIndex\s*=\s*navigationTab/,
  'navigation mode switch is rendered below the hero');
assert.match(page, /onOpen\("vehicle_link\/settings"\)/,
  'navigation opens the shared projection settings page');
assert.match(castPage, /Res\.string\.vp_cast_settings/,
  'screen cast uses the shared settings label');
assert.match(castPage, /Res\.string\.vp_project_now/,
  'screen cast uses the shared action label');
assert.equal((castPage.match(/label = stringResource\(Res\.string\.vp_project_now\)/g) || []).length, 2,
  'cast and CarLife use the same immediate projection label');
assert.match(page, /label = stringResource\(Res\.string\.vp_project_now\)/,
  'navigation uses the same immediate projection label');
assert.match(settings, /FloatingEditToolbarItem\([\s\S]*vp_project_now/,
  'shared projection settings keeps the common action');
assert.doesNotMatch(entry, /vs_vehicle_link_subtitle/,
  'vehicle link entry must not expose transport implementation copy');
assert.doesNotMatch(settingsStrings, /手机投屏、车联和导航共用车机连接入口/,
  'shared settings description must not advertise an implementation channel');
assert.doesNotMatch(vehicleStrings, /投屏、车联和导航共用同一车机投放通道/,
  'vehicle settings entry must not advertise an implementation channel');

console.log('projection navigation contract: ok');
