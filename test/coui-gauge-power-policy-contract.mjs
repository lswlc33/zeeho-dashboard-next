// Executes the actual pure production Kotlin, with cached tools and no Gradle/Android build.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const runner = compileKotlinOffline({
  sources: [path.join(source, 'CouiGaugePowerPolicy.kt'), path.join(root, 'test/CouiGaugePowerPolicyContract.kt')],
  mainClass: 'io.github.lswlc33.zeehowebnext.CouiGaugePowerPolicyContract',
  prefix: 'coui-gauge-power-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }

const resources = ['values', 'values-en'].map(locale => readFileSync(path.join(root, 'app-shell/webnext/src/main/res', locale, 'strings_coui_gauge_settings.xml'), 'utf8'));
const keys = text => [...text.matchAll(/<string name="([^"]+)"/g)].map(match => match[1]).sort();
assert.deepEqual(keys(resources[0]), keys(resources[1]), 'gauge settings bilingual keys');
for (const key of ['cgs_formula_cancel', 'cgs_formula_save']) assert.ok(keys(resources[0]).includes(key), key);
for (const text of resources) for (const token of ['45', '5', '256', '+ - * /', '(x - 1500)*20']) assert.ok(text.includes(token), token);
const settings = readFileSync(path.join(source, 'CouiGaugeSettingsPage.kt'), 'utf8');
for (const api of ['CouiPage(', 'CardListGroup', 'SwitchPreference(', 'registerOnSharedPreferenceChangeListener', 'unregisterOnSharedPreferenceChangeListener']) assert.ok(settings.includes(api), api);
assert.doesNotMatch(settings, /\bInputPreference\b/);
const overlays = settings.slice(settings.indexOf('overlays = {'), settings.indexOf('item(key = "gauge_speed")'));
const powerRow = settings.slice(settings.indexOf('item(key = "gauge_power")'), settings.indexOf('item(key = "gauge_external")'));
assert.match(overlays, /CouiOverlayLifetime\s*\{\s*OverlayInputDialog\(/);
assert.match(overlays, /summary = summary,/);
for (const key of ['cgs_formula_summary', 'cgs_current_summary', 'cgs_formula_error']) {
  assert.ok(overlays.includes(key), key + ' belongs in the dialog');
  assert.equal(settings.split(key).length, 2, key + ' is not duplicated outside the dialog');
}
assert.match(powerRow, /ArrowPreference\([\s\S]*draftFormula = preferences\.powerFormula\s+showFormulaDialog = true/);
assert.match(overlays, /value = draftFormula,\s+onValueChange = \{ draftFormula = it \}/);
assert.match(overlays, /maxCount = CouiGaugePowerPolicy\.MAX_FORMULA_LENGTH/);
assert.match(overlays, /negative = DialogButtonBarAction\([^\n]*onClick = dismissFormula\)/);
assert.match(overlays, /positive = DialogButtonBarAction\([^\n]*enabled = validDraft\)\s*\{[\s\S]*if \(showFormulaDialog && CouiGaugePowerPolicy\.isValidFormula\(formula\)\) \{\s*store\.edit\(\)\.putString\(CouiGaugePowerPolicy\.KEY_POWER_FORMULA, formula\)\.apply\(\)/);
assert.equal(settings.match(/\.putString\(/g)?.length, 1, 'Save is the only formula write');
assert.match(settings, /dismissFormula: \(\) -> Unit = \{ showFormulaDialog = false \}/);
assert.match(overlays, /onDismissRequest = dismissFormula/);
assert.match(settings, /if \(showFormulaDialog\) dismissFormula\(\) else onBack\(\)/);
console.log('Gauge settings: bilingual resources and formula dialog contracts passed');
