// The navigation workspace owns the map preview and projects through the unified engine.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFileSync(path.join(root, relative), 'utf8');

const page = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationPage.kt');
const hud = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationHud.kt');
const androidMedia = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidMediaHostPort.kt');
const gps = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiGaugeGps.kt');
const castGps = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionNavigationGps.kt');
const track = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionNavigationProgress.kt');
const manifest = read('app-shell/webnext/src/main/AndroidManifest.xml');
const output = read('app-shell/webnext/src/main/java/com/example/carwithin/InstrumentOutput.kt');
const workspace = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionWorkspacePage.kt');
const settings = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionSettingsPage.kt');
const routes = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/SharedAndroidRoutes.kt');
const mediaPort = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const adapter = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt');
const engine = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionService.kt');
const renderer = read('app-shell/webnext/src/main/java/com/example/carwithin/ProjectionNavigationRenderer.kt');
const mapView = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ProjectionTileSurface.kt');
const tileMap = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ProjectionTileMap.kt');
const camera = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ProjectionTileCamera.kt');
const androidGradle = read('app-shell/webnext/build.gradle.kts');
const zhStrings = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_projection_navigation.xml');
const enStrings = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_projection_navigation.xml');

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

// The map preview comes from the shared map host and opens an interactive fullscreen map with route HUD cards.
assert.match(page, /historyHost\.ProjectionMap3D\(/);
assert.match(page, /ProjectionMapHeadingMode\.Route/);
assert.match(page, /ProjectionMapCameraAction\.None/);
assert.match(page, /ProjectionHudGuidanceCard\(/);
assert.match(page, /ProjectionHudTripCard\(/);
assert.match(page, /ProjectionHudSpeedBubble\(/);
assert.match(page, /Column\(Modifier\.align\(Alignment\.BottomEnd\)[\s\S]*?ProjectionHudIcon\.Recenter else ProjectionHudIcon\.Overview[\s\S]*?ProjectionHudIcon\.heading\(headingMode\)/);
assert.match(page, /if \(mapOverview\) ProjectionHudIcon\.Recenter else ProjectionHudIcon\.Overview/);
assert.match(page, /mapOverview = !mapOverview/);
assert.match(page, /fun ProjectionNavFix\.speedText\(\) = speedKph\?\.let \{ if \(it > 0\.0 && it < 1\.0\) "<1" else it\.roundToInt\(\)\.toString\(\) \}/);
assert.match(page, /ProjectionHudSpeedBubble\(speedText,/);
assert.match(page, /ProjectionHudState\(\s*headingMode, frame\.phoneHeading, frame\.overview, frame\.speedText, frame\.origin, outputPlace\?\.point,/);
assert.match(page, /outputRoute\?\.points\.orEmpty\(\), bearing \?: 0\.0, hudTexts\.maneuver\.name,/);
assert.match(page, /hudTexts\.guidanceDistance, hudTexts\.guidanceTitle, hudTexts\.tripTitle, hudTexts\.tripDetail/);
assert.ok(page.includes('if (fullscreen && !navigationRunning && identity != null) media.navigationFix(identity)'));
assert.ok(page.includes('if (casting) mediaSnapshot.navigationFix else previewFix'));
assert.ok(page.includes('val sample = mediaSnapshot.navigationFix'));
assert.ok(page.includes('sample?.speedText()'));
assert.ok(page.includes('}.collectLatest { frame ->'));
assert.ok(page.includes('getString(Res.string.proj_nav_hud_trip_summary, minutes, distance)'));
assert.doesNotMatch(page, /LaunchedEffect\(media, identity, view\)/);
assert.match(page, /headingModeIndex = \(headingModeIndex \+ 1\) % headingModes\.size/);
const button = page.slice(page.indexOf('private fun ProjectionHudButton('), page.indexOf('private fun ProjectionHudOriginCompass('));
assert.match(button, /contentDescription = label/);
assert.match(button, /drawPath\(icon\.path/);
assert.doesNotMatch(button, /Text\(/);
assert.match(hud, /Overview, Recenter, Phone, Route, North/);
assert.match(hud, /val buttonGap = inset/);
assert.match(hud, /val controlWidth = maxOf\(speedSize, buttonSize\)/);
assert.match(page, /val cutoutInGap = hud\.landscape && historyHost\?\.projectionCutoutInGap\(hud\.gapTop, hud\.gapBottom\)/);
assert.match(page, /Modifier\.matchParentSize\(\)\.windowInsetsPadding\(safe\)\.padding\(hud\.inset\.dp\)/);
assert.match(button, /size\(hud\.controlWidth\.dp, hud\.buttonSize\.dp\)/);
assert.match(button, /RoundedCornerShape\(hud\.corner\.dp\)/);
for (const source of [button, renderer]) {
  assert.match(source, /ProjectionHudIcon\.STROKE/);
  assert.match(source, /ProjectionHudIcon\.SIZE_FRACTION/);
}
assert.match(renderer, /drawSpeedBubble\(canvas, cx,[\s\S]*?drawHudButton\(canvas, cx,[\s\S]*?drawHudButton\(canvas, cx,/);
assert.match(renderer, /drawRoundedSurface\(canvas, rect, hud\.corner, surface, hud\.scale/);
assert.match(page, /ProjectionHudOriginCompass\(/);
assert.match(page, /mapOverview/);
assert.match(page, /mapDetached/);
assert.match(page, /cameraPaused = mapDetached/);
assert.match(page, /onUserGesture = \{ mapDetached = true \}/);
assert.match(page, /onOriginPosition = \{ x, y ->/);
assert.match(page, /rememberDeviceHeading\(\)/);
assert.match(page, /projectionHudTexts\(/);
assert.match(page, /targetScreenX = hud\.anchorX, targetScreenY = hud\.anchorY/);
assert.match(hud, /val anchorY = if \(landscape\) 0\.69f/);
assert.ok(hud.includes("val cardWidth = width * (if (landscape) 0.34f else 0.67f)"));
assert.ok(page.includes("val scale = hud.cardScale") && renderer.includes("hud.cardScale, surface"));
assert.match(page, /18\.2,\s*mapHeading/);
assert.match(page, /formatHomeLocalDateTime\(kotlin\.time\.Clock\.System\.now\(\)\.toEpochMilliseconds\(\) \+ outputRoute\.durationSeconds \* 1000L, "HH:mm"\)/);
// Position and overview fit must use the free space between both overlay columns.
assert.ok(mapView.includes('width * request.targetScreenX, height * request.targetScreenY'));
assert.ok(mapView.includes('request.cameraPaused'));
assert.ok(mapView.includes('detectTransformGestures'));
assert.ok(mapView.includes('detectTapGestures(onDoubleTap'));
assert.ok(mapView.includes('request.onOriginPosition?.invoke'));
assert.ok(mapView.includes('request.onCameraIdle(camera.heading, camera.zoom)'));
assert.ok(camera.includes('CouiMapTileRequest(CouiMapProvider.AMAP, z, Math.floorMod(i, n), j, dark)'));
assert.ok(camera.includes('area.center'));
// Maneuver hints come from the route step action with a text fallback; step speed is not invented.
assert.match(read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HistoryHostPort.kt'), /data class ProjectionNavStep\(val instruction: String, val distanceMeters: Long, val action: String, val road: String, val endPointIndex: Int\)/);
assert.match(read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HistoryHostPort.kt'), /val targetScreenX: Float = 0\.5f/);
assert.match(read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAmapRegeo.kt'), /step\.optString\("action"\)/);
assert.match(read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAmapRegeo.kt'), /step\.optString\("assistant_action"\)/);
assert.match(page, /stringResource\(Res\.string\.proj_nav_speed_unavailable\)/);
assert.match(page, /put\("headingMode", headingMode\.name\)/);
for (const label of ['headingPhoneLabel', 'headingRouteLabel', 'headingNorthLabel']) assert.ok(page.includes(`hudTexts.${label}`));
assert.match(page, /media\.navigationFix\(identity\)/);
assert.match(page, /media\.updateNavigationHud\(identity, view\)/);
assert.doesNotMatch(page, /DeviceHostAction|GaugeConnect|VehicleSpeed/);
const speed = androidMedia.slice(androidMedia.indexOf('override fun navigationFix'), androidMedia.indexOf('override fun updateNavigationHud'));
assert.match(speed, /Lifecycle\.State\.RESUMED/);
assert.ok(speed.includes('?.projectionFix()'));
assert.ok(speed.includes('delay(fix.validForMs)'));
assert.ok(castGps.includes('SystemClock.elapsedRealtime() - elapsedMs !in 0L until 5_000L'));
assert.ok(castGps.includes('historyMapGcj(longitude, latitude)'));
assert.ok(castGps.includes('speed.takeIf { hasSpeed() && it.isFinite() && it >= 0f }?.times(3.6)'));
assert.ok(castGps.includes('manager.requestLocationUpdates(LocationManager.GPS_PROVIDER'));
assert.ok(castGps.includes('main.postDelayed(expire, fix.validForMs)'));
assert.ok(castGps.includes('private val expire = Runnable { publish(null) }'));
assert.ok(castGps.includes('manager.removeUpdates(this)'));
assert.doesNotMatch(castGps, /Shizuku|Lifecycle|RESUMED|speedKph.*\?: 0/);
assert.match(manifest, /ProjectionService"[^>]*foregroundServiceType="specialUse\|mediaProjection\|location"/);
assert.doesNotMatch(manifest, /ACCESS_BACKGROUND_LOCATION/);
assert.ok(engine.includes('navigation -> ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION'));
assert.ok(engine.includes('mediaProjection -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION'));
assert.match(engine, /keepRunning\(navigation = true\)\s+gps\.start\(\)/);
assert.match(engine, /internal fun stopNavigation[\s\S]*?navigationGps\?\.close\(\)[\s\S]*?navigationRunning = false, navigationFix = null/);
assert.ok(androidMedia.includes('navigationFix = state.navigationFix'));
assert.doesNotMatch(speed, /GaugeConnect|GaugeSession|readGaugePreferences|speedKph.*\?: 0/);
assert.match(gps, /sample = location\.takeIf \{ it\.provider == LocationManager\.GPS_PROVIDER \}/);
assert.match(gps, /manager\.removeUpdates\(listener\)/);
assert.doesNotMatch(page, /searchLabel|proj_nav_hud_search_charging|ProjectionHudSearchPill/);
assert.match(page, /put\("road", step\.road\)/);
assert.match(page, /put\("action", hudTexts\.maneuver\.name\)/);
assert.match(page, /put\("guidanceDistance", hudTexts\.guidanceDistance\)/);
assert.match(page, /put\("guidanceTitle", hudTexts\.guidanceTitle\)/);
assert.match(page, /put\("tripTitle", hudTexts\.tripTitle\)/);
assert.match(page, /put\("tripDetail", hudTexts\.tripDetail\)/);
assert.match(page, /put\("speedUnit", hudTexts\.speedUnit\)/);
assert.match(page, /stringResource\(Res\.string\.proj_nav_hud_trip_summary, minutes, tripDistance\)/);
assert.ok(page.includes('format(Res.string.proj_nav_hud_arrival_detail, period)'));
assert.match(page, /val previewReady = identity != null && historyHost != null && origin != null/);
assert.match(page, /Modifier\.matchParentSize\(\)\.clickable \{ fullscreen = true \}/);
assert.match(page, /setProjectionFullscreen\(true, savedPreferences\.orientation\.name\.lowercase\(\)\)/);
assert.match(page, /setProjectionFullscreen\(false\)/);
// COUI can keep the previous route STARTED while fullscreen rotates the same Activity.
const modelStage = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleModelPageStage.kt');
const beforeViewer = modelStage.slice(modelStage.indexOf('val session = retainedSession'), modelStage.indexOf('ModelViewerHost('));
assert.match(beforeViewer, /if \(use3d\) \{\s*val entryState by LocalLifecycleOwner\.current\.lifecycle\.currentStateFlow\.collectAsState\(\)/);
assert.match(beforeViewer, /if \(entryState != Lifecycle\.State\.RESUMED\) \{[^}]*return\s*\}/);
assert.match(page, /LocalRideBackHandler\.current/);
assert.match(page, /stringResource\(Res\.string\.proj_nav_preview_fullscreen\)/);
assert.match(page, /stringResource\(Res\.string\.proj_nav_preview_empty_hint\)/);
assert.match(page, /COUIIcons\.Close/);
// The page title is shown once by the CouiPage top bar, not repeated inside the hero.
assert.doesNotMatch(page, /Text\(stringResource\(Res\.string\.proj_nav_title\)/);
// The phone and encoder use the same raster renderer, not SDK snapshots.
assert.doesNotMatch(androidGradle + mapView + renderer + tileMap + camera + page, /maplibre|OpenFreeMap|MapSnapshotter|wgs84LatLng/i);
for (const source of [mapView, renderer]) {
  for (const token of ['ProjectionTileMap(', 'map.draw(', 'map.close()', 'ProjectionTileCamera.overview(', 'ProjectionTileCamera.follow(']) assert.ok(source.includes(token), token);
}
for (const token of ['couiMapSourceTile(request, navigation = true)', 'queue.replace', 'scope.cancel()', 'projection_tiles_attribution',
  'canvas.rotate(-camera.heading', 'route.map(camera::pixel)', 'drawOriginArrow(', 'drawDestination(', 'drawRouteChevrons(',
  '2 -> 0xFFFACC15', '3 -> 0xFFEF4444', '4 -> 0xFF991B1B']) assert.ok(tileMap.includes(token), token);
assert.doesNotMatch(page, /ProjectionHudGuidancePill|ProjectionHudTripBar|ProjectionHudSearchPill|ProjectionHudCompassBubble|ProjectionCompass\(/);
assert.ok(tileMap.indexOf('for (road in traffic)') < tileMap.indexOf('drawDestination(canvas, camera.pixel(it)'));
assert.ok(tileMap.indexOf('drawDestination(canvas, camera.pixel(it)') < tileMap.indexOf('drawOriginArrow(canvas, originPixel'));
// Preview full-screen and empty-route hints are translated in both locales.
for (const strings of [zhStrings, enStrings]) {
  assert.match(strings, /name="proj_nav_preview_fullscreen"/);
  assert.match(strings, /name="proj_nav_preview_empty_hint"/);
  assert.match(strings, /name="proj_nav_hud_trip_summary"/);
  assert.match(strings, /name="proj_nav_hud_arrival_detail"/);
  for (const key of ['proj_nav_hud_distance_m', 'proj_nav_hud_distance_km', 'proj_nav_hud_trip_distance_m', 'proj_nav_hud_trip_distance_km', 'proj_nav_hud_arrival_morning', 'proj_nav_hud_arrival_afternoon', 'proj_nav_hud_arrival_evening', 'proj_nav_hud_arrival_night', 'proj_nav_hud_unnamed_road']) assert.ok(strings.includes(`name="${key}"`), `${key} missing`);
  for (const key of ['proj_nav_overview', 'proj_nav_recenter', 'proj_nav_heading_phone', 'proj_nav_heading_route', 'proj_nav_heading_north']) assert.ok(strings.includes(`name="${key}"`), `${key} missing`);
  assert.doesNotMatch(strings, /proj_nav_hud_search_charging/);
  for (const key of [
    'proj_nav_speed', 'proj_nav_speed_unavailable', 'proj_nav_heading_label',
    'proj_nav_distance_ahead', 'proj_nav_remaining_summary', 'proj_nav_route_not_ready',
    'proj_nav_maneuver_straight', 'proj_nav_maneuver_left', 'proj_nav_maneuver_right',
  ]) assert.ok(strings.includes(`name="${key}"`), `${key} missing`);
}
assert.match(page, /searchProjectionPlaces\(/);
assert.match(page, /planProjectionRoute\(/);

// Search and route controls sit below the preview; selecting a destination only plans a route and must not start projection until the user asks.
assert.match(page, /SearchBar\(/);
assert.doesNotMatch(page, /pendingAutoStart/);
// Mirror/CarLink workspace keeps state, logs, and preview tied to its own request; hero is removed so preview is first.
assert.doesNotMatch(workspace, /item\("projection-hero"\)/);
assert.match(workspace, /val pageSnapshot = snapshot\.request\?\.takeIf \{ it\.requestId == requestId && it\.identity == identity \}/);
assert.ok(workspace.includes('val previewReady = if (usePicker) castPreviewReady else pageSnapshot?.previewAvailable == true'));
assert.ok(workspace.includes('previewAvailable = if (amap) amapPreview else previewReady || castSessionActive || castPreviewReady'));
assert.ok(workspace.includes('mediaSnapshot.carLife.text("amapProtocol") == amapSession && mediaSnapshot.carLife.text("carLifeRunning") == "true"'));
assert.match(workspace, /lines = pageSnapshot\?\.logs\.orEmpty()/);
assert.ok(workspace.includes('val stopAvailable = pageSnapshot?.active == true || amapSession != null || nativeSource'));
assert.ok(workspace.includes('ProjectionMode.Mirror -> mediaSnapshot.carLife.text("localScreenRunning") == "true"'));
assert.ok(workspace.includes('ProjectionMode.CarLink -> mediaSnapshot.carLife.text("carLifeRunning") == "true"'));
const toolbar = workspace.slice(workspace.indexOf('floatingToolbar = {'), workspace.indexOf('item("projection-preview")'));
assert.match(toolbar, /projection_settings[\s\S]*host\.startAmapOneTap\(request\)[\s\S]*projection_one_tap/);
assert.match(toolbar, /if \(stopAvailable\)[\s\S]*stopProjection\(\)[\s\S]*projection_stop/);
assert.ok(toolbar.includes('enabled = !actions.stopping && pageSnapshot?.phase != ProjectionPhase.Stopping'));
assert.doesNotMatch(toolbar, /projection_amap_start|host\.startLocalSource/);
assert.ok(workspace.includes('sourceEnabled = !actionRunning && (!amap || amapStart)'));
assert.ok(workspace.includes('outputEnabled = !actionRunning && (!amap || amapOutput)'));
assert.equal(workspace.match(/host\.startAmapOneTap\(/g)?.length, 1);
assert.match(workspace, /onStartLocalSource = .*host\.startLocalSource\(request\).*\n.*onStart = .*host\.start\(request\)/);
assert.ok(workspace.includes('if (mode == ProjectionMode.Mirror && (stopAvailable || actionRunning)) stopProjection(leave = true) else onBack()'));
assert.ok(workspace.includes('if (stopped && leave) onBack()'));
assert.match(workspace, /var actualPreviewFrame by remember\(mode, identity\)/);
assert.ok(workspace.includes('val frameReady = if (iosOutput) previewReady else pageSnapshot?.firstFrame == true || actualPreviewFrame'));
assert.ok(workspace.includes('frameReady = frameReady,'));
assert.match(workspace, /host\.PreviewWithFrameState\(modifier\) \{ actualPreviewFrame = it \}/);
assert.match(androidMedia, /reportFrameState\.value\(true\)/);
assert.match(androidMedia, /onDispose \{ reportFrameState\.value\(false\) \}/);
assert.ok(workspace.includes('current?.requestId == requestId && current.identity == identity -> host.stop()'));
assert.ok(workspace.includes('nativeSource -> media.project(identity, "stop")'));
assert.doesNotMatch(workspace, /!current\.active/);
assert.ok(workspace.includes('val actions = remember(mode, identity) { ProjectionActions(scope) }'));
assert.ok(workspace.includes('val actionRunning = actions.busy'));
// The bottom toolbar must switch its label to Stop while running instead of inviting another tap that stops the cast.
assert.ok(page.includes('val canStopNavigation = navigationRunning || mediaSession.isBusy("navigation-start")'));
assert.ok(page.includes('label = stringResource(if (canStopNavigation) Res.string.proj_nav_cast_stop else Res.string.vp_project_now)'));
assert.ok(page.includes('if (canStopNavigation) stopNavigation() else startNavigation(hudTexts)'));
const navStop = page.slice(page.indexOf('fun stopNavigation()'), page.indexOf('fun choosePlace('));
assert.doesNotMatch(navStop, /mediaSession\.busy/);
assert.match(navStop, /launch\("navigation-stop"\)[\s\S]*cancelOperation\("navigation-start"\)[\s\S]*"navigationRunning"[\s\S]*host\.project\(currentIdentity, "stop"\)/);
assert.match(page, /ProjectionLogCard\(/);

// Navigation projects through the one engine entry and never claims a frame from a command.
assert.match(page, /host\.connectProjection\(currentIdentity, manual = false\)/);
assert.match(page, /host\.project\(currentIdentity, "start", content, args\)/);
assert.match(page, /host\.project\(currentIdentity, "stop"\)/);
assert.match(mediaPort, /suspend fun project\(/);
assert.match(mediaPort, /suspend fun connectProjection\(/);
assert.match(adapter, /media\.project\(/);

// The engine still rejects a frame without navigation map consent.
assert.match(engine, /internal suspend fun project\(content: ProjectionContent\): Boolean/);
assert.match(engine, /ProjectionContent\.Navigation/);
assert.match(engine, /val mapVisible = \(args\["mapVisible"\] as\? JsonPrimitive\)/);
assert.ok(renderer.includes('if (unavailable && !offline) onError(map.unavailable)'));
assert.ok(renderer.includes('preview.update(target)'));
assert.match(renderer, /drawOriginCompass\(/);
assert.match(renderer, /drawHud\(/);
assert.match(renderer, /guidanceDistance/);
assert.match(renderer, /ProjectionHudIcon\.Recenter else ProjectionHudIcon\.Overview/);
assert.match(renderer, /ProjectionHudIcon\.heading\(view\.headingMode\)/);
assert.match(renderer, /view\.speedText \?: "--"/);
assert.ok(renderer.includes('view = next'));
assert.ok(renderer.includes('scheduleFrame()'));
assert.ok(renderer.includes('camera.pixel(home)'));
assert.ok(renderer.includes('view.traffic'));
assert.ok(renderer.includes('main.removeCallbacks(redraw)'));
assert.match(renderer, /drawLineText\(canvas, view\.guidanceDistance/);
assert.match(renderer, /drawLineText\(canvas, view\.tripTitle/);
assert.match(engine, /navigationRenderer\?\.updateHud\(view\)/);
assert.doesNotMatch(renderer, /searchLabel|drawLightning/);
assert.match(renderer, /drawGuidanceCard\(/);
assert.match(renderer, /drawTripCard\(/);
assert.match(renderer, /drawSpeedBubble\(/);
assert.match(renderer, /drawHudButton\(/);
assert.doesNotMatch(renderer, /drawHeadingSwitch|drawOverviewButton|headingPhoneLabel/);
assert.ok(renderer.includes('hud.overviewArea'));
assert.match(page, /hudTexts\.tripDetail,\s*dark = dark,/);
assert.ok(renderer.includes('dark = (args["dark"] as? JsonPrimitive)?.contentOrNull == "true"'));
assert.ok(renderer.includes('private val dark get() = view.dark'));
assert.ok(renderer.includes('camera.viewport(width, height, dark)'));
assert.match(hud, /val overviewArea = Rect\(overviewLeft, overviewTop, width - overviewRight, height - overviewBottom\)/);
assert.match(mapView, /hud\.overviewArea/);
assert.match(renderer, /view\.overview \|\| view\.headingMode == ProjectionMapHeadingMode\.North -> 0\.0/);
assert.match(output, /onConfigured\?\.invoke\(profile, margins\)/);
assert.match(output, /internal class VideoPreview/);
assert.match(output, /fun copyForPreview\(serial: Long, target: Bitmap\?\)/);
assert.match(renderer, /val preview = VideoPreview \{ profile, margins ->/);
assert.match(engine, /copyNavigationPreviewForUi\(serial: Long, target: Bitmap\?\)/);
assert.match(renderer, /profile\.width\(\) - area\.left\(\) - area\.right\(\)/);
assert.match(renderer, /profile\.height\(\) - area\.top\(\) - area\.bottom\(\)/);

// The mirror workspace must not draw a navigation placeholder for its own preview.
assert.doesNotMatch(workspace, /ProjectionMapPreview/);
assert.match(workspace, /ProjectionPreviewCard/);
assert.match(workspace, /host\.Preview\(Modifier\.fillMaxSize\(\)\)/);

// Shared settings: target class, Wi-Fi, connection mode, dynamic test and per-mode options.
for (const token of [
  'projection_settings_vehicle_target', 'projection_settings_wifi_name', 'projection_settings_wifi_password',
  'projection_settings_connect_mode', 'projection_settings_dynamic_test', 'projection_settings_nav_map_kind',
]) assert.ok(settings.includes(token), token);
// 起点=本机定位：页面不再读车辆停车位置，宿主提供一次性设备定位。
const androidHost = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidHistoryHostPort.kt');
const iosHost = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosHistoryHostPort.kt');
const historyHost = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HistoryHostPort.kt');
assert.match(page, /var deviceOrigin by remember\(identity\) \{ mutableStateOf<HistoryMapPoint\?>\(null\) \}/);
assert.match(page, /val origin = fix\?\.point \?: lastPosition \?: deviceOrigin/);
assert.match(page, /LaunchedEffect\(identity, deviceOrigin, selectedPlace, mode, historyHost, routeRetry, destinationMode\)/);
assert.ok(page.includes('if (destinationMode) track.advance(fix)'));
assert.ok(page.includes('snapshotFlow { track.replanStart }.collectLatest'));
assert.match(track, /val matched = progress\.remaining\(fix\)/);
assert.match(track, /replanStart == null && fix\.elapsedMs - lastReplanMs >= 8_000L/);
assert.match(page, /historyHost\.planProjectionRoute\(identity, start, selectedPlace\.point, mode\)/);
assert.ok(page.includes('track.route !== activeRoute || track.replanStart != start'));
assert.ok(page.includes('track.completeReplan(result)'));
assert.ok(track.includes('if (result != null) return setPlan(result)'));
assert.match(page, /if \(texts\.maneuver != ProjectionManeuver\.Unknown\)/);
assert.match(renderer, /val showTurn = view\.action != "Unknown"/);
for (const strings of [zhStrings, enStrings]) {
  assert.match(strings, /name="proj_nav_rerouting"/);
  assert.match(strings, /name="proj_nav_reroute_failed"/);
}
assert.doesNotMatch(page, /\.mapVisible|setMapVisible|needsMapSettings|proj_nav_(open_map_settings|need_map_visible)/);
assert.doesNotMatch(zhStrings + enStrings, /proj_nav_(open_map_settings|need_map_visible)/);
assert.match(page, /LaunchedEffect\(identity, historyHost, media, positionRefresh\) \{[\s\S]*?if \(media\.requestNavigationLocation\(identity\)\) historyHost\.locateDevice\(\) else null\s+if \(!repository\.featureIdentityCurrent\(identity\)\) return@LaunchedEffect\s+deviceOrigin = point/);
assert.match(page, /focused && returningFromSettings[\s\S]*?positionRefresh\+\+/);
assert.match(page, /if \(origin == null && !positionLoading && identity != null\) \{\s*item\(key = "projection_location_retry"\)/);
assert.match(page, /put\("mapVisible", origin != null\)/);
assert.match(androidMedia, /override suspend fun requestNavigationLocation[\s\S]*?foreground && current\(identity\) && requestPermissions\(arrayOf\(Manifest\.permission\.ACCESS_FINE_LOCATION\)\)/);
assert.doesNotMatch(androidMedia, /!it\.mapVisible.*stopNavigation|current\(identity\) && repository\.state\.value\.mapVisible/);
const navQueries = androidHost.slice(androidHost.indexOf("private fun navigationAllowed"), androidHost.indexOf("override fun projectionNavigationPreferences"));
const navMap = androidHost.slice(androidHost.indexOf("override fun ProjectionMap3D"), androidHost.indexOf("override fun MapSurface"));
assert.match(navQueries, /current\(identity\) &&\s*context\.checkSelfPermission\(Manifest\.permission\.ACCESS_FINE_LOCATION\)/);
assert.match(navQueries, /caller\[Job\]\?\.isActive != false && navigationAllowed\(identity\)/);
assert.match(navMap, /!request\.visible \|\| !navigationAllowed\(request\.identity\)/);
assert.ok(navMap.includes('ProjectionTileSurface(request, modifier)'));
assert.doesNotMatch(navQueries + navMap, /\.mapVisible/);
assert.doesNotMatch(androidHost, /[.]mapVisible|[.]parkingVisible/);
assert.ok(androidHost.includes('current(identity) && visit.allows(identity)'));
assert.ok(androidHost.includes('current(identity) && visit?.allows(identity) != false'));
assert.ok(androidHost.includes('!request.canDisplay() || !current(request.identity)'));
assert.match(historyHost, /suspend fun locateDevice\(\): HistoryMapPoint\? = null/);
assert.match(androidHost, /override suspend fun locateDevice\(\): HistoryMapPoint\?[\s\S]*?historyMapLocateOnce\(context\)/);
assert.match(iosHost, /override suspend fun locateDevice\(\): HistoryMapPoint\?[\s\S]*?withTimeoutOrNull\(12_000\)/);
assert.doesNotMatch(page, /vehicle_home|parkingPositionForDisplay|fetchedHome/);
// 列表按 COUI 规范：PreferenceCategory + RowsCard + BasicComponent，搜索框与 Chip 行左对齐。
assert.match(page, /PreferenceCategory\(title = stringResource\(Res\.string\.proj_nav_search_results\)\)/);
assert.match(page, /insideMargin = DpSize\(0\.dp, 0\.dp\)/);
assert.match(page, /endActions = \{\s*Text\(projectionAwayText\(origin, place\.point\)/);
assert.match(page, /import io\.github\.suqi8\.coui\.kmp\.preference\.PreferenceCategory/);
assert.doesNotMatch(page, /ProjectionNavAction|ProjectionNavSection|projection_hero/);
for (const key of ['proj_nav_locating', 'proj_nav_location_retry', 'proj_nav_location_missing', 'proj_nav_location_settings', 'proj_nav_cruise_ready', 'proj_nav_cruise_unavailable']) {
  assert.ok(zhStrings.includes(`name="${key}"`) && enStrings.includes(`name="${key}"`), key);
}
assert.doesNotMatch(zhStrings, /车辆位置/);
// 搜索栏与快捷 Chip 直接放在页面上（不套卡片）；快捷搜索不含加油站；页面不再列出周边地点。
assert.match(page, /item\(key = "projection_search"\) \{\s*Column\(Modifier\.fillMaxWidth\(\)\.padding\(horizontal = 16\.dp\)\.padding\(bottom = 16\.dp\)/);
assert.doesNotMatch(page, /projection_nearby|proj_nav_nearby|proj_nav_quick_fuel/);
assert.doesNotMatch(zhStrings + enStrings, /proj_nav_quick_fuel|proj_nav_nearby/);
// 设置入口只保留底部悬浮栏；页面右上角不再放设置按钮。
assert.doesNotMatch(page, /actions = \{/);
assert.doesNotMatch(workspace, /actions = \{/);
// 全屏返回处理在退出时必须无条件释放，否则第二次返回会停留在本页。
assert.match(page, /onDispose \{ registerBack\(null\) \}/);
assert.doesNotMatch(page, /onDispose \{ if \(fullscreen\) registerBack\(null\) \}/);
console.log('projection navigation contract: ok');
