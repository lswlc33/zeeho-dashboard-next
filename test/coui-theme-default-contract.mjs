import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

const shared = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/', import.meta.url);
const [theme, preferences, appearance, app, appearanceEn, appearanceZh] = await Promise.all([
  readFile(new URL('theme/CouiTheme.kt', shared), 'utf8'),
  readFile(new URL('theme/CouiThemePreferences.kt', shared), 'utf8'),
  readFile(new URL('ui/AppearancePage.kt', shared), 'utf8'),
  readFile(new URL('ui/ZeehoCouiApp.kt', shared), 'utf8'),
  readFile(new URL('composeResources/values/strings_appearance.xml', new URL('../app-shell/composeApp/src/commonMain/', import.meta.url)), 'utf8'),
  readFile(new URL('composeResources/values-zh/strings_appearance.xml', new URL('../app-shell/composeApp/src/commonMain/', import.meta.url)), 'utf8'),
]);

test('shared preference model defaults safely and parses saved keys without writing defaults', () => {
  assert.match(preferences, /DEFAULT_COUI_ACCENT: String = "cyan"/);
  assert.match(preferences, /CouiThemeMode\(public val key: String\)[\s\S]*System\("system"\), Light\("light"\), Dark\("dark"\)/);
  assert.match(preferences, /CouiAccent\(public val key: String\)[\s\S]*Monet\("monet"\), Blue\("blue"\), Cyan\("cyan"\)/);
  assert.match(preferences, /mode = CouiThemeMode\.fromKey\(themeMode\)/);
  assert.match(preferences, /accent = CouiAccent\.fromKey\(accentKey\)/);
  assert.match(preferences, /monetEnabled = monetEnabled/);
  assert.match(preferences, /Parsing never writes defaults back over an existing saved choice/);
});

test('shared palette preserves preset identities and separates system colors from Monet tonal palettes', () => {
  const colors = Object.fromEntries([...theme.matchAll(/"([a-z]+)" -> Color\(0x([A-F0-9]{8})\)/g)].map(([, key, value]) => [key, value]));
  assert.deepEqual(colors, {
    blue: 'FF3B82F6', cyan: 'FF06B6D4', teal: 'FF14B8A6', green: 'FF22C55E', lime: 'FF84CC16',
    yellow: 'FFEAB308', orange: 'FFF97316', red: 'FFEF4444', pink: 'FFEC4899', purple: 'FF8B5CF6',
  });
  assert.match(theme, /systemPalette: CouiThemePalette\? = null/);
  assert.match(theme, /preferences\.accent == CouiAccent\.Monet/);
  assert.match(theme, /if \(!preferences\.monetEnabled\)/);
  assert.match(theme, /keyColor = couiAccentColor\(preferences\.accent\.key\)/);
  assert.match(theme, /ThemeController\([\s\S]*?colorSchemeMode = mode, lightColors = system\.light, darkColors = system\.dark\)/);
  assert.match(theme, /accentBaseColors\(lightColorScheme\(\), lightAccent\)/);
});

test('Compose root applies the shared controller and appearance edits only the chosen preference', () => {
  assert.match(app, /rememberCouiThemePreferenceStore\(\)/);
  assert.match(app, /rememberSharedCouiThemeController\(preferences\)/);
  assert.match(app, /COUITheme\(controller = theme\)/);
  assert.match(appearance, /onChange\(preferences\.copy\(mode = it\)\)/);
  assert.match(appearance, /onChange\(preferences\.copy\(monetEnabled = it\)\)/);
  assert.match(appearance, /onChange\(preferences\.copy\(accent = it\)\)/);
  assert.match(appearanceEn, /<string name="appearance_shared_cyan">Cyan<\/string>/);
  assert.match(appearanceZh, /<string name="appearance_shared_cyan">青色<\/string>/);
  const keys = text => [...text.matchAll(/name="(appearance_shared_[a-z_]+)"/g)].map(([, key]) => key).sort();
  assert.deepEqual(keys(appearanceEn), keys(appearanceZh), 'shared accent and mode resources must stay bilingual');
});
