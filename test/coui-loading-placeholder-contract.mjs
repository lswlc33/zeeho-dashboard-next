// Source contract for loading placeholders; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-loading-placeholder-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';

test('first load uses a placeholder and refresh retains its snapshot', async () => {
  const [placeholder, batteryHistory, rideCharge, rangeSettings] = await Promise.all([
    read(ui + 'LoadingPlaceholder.kt'),
    read(ui + 'BatteryHistoryPage.kt'),
    read(ui + 'AndroidRideCharge.kt'),
    read(ui + 'BatteryChargeRangeSettings.kt'),
  ]);

  assert.ok(placeholder.includes('internal fun LoadingPlaceholder('),
    'One shared placeholder owns the spinner and its reserved height');
  assert.ok(placeholder.includes('CircularProgressIndicator()'),
    'The placeholder is the only place that draws the spinner');

  const screens = [
    ['BatteryHistoryPage.kt', batteryHistory, 'if (state.loading && !state.hasSnapshot) LoadingPlaceholder(height = 240.dp)'],
    ['AndroidRideCharge.kt', rideCharge, 'if (load?.loading == true) LoadingPlaceholder(height = 160.dp)'],
    ['BatteryChargeRangeSettings.kt', rangeSettings, 'if (loading && data == null) LoadingPlaceholder(height = 96.dp)'],
  ];
  for (const [name, source, expected] of screens) {
    assert.ok(source.includes(expected), name + ' swaps the spinner in for its content while loading');
    assert.ok(!source.includes('CircularProgressIndicator'),
      name + ' must not draw its own spinner next to the content it loads');
  }
});
