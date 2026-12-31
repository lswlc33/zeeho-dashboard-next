import assert from 'node:assert/strict';
import { readdir, readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';

const root = path.resolve('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const adapter = path.join(root, 'DashboardCardMotion.kt');

async function kotlinFiles(directory) {
  const entries = await readdir(directory, { withFileTypes: true });
  const nested = await Promise.all(entries.map(entry => entry.isDirectory()
    ? kotlinFiles(path.join(directory, entry.name))
    : entry.name.endsWith('.kt') ? [path.join(directory, entry.name)] : []));
  return nested.flat();
}

test('shared COUI card surfaces and dynamic slots use stable motion', async () => {
  const [files, motion] = await Promise.all([kotlinFiles(root), readFile(adapter, 'utf8')]);
  const cardSources = await Promise.all(files.map(async file => [file, await readFile(file, 'utf8')]));
  const rawCards = cardSources.filter(([file, source]) => file !== adapter && /\bCard\(/.test(source));
  assert.ok(rawCards.length >= 40, 'Expected the shared UI card surface audit to cover all current card call sites');
  for (const [file, source] of rawCards) {
    const aliases = Array.from(source.matchAll(/^import (\S+) as Card$/gm), match => match[1]);
    const wrapper = 'io.github.lswlc33.zeehocoui.ui.MediaHomeSurfaceCard';
    const dashboardCard = 'io.github.lswlc33.zeehocoui.ui.DashboardCard';
    assert.deepEqual(aliases, [source.includes(`import ${wrapper} as Card`) ? wrapper : dashboardCard], path.relative(root, file));
    if (aliases[0] === wrapper) assert.match(cardSources.find(([entry]) => path.basename(entry) === 'MediaHomeSurface.kt')[1], /fun MediaHomeSurfaceCard\([\s\S]*?\bCard\(modifier = surface/);
  }
  assert.match(motion, /animateContentSize\([\s\S]*?tween\(200,[\s\S]*?alignment = Alignment.TopStart/);
  assert.match(motion, /expandVertically\(tween\(220[\s\S]*?shrinkVertically\(tween\(160/);
  assert.match(motion, /content\(visible\)/);
});

test('vehicle setting row resize does not overlap COUI expansion', async () => {
  const settings = await readFile(path.join(root, 'VehicleSettingsPage.kt'), 'utf8');
  assert.ok(settings.includes('Column(if (open) Modifier.dashboardCardHeight() else Modifier)'));
  assert.ok(!settings.includes('expansionSettled'));
  const background = await readFile(path.join(root, 'BackgroundProtectionPage.kt'), 'utf8');
  assert.ok(background.includes('if (advanced) Column(Modifier.dashboardCardHeight())'));
  assert.ok(!background.includes('if (advanced) Box(Modifier.dashboardCardHeight())'));
  assert.ok(settings.includes('insideMargin = PaddingValues(0.dp), animateHeight = false'));
});
