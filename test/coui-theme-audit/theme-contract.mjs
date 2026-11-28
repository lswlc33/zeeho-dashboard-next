import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { resolve, join } from 'node:path';

// Run from repository root. --home-root optionally checks the independently owned Home integration.
const source = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext';
const root = resolve(process.cwd());
const files = (await readdir(join(root, source))).filter(name => name.endsWith('.kt'));
const rows = await Promise.all(files.map(async name => ({ name, text: await readFile(join(root, source, name), 'utf8') })));
const literal = /Color\s*\(\s*0x|Color\.(?:Red|Green|Blue|Yellow|Cyan|Magenta|White|Black)\b/;
for (const name of ['CouiSocialSignin.kt', 'CouiSocialSheet.kt', 'CouiBatteryPage.kt', 'CouiChargeCards.kt', 'CouiSystemPage.kt', 'CouiDashboard.kt', 'CouiTasksPage.kt', 'CouiCapturePage.kt']) {
  const text = rows.find(row => row.name === name).text;
  assert.equal(literal.test(text), false, `${name}: ordinary surfaces must use official semantic colors`);
}
const signin = rows.find(row => row.name === 'CouiSocialSignin.kt').text;
assert.equal(/colorScheme\.onPrimary/.test(signin), false, 'calendar text must remain readable on light tonal containers, including unknown numeric states');
const theme = rows.find(row => row.name === 'CouiTheme.kt').text;
const accentOnly = theme.split('if (!monetEnabled) {')[1]?.split('} else if (system != null) {')[0];
assert(accentOnly, 'Monet must be independent from the saved accent key');
assert.match(accentOnly, /lightColors = accentBaseColors\(lightColorScheme\(\), lightAccent\)/);
assert.match(accentOnly, /darkColors = accentBaseColors\(darkColorScheme\(\), darkAccent\)/);
assert.match(accentOnly, /themeColor = COUIThemeColor\.fromColor\(lightAccent, darkAccent\)/);
assert.match(accentOnly, /system\?\.light\?\.primary/);
assert.match(accentOnly, /system\?\.dark\?\.primary/);
assert.doesNotMatch(accentOnly, /Colors = system\.|MonetLight|MonetDark|MonetSystem/);
const foregroundCopy = theme.split('return base.copy(')[1]?.split(')\n}')[0]?.split(')\r\n}')[0] ?? '';
const copiedRoles = [...foregroundCopy.matchAll(/^\s*(\w+) =/gm)].map(([, role]) => role);
assert.deepEqual(copiedRoles, ['onPrimary', 'labelOnColor', 'disabledOnPrimaryButton'], 'accent-only mode must preserve stock surfaces, neutrals, and semantic colors');
assert.match(theme, /accent\.luminance\(\)/);
assert.match(theme, /onAccent\.copy\(alpha = base\.disabledOnPrimaryButton\.alpha\)/);
assert.match(theme, /remember\(themeMode, accentKey, monetEnabled, system\)/);
assert.match(theme, /keyColor\s*=\s*accentColor/);
const palette = rows.find(row => row.name === 'CouiSystemPalette.kt').text;
assert(palette.indexOf('cached(revision)?.let { return it }') < palette.indexOf('light = platformDynamicColors'), 'system palette cache must short circuit platform reads');
const homeFlag = process.argv.indexOf('--home-root');
if (homeFlag >= 0) {
  assert(process.argv[homeFlag + 1], '--home-root requires a repository path');
  const home = await readFile(join(resolve(process.argv[homeFlag + 1]), source, 'CouiHomePage.kt'), 'utf8');
  assert.equal(/colors\.(greenVariant|azureVariant)/.test(home), false, 'ordinary home battery/status colors must follow theme');
  assert.equal(/Color\(0xFFE5484D\)/.test(home), false, 'unread badge must not hardcode red');
  assert.match(home, /containerThemeHalftone/);
  assert.match(home, /colors\.error/);
}
const compose = rows.filter(row => row.text.includes('@Composable'));
const hits = rows.flatMap(row => row.text.split(/\r?\n/).flatMap((line, i) => literal.test(line) ? [{ file: row.name, line: i + 1, text: line.trim() }] : []));
console.log(JSON.stringify({ result: 'PASS', kotlinFiles: rows.length, composableFiles: compose.length, literalFindingsOutsideScopedPages: hits }, null, 2));
