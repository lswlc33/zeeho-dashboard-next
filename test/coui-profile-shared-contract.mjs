// Shared profile contract: common UI, current host injection, and offline model behavior.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const profileDir = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui';
const resourceDir = 'app-shell/composeApp/src/commonMain/composeResources';
const read = relative => readFile(path.join(root, relative), 'utf8');
const [page, models, sections, sectionModels, host, updater, main, port, en, zh, sectionEn, sectionZh, updateEn, updateZh] = await Promise.all([
  read(profileDir + '/ProfilePage.kt'), read(profileDir + '/ProfileModels.kt'), read(profileDir + '/ProfileSections.kt'), read(profileDir + '/ProfileSectionModels.kt'),
  read(profileDir + '/ProfileHost.kt'), read(profileDir + '/ProfileUpdateCard.kt'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMainActivity.kt'), read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidProfileHostPort.kt'),
  read(resourceDir + '/values/strings_profile_shared.xml'), read(resourceDir + '/values-zh/strings_profile_shared.xml'),
  read(resourceDir + '/values/strings_profile_shared_sections.xml'), read(resourceDir + '/values-zh/strings_profile_shared_sections.xml'),
  read(resourceDir + '/values/strings_profile_update.xml'), read(resourceDir + '/values-zh/strings_profile_update.xml'),]);
for (const source of [page, models, sections, sectionModels, host, updater]) {
  assert.match(source, /^package io\.github\.lswlc33\.zeehocoui\.profile/m);
  assert.doesNotMatch(source, /^import (?:android|java)\./m, 'Shared profile remains platform neutral'); }
for (const slot of ['modifier', 'refreshing', 'onRefresh', 'bottomBar', 'actions', 'overlays', 'avatar', 'notices', 'batteryContent', 'vehicleContent', 'backgroundContent', 'updateContent', 'batteryValues', 'cardSurface', 'pageHost']) assert.match(page, new RegExp('\\b' + slot + ': '));
const items = [...page.matchAll(/item\("([^"]+)"\)/g)].map(match => match[1]);
assert.deepEqual(items, ['profile_notices', 'user_card', 'ride_analyse', 'battery_card', 'vehicle_props', 'background_card', 'login_card', 'app_update']);
for (const card of ['ProfileUserCard', 'ProfileRideCard', 'ProfileAccountsCard']) assert.match(page, new RegExp('private fun ' + card + '\\('));
assert.equal((page.match(/host\(content\)/g) || []).length, 1);
for (const route of ['tasks', 'mall', 'ride', 'cache', 'logs', 'battery_history', 'background', 'automation', 'notifications']) assert.ok((page + sections).includes('onOpen("' + route + '")'), 'Missing shared route: ' + route);
assert.match(page, /ProfileActionButton\(stringResource\(Res\.string\.profile_shared_settings\), true, onAppSettings\)/);
assert.match(page, /val refreshAction = onRefresh\.takeUnless \{ model\.readOnly \}/);
assert.match(page, /onRefresh = if \(refreshAction == null\) null else pullRefresh/);
assert.ok(host.includes('SharedProfileHost(') && host.includes('SharedProfilePage('));
assert.ok(main.includes('rememberAndroidProfileHostPort(runtime.repository)') && main.includes('LocalProfileHostPort provides profile'));
assert.ok(port.includes('ProfileHostPort') && port.includes('ProfileUpdateSource'));
for (const action of ['actions.check', 'actions.selectSource', 'actions.download', 'actions.cancel']) assert.ok(updater.includes(action));
assert.ok(updater.includes('ProfileUpdateSource.entries.forEach') && page.includes('ProfileUpdateOverlays('));
assert.match(updater, /else if \(model\.phase == ProfileUpdatePhase\.LATEST\) Res\.string\.profile_update_cuu_latest/);
assert.doesNotMatch(updater, /model\.phase == ProfileUpdatePhase\.LATEST -> stringResource/);
assert.doesNotMatch(updater, /inlineFallback/);
assert.match(updater, /ButtonDefaults\.buttonColors\(\), materialBackdrop = false/);
const strings = xml => new Map([...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)].map(match => [match[1], match[2]]));
const locales = [strings(en + sectionEn + updateEn), strings(zh + sectionZh + updateZh)];
assert.deepEqual([...locales[0].keys()].sort(), [...locales[1].keys()].sort());
for (const key of locales[0].keys()) assert.deepEqual([...locales[0].get(key).matchAll(/%[1-9]\$[ds]/g)].map(x => x[0]).sort(), [...locales[1].get(key).matchAll(/%[1-9]\$[ds]/g)].map(x => x[0]).sort(), key);
for (const [, key] of (page + sections + host + updater).matchAll(/Res\.string\.(profile_shared_\w+)/g)) assert.ok(locales[0].has(key), 'Missing profile resource: ' + key);
const contract = compileKotlinOffline({ sources: [path.join(root, profileDir, 'ProfileModels.kt'), path.join(root, profileDir, 'ProfileSectionModels.kt'), path.join(root, 'test/CouiProfileSharedContract.kt')], mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileSharedContractKt', prefix: 'coui-profile-shared-' });
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
console.log('PASS shared profile hierarchy, host injection, bilingual resources and offline model contract');