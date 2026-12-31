// Runs the commonMain parser through the existing Android numeric/invalid-input cases.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const shared = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const android = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const production = readFileSync(path.join(shared, 'AndroidDeviceGaugeFormula.kt'), 'utf8');
const original = readFileSync(path.join(android, 'CouiGaugePowerPolicy.kt'), 'utf8');
const policyBody = text => text.slice(text.indexOf('/** Pure, bounded arithmetic;')).trim();
assert.equal(policyBody(production), policyBody(original).replace('object CouiGaugePowerPolicy', 'internal object AndroidDeviceGaugeFormula'));
const cases = readFileSync(path.join(root, 'test/CouiGaugePowerPolicyContract.kt'), 'utf8')
  .replace('package io.github.lswlc33.zeehowebnext', 'package io.github.lswlc33.zeehocoui.ui')
  .replaceAll('CouiGaugePowerPolicy', 'AndroidDeviceGaugeFormula')
  .replace(/        checks\+\+\r?\n        check\(GaugePreferences\(\) == GaugePreferences\("\(x - 1500\)\*20", false\)\)\r?\n/, '')
  .replace('Gauge power policy:', 'Shared device gauge formula:');
assert.ok(!cases.includes('GaugePreferences'), 'Common UI formula cases must not depend on Android preferences');
const runner = compileKotlinOffline({
  sources: [path.join(shared, 'AndroidDeviceGaugeFormula.kt')],
  generated: { 'SharedGaugeFormulaContract.kt': cases },
  mainClass: 'io.github.lswlc33.zeehocoui.ui.AndroidDeviceGaugeFormulaContract',
  prefix: 'coui-device-formula-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('Shared device formula: exact source parity and bounded arithmetic cases passed');
