// Offline production scalar execution plus opt-in UI probe wiring checks.
// Real Compose/PanelStore propagation evidence requires instrumentation -e suite dual.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = (file) => readFileSync(path.join(root, file), 'utf8').replaceAll(String.fromCharCode(13), '');
const main = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/';
const display = read(main + 'CouiBatteryDisplay.kt');
const start = display.indexOf('internal fun batteryDisplayValue(');
const end = display.indexOf('@Composable', start);
assert.ok(start >= 0 && end > start, 'Missing production scalar API');
const scalar = display.slice(start, end);
const activity = read('test/coui-feature-completion/debug/CouiFeatureCompletionActivity.kt');
const instrumentation = read('test/coui-feature-completion/androidTest/CouiFeatureCompletionInstrumentation.kt');
for (const [source, expected] of [
  [activity, '"dual" -> DualBatteryProjection()'],
  [activity, 'val repository by lazy'],
  [activity, 'CouiState(selectedVin = dualVin, demo = false)'],
  [activity, 'val scale = rememberCouiBatteryScale(state)'],
  [activity, 'batteryDisplayValue(null, field, scale)'],
  [activity, 'val mount = remember { Any() }'],
  [instrumentation, 'getString("suite") == "dual"'],
  [instrumentation, 'PanelStore.put(targetContext, key, raw)'],
  [instrumentation, 'activity.dualMount === mount'],
  [instrumentation, 'activity.dualVin = b'],
  [instrumentation, 'put("true")'],
  [instrumentation, 'chargeCurvePoints(points, field, scale)'],
  [instrumentation, 'points.map { it.toString() } == before'],
]) assert.ok(source.includes(expected), 'Missing UI probe contract: ' + expected);
for (const suite of ['runFixProbes()', 'screen("gauge", false)', 'screen("widgets", false)', 'screen("tracks", false)']) {
  assert.ok(instrumentation.includes(suite), 'Missing existing suite: ' + suite);
}
console.log('PASS dual probe source wiring; fixes/gauge/widgets/tracks retained (not device execution)');

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, name, version) {
  const folder = path.join(cache, group, name);
  for (const v of version ? [version] : readdirSync(folder).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(folder, v))) {
      const file = path.join(folder, v, hash, name + '-' + v + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw new Error('Missing cached Kotlin dependency: ' + name);
}
const version = '2.4.20';
const group = 'org.jetbrains.kotlin';
const stdlib = jar(group, 'kotlin-stdlib', version);
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar(group, 'kotlin-compiler-embeddable', version), stdlib, annotations,
  jar(group, 'kotlin-script-runtime', version), jar(group, 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
function run(args) {
  const result = spawnSync(java, args, { encoding: 'utf8', windowsHide: true, timeout: 60000 });
  if (result.error) throw result.error;
  assert.equal(result.status, 0, result.stderr || result.stdout);
  if (result.stdout) process.stdout.write(result.stdout);
}
const temp = mkdtempSync(path.join(tmpdir(), 'coui-dual-display-'));
try {
  const source = path.join(temp, 'DualDisplayContract.kt');
  const output = path.join(temp, 'contract.jar');
  writeFileSync(source, scalar + `
fun main() {
    var assertions = 0
    fun expect(actual: Double?, expected: Double?) {
        check(actual == expected) { "projection: $actual != $expected" }
        assertions++
    }
    for (scale in listOf(1, 2, 1, 0, -2, 3)) {
        for (field in listOf("a", "w", "ah", "kwh")) {
            val factor = if (scale == 2) 2 else 1
            expect(batteryDisplayValue(1.25, field, scale), 1.25 * factor)
            expect(batteryDisplayValue(0.0, field, scale), 0.0)
            expect(batteryDisplayValue(-2.5, field, scale), -2.5 * factor)
            expect(batteryDisplayValue(null, field, scale), null)
            expect(batteryDisplayValue(Double.NaN, field, scale), null)
            expect(batteryDisplayValue(Double.POSITIVE_INFINITY, field, scale), null)
            expect(batteryDisplayValue(Double.NEGATIVE_INFINITY, field, scale), null)
        }
        for (field in listOf("soc", "v", "temp", "cycles", "unknown")) {
            expect(batteryDisplayValue(7.25, field, scale), 7.25)
            expect(batteryDisplayValue(null, field, scale), null)
        }
    }
    println("PASS production batteryDisplayValue: $assertions JVM assertions; scaling/identity/unknown/nonfinite/zero; no Android execution")
}
`);
  run(['-Dfile.encoding=UTF-8', '-cp', compiler, group + '.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-classpath', [stdlib, annotations].join(path.delimiter), '-d', output, source]);
  run(['-cp', [output, stdlib].join(path.delimiter), 'DualDisplayContractKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)), path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-dual-display-'));
  rmSync(temp, { recursive: true, force: true });
}
