// Source contract for the app-settings entries; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-app-settings-entries-contract.mjs
import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/';

test('the account detail copy action uses a transparent button and keeps its account check', async () => {
  const sheet = await read(ui + 'ui/SharedCommonTopBar.kt');
  const from = sheet.indexOf('Res.string.secondary_coui_login_credential');
  const to = sheet.indexOf('Res.string.secondary_coui_copy_token', from);
  assert.ok(from >= 0 && to > from);
  const copy = sheet.slice(from, to);
  assert.ok(copy.includes('Color.Transparent') && copy.includes('materialBackdrop = false'));
  assert.ok(copy.includes('it.id == shown.id && it.token == shown.token'));
});

test('the app settings sheet no longer offers backup and migration', async () => {
  const [sheet, systemPage, route, routes] = await Promise.all([
    read(ui + 'ui/SharedCommonTopBar.kt'),
    read(ui + 'ui/AndroidSystemPage.kt'),
    read(ui + 'navigation/CouiRoute.kt'),
    read(ui + 'ui/SharedAndroidRoutes.kt'),
  ]);

  assert.ok(!sheet.includes('secondary_cm_title'), 'The settings sheet has no backup entry');
  assert.ok(!sheet.includes('state.error'),
    'The sheet never echoes the app-wide error it does not own');
  assert.ok(!sheet.includes('OperationNotice('),
    'The sheet reports failures through the shared snackbar feedback, not an inline banner');
  assert.ok(!sheet.includes('"recovery"'), 'The settings sheet never routes to the removed page');
  assert.ok(!systemPage.includes('AndroidSystemRecoveryPage'), 'The migration page is gone');
  assert.ok(!systemPage.includes('"recovery"'), 'No route branch still points at it');
  assert.ok(!route.includes('CouiRoute.Recovery'), 'The route declaration and registry drop it');
  assert.ok(!routes.includes('AppRoute.Recovery'), 'Route registration drops it');
});

test('iOS rendering is fixed to serial mode and exposes no user preference', async () => {
  const [entries, main] = await Promise.all([
    read(ui + 'ui/SharedNativeSettingsEntries.kt'),
    read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt'),
  ]);
  assert.doesNotMatch(entries, /ParallelRenderingPreference|LocalParallelRenderingPreference|ios_parallel_rendering/);
  assert.doesNotMatch(main, /PARALLEL_RENDERING_KEY|iosParallelRenderingPreference|LocalParallelRenderingPreference/);
  assert.match(main, /ComposeUIViewController\(configure = \{ parallelRendering = false \}\)/);
});

test('iOS rendering resources and legacy preference labels are removed', async () => {
  for (const locale of ['values', 'values-zh']) {
    const strings = await read('app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_ios.xml');
    assert.doesNotMatch(strings, /ios_parallel_rendering/);
  }
});
