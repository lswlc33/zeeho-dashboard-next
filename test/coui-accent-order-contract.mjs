import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const source = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const [home, dropdown, dashboard, androidTheme] = await Promise.all(
  ['CouiHomePage.kt', 'CouiAccentDropdown.kt', 'CouiDashboard.kt', 'CouiTheme.kt'].map(
    (file) => readFile(new URL(file, source), 'utf8'),
  ),
);

const sharedTheme = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme/', import.meta.url);
const theme = (await Promise.all(['CouiTheme.kt', 'CouiThemePreferences.kt'].map(
  file => readFile(new URL(file, sharedTheme), 'utf8'),
))).join('\n');

test('theme menu shows system color first without changing the existing preset keys', () => {
  const presets = home.match(/val accentPresets = listOf\(([\s\S]*?)\r?\n\)/)?.[1] ?? '';
  const keys = [...presets.matchAll(/"([a-z]+)" to R\.string\.home_accent_\1\b/g)].map(([, key]) => key);
  assert.deepEqual(keys, ['monet', 'blue', 'cyan', 'teal', 'green', 'lime', 'yellow', 'orange', 'red', 'pink', 'purple']);
  assert.match(dropdown, /DropdownEntry\(accentPresets\.map/);
});

test('no saved value uses cyan, including an empty or unrecognized menu key', () => {
  assert.match(theme, /public const val DEFAULT_COUI_ACCENT: String = "cyan"/);
  assert.match(dashboard, /var accentKey by remember \{ mutableStateOf\(preferences\.getString\("accent", DEFAULT_COUI_ACCENT\)/);
  assert.match(dropdown, /val selectedKey = accentPresets\.firstOrNull \{ it\.first == accentKey \}\?\.first\s*\?: DEFAULT_COUI_ACCENT/);
  assert.match(theme, /else -> couiAccentColor\(DEFAULT_COUI_ACCENT\)/);
});

test('saved accents are selected and written by key, not by their new position', () => {
  assert.match(dropdown, /selected = key == selectedKey/);
  assert.match(dropdown, /onClick = \{ onSelect\(key\) \}/);
  assert.match(home, /CouiAccentDropdown\(accentKey\) \{ picked ->\s*preferences\.edit\(\)\.putString\("accent", picked\)\.apply\(\)/);
  assert.match(dashboard, /onAccentChanged = \{ accentKey = it; preferences\.edit\(\)\.putString\("accent", it\)\.apply\(\) \}/);
  assert.match(androidTheme, /val system = if \(accentKey == "monet"\) rememberCouiSystemPalette\(\) else null/);
});

const [common, cast, welcome, vehicle] = await Promise.all(
  ['CouiCommonTopBar.kt', 'CouiCastActivity.kt', 'CouiWelcome.kt', 'vehicle/settings/ui/CouiVehicleSettingsPage.kt'].map(
    (file) => readFile(new URL(file, source), 'utf8'),
  ),
);
const [zh, en] = await Promise.all(['values', 'values-en'].map(
  (locale) => readFile(new URL('../app-shell/webnext/src/main/res/' + locale + '/strings_coui_home.xml', import.meta.url), 'utf8'),
));

test('Android theme sheets retain mode, Monet, personalization and color sections', () => {
  for (const text of [home, common]) {
    const mode = text.indexOf('PreferenceCategory(title = stringResource(R.string.home_theme_mode))');
    const monet = text.indexOf('title = stringResource(R.string.home_theme_monet)');
    const color = text.indexOf('PreferenceCategory(title = stringResource(R.string.home_theme_color))');
    const personal = text.indexOf('PreferenceCategory(title = stringResource(R.string.home_theme_personal))');
    assert(mode >= 0 && mode < monet && monet < personal && personal < color);
    assert.match(text, /SwitchPreference\([\s\S]*?checked = monetEnabled,\s*onCheckedChange = onMonetChanged,/);
    assert.match(text, /pendingThemeRoute = "vehicle_model"/);
    assert.match(text, /onDismissFinished =/);
  }
});

test('all theme entrypoints persist the same flag and forward it without changing the accent', () => {
  const writes = dashboard.match(/onMonetChanged = \{ monetEnabled = it; preferences\.edit\(\)\.putBoolean\("monet_enabled", it\)\.apply\(\) \}/g) ?? [];
  assert.equal(writes.length, 4, 'Home, routed settings, vehicle tab, and profile must all persist Monet');
  assert.match(dashboard, /"monet_enabled" -> monetEnabled = prefs\.getBoolean\("monet_enabled", false\)/);
  for (const text of [dashboard, vehicle]) {
    assert.match(text, /monetEnabled = monetEnabled,/);
    assert.match(text, /onMonetChanged = onMonetChanged,/);
  }
  assert.match(cast, /if \(key == "monet_enabled"\) monetEnabled = preferences\.getBoolean\(key, false\)/);
  assert.match(cast, /rememberCouiThemeController\(mode, accent, monetEnabled\)/);
  assert.match(dashboard, /rememberCouiThemeController\(themeMode, accentKey, monetEnabled\)/);
  for (const text of [dashboard, cast, welcome]) assert.match(text, /getBoolean\("monet_enabled", false\)/);
});

test('shared appearance changes mode, accent and Monet independently', async () => {
  const appearance = await readFile(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AppearancePage.kt', import.meta.url), 'utf8');
  assert.match(appearance, /CouiThemeMode\.entries\.getOrNull\(index\)\?\.let \{ onChange\(preferences\.copy\(mode = it\)\)/);
  assert.match(appearance, /CouiAccent\.entries\.getOrNull\(index\)\?\.let \{ onChange\(preferences\.copy\(accent = it\)\)/);
  assert.match(appearance, /SwitchPreference\([\s\S]*?checked = preferences\.monetEnabled,\s*onCheckedChange = \{ onChange\(preferences\.copy\(monetEnabled = it\)\) \}/);
});

test('system color label is separate from bilingual Monet switch text', () => {
  assert.match(zh, /<string name="home_accent_monet">系统取色<\/string>/);
  assert.match(en, /<string name="home_accent_monet">System colors<\/string>/);
  for (const text of [zh, en]) {
    for (const key of ['home_theme_monet', 'home_theme_monet_hint']) {
      assert.equal((text.match(new RegExp('name="' + key + '"', 'g')) ?? []).length, 1);
    }
  }
});
