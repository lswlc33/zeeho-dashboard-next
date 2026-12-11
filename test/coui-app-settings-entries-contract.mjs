// Source contract for the app-settings entries; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-app-settings-entries-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/';

test('the app settings sheet no longer offers backup and migration', async () => {
  const [sheet, systemPage, route, routes] = await Promise.all([
    read(ui + 'ui/SharedCommonTopBar.kt'),
    read(ui + 'ui/AndroidSystemPage.kt'),
    read(ui + 'navigation/CouiRoute.kt'),
    read(ui + 'ui/SharedAndroidRoutes.kt'),
  ]);

  assert.ok(!sheet.includes('secondary_cm_title'), 'The settings sheet has no backup entry');
  assert.ok(!sheet.includes('task.error.ifBlank { state.error }'),
    'The sheet no longer echoes the app-wide error it does not own');
  assert.ok(sheet.includes('OperationNotice(task.error)'),
    'The sheet reports only failures of the actions taken in it');
  assert.ok(!sheet.includes('"recovery"'), 'The settings sheet never routes to the removed page');
  assert.ok(!systemPage.includes('AndroidSystemRecoveryPage'), 'The migration page is gone');
  assert.ok(!systemPage.includes('"recovery"'), 'No route branch still points at it');
  assert.ok(!route.includes('CouiRoute.Recovery'), 'The route declaration and registry drop it');
  assert.ok(!routes.includes('AppRoute.Recovery'), 'Route registration drops it');
});
