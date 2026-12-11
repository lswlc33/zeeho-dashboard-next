// Source contract for the home top bar (title overlay + action row); no UI runtime or device validation.
// Run from the repository root: node --test test/coui-home-topbar-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';

test('the vehicle title wraps its own label instead of filling the bar up to the actions', async () => {
  const host = await read(ui + 'HomePageHost.kt');

  // The overlay title is bounded by the measured actions width, and it must hug its own content:
  // filling the whole slot pushes the grey title capsule against the action buttons.
  assert.ok(host.includes('.height(titleHeight).widthIn(max = titleWidth).padding(start = 22.dp)'),
    'The title overlay keeps the measured maximum width');
  assert.ok(!host.includes('widthIn(max = titleWidth).fillMaxWidth()'),
    'The title overlay must not stretch to the action row');
  assert.ok(host.includes('val actionGapPx = with(density) { 16.dp.roundToPx() }'),
    'A 16dp gap stays reserved between the title and the action row');
  assert.ok(host.includes('actionGapPx = actionGapPx,'),
    'The reserved gap is part of the title width calculation');
});

test('top bar action buttons keep a gap between their circular surfaces', async () => {
  const actions = await read(ui + 'SharedCommonTopBar.kt');
  const start = actions.indexOf('private fun SharedCommonTopBarActionButtons(');
  assert.ok(start > 0, 'The shared action row is still the single place that renders the buttons');
  const body = actions.slice(start);

  assert.ok(body.includes('Row(horizontalArrangement = Arrangement.spacedBy('),
    'The three actions share one spaced row instead of touching edge to edge');
  const icons = ['COUIIcons.Email', 'COUIIcons.Theme', 'COUIIcons.Settings'];
  for (const icon of icons) {
    assert.ok(body.indexOf(icon) > body.indexOf('Row(horizontalArrangement = Arrangement.spacedBy('),
      icon + ' stays inside the spaced action row');
  }
});
