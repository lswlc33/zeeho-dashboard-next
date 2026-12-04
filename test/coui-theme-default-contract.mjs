import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const source = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const names = ['CouiTheme.kt', 'CouiDashboard.kt', 'CouiCastActivity.kt', 'CouiWelcome.kt',
  'CouiAccentDropdown.kt', 'CouiHomePage.kt', 'vehicle/settings/ui/CouiVehicleSettingsPage.kt'];
const texts = Object.fromEntries(await Promise.all(names.map(async name =>
  [name, await readFile(new URL(name, source), 'utf8')])));
const androidTheme = texts['CouiTheme.kt'];
const sharedTheme = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme/', import.meta.url);
const theme = (await Promise.all(['CouiTheme.kt', 'CouiThemePreferences.kt'].map(
  file => readFile(new URL(file, sharedTheme), 'utf8'),
))).join('\n');

// These are source contracts for Android SharedPreferences/Compose integration, not device UI tests.
test('first run and removed preferences share the cyan default in every theme entrypoint', () => {
  assert.match(theme, /public const val DEFAULT_COUI_ACCENT: String = "cyan"/);
  for (const [name, expectedReads] of [['CouiDashboard.kt', 2], ['CouiCastActivity.kt', 2], ['CouiWelcome.kt', 1]]) {
    const reads = [...texts[name].matchAll(/getString\((?:"accent"|key), DEFAULT_COUI_ACCENT\)\.orEmpty\(\)/g)];
    assert.equal(reads.length, expectedReads, name + ': initial and listener reads must share the default');
    assert.doesNotMatch(texts[name], /getString\("accent", "blue"\)/);
  }
  for (const name of ['CouiDashboard.kt', 'CouiHomePage.kt', 'vehicle/settings/ui/CouiVehicleSettingsPage.kt']) {
    assert.match(texts[name], /accentKey: String = DEFAULT_COUI_ACCENT/, name);
  }
  assert.match(texts['CouiAccentDropdown.kt'], /it\.first == accentKey[\s\S]*?\?: DEFAULT_COUI_ACCENT/);
  assert.match(theme, /else -> couiAccentColor\(DEFAULT_COUI_ACCENT\)/);
});

test('saved preset colors including blue keep their identity and are never overwritten by the default', () => {
  const colors = Object.fromEntries([...theme.matchAll(/"([a-z]+)" -> Color\(0x([A-F0-9]{8})\)/g)]
    .map(([, key, value]) => [key, value]));
  assert.deepEqual(colors, {
    blue: 'FF3B82F6', cyan: 'FF06B6D4', teal: 'FF14B8A6', green: 'FF22C55E', lime: 'FF84CC16',
    yellow: 'FFEAB308', orange: 'FFF97316', red: 'FFEF4444', pink: 'FFEC4899', purple: 'FF8B5CF6',
  });
  for (const [name, text] of Object.entries(texts)) {
    assert.doesNotMatch(text, /putString\("accent",\s*(?:DEFAULT_COUI_ACCENT|"[a-z]+")\)/,
      name + ': defaults must never write over a saved user choice');
  }
  assert.match(texts['CouiDashboard.kt'], /putString\("accent", it\)/);
  assert.match(texts['CouiHomePage.kt'], /putString\("accent", picked\)/);
  assert.match(texts['CouiAccentDropdown.kt'], /onClick = \{ onSelect\(key\) \}/);
});

test('cyan uses the existing bilingual preset while light, dark and system palette semantics remain independent', async () => {
  const [zh, en] = await Promise.all(['values', 'values-en'].map(locale =>
    readFile(new URL('../app-shell/webnext/src/main/res/' + locale + '/strings_coui_home.xml', import.meta.url), 'utf8')));
  assert.match(zh, /<string name="home_accent_cyan">青色<\/string>/);
  assert.match(en, /<string name="home_accent_cyan">Cyan<\/string>/);
  const keys = text => [...text.matchAll(/name="(home_accent_[a-z]+)"/g)].map(([, key]) => key).sort();
  assert.deepEqual(keys(zh), keys(en));
  assert.match(theme, /CouiThemeMode\.Light -> ColorSchemeMode\.Light/);
  assert.match(theme, /CouiThemeMode\.Dark -> ColorSchemeMode\.Dark/);
  assert.match(theme, /CouiThemeMode\.System -> ColorSchemeMode\.System/);
  assert.match(androidTheme, /if \(accentKey == "monet"\) rememberCouiSystemPalette\(\) else null/);
  assert.match(theme, /if \(!preferences\.monetEnabled\)/);
  for (const name of ['CouiDashboard.kt', 'CouiCastActivity.kt', 'CouiWelcome.kt']) {
    assert.match(texts[name], /getString\("theme_mode", "system"\)/);
    assert.match(texts[name], /getBoolean\("monet_enabled", false\)/);
  }
});
