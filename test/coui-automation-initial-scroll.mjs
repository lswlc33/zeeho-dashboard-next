// Source contract for AutomationSettingsPage's initial scroll only; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-automation-initial-scroll.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const scrollTest = 'app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/AutomationSettingsScrollTest.kt';

test('automation entry and identity start at top without resetting in-page interaction', async () => {
  const [page, utility, systemPage, couiPage, model, policyTest] = await Promise.all([
    read(ui + 'AutomationSettingsPage.kt'),
    read(ui + 'AndroidSystemUtilityPages.kt'),
    read(ui + 'AndroidSystemPage.kt'),
    read(ui + 'CouiPage.kt'),
    read(ui + 'AutomationSettingsModel.kt'),
    read(scrollTest),
  ]);

  assert.ok(utility.includes('if (route == "automation")') && utility.includes('AutomationSettingsPage(state, onBack, onOpen, modifier)'),
    'Keep the automation route isolated from the other shared utility pages');
  assert.ok(systemPage.includes('key(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch)'),
    'The outer page subtree remains identity-scoped');
  assert.ok(page.includes('remember(port, identity, accountIds) {'),
    'The page model and its list state restart when host identity or account membership changes');
  assert.ok(page.includes('val listState = remember(model) { LazyListState() }'),
    'Use an entry-local, non-saveable list state instead of restored/shared route scroll');
  assert.ok(page.includes('val initialScrollPolicy = remember(model) { AutomationSettingsInitialScrollPolicy() }'),
    'A new page model receives a fresh one-shot initial scroll policy');
  assert.ok(page.includes('LaunchedEffect(model, data != null) {') &&
      page.includes('if (initialScrollPolicy.shouldScrollToTop(data != null)) listState.scrollToItem(0)'),
    'Scroll to item zero only after the first settings snapshot is available');
  assert.ok(page.includes('listState = listState,'), 'Pass the entry-local list state into CouiPage');
  assert.ok(couiPage.includes('item(key = "coui_page_tail")'),
    'Account for the stable tail key that can otherwise stay anchored as sections load');
  assert.ok(!page.includes('rememberSaveable') && !page.includes('FocusRequester') &&
      !page.includes('requestFocus') && !page.includes('LocalWindowInfo'),
    'Do not restore scroll state or tie initial position to window focus');

  assert.ok(policyTest.includes('resetsAfterTheFirstSnapshotButNotLaterRefreshes') &&
      policyTest.includes('aFreshEntryOrIdentityGetsItsOwnInitialReset'),
    'Keep pure commonTest coverage for the first snapshot and fresh page identity');

  assert.ok(page.includes('model.dirty || model.pendingReadback != null'),
    'Keep unsaved draft and pending readback leave confirmation');
  assert.ok(page.includes('ChipTabRow(tabs = state.accounts.map') &&
      page.includes('model.saveKey(AutomationSettingKey.global(key), revision)') &&
      page.includes('model.saveKey(AutomationSettingKey.account(accountId, key), revision)'),
    'Apply global and account edits through per-setting immediate saves');
  assert.ok(!page.includes('LoadingButton') && !page.includes('automation_save_all') &&
      !page.includes('item("automation_save")') && !page.includes('onClick = { confirmation = "save" }') &&
      !page.includes('"save" -> scope.launch'),
    'Remove the save-all button and explicit save confirmation flow');
  const saveKeyStart = model.indexOf('suspend fun saveKey(');
  const saveKeyEnd = model.indexOf('suspend fun retryKeyReadbacks()');
  const saveKey = model.slice(saveKeyStart, saveKeyEnd);
  assert.ok(saveKey.includes('port.perform("automation.save", identity, submitted)') && saveKey.includes('verifyKey(key, submitted, revision)'),
    'Immediate save performs one identity-guarded write and key readback');
  assert.equal(saveKey.split('port.perform(').length - 1, 1,
    'Each immediate setting save performs one host write');
  const keyReadback = model.slice(model.indexOf('suspend fun retryKeyReadbacks()'), model.indexOf('suspend fun reload('));
  assert.ok(!keyReadback.includes('port.perform('), 'Readback retry does not repeat an unconfirmed write');
});
