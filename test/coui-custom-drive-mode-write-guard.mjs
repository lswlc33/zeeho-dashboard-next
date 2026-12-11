// Source contract: custom driving-mode writes may only ever carry real vehicle readings.
// Run from the repository root: node --test test/coui-custom-drive-mode-write-guard.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const resources = 'app-shell/composeApp/src/commonMain/composeResources/';

const page = await read(ui + 'CustomDriveModePage.kt');

function region(start, end) {
  const first = page.indexOf(start);
  const last = page.indexOf(end, first + start.length);
  assert.ok(first >= 0 && last > first, 'Missing exact source region: ' + start);
  return page.slice(first, last);
}

test('a failed mode read never exposes writable sample rows', () => {
  const display = region('val displayModes: List<DrivingModeItem>', 'val displaySpeeds');
  // Sample values exist for the first-run preview only; a real vehicle page renders exactly the
  // rows the vehicle returned, so a failed read leaves nothing to switch or save.
  assert.ok(display.includes('if (isPreview) CustomDriveModePolicy.sampleModes() else snapshot?.modes.orEmpty()'),
    'Writable rows come from the vehicle read, not from sample data');
  assert.ok(!display.includes('snapshot!!.modes'), 'The mode list no longer force-unwraps the snapshot');
  assert.ok(!/else\s*\{\s*CustomDriveModePolicy\.sampleModes\(\)/m.test(display),
    'No non-preview branch may fall back to sample modes');
});

test('a failed mode read is explained instead of rendering fake rows', () => {
  assert.ok(page.includes('snapshot?.modes?.isEmpty() == true'),
    'The empty mode table is detected outside the preview');
  assert.ok(page.includes('CdmInfoBanner(text = stringResource(Res.string.cdm_mode_unavailable))'),
    'The unavailable banner explains why no rows are writable');
  assert.ok(page.includes('if (!isPreview && snapshot == null) item(key = "modes-loading") { LoadingPlaceholder(height = 240.dp) }'),
    'The loading state replaces the rows instead of showing sample values');
});

test('the mode detail page refuses to save parameters the vehicle never sent', () => {
  const route = page.slice(page.indexOf('internal fun CustomDriveModeDetailRoutePage('));
  assert.ok(route.length > 0, 'Missing the standalone custom mode detail page');
  assert.ok(route.includes('val loadedItem = remember(snapshot, targetMode) { snapshot?.modes?.firstOrNull { it.mode == targetMode } }'),
    'The detail item is looked up in the real mode list');
  assert.ok(route.includes('val modeUnavailable = !isPreview && snapshot != null && loadedItem == null'),
    'A missing mode row is treated as unavailable rather than filled in');
  assert.ok(route.includes('readOnly = readOnly || modeUnavailable'),
    'Unavailable mode data is read-only');
  assert.ok(route.includes('readOnlyNotice = if (modeUnavailable) stringResource(Res.string.cdm_mode_unavailable) else null'),
    'The detail page says the parameters are missing instead of reusing the preview wording');
  assert.ok(route.includes('if (writing || readOnly || modeUnavailable) return@CdmDetailScreen'),
    'The save path re-checks unavailability next to the write');
  assert.ok(!route.includes('loadedItem\n            ?: CustomDriveModePolicy.sampleModes()'),
    'The detail item is never fabricated for a real vehicle');

  const detail = region('private fun CdmDetailScreen(', 'private fun CdmPowerCurveEditor');
  assert.ok(detail.includes('enabled = !readOnly && !writing,'),
    'The save button stays disabled while the mode data is unavailable');
});

test('both locales carry the unavailable wording', async () => {
  for (const locale of ['values', 'values-zh']) {
    const text = await read(resources + locale + '/strings_custom_drive_mode.xml');
    assert.ok(/<string name="cdm_mode_unavailable">[^<]+<\/string>/.test(text),
      locale + ' defines cdm_mode_unavailable');
  }
});
