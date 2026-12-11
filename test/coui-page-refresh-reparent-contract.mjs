// Source contract for the page list / pull-to-refresh container; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-page-refresh-reparent-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';

test('a page keeps one list composition when its refresh container comes and goes', async () => {
  const [couiPage, settingsPort] = await Promise.all([
    read(ui + 'CouiPage.kt'),
    read(ui + 'VehicleSettingsPortPage.kt'),
  ]);

  // The list is movable content with every varying value as a parameter, so switching between the
  // plain box and the pull-to-refresh container moves the same nodes instead of rebuilding them
  // on top of a reused LazyListState.
  assert.ok(couiPage.includes('movableContentOf<CouiPageContentScope, LazyListState, LazyListScope.() -> Unit, Dp>'),
    'CouiPage must keep the page list as movable content across the two refresh containers');
  assert.ok(!couiPage.includes('val listContent: @Composable () -> Unit = {'),
    'The page list must not be an inline lambda rebuilt for each container branch');
  assert.ok(couiPage.includes('val tailHeight = 24.dp + bottomClearance'),
    'The tail spacer height is a parameter of the moved content, not captured state');
  assert.equal(couiPage.split('listContent(scope, listState, content, tailHeight)').length - 1, 2,
    'Both refresh branches invoke the same moved content');

  // A refresh handler that turns null on focus/pager changes re-parents the list at runtime.
  assert.ok(!settingsPort.includes('onRefresh = if (!active) null else pullRefresh'),
    'The vehicle settings page must not withdraw the refresh handler on focus changes');
  assert.ok(settingsPort.includes('onRefresh = pullRefresh,'),
    'The vehicle settings page keeps a stable refresh handler');
  assert.ok(settingsPort.includes('if (active && pending == null'),
    'The refresh gesture stays gated on the active page session inside the trigger');
});
