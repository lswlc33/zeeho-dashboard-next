import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { resolve, join } from 'node:path';

// Run from repository root; the Compose commonMain sources are the current shared UI.
const root = resolve(process.cwd());
const uiRoot = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui';
const themeRoot = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme';
const read = (base, name) => readFile(join(root, base, name), 'utf8');
const [dashboard, topbar, device, connections, system, tasks, widgets, preview, theme, preferences, app] = await Promise.all([
  read(uiRoot, 'DashboardPages.kt'), read(uiRoot, 'SharedCommonTopBar.kt'), read(uiRoot, 'AndroidDeviceGaugePages.kt'),
  read(uiRoot, 'AndroidDeviceConnectionPages.kt'), read(uiRoot, 'AndroidSystemPage.kt'),
  read(uiRoot, 'AndroidSystemTaskCapturePages.kt'), read(uiRoot, 'AndroidSystemWidgetPage.kt'),
  read(uiRoot, 'HomePreview.kt'), read(themeRoot, 'CouiTheme.kt'), read(themeRoot, 'CouiThemePreferences.kt'),
  read(uiRoot, 'ZeehoCouiApp.kt'),
]);
const ordinaryUi = [dashboard, topbar, connections, system, tasks, widgets, preview];
const literal = /Color\s*\(\s*0x|Color\.(?:Red|Green|Blue|Yellow|Cyan|Magenta|White|Black)\b/;
for (const [name, text] of [['DashboardPages.kt', dashboard], ['SharedCommonTopBar.kt', topbar],
  ['AndroidDeviceConnectionPages.kt', connections], ['AndroidSystemPage.kt', system],
  ['AndroidSystemTaskCapturePages.kt', tasks], ['AndroidSystemWidgetPage.kt', widgets], ['HomePreview.kt', preview]]) {
  assert.equal(literal.test(text), false, name + ': ordinary surfaces must use COUI semantic colors');
}
assert.match(device, /GAUGE_LAMP_(?:GREEN|BLUE|RED)_(?:LIGHT|DARK)/, 'instrument telltales retain status colors');
assert.match(app, /val themeStore = rememberCouiThemePreferenceStore\(\)/);
assert.match(app, /val preferences by themeStore\.preferences\.collectAsState\(\)/);
assert.match(app, /rememberSharedCouiThemeController\(preferences\)/);
assert.match(app, /COUITheme\(controller = theme\)/);
assert.match(theme, /remember\(preferences, system\) \{ createCouiThemeController\(preferences, system\) \}/);
assert.match(theme, /preferences\.accent == CouiAccent\.Monet/);
assert.match(theme, /CouiThemeMode\.Light -> ColorSchemeMode\.MonetLight/);
assert.match(theme, /CouiThemeMode\.Dark -> ColorSchemeMode\.MonetDark/);
assert.match(theme, /CouiThemeMode\.System -> ColorSchemeMode\.MonetSystem/);
assert.match(theme, /keyColor = couiAccentColor\(preferences\.accent\.key\)/);
assert.match(theme, /themeColor = COUIThemeColor\.fromColor\(lightAccent, darkAccent\)/);
const accentOnly = theme.slice(theme.indexOf('if (!preferences.monetEnabled) {'), theme.indexOf('} else if (system != null) {'));
assert.match(accentOnly, /lightColors = accentBaseColors\(lightColorScheme\(\), lightAccent\)/);
assert.match(accentOnly, /darkColors = accentBaseColors\(darkColorScheme\(\), darkAccent\)/);
assert.doesNotMatch(accentOnly, /Colors = system\.|MonetLight|MonetDark|MonetSystem/);
const foregroundCopy = theme.split('return base.copy(')[1]?.split(')\n}')[0] ?? '';
assert.deepEqual([...foregroundCopy.matchAll(/^\s*(\w+) =/gm)].map(([, role]) => role),
  ['onPrimary', 'labelOnColor', 'disabledOnPrimaryButton'], 'accent-only mode preserves stock surfaces and semantic colors');
assert(theme.indexOf('SharedSystemPaletteCache.palette?.let { return it }') < theme.indexOf('light = platformDynamicColors'),
  'cached system palette must short circuit platform color reads');
assert.match(preferences, /public const val DEFAULT_COUI_ACCENT: String = "cyan"/);
assert.match(preferences, /accent = CouiAccent\.fromKey\(accentKey\)/);
assert.match(preferences, /monetEnabled = monetEnabled/);
assert.match(topbar, /onOpen\(\"app_settings\"\)/);
console.log(JSON.stringify({ result: 'PASS', auditedComposeFiles: ordinaryUi.length, scope: 'commonMain host and semantic surfaces', exceptions: ['instrument telltales', 'media artwork overlays'] }, null, 2));
