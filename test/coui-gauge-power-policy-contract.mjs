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
const formula = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugeFormula.kt'), 'utf8');
const page = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt'), 'utf8');
for (const [token, label] of [
  ['internal object AndroidDeviceGaugeFormula', 'shared formula object'],
  ['DEFAULT_POWER_FORMULA = "(x - 1500)*20"', 'default formula'],
  ['PREFERENCES_NAME = "coui-gauge"', 'canonical preference store'],
  ['KEY_POWER_FORMULA = "power_formula"', 'formula preference key'],
  ['KEY_GPS_ABOVE_45 = "gps_above_45"', 'GPS preference key'],
  ['DEFAULT_MAX_OUTPUT_CURRENT_A = 80', 'output bus full scale'],
  ['DEFAULT_BOOST_THRESHOLD_A = 65', 'Boost entry current'],
  ['DEFAULT_MAX_REGEN_CURRENT_A = 15', 'regeneration full scale'],
  ['MAX_FORMULA_LENGTH = 256', 'formula length limit'],
  ['fun isValidFormula(formula: String): Boolean', 'formula validation'],
  ['fun evaluate(formula: String, x: Double): Double?', 'formula evaluation'],
  ['fun currentAmps(powerW: Double?, voltageV: Double?): Double?', 'current derivation'],
]) assert.ok(formula.includes(token), label);
for (const token of ['DeviceHostAction.GaugeFormula', 'DeviceHostAction.GaugeGps', 'DeviceHostAction.GaugeBoostStyle', 'validFormula']) assert.ok(page.includes(token), token + ' is wired from shared settings');
assert.match(page, /feedback\.host\(DeviceHostAction\.GaugeFormula, mapOf\("formula" to formula\)\)/);
for (const action of ['GaugeMaxOutputCurrent', 'GaugeBoostThreshold', 'GaugeMaxRegenCurrent']) {
  assert.ok(page.includes(`feedback.host(DeviceHostAction.${action}, mapOf("amps" to `), action + " writes amps");
}
assert.doesNotMatch(page, /boostThresholdW|maxInputPowerW|maxPowerW/, 'no watt-based thresholds on the shared dial');
assert.match(page, /feedback\.host\(DeviceHostAction\.GaugeGps/);
assert.match(page, /feedback\.host\(DeviceHostAction\.GaugeBoostStyle/);
assert.match(page, /AndroidDeviceGaugeFormula\.isValidFormula\(formula\)/);
console.log('Gauge settings: shared formula constants, validation and Android host action contracts passed');
