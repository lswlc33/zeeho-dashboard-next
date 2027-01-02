// Source contract for the profile background card; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-profile-background-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';

test('the daily task schedule stays known for legacy random ranges', async () => {
  const binding = await read(ui + 'ProfileBackgroundBinding.kt');
  assert.ok(binding.includes('random == false || (range != null && range > 0)'),
    'Any positive random range keeps the schedule known, matching what the old app stored');
  assert.ok(!binding.includes('range in listOf(30, 60)'),
    'A whitelist of 30/60 would report the stored 15-minute range as unknown');
});

test('each background row reports only its verifiable fact', async () => {
  const [sections, zh] = await Promise.all([
    read(ui + 'ProfileSections.kt'),
    read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_profile_shared_sections.xml'),
  ]);
  assert.ok(zh.includes('<string name="profile_shared_guard">后台同步与保护</string>'),
    'The guard row is titled background sync & protection');
  assert.ok(zh.includes('<string name="profile_shared_notifications">通知管理</string>'),
    'The notification row names the notification management destination');
  assert.ok(sections.includes('profileGuardStatus(model)') && sections.includes('Res.string.profile_shared_root'),
    'The guard status reports ROOT, enabled or off only');
  assert.ok(sections.includes('profileTaskStatus(model)') && sections.includes('Res.string.profile_shared_closed'),
    'The daily-task status reports enabled or off only');
  assert.ok(sections.includes('profileNotificationStatus(model)') && sections.includes('Res.string.profile_shared_allowed'),
    'The notification status reports allowed or not allowed only');
  assert.ok(sections.includes('Res.string.profile_shared_protections, model.optimized, model.protectionTotal'),
    'The guard summary keeps the detectable-protection count');
});

test('the background guard row uses a well-formed shared icon', async () => {
  const sections = await read(ui + 'ProfileSections.kt');
  assert.ok(sections.includes('COUIIcons.Refresh, model.guard'),
    'The guard row draws a COUI vector');
  assert.ok(!sections.includes('ProfileBackgroundSync'),
    'The hand-written sync vector that rendered incorrectly is gone');
});
