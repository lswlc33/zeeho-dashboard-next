// Production Kotlin behavior + static host wiring. No Gradle, network or device acceptance.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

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
match(components, /model\.validSoc\?\.let \{ soc ->[\s\S]*?LinearProgressIndicator/, 'Missing SOC must not render a fabricated zero progress');
match(components, /enabled = model\.canInteract && onPrimaryMetricClick != null/, 'Primary metric respects active/busy/read-only policy');
match(components, /combinedClickable\(enabled = action\.enabled, onClick = action\.onClick, onLongClick = action\.onLongClick\)/, 'Short/long press keep independent host callbacks');
match(components, /rideDays\.filter \{ it\.mileageKm\.isFinite\(\) && it\.mileageKm >= 0 \}\.takeLast\(7\)/, 'Ride trend rejects malformed samples and keeps the recent seven');
assert.doesNotMatch(components, /coerceIn\(0\.08f, 1f\)/, 'Zero-mileage days must remain zero-height');
match(components, /day\.mileageKm > 0\.0/, 'Ride trend draws a bar only for positive mileage');
match(androidHome, /mapNotNull \{[\s\S]*?it\.isFinite\(\) && it >= 0[\s\S]*?takeLast\(7\)/, 'Android filters invalid daily mileage before selecting the recent seven');
for (const field of ['todayMileageKm', 'monthMileageKm', 'monthRideMinutes', 'averageSpeed']) {
  match(components, new RegExp('model\\.' + field + '\\b'), 'Ride card renders production ' + field);
}
const rideCard = between(components, 'fun HomeRideStatisticsCard(', 'private fun HomeRideTile(');
for (const [field, unit] of [['todayMileageKm', 'home_shared_unit_km'], ['monthMileageKm', 'home_shared_unit_km'], ['averageSpeed', 'home_shared_unit_kmh']]) {
  wiringChecks++; assert.ok(rideCard.includes('homeSharedNumber(model.' + field + '), Modifier.weight(1f), unit = stringResource(Res.string.' + unit + ')'), 'Ride measurement keeps its explicit localized unit: ' + field);
}
const rideTile = between(components, 'private fun HomeRideTile(', 'private fun homeSharedNumber(');
wiringChecks++; assert.ok(rideTile.includes(String.raw`Text(if (unit.isNullOrBlank()) label else if (unit.length >= 4) "$label\n$unit" else "$label · $unit"`), 'Ride units stay in the small label with Android compact wrapping');
match(components, /if \(value == null \|\| !value\.isFinite\(\)\) return "—"/, 'Missing or invalid ride numbers remain unknown beside their unit label');
const hero = between(androidHome, 'HomeDashboardSections(', 'mapPreview = if (locationVisibility.shown');
match(hero, /model = geometryDashboard, actions = geometryActions/, 'Android Geometry Home uses the same production section tree');
match(sections, /HomeVehicleHeroCard\(model\.vehicle/, 'Shared section hero delegates to the original common hero');
match(androidHome, /CouiHomeLayoutPolicy\.hero\(frontReading != null \|\| rearReading != null, LocalDensity\.current\.fontScale\)/, 'Original responsive/tire layout remains');
for (const token of ['CouiVehicleArtStage(', 'VehicleArtBitmap(', 'HomeOriginalVehicleArtwork(', 'LocalHomeVehicleViewerSession.current', 'active = active']) {
  wiringChecks++; assert.ok(hero.includes(token), 'Android platform media slot retains ' + token);
}
match(sections, /model\.frontTire\?\.let[\s\S]*?Alignment\.BottomStart[\s\S]*?model\.rearTire\?\.let[\s\S]*?Alignment\.BottomEnd/, 'Original front/rear tire positions stay in the shared hero');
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
match(commonHome, /if \(readOnlyPreview \|\| busy\) return[\s\S]*?val capture = vehicleModel[\s\S]*?val identity = capture\.identity \?: return[\s\S]*?repository\.prepareControl\(action\)/, 'Common/iOS controls prepare a captured review ticket only for a real active identity');
match(commonHome, /current\.currentAccountId == identity\.accountId[\s\S]*?current\.selectedVehicleAccountId == identity\.vehicleOwnerAccountId[\s\S]*?current\.selectedVin == identity\.vin[\s\S]*?current\.accountEpoch == capture\.accountEpoch && current\.vehicleEpoch == capture\.vehicleEpoch/, 'Common/iOS discards tickets after account, owner, VIN or either epoch changes');
match(commonHome, /repository\.confirmControl\(ticket\.id\)/, 'Common/iOS confirmation remains explicit');
match(commonHome, /LaunchedEffect\(state\.accountEpoch, state\.vehicleEpoch\) \{ control = null; vehiclePicker = false \}/, 'Common/iOS clears captured controls on either epoch');
match(commonHome, /HomeDashboardSections\(dashboard, dashboardActions\)/, 'Common/iOS renders the full shared Home section tree');
match(sections, /HomeRideStatisticsCard\(model\.vehicle/, 'Shared section tree renders its ride snapshot with the original shared card');
for (const name of ['HomeDashboardChargingCard(', 'HomeDashboardLocationCard(', 'HomeDashboardFooter(']) {
  wiringChecks++; assert.ok(sections.includes(name), 'Actual shared section tree renders: ' + name);
}
match(androidHome, /mapPreview = if \(visibility\.shown && latLng != null\)/, 'Android injects real map tiles only after location is shown');
match(androidHome, /surface = \{ cardModifier, click, content -> HomeCardBox\(cardModifier, click, content\) \}/, 'Android keeps wallpaper-aware card surfaces');
match(androidHome, /previewBackground = \{ it\.homeSurfaceBackground/, 'Android map preview keeps its original wallpaper material');
match(sections, /if \(model\.vehicle\.locationVisible && mapPreview != null\) mapPreview\(\)/, 'Shared hidden location does not invoke a platform map');
for (const source of [androidHome, commonHome]) {
  match(source, /responses\["vehicle_home"\]\?\.takeIf \{ it\.ok \}/, 'Only successful production home responses project into shared UI');
  match(source, /responses\["ride_home"\]\?\.takeIf \{ it\.ok \}/, 'Only successful production ride responses project into shared UI');
}
match(commonHome, /todayMileageKm = if \(readOnlyPreview\) 18\.6 else ride\?\.number\("rideMileageDay"\) \?: home\?\.number\("rideMileageDay", "todayMile", "todayKm"\)/, 'Today mileage prefers ride_home real field outside UI-only preview');
match(commonHome, /monthMileageKm = if \(readOnlyPreview\) 186\.5 else home\?\.number\("rideMileageMonth", "monthMile", "monthKm"\)/, 'Month mileage prefers vehicle_home real field outside UI-only preview');
match(commonHome, /monthRideMinutes = if \(readOnlyPreview\) 426\.0 else home\?\.number\("ridingTimeMonthUnitMinute", "monthMinutes", "rideMinutes"\) \?: ride\?\.number\("ridingTimeMonthUnitMinute"\)/, 'Monthly duration preserves Android real field and fallback');
match(commonHome, /averageSpeed = if \(readOnlyPreview\) 26\.3 else home\?\.number\("avgVelocityMonth", "avgSpeed"\)/, 'Average speed prefers vehicle_home real field outside UI-only preview');
match(commonHome, /rideDays = if \(readOnlyPreview\)[\s\S]*?ride\?\.get\("mileages"\)[\s\S]*?toDoubleOrNull\(\)[\s\S]*?it\.isFinite\(\) && it >= 0[\s\S]*?takeLast\(7\)/, 'Trend uses real ride_home mileages array with numeric validation');
match(androidHome, /todayKm = homeNumber\(ride, "rideMileageDay"\)/, 'Android daily production key retained');
match(androidHome, /monthMileageKm = homeNumber\(home, "rideMileageMonth"\)/, 'Android month production key retained');
match(androidHome, /monthRideMinutes = homeNumber\(home, "ridingTimeMonthUnitMinute"\)/, 'Android duration production key retained');
match(androidHome, /averageSpeed = homeNumber\(home, "avgVelocityMonth"\)/, 'Android speed production key retained');
match(androidHome, /optJSONArray\("mileages"\)/, 'Android trend production key retained');
match(androidHome, /it\.isFinite\(\) && it >= 0[\s\S]*?takeLast\(7\)/, 'Android filters invalid daily mileage before selecting the recent seven');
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
    'object HomeFallbackProbe {',
    '  var calls = 0; var chrome: HomePageChrome? = null; var content: (LazyListScope.() -> Unit)? = null',
    '  fun reset() { calls = 0; chrome = null; content = null }',
    '}',
    '@Composable fun CouiPage(title: String, modifier: Modifier, subtitle: String, onBack: (() -> Unit)?,',
    '  topBarStyle: CouiTopBarStyle, wide: Boolean, actions: @Composable RowScope.() -> Unit,',
    '  topBarBottomContent: @Composable () -> Unit, snackbarHostState: SnackbarHostState?,',
    '  bottomBar: @Composable () -> Unit, listState: LazyListState, refreshing: Boolean,',
    '  onRefresh: (() -> Unit)?, overlays: @Composable () -> Unit,',
    '  topBarContainer: @Composable (@Composable () -> Unit) -> Unit, content: LazyListScope.() -> Unit) {',
    '  HomeFallbackProbe.calls++',
    '  HomeFallbackProbe.chrome = HomePageChrome(title, modifier, subtitle, onBack, topBarStyle, wide, false,',
    '    actions, topBarBottomContent, snackbarHostState, bottomBar, listState, refreshing, onRefresh, overlays, topBarContainer)',
    '  HomeFallbackProbe.content = content',
    '}',
  ].join('\n'),
};
const contract = compileKotlinOffline({
  sources: ['HomePageModel.kt', 'HomeSharedPage.kt'].map(file => path.join(root, common, file)).concat(path.join(root, 'test/CouiHomeSharedContract.kt')),
  generated,
  mainClass: 'io.github.lswlc33.zeehocoui.ui.home.CouiHomeSharedContractKt',
  prefix: 'coui-home-shared-',
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
