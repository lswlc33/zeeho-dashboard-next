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
const [page, models, dashboard, en, zh, sharedHost, sections, sectionModels, host, sectionEn, sectionZh, updater, updateEn, updateZh] = await Promise.all([
  read(profileDir + '/ProfilePage.kt'),
  read(profileDir + '/ProfileModels.kt'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt'),
  read(resourceDir + '/values/strings_profile_shared.xml'),
  read(resourceDir + '/values-zh/strings_profile_shared.xml'),
  read(profileDir + '/DashboardPages.kt'),
  read(profileDir + '/ProfileSections.kt'),
  read(profileDir + '/ProfileSectionModels.kt'),
  read(profileDir + '/ProfileHost.kt'),
  read(resourceDir + '/values/strings_profile_shared_sections.xml'),
  read(resourceDir + '/values-zh/strings_profile_shared_sections.xml'),
  read(profileDir + '/ProfileUpdateCard.kt'),
  read(resourceDir + '/values/strings_profile_update.xml'),
  read(resourceDir + '/values-zh/strings_profile_update.xml'),
]);
const androidStart = dashboard.indexOf('internal fun CouiProfileContent(');
const androidEnd = dashboard.indexOf('\n@Composable', androidStart + 1);
assert.ok(androidStart >= 0 && androidEnd > androidStart);
const android = dashboard.slice(androidStart, androidEnd);
assert.ok(dashboard.includes('import io.github.lswlc33.zeehowebnext.HomeSurfaceCard as Card'), 'Android profile Card must retain the wallpaper surface adapter alias');
for (const source of [page, models, sections, sectionModels, host, updater]) {
  assert.match(source, /^package io\.github\.lswlc33\.zeehocoui\.profile/m);
  assert.doesNotMatch(source, /^import (?:android|java)\./m, 'Shared profile must remain platform neutral');
}
for (const slot of ['modifier', 'refreshing', 'onRefresh', 'bottomBar', 'actions', 'overlays', 'avatar',
  'notices', 'batteryContent', 'vehicleContent', 'backgroundContent', 'updateContent', 'batteryValues', 'cardSurface', 'pageHost']) {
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
for (const source of ['SharedProfilePage(', 'CouiBatteryHealthPair(repository, state)', 'ProfileVehicleModel(',
  'ProfileBackgroundModel(', 'CouiUpdateCard(checkOnly = readOnly)', 'CouiCommonTopBarActions(', 'CouiCommonTopBarSheets(',
  'CouiSocialSheet(', 'CouiAppSettingsSheet(', 'rememberCouiPullRefresh(profileBusy)', 'cardSurface = { cardModifier, cardContent -> Card(modifier = cardModifier) { cardContent() } }',
  'identity = listOf(state.currentAccountId, state.accountEpoch, state.vehicleEpoch)',
  'url = avatarUrl.takeUnless { readOnly }.orEmpty()', 'credentialSummary = account?.let { maskToken(it.token) }']) {
  assert.ok(android.includes(source), 'Android adapter lost production behavior: ' + source);
}
assert.ok(sharedHost.includes('SharedProfileHost('), 'The iOS/common host must use the complete shared profile');
assert.ok(host.includes('profileModelFromResponses('));
assert.ok(host.includes('credentialPresent = account?.token?.isNotBlank() == true'));
assert.ok(host.includes('credentialPresentLabel = stringResource(Res.string.profile_truth_credential_present)'));
assert.ok(host.includes('SharedProfilePage('));
assert.ok(host.includes('onAppSettings: () -> Unit = { onOpen("app_settings") }'),
  'Default APP settings action must open local application settings');
assert.ok(!host.includes('onAppSettings: () -> Unit = { onOpen("settings") }'),
  'APP settings must not open the vehicle settings route');
assert.doesNotMatch(host, /BatteryHealthSection|Capabilities/);
assert.doesNotMatch(page, /model\.user\?\.let/, 'Logged-out state must retain header, avatar, tasks and statistics');
for (const card of ['ProfileBatteryCard', 'ProfileVehicleCard', 'ProfileBackgroundCard', 'ProfileUpdateCard']) {
  assert.ok(page.includes(card + '('), 'Every original Android section has a complete shared default: ' + card);
  assert.ok((sections + updater).includes('fun ' + card + '('), 'Default visuals must be common source: ' + card);
}
for (const nativeCard of ['CouiVehiclePropertiesCard(', 'CouiProfileBackgroundCard(']) {
  assert.ok(!android.includes(nativeCard), 'Native adapter must use the common section: ' + nativeCard);
}
for (const route of ['battery_history', 'background', 'automation', 'notifications']) {
  assert.ok(sections.includes('onOpen("' + route + '")'), 'Keep the original entry action: ' + route);
}
assert.ok(android.includes('batteryValues = {'), 'Native battery pair belongs inside the common battery card');
assert.ok(!android.includes('batteryContent = {'), 'Native adapter must not replace the common battery wrapper');
assert.doesNotMatch(sections, /BatteryHealthSection|ios_capabilities/);
const trailingValue = sections.slice(sections.indexOf('internal fun ProfileTrailingValue('), sections.indexOf('internal fun ProfileBackgroundCard('));
assert.doesNotMatch(trailingValue, /BoxWithConstraints\s*\{/, 'Preference end actions are intrinsically measured; subcomposition crashes the real profile');
assert.ok(trailingValue.includes('LocalWindowInfo.current.containerSize.width.toDp()'));
assert.ok(trailingValue.includes('windowWidth.coerceAtLeast(240.dp) * 0.45f'));
for (const action of ['actions.check', 'actions.selectSource', 'actions.download', 'actions.cancel']) {
  assert.ok(updater.includes(action), 'Keep original updater action: ' + action);
}
assert.ok(updater.includes('ProfileUpdateSource.entries.forEach'), 'Keep original update source selector');
assert.ok(page.includes('ProfileUpdateOverlays('), 'Updater overlays must stay in page overlay scope');
const strings = xml => new Map([...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)]
  .map(match => [match[1], match[2]]));
const locales = [strings(en + sectionEn + updateEn), strings(zh + sectionZh + updateZh)];
assert.equal(strings(en).size, 35);
assert.equal(strings(updateEn).size, 20);
assert.equal(strings(sectionEn).size, 37);
assert.deepEqual([...locales[0].keys()].sort(), [...locales[1].keys()].sort());
for (const key of locales[0].keys()) {
  const formats = locales.map(locale => [...locale.get(key).matchAll(/%[1-9]\$[ds]/g)].map(match => match[0]).sort());
  assert.deepEqual(formats[0], formats[1], 'Bilingual argument mismatch: ' + key);
}
for (const [, key] of (page + sections + host + updater).matchAll(/Res\.string\.(profile_shared_\w+)/g)) {
  assert.ok(locales[0].has(key), 'Missing profile resource: ' + key);
}
const contract = compileKotlinOffline({
  sources: [path.join(root, profileDir, 'ProfileModels.kt'), path.join(root, profileDir, 'ProfileSectionModels.kt'), path.join(root, 'test/CouiProfileSharedContract.kt')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileSharedContractKt',
  prefix: 'coui-profile-shared-',
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
console.log('PASS complete Android profile hierarchy, default entry visuals, shared native sections, updater overlays and bilingual resource keys');
