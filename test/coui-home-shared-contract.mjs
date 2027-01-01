// Production Kotlin behavior + static host wiring. No Gradle, network or device acceptance.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const common = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const android = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiHomePage.kt';
const read = file => readFile(path.join(root, file), 'utf8');
const [model, page, components, androidHome, commonHome, adapters, en, zh, androidPage, sections] = await Promise.all([
  read(common + 'HomePageModel.kt'), read(common + 'HomeSharedPage.kt'), read(common + 'HomePageComponents.kt'),
  read(android), read(common + 'HomePageHost.kt'), read(common + 'HomeCards.kt'),
  read('app-shell/composeApp/src/commonMain/composeResources/values/strings_home_shared.xml'),
  read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_home_shared.xml'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiPage.kt'),
  read(common + 'HomeDashboardSections.kt'),
]);
let wiringChecks = 0;
function match(text, pattern, message) { wiringChecks++; assert.match(text, pattern, message); }
function between(text, begin, end) {
  const start = text.indexOf(begin), stop = text.indexOf(end, start + begin.length);
  assert.ok(start >= 0 && stop > start, 'Missing bounded source region: ' + begin);
  return text.slice(start, stop);
}
for (const [file, text] of [['model', model], ['page', page], ['components', components]]) {
  wiringChecks++;
  assert.doesNotMatch(text, /^\s*import\s+(?:android\.|java\.|javax\.|io\.github\.lswlc33\.zeehowebnext\.)/m, 'Common Home ' + file + ' cannot depend on native Android');
}
for (const [file, text] of [['Android', androidHome], ['common/iOS', commonHome]]) {
  match(text, /import io\.github\.lswlc33\.zeehocoui\.ui\.home\.\*/, file + ' uses the shared Home API');
  match(text, /\bHomeSharedPage\(/, file + ' uses the same production page entry');
}
match(page, /content:\s*LazyListScope\.\(\) -> Unit/, 'Unmigrated platform cards remain first-class list slots');
match(page, /platformPage:\s*\(@Composable \(HomePageChrome, LazyListScope\.\(\) -> Unit\) -> Unit\)\?/, 'Android may retain its production chrome');
match(page, /backdrop:\s*@Composable \(@Composable \(\) -> Unit\) -> Unit/, 'Backdrop is host-injected');
match(components, /platformMedia:\s*@Composable BoxScope\.\(\) -> Unit/, '3D, art, tires and platform media remain injectable');
for (const token of ['HomeVehicleStatusRow(model', 'platformMedia()', 'HomeVehicleReadouts(model', 'HomeVehicleMeta(model)']) {
  wiringChecks++; assert.ok(components.includes(token), 'Shared hero must render actual ' + token);
}
match(components, /model\.validSoc\?\.let \{ soc ->[^}]*val progress = \(soc \/ 100\.0\)\.toFloat\(\)[^}]*\.progressSemantics\(progress\)[^}]*\.homeBatteryBar\(progress,/, 'Missing SOC must not render a fabricated zero progress');
match(components, /enabled = model\.canInteract && onPrimaryMetricClick != null/, 'Primary metric respects active/busy/read-only policy');
match(components, /combinedClickable\(enabled = action\.enabled, onClick = action\.onClick, onLongClick = action\.onLongClick\)/, 'Short/long press keep independent host callbacks');
match(components, /homeRideBarHeightFraction\(it\.mileageKm\?\.takeIf \{[^}]*\}, peak\)/, 'Ride bars scale from the measured daily mileage');
for (const field of ['todayMileageKm', 'monthMileageKm', 'monthRideMinutes', 'averageSpeed']) {
  match(components, new RegExp('model\\.' + field + '\\b'), 'Ride card renders production ' + field);
}
const editor = await read(common + 'HomeEditor.kt');
match(editor, /item\(key = id\)[\s\S]*?Icon\(icon,/, 'Reordered cards retain their key and icon');
match(editor, /onDragCancel = \{[^}]*draft = order/, 'Cancelling restores the original order');
match(editor, /onDragEnd = \{[^}]*if \(draft != order\) save\(draft\)/, 'Only completed changes persist');
match(editor, /if \(draft != before\) haptic\(CouiHapticEffect\.SteppingShort\)/, 'Only a position change provides drag feedback');
match(editor, /CardGroup\(draft, visible = true\)\s+CardGroup\(homeTiles\.keys - order\.toSet\(\), visible = false\)/, 'Visible and available cards use the same row group');
match(editor, /save\(if \(visible\) order - id else order \+ id\)[\s\S]*?if \(visible\) COUIIcons\.Remove else COUIIcons\.Add/, 'Minus removes a shown card and plus appends an available one');
match(editor, /if \(!visible\) \{\s*Spacer\(Modifier\.size\(48\.dp\)\)\s*return@actions\s*\}[\s\S]*?Canvas\(Modifier\.size\(48\.dp\)/, 'Available actions align with remove actions without exposing a drag handle');

const rideCard = between(components, 'fun HomeRideStatisticsCard(', 'private fun HomeRideTile(');
match(rideCard, /homeRideDurationHours\(model\.monthRideMinutes\)/, 'Duration uses the tested decimal-hours formatter');
match(rideCard, /home_shared_average_speed_kmh/, 'Average-speed unit is part of its label line');
wiringChecks++; assert.doesNotMatch(rideCard, /unitAfterValue|coerceAtLeast\(1\.0\)/, 'No value-line unit or fabricated 1km chart peak');
match(rideCard, /heightIn\(min = 40\.dp\)/, 'Plot retains a visible minimum height');
match(rideCard, /home_shared_ride_day_missing/, 'Missing-day accessibility describes missing data');
match(rideCard, /home_shared_ride_day_distance/, 'Measured zero is announced as a distance');
const rideTile = between(components, 'private fun HomeRideTile(', 'private fun homeSharedNumber(');
match(rideTile, /Text\(labelText,[\s\S]*?maxLines = 1, softWrap = false, overflow = TextOverflow\.Ellipsis/, 'Ride label remains single-line');
match(rideTile, /RollingMetric\(value,/, 'Ride value uses the rolling single-line readout');
const rolling = await read(common + 'RollingMetric.kt');
match(rolling, /maxLines = 1, softWrap = false, overflow = overflow/, 'Non-numeric placeholders remain single-line');
match(rolling, /Row\([\s\S]*?Constraints\.Infinity[\s\S]*?scaleX = width\.toFloat\(\) \/ reading\.width[\s\S]*?scaleY = scaleX/, 'Rolling values scale as one line without losing digits');
wiringChecks++; assert.equal((rideCard.match(/HomeRideTile\([^\n]*Modifier\.weight\(1f\)/g) || []).length, 4, 'Every tile keeps the same column width');
const hero = between(androidHome, 'HomeDashboardSections(', 'mapPreview = if (locationVisibility.shown');
match(hero, /model = geometryDashboard, actions = geometryActions/, 'Android Geometry Home uses the same production section tree');
match(sections, /HomeVehicleHeroCard\(model\.vehicle/, 'Shared section hero delegates to the original common hero');
match(androidHome, /CouiHomeLayoutPolicy\.hero\(frontReading != null \|\| rearReading != null, LocalDensity\.current\.fontScale\)/, 'Original responsive/tire layout remains');
for (const token of ['CouiVehicleArtStage(', 'VehicleArtBitmap(', 'HomeOriginalVehicleArtwork(', 'LocalHomeVehicleViewerSession.current', 'active = active']) {
  wiringChecks++; assert.ok(hero.includes(token), 'Android platform media slot retains ' + token);
}
match(sections, /tireStrip = \{[\s\S]*?model\.frontTire\?\.let[\s\S]*?Alignment\.CenterStart[\s\S]*?model\.rearTire\?\.let[\s\S]*?Alignment\.CenterEnd/, 'Tire readings sit left and right between the readouts and the charge bar');
const chrome = between(androidHome, 'platformPage = { chrome, listContent ->', 'title = "",');
for (const field of ['modifier', 'subtitle', 'onBack', 'wide', 'transparentBackground', 'actions', 'topBarBottomContent', 'topBarContainer', 'snackbarHostState', 'listState', 'refreshing', 'onRefresh', 'overlays']) {
  match(chrome, new RegExp(field + ' = chrome\\.' + field), 'Android chrome forwards ' + field);
}
match(chrome, /content = listContent/, 'Android original list is forwarded to the platform page');
const androidPageSignature = between(androidPage, 'fun CouiPage(', ') {');
wiringChecks++; assert.doesNotMatch(androidPageSignature, /bottomBar:/, 'Android page keeps navigation owned by its dashboard');
wiringChecks++; assert.doesNotMatch(chrome, /bottomBar\s*=/, 'Home adapter does not pass an unsupported Android page parameter');
for (const slot of ['vehicle_ninebot', 'vehicle_controls', 'external_device', 'charging', 'duo', 'last_charge', 'home_footer', 'home_bottom_inset']) {
  wiringChecks++; assert.ok((androidHome + sections).includes('item(key = "' + slot + '")'), 'Shared section tree and native insertions keep rich slot: ' + slot);
}
match(androidHome, /onHorn = if \(!readOnly && hornCommand\.allowed\) \(\{ confirm\(hornCommand\) \}\)[\s\S]*?confirm\(loudCommand\)[\s\S]*?confirm\(lockCommand\)[\s\S]*?confirm\(seatCommand\)/, 'Android controls still use native policy and confirmation per command');
match(androidHome, /rememberCouiPullRefresh\(busy\) \{ refresh\(\) \}/, 'Android keeps its pull lifecycle');
match(androidHome, /epoch != localIdentityEpoch[\s\S]*?!homeNativeMatches\(captured, state\)/, 'Android async work keeps local/native identity guards');
match(androidHome, /if \(locationVisibility\.shown && longitude != null && latitude != null\)[\s\S]*?CouiAmapRegeo\.address/, 'Hidden location does not reverse-geocode');
match(androidHome, /latLng = homeLatLng\(home\)\.takeIf \{ locationVisibility\.shown \}/, 'Hidden location does not feed map rendering');
match(androidHome, /HomeRideStatisticsCard\(/, 'Android ride card delegates to the shared component');
match(androidHome, /identity = vehicle\?\.let \{ HomePageIdentity\(state\.currentAccountId, it\.ownerAccountId, it\.vin\) \}/, 'Android preserves account and vehicle owner separately');
match(androidHome, /accountEpoch = state\.accountEpoch, vehicleEpoch = state\.vehicleEpoch/, 'Android forwards both epochs');
match(adapters, /HomeVehicleHeroCard\(model/, 'Common/iOS adapter delegates its hero');
match(adapters, /HomeControlEntryRow\(listOf\(/, 'Common/iOS adapter delegates controls');
match(adapters, /onClick = \{ onRequest\("horn"\) \}, onLongClick = \{ onRequest\("loud"\) \}/, 'Common/iOS horn short and long press keep separate review actions');
match(commonHome, /onHorn = if \(readOnlyPreview\) null else \(\{ request\("horn"\) \}\)[\s\S]*?onLoudHorn = if \(readOnlyPreview\) null else \(\{ request\("loud"\) \}\)/, 'Common/iOS separate short and long press prepare review requests');
match(commonHome, /if \(readOnlyPreview \|\| controlTask\.busy\) return[\s\S]*?val capture = vehicleModel[\s\S]*?val identity = capture\.identity \?: return[\s\S]*?repository\.prepareControlForUser\(action\)/, 'Common/iOS controls are independent of background refresh and prepare an identity-verified review');
match(commonHome, /val controlTask = rememberUiTask\(\)[\s\S]*?val prepareTask = rememberUiTask\(\)/, 'Unsent review preparation has its own task separate from a confirmed command');
match(commonHome, /prepareTask\.cancel\(\)[\s\S]*?prepareTask\.run \{[\s\S]*?repository\.prepareControlForUser\(action\)/, 'The latest quick-control tap replaces an older unsent preparation');
match(commonHome, /busy = controlTask\.busy/, 'Only an in-flight confirmed command gates the control buttons');
match(commonHome, /HomeVehicleSelector\(vehicleName, enabled = true/, 'The garage remains reachable while data refreshes');
match(commonHome, /current\.currentAccountId == identity\.accountId[\s\S]*?current\.selectedVehicleAccountId == identity\.vehicleOwnerAccountId[\s\S]*?current\.selectedVin == identity\.vin[\s\S]*?current\.accountEpoch == capture\.accountEpoch && current\.vehicleEpoch == capture\.vehicleEpoch/, 'Common/iOS discards tickets after account, owner, VIN or either epoch changes');
match(commonHome, /repository\.confirmControl\(ticket\.id\)/, 'Common/iOS confirmation remains explicit');
match(commonHome, /LaunchedEffect\(state\.accountEpoch, state\.vehicleEpoch\) \{ prepareTask\.cancel\(\); control = null; vehiclePicker = false \}/, 'Common/iOS clears captured controls and unsent preparation on either epoch');
match(commonHome, /HomeDashboardSections\(\s*dashboard, dashboardActions,/, 'Common/iOS renders the full shared Home section tree with real platform slots');
wiringChecks++; assert.doesNotMatch(commonHome, /homeLongPress/, 'No page-wide long press steals card actions');
match(commonHome, /onEditDashboard = if \(readOnlyPreview\) null else \(\{ editing = true \}\)/, 'Editing is wired to the shared footer action');
match(sections, /TextButton\(text = stringResource\(Res\.string\.home_edit_cards\), onClick = onEdit,[\s\S]*?textButtonColorsBorderless\(\)/, 'Editing uses a borderless text button');
match(components, /detectTapGestures\(onLongPress =[\s\S]*latestSettings\.value\?\.invoke\(\)/, 'SOC offers battery settings');
match(components, /onLongClick = onBatterySettings, onClick = \{ onPrimaryMetricClick/, 'Long press opens settings without replacing the voltage/range tap');
match(commonHome, /HomeBatterySettings\(batterySettings && !readOnlyPreview/, 'Battery preferences use a separate real-account overlay');
match(sections, /actions\.onLocation, actions\.onParkingDetail/, 'Parking has distinct tap and hold callbacks');
const tipSource = await read(common + 'HomeDashboardTips.kt');
const tips = [...tipSource.matchAll(/add\(Res\.string\.(home_tip_\w+)\)/g)].map(m => m[1]);
wiringChecks++; assert.equal(new Set(tips).size, 12, 'All twelve Home tips are selectable');
for (const locale of ['values', 'values-zh']) {
  const xml = await read('app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_home_dashboard.xml');
  const translations = [...xml.matchAll(/<string name="(home_tip_\w+)">[^<]+<\/string>/g)].map(m => m[1]);
  wiringChecks++; assert.deepEqual(translations.sort(), [...tips].sort(), 'Each tip needs a translation in ' + locale);
  const prefix = locale === 'values-zh' ? 'Tips：' : 'Tips: ';
  wiringChecks++; assert.ok(xml.includes(`<string name="home_dashboard_tip">${prefix}%1$s</string>`), 'Capitalized Tips prefix in ' + locale);
}
match(tipSource, /^private val launchTipSeed = Random\.nextInt\(\)$/m, 'The tip seed belongs to the process, not to a page or account');
match(tipSource, /\.random\(Random\(launchTipSeed\)\)/, 'Recreating the page repeats the launch draw within the eligible tips');
match(commonHome, /remember\(capabilities\) \{ homeDashboardTip\(capabilities\) \}/, 'Visibility and data refreshes do not rotate the tip');
const duoSurface = between(components, 'fun HomeDuoSurface(', 'fun HomeRideStatisticsCard(');
match(duoSurface, /!LocalMediaRootWallpaper\.current && isSquircleEnabled\(\)[\s\S]*squircleClip\(CardDefaults\.CornerRadius, COUIRoundCorner\.Normal\.Weight\)[\s\S]*clip\(RoundedCornerShape\(CardDefaults\.CornerRadius\)\)/, 'Duo highlights follow the material and standard card contours');
match(duoSurface, /surface\(clipped, onClick, content\)[\s\S]*surface\(clipped\.combinedClickable\(.*\), null, content\)/, 'Clip outside both the tap-only and combined gesture indicators');
match(components, /weight\(1f\)\.clip\(RoundedCornerShape\(18\.dp\)\)\s*\.combinedClickable\(enabled = action\.enabled/, 'Control highlights stay inside their rounded boxes');
match(commonHome, /appVersionLabel,[\s\S]*home_dashboard_updated_at[\s\S]*joinToString\(" · "\)/, 'Platform version precedes the clock');
match(commonHome, /footer = footerTitle\.takeIf \{ it\.isNotBlank\(\) \},\s*footerTip = stringResource\(Res\.string\.home_dashboard_tip, stringResource\(tip\)\)/, 'Version and Tips are separate footer entries');
match(sections, /Arrangement\.spacedBy\(8\.dp\)[\s\S]*?model\.footer\?\.let[\s\S]*?model\.footerTip\?\.let[\s\S]*?actions\.onEditDashboard\?\.let/, 'Version, Tips, and editing share uniform footer spacing');
const parkingShortcut = between(commonHome, 'val openParking = shortcut {', 'val dashboardActions =');
match(parkingShortcut, /recentRide\.cancel\(\)\s+onOpen\(AppRoute\.BigMap\)/, 'A current tap or hold opens the map');
match(sections, /HomeDuoSurface\(surface, modifier\.fillMaxHeight\(\), actions\.onLocation, actions\.onParkingDetail,\s*showPressIndication = false\)/, 'Parking preserves tap and hold without a whole-card press effect');
match(duoSurface, /if \(!showPressIndication\) \{[\s\S]*?enabled = onClick != null \|\| onLongClick != null,[\s\S]*?indication = null,[\s\S]*?onClick = \{ currentClick\.value\?\.invoke\(\) \},[\s\S]*?surface\(clipped\.combinedClickable\(/, 'The no-indication gesture wrapper stays mounted while parking callbacks toggle');
match(commonHome, /onLocation = openParking,\s+onParkingDetail = openParking,/, 'Both parking gestures use the same identity-checked action');
match(commonHome, /onToggleLocation = if \(readOnlyPreview\) null .*repository\.setMapVisible\(!state\.mapVisible\)/, 'Only the eye changes Home visibility');
wiringChecks++; assert.equal(commonHome.match(/setMapVisible\(/g)?.length, 1);
match(commonHome, /mapVisible = !readOnlyPreview && state\.mapVisible/, 'The card stays hidden in preview');
match(commonHome, /parkingPositionForDisplay\(parkingDisplay, home\)/, 'No position or metadata is derived for a hidden card');
match(commonHome, /repository\.homeParkingVisit\(parkingIdentity\)[\s\S]*?rememberParkingAddress\(.*cardVisit\)[\s\S]*?parkingVisit = cardVisit/, 'Home address and map share the same visit');
wiringChecks++; assert.doesNotMatch(parkingShortcut, /\.mapVisible|setMapVisible/, 'Opening the map never toggles the card');
wiringChecks++; assert.doesNotMatch(commonHome, /parkingPeek|CouiBottomSheet\([^)]*parking_title/, 'Holding the card must not show a coordinate sheet');
wiringChecks++; assert.doesNotMatch(await read(common + 'ZeehoCouiApp.kt'), /[pP]arkingVisit|openHiddenParking|LocalParkingMapVisit/);
wiringChecks++; assert.doesNotMatch(adapters + await read(common + 'VehiclePages.kt'), /setMapVisible/, 'No extra eye switches appear outside the card');
wiringChecks++; assert.doesNotMatch(androidHome, /locationVisibility\.toggle\(/, 'The Android shortcut also opens without toggling');
match(commonHome, /latestHomeRide\([\s\S]*if \(!shortcutCurrent\(capture\)\) return@run[\s\S]*AppRoute\.RideTrip\(/, 'A late ride cannot navigate another vehicle');
match(sections, /onLongClick = actions\.onLatestRide/, 'Rides retain a separate latest-trip callback');
match(sections, /HomeRideStatisticsCard\(model\.vehicle/, 'Shared section tree renders its ride snapshot with the original shared card');
for (const name of ['HomeChargingContent(', 'HomeDashboardLocationCard(', 'HomeDashboardFooter(']) {
  wiringChecks++; assert.ok(sections.includes(name), 'Actual shared section tree renders: ' + name);
}
match(androidHome, /mapPreview = if \(visibility\.shown && latLng != null\)/, 'Android injects real map tiles only after location is shown');
match(androidHome, /surface = \{ cardModifier, click, content -> HomeCardBox\(cardModifier, click, content\) \}/, 'Android keeps wallpaper-aware card surfaces');
match(androidHome, /previewBackground = \{ it\.homeSurfaceBackground/, 'Android map preview keeps its original wallpaper material');
match(sections, /if \(!model\.vehicle\.locationVisible\) [\s\S]*?else if \(mapPreview != null\) Box\(Modifier\.fillMaxWidth\(\)\.wrapContentHeight\(unbounded = true\)\s*\.height\(mapStageHeight\)\.homeResultReveal\(\), content = mapPreview\)/, 'Shared hidden location does not invoke a platform map');
match(commonHome, /if \(state\.accountsLoaded && \(readOnlyPreview \|\| state\.vehicle != null\)\) HomeDashboardSections/, 'Known vehicles mount the real Home cards without waiting for the refresh');
wiringChecks++; assert.doesNotMatch(commonHome, /HomeLoadingSkeleton|home_dashboard_loading|LocalResultAnimationsReady provides/);
for (const source of [androidHome, commonHome]) {
  match(source, /responses\["vehicle_home"\]\?\.takeIf \{ it\.ok \}/, 'Only successful production home responses project into shared UI');
  match(source, /responses\["ride_home"\]\?\.takeIf \{ it\.ok \}/, 'Only successful production ride responses project into shared UI');
}
match(commonHome, /todayMileageKm = if \(readOnlyPreview\) 18\.6 else ride\?\.number\("rideMileageDay"\) \?: home\?\.number\("rideMileageDay", "todayMile", "todayKm"\)/, 'Today mileage prefers ride_home real field outside UI-only preview');
match(commonHome, /monthMileageKm = if \(readOnlyPreview\) 186\.5 else home\?\.number\("rideMileageMonth", "monthMile", "monthKm"\)/, 'Month mileage prefers vehicle_home real field outside UI-only preview');
match(commonHome, /monthRideMinutes = if \(readOnlyPreview\) 426\.0 else home\?\.number\("ridingTimeMonthUnitMinute", "monthMinutes", "rideMinutes"\) \?: ride\?\.number\("ridingTimeMonthUnitMinute"\)/, 'Monthly duration preserves Android real field and fallback');
match(commonHome, /averageSpeed = if \(readOnlyPreview\) 26\.3 else home\?\.number\("avgVelocityMonth", "avgSpeed"\)/, 'Average speed prefers vehicle_home real field outside UI-only preview');
for (const [name, host] of [['Android', androidHome], ['common/iOS', commonHome]]) {
  for (const token of ['homeRideRequiredMonths(rideToday)', 'homeRideMonthResponseKey(month)', 'rideRecordList']) {
    wiringChecks++; assert.ok(host.includes(token), name + ' reads the exact months needed by dated slots: ' + token);
  }
  wiringChecks++; assert.doesNotMatch(host, /(?:optJSONArray\("mileages"\)|get\("mileages"\))/, name + ' does not attach undated readings to guessed calendar days');
}
match(androidHome, /todayKm = homeNumber\(ride, "rideMileageDay"\)/, 'Android daily production key retained');
match(androidHome, /monthMileageKm = homeNumber\(home, "rideMileageMonth"\)/, 'Android month production key retained');
match(androidHome, /monthRideMinutes = homeNumber\(home, "ridingTimeMonthUnitMinute"\)/, 'Android duration production key retained');
match(androidHome, /averageSpeed = homeNumber\(home, "avgVelocityMonth"\)/, 'Android speed production key retained');
const nativeRepository = await read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRepository.kt');
for (const token of ['homeRideRequiredMonths(LocalDate.now().toString())', 'callCaptured("ride_month", mapOf("month" to month)', 'homeRideMonthResponseKey(params.second.getValue("month"))', 'tickets[responseKey]', '(responseKey to stored)', 'id.startsWith("ride_month:")']) {
  wiringChecks++; assert.ok(nativeRepository.includes(token), 'Native month reads and caches keep request month identity: ' + token);
}
const sharedRepository = await read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppRepository.kt');
const sharedTransport = await read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppTransport.kt');
for (const token of ['homeRideRequiredMonths(today)', 'val key = homeRideMonthResponseKey(month)', 'val reply = request("ride_month"', 'requireCurrent(frame); guard();', 'frame.owner?.token', 'queryOverride["month"]']) {
  wiringChecks++; assert.ok(sharedRepository.includes(token), 'Common month reads preserve identity and requested month: ' + token);
}
const featureEndpoints = await read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureEndpoints.kt');
match(featureEndpoints, /e\("ride_month", "\/v1\.0\/app\/cfmotoserverapp\/myRideInfo", query = mapOf\("month" to "\{month_dot\}", "vinNo" to "\{vin\}"\)\)/, 'Common month route and explicit month/VIN query match Android');
const keys = xml => [...xml.matchAll(/<string name="([^"]+)"/g)].map(item => item[1]).sort();
const english = keys(en);
assert.ok(english.length >= 20, 'Shared status/readout/ride resources must be present');
assert.equal(new Set(english).size, english.length, 'Shared Home keys must be unique');
assert.deepEqual(english, keys(zh), 'Chinese and English shared Home keys must match');
for (const xml of [en, zh]) for (const [key, unit] of [['home_shared_unit_km', 'km'], ['home_shared_unit_kmh', 'km/h']]) {
  wiringChecks++; assert.ok(xml.includes('<string name="' + key + '">' + unit + '</string>'), 'Both languages preserve the ride unit ' + unit);
}
for (const key of new Set([...components.matchAll(/Res\.string\.(home_shared_\w+)/g)].map(item => item[1]))) {
  wiringChecks++; assert.ok(english.includes(key), 'Shared Home resource resolves in both languages: ' + key);
}
assert.ok(zh.includes('<string name="home_shared_average_speed_kmh">均速km/h</string>'));
assert.ok(zh.includes('<string name="home_shared_duration_hour">时长·H</string>'));
console.log('PASS shared Home Android + common/iOS host wiring: ' + wiringChecks + ' source assertions, ' + english.length + ' bilingual keys');

// Recording doubles cover page delegation only; they do not claim Compose rendering acceptance.
const generated = {
  'Composable.kt': ['package androidx.compose.runtime', '@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE)', 'annotation class Composable'].join('\n'),
  'Modifier.kt': ['package androidx.compose.ui', 'interface Modifier { companion object : Modifier }'].join('\n'),
  'RowScope.kt': ['package androidx.compose.foundation.layout', 'interface RowScope'].join('\n'),
  'LazyList.kt': ['package androidx.compose.foundation.lazy', 'interface LazyListScope', 'class LazyListState', 'fun rememberLazyListState() = LazyListState()'].join('\n'),
  'Snackbar.kt': ['package io.github.suqi8.coui.kmp.basic', 'class SnackbarHostState'].join('\n'),
  'CouiPage.kt': [
    'package io.github.lswlc33.zeehocoui.ui',
    'import androidx.compose.runtime.Composable',
    'import androidx.compose.ui.Modifier',
    'import androidx.compose.foundation.layout.RowScope',
    'import androidx.compose.foundation.lazy.LazyListScope',
    'import androidx.compose.foundation.lazy.LazyListState',
    'import io.github.suqi8.coui.kmp.basic.SnackbarHostState',
    'import io.github.lswlc33.zeehocoui.ui.home.HomePageChrome',
    'enum class CouiTopBarStyle { Small, Large }',
    'object LocalMediaRootWallpaper { var current = false }',
    'object HomeFallbackProbe {',
    '  var calls = 0; var chrome: HomePageChrome? = null; var content: (LazyListScope.() -> Unit)? = null',
    '  fun reset() { calls = 0; chrome = null; content = null }',
    '}',
    '@Composable fun CouiPage(title: String, modifier: Modifier, subtitle: String, onBack: (() -> Unit)?,',
    '  topBarStyle: CouiTopBarStyle, wide: Boolean, transparentBackground: Boolean, actions: @Composable RowScope.() -> Unit,',
    '  topBarBottomContent: @Composable () -> Unit, snackbarHostState: SnackbarHostState?,',
    '  bottomBar: @Composable () -> Unit, listState: LazyListState, refreshing: Boolean,',
    '  onRefresh: (() -> Unit)?, overlays: @Composable () -> Unit,',
    '  topBarContainer: @Composable (@Composable () -> Unit) -> Unit, content: LazyListScope.() -> Unit) {',
    '  HomeFallbackProbe.calls++',
    '  HomeFallbackProbe.chrome = HomePageChrome(title, modifier, subtitle, onBack, topBarStyle, wide, transparentBackground,',
    '    actions, topBarBottomContent, snackbarHostState, bottomBar, listState, refreshing, onRefresh, overlays, topBarContainer)',
    '  HomeFallbackProbe.content = content',
    '}',
  ].join('\n'),
};
// Execute the real native JSON adapter as well as the common calendar and format functions.
generated['NativeHomeRideProjection.kt'] = [
  'package io.github.lswlc33.zeehowebnext',
  'import org.json.JSONObject', 'import org.json.JSONArray',
  'import io.github.lswlc33.zeehocoui.ui.home.HomeRideDay',
  'import io.github.lswlc33.zeehocoui.ui.home.homeRideDays as sharedHomeRideDays',
  between(androidHome, '/** Only dated records can populate', '/** 车辆清单自带的车型文案'),
  'fun runNativeHomeRideProjectionContract() {',
  '  fun row(date: String, km: Any) = JSONObject().put("date", date).put("rideMileage", km)',
  '  val previous = JSONObject().put("rideRecordList", JSONArray().put(row("2032.2.29", "10")).put(row("2032.02.26", 0)))',
  '  val current = JSONObject().put("rideRecordList", JSONArray().put(row("2032-3-3", "20")).put(row("2032.3.1", "5")).put(row("2032-03-03", "8")).put(row("2032-03-02", "NaN")).put(row("2032-02-30", 900)).put(row("2032-03-04", 800)))',
  '  val days = homeRideDays(listOf(current, previous), "2032-03-03")',
  '  check(days.map { it.mileageKm } == listOf(0.0, null, null, 10.0, 5.0, null, 20.0)) { "Native JSON mapping preserves cross-month slots, zeroes, duplicate daily totals and malformed gaps" }',
  '  check(homeRideDays(listOf(JSONObject().put("mileages", JSONArray().put(999))), "2032-03-03").all { it.mileageKm == null }) { "Undated arrays must not manufacture dated observations" }',
  '  check(homeRideDays(listOf(previous, current), "2032-03-03") == days)',
  '  println("PASS native Home dated-record projection: cross-month, numeric strings, duplicate days, malformed/future dates and undated input")',
  '}',
].join('\n');
generated['CommonHomeRideRepository.kt'] = [
  'package io.github.lswlc33.zeehocoui.data',
  'import kotlinx.coroutines.*', 'import kotlinx.coroutines.flow.MutableStateFlow',
  'import kotlinx.coroutines.sync.Mutex', 'import kotlinx.coroutines.sync.withLock',
  'import kotlinx.serialization.json.*', 'import io.github.lswlc33.zeehocoui.ui.home.*',
  between(sharedTransport, 'public class AppRequest(', '/** No retry, redirect'),
  'data class AppReply(val ok:Boolean=false,val code:String="",val auth:Boolean=false,val receivedAt:Long=0,val marker:String="",val requestAt:Long=0,val live:Boolean=ok)',
  'data class AppState(val responses:Map<String,AppReply> = emptyMap())',
  'class AppFailure(val code:String):IllegalStateException(code)',
  'interface RetainedAccountSecureAppStore { suspend fun revokeVerifiedAccounts(accountIds:Set<String>) }',
  'data class ReviewAccount(val id:String="synthetic-owner",val token:String="synthetic-token",val userid:String="synthetic-id")',
  'data class ReviewVehicle(val vin:String="synthetic-vehicle")',
  'enum class AccountFailure { AuthExpired }',
  'data class ReviewState(val accounts:List<ReviewAccount> = listOf(ReviewAccount()),val responses:Map<String,AppReply> = emptyMap(),val accountFailures:Map<String,AccountFailure> = emptyMap())',
  'data class ReviewTicket(val ownerAccountId:String)',
  'fun fail(code:String):Nothing = error(code)',
  'fun encodePath(value:String) = value',
  'class HomeRideRepositoryReview(private val transport:AppTransport) {',
  '  private val mutex=Mutex()',
  '  val revoked=mutableSetOf<String>()',
  '  private val store:Any=object:RetainedAccountSecureAppStore { override suspend fun revokeVerifiedAccounts(accountIds:Set<String>) { revoked.addAll(accountIds) } }',
  '  private val mutableState=MutableStateFlow(ReviewState())',
  '  val state get()=mutableState',
  '  private val verifiedRoutes=mutableSetOf("synthetic-owner")',
  '  private val settingsRouteState=MutableStateFlow<Set<String>>(emptySet())',
  '  private val controls=mutableMapOf<String,Pair<ReviewTicket,Frame>>()',
  '  var refreshSequence=0L; private var homeRideSequence=0L',
  '  var identityEpoch=0L',
  '  private val platform=object { fun nowMillis()=0L }',
  '  private data class Frame(val epoch:Long,val owner:ReviewAccount?=ReviewAccount(),val account:ReviewAccount?=ReviewAccount(),val vehicle:ReviewVehicle?=ReviewVehicle())',
  '  private suspend fun ensureLoaded() {}',
  '  private fun frameLocked()=Frame(identityEpoch)',
  '  private fun requireCurrent(frame:Frame) { if(frame.epoch!=identityEpoch) fail("STALE_RESULT") }',
  between(sharedRepository, '    /** The Home host supplies its local date;', '    private suspend fun captureMediaFrame('),
  between(sharedRepository, '    private suspend fun request(', '    /** Shared settings owns its page coroutine;'),
  '}',
  'suspend fun runCommonHomeRideRepositoryContract() = coroutineScope {',
  '  val calls=mutableListOf<AppRequest>()',
  '  var mode="success"',
  '  var blocked:CompletableDeferred<Unit>?=null; var release:CompletableDeferred<Unit>?=null',
  '  val repo=HomeRideRepositoryReview(AppTransport { request ->',
  '    calls+=request',
  '    val captured=mode',
  '    if(captured=="late") { blocked!!.complete(Unit); release!!.await() }',
  '    AppReply(ok=captured!="failure",marker=captured+":"+request.query.getValue("month"))',
  '  })',
  '  repo.refreshHomeRideMonths("2032-03-03")',
  '  check(calls.map { it.query["month"] }.toSet()==setOf("2032.02","2032.03")) { "Common must request both months across the boundary" }',
  '  check(calls.all { it.path=="/v1.0/app/cfmotoserverapp/myRideInfo" && it.token=="synthetic-token" && it.query["vinNo"]=="synthetic-vehicle" }) { "Month route uses captured owner and vehicle" }',
  '  check(repo.state.value.responses[homeRideMonthResponseKey("2032-02")]?.marker=="success:2032.02")',
  '  check(repo.state.value.responses[homeRideMonthResponseKey("2032-03")]?.marker=="success:2032.03")',
  '  calls.clear(); repo.refreshHomeRideMonths("2032-03-07")',
  '  check(calls.size==1 && calls.single().query["month"]=="2032.03") { "No previous-month read once all seven dates fit this month" }',
  '  check(repo.state.value.responses.keys==setOf(homeRideMonthResponseKey("2032-03")))',
  '  mode="failure"; repo.refreshHomeRideMonths("2032-03-07")',
  '  check(repo.state.value.responses.values.single().ok==false) { "Failed month is not treated as measured zero or cached success" }',
  '  for(boundary in listOf("newer","identity","refresh")) {',
  '    mode="late"; blocked=CompletableDeferred(); release=CompletableDeferred()',
  '    val late=async { runCatching { repo.refreshHomeRideMonths("2032-03-07") } }',
  '    blocked.await(); mode="new"',
  '    when(boundary) { "identity" -> repo.identityEpoch++; "refresh" -> repo.refreshSequence++ }',
  '    repo.refreshHomeRideMonths("2032-03-07")',
  '    release.complete(Unit); check(late.await().isFailure) { "Older request must fail capture guard: "+boundary }',
  '    check(repo.state.value.responses.values.single().marker=="new:2032.03") { "Late month cannot replace current result: "+boundary }',
  '  }',
  '  val count=calls.size; repo.refreshHomeRideMonths("bad-date"); check(calls.size==count)',
  '  println("PASS common Home repository request methods: cross-month reads, route/owner, failure state, newer request, identity and refresh guards")',
  '}',
].join('\n');
generated['HomeRideCombinedContract.kt'] = [
  'package io.github.lswlc33.zeehocoui.ui.home.contract',
  'import io.github.lswlc33.zeehocoui.ui.home.HomeRideFormattingTest',
  'fun main() = kotlinx.coroutines.runBlocking {',
  '  io.github.lswlc33.zeehocoui.ui.home.main()',
  '  val instance = HomeRideFormattingTest()',
  '  val tests = HomeRideFormattingTest::class.java.declaredMethods.filter { it.getAnnotation(org.junit.Test::class.java) != null }.sortedBy { it.name }',
  '  check(tests.size == 7) { "All calendar/formatting behavior cases must run" }',
  '  tests.forEach { it.invoke(instance) }',
  '  println("PASS shared Home ride behavior: "+tests.size+" synthetic format/calendar/baseline test cases")',
  '  io.github.lswlc33.zeehowebnext.runNativeHomeRideProjectionContract()',
  '  io.github.lswlc33.zeehocoui.data.runCommonHomeRideRepositoryContract()',
  '}',
].join('\n');
const contract = compileKotlinOffline({
  sources: ['HomePageModel.kt', 'HomeSharedPage.kt'].map(file => path.join(root, common, file)).concat(
    path.join(root, 'test/CouiHomeSharedContract.kt'),
    path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureModels.kt'),
    path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/StartupTiming.kt'),
    path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureEndpoints.kt'),
    path.join(root, 'app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/home/HomeRideFormattingTest.kt')),
  extraClasspath: [cachedJar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20'), cachedJar('org.jetbrains.kotlin', 'kotlin-test-junit', '2.4.20'), cachedJar('junit', 'junit', '4.13.2'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm')],
  javaSources: jsonStubs,
  generated,
  mainClass: 'io.github.lswlc33.zeehocoui.ui.home.contract.HomeRideCombinedContractKt',
  prefix: 'coui-home-shared-',
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }