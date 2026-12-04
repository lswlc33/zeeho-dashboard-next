// Shared profile extraction contracts: production display model + adapter/entry/resource wiring.
// This does not claim device rendering, native lifecycle or account/vendor acceptance.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const profileDir = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui';
const resourceDir = 'app-shell/composeApp/src/commonMain/composeResources';
const read = relative => readFile(path.join(root, relative), 'utf8');
const [page, models, dashboard, en, zh, sharedHost] = await Promise.all([
  read(profileDir + '/ProfilePage.kt'),
  read(profileDir + '/ProfileModels.kt'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt'),
  read(resourceDir + '/values/strings_profile_shared.xml'),
  read(resourceDir + '/values-zh/strings_profile_shared.xml'),
  read(profileDir + '/DashboardPages.kt'),
]);
const androidStart = dashboard.indexOf('internal fun CouiProfileContent(');
const androidEnd = dashboard.indexOf('\n@Composable', androidStart + 1);
assert.ok(androidStart >= 0 && androidEnd > androidStart);
const android = dashboard.slice(androidStart, androidEnd);
assert.ok(dashboard.includes('import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card'), 'Android profile Card must retain the wallpaper surface adapter alias');
for (const source of [page, models]) {
  assert.match(source, /^package io\.github\.lswlc33\.zeehocoui\.profile/m);
  assert.doesNotMatch(source, /^import (?:android|java)\./m, 'Shared profile must remain platform neutral');
}
for (const slot of ['modifier', 'refreshing', 'onRefresh', 'bottomBar', 'actions', 'overlays', 'avatar',
  'notices', 'batteryContent', 'vehicleContent', 'backgroundContent', 'updateContent', 'cardSurface', 'pageHost']) {
  assert.match(page, new RegExp('\\b' + slot + ': '), 'Missing public profile slot: ' + slot);
}
const items = [...page.matchAll(/item\("([^"]+)"\)/g)].map(match => match[1]);
assert.deepEqual(items, ['profile_notices', 'user_card', 'ride_analyse', 'battery_card', 'vehicle_props',
  'background_card', 'login_card', 'app_update'], 'Keep the mature Android card hierarchy');
for (const card of ['ProfileUserCard', 'ProfileRideCard', 'ProfileAccountsCard']) {
  assert.match(page, new RegExp('private fun ' + card + '\\('), 'Real profile card content must be common');
  assert.doesNotMatch(android, new RegExp(card + '\\('), 'Android must delegate shared card content');
}
assert.equal((page.match(/host\(content\)/g) || []).length, 1, 'Compose the selected page host once');
for (const route of ['tasks', 'mall', 'ride', 'cache', 'logs']) {
  assert.ok(page.includes('onOpen("' + route + '")'), 'Missing shared route: ' + route);
}
for (const kind of ['integral', 'signin', 'green', 'posts', 'follows', 'fans']) {
  assert.ok(page.includes('"' + kind + '"'), 'Missing profile statistic: ' + kind);
}
assert.match(page, /ProfileActionButton\(stringResource\(Res\.string\.profile_shared_settings\), true, onAppSettings\)/,
  'Local settings must remain reachable on a fresh install');
assert.match(page, /onRefresh = onRefresh\.takeUnless \{ model\.readOnly \}/);
for (const source of ['SharedProfilePage(', 'CouiBatteryHealthPair(repository, state)', 'CouiVehiclePropertiesCard(vehicle, home)',
  'CouiProfileBackgroundCard(', 'CouiUpdateCard(checkOnly = readOnly)', 'CouiCommonTopBarActions(', 'CouiCommonTopBarSheets(',
  'CouiSocialSheet(', 'CouiAppSettingsSheet(', 'rememberCouiPullRefresh(profileBusy)', 'cardSurface = { cardModifier, cardContent -> Card(modifier = cardModifier) { cardContent() } }',
  'identity = listOf(state.currentAccountId, state.accountEpoch, state.vehicleEpoch)',
  'url = avatarUrl.takeUnless { readOnly }.orEmpty()', 'credentialSummary = account?.let { maskToken(it.token) }']) {
  assert.ok(android.includes(source), 'Android adapter lost production behavior: ' + source);
}
const sharedStart = sharedHost.indexOf('    val profile = profileModelFromResponses(state, accountName)');
const sharedEnd = sharedHost.indexOf('\n@Composable', sharedStart + 1);
assert.ok(sharedStart >= 0);
const sharedAdapter = sharedHost.slice(sharedStart, sharedEnd > sharedStart ? sharedEnd : undefined);
for (const behavior of ['SharedProfilePage(', 'bottomBar = navigation', 'onAppSettings = { onOpen(AppRoute.Settings) }',
  'BatteryHealthSection(BatteryAnalysis(), localAnalysisAvailable = false)', 'backgroundContent = {', 'else -> AppRoute.Capabilities']) {
  assert.ok(sharedAdapter.includes(behavior), 'Shared/iOS adapter lost platform capability boundary: ' + behavior);
}
const strings = xml => new Map([...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)]
  .map(match => [match[1], match[2]]));
const locales = [strings(en), strings(zh)];
assert.equal(locales[0].size, 33);
assert.deepEqual([...locales[0].keys()].sort(), [...locales[1].keys()].sort());
for (const key of locales[0].keys()) {
  const formats = locales.map(locale => [...locale.get(key).matchAll(/%[1-9]\$[ds]/g)].map(match => match[0]).sort());
  assert.deepEqual(formats[0], formats[1], 'Bilingual argument mismatch: ' + key);
}
for (const [, key] of page.matchAll(/Res\.string\.(profile_shared_\w+)/g)) {
  assert.ok(locales[0].has(key), 'Missing profile resource: ' + key);
}
const contract = compileKotlinOffline({
  sources: [path.join(root, profileDir, 'ProfileModels.kt'), path.join(root, 'test/CouiProfileSharedContract.kt')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileSharedContractKt',
  prefix: 'coui-profile-shared-',
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
console.log('PASS shared profile card hierarchy, all entry/host slots, Android adapters and 33 bilingual resource keys');
