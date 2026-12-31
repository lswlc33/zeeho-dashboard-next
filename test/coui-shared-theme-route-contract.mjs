import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import { sharedRouteSource, sharedRouteStubs } from './coui-shared-route-harness.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const contract = compileKotlinOffline({
  sources: [sharedRouteSource,
    path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme/CouiThemePreferences.kt'),
    path.join(root, 'test/CouiSharedThemeRouteContract.kt')],
  generated: sharedRouteStubs,
  mainClass: 'io.github.lswlc33.zeehocoui.navigation.CouiSharedThemeRouteContractKt',
  prefix: 'coui-shared-theme-route-',
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
const read = relative => readFile(path.join(root, relative), 'utf8');
const [en, zh, android, ios, sharedTheme, androidTheme] = await Promise.all([
  read('app-shell/composeApp/src/commonMain/composeResources/values/strings_theme_shared.xml'),
  read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_theme_shared.xml'),
  read('app-shell/composeApp/src/androidMain/kotlin/io/github/lswlc33/zeehocoui/theme/AndroidCouiThemePreferenceStore.kt'),
  read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/theme/IosCouiThemePreferenceStore.kt'),
  read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/theme/CouiTheme.kt'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiTheme.kt'),
]);
const keys = xml => [...xml.matchAll(/name="([^"]+)"/g)].map(match => match[1]).sort();
assert.deepEqual(keys(en), keys(zh));
assert.equal(keys(en).length, 19);
assert.equal(new Set(keys(en)).size, 19);
assert.match(android, /getSharedPreferences\(CouiThemePreferenceKeys\.STORE/);
assert.match(android, /registerOnSharedPreferenceChangeListener/);
assert.match(ios, /NSUserDefaults\(suiteName = CouiThemePreferenceKeys\.STORE\)/);
for (const text of [android, ios]) for (const key of ['MODE', 'ACCENT', 'MONET']) {
  assert.match(text, new RegExp('CouiThemePreferenceKeys\\.' + key));
}
assert.match(sharedTheme, /if \(!preferences\.monetEnabled\)/);
assert.match(sharedTheme, /SharedSystemPaletteCache\.palette\?\.let/);
assert.match(sharedTheme, /COUIThemeColor\.fromColor\(lightAccent, darkAccent\)/);
assert.match(androidTheme, /return rememberSharedCouiThemeController\(/);
assert.match(androidTheme, /rememberCouiSystemPalette\(\)/);
console.log('PASS bilingual resources, native persistence wiring and single controller source contracts');
