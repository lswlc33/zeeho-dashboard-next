// Offline execution of production tire Policy/Service and repository body validation with synthetic transport only.
// Requires cached Kotlin/Gson artifacts and local JDK; never downloads dependencies or contacts accounts/vehicles.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonBoundary from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar (offline runner does not download): ' + artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const executable = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
const java = executable('java'), javac = executable('javac');
assert.ok(existsSync(java) && existsSync(javac), 'Missing local Java/Javac: ' + javaHome);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains', 'annotations');
const gson = jar('com.google.code.gson', 'gson');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
const prefix = 'coui-tire-pressure-cloud-';
const temp = mkdtempSync(path.join(tmpdir(), prefix));
function run(command, args, label, timeout = 60000) {
  const result = spawnSync(command, args, { encoding: 'utf8', timeout, maxBuffer: 2 * 1024 * 1024 });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  if (result.error || result.status !== 0) throw Error(label + ': ' + (result.error?.message || result.status));
}
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const jsonSources = Object.entries(jsonBoundary).map(([relative, text]) => {
    const file = path.join(temp, relative);
    mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); return file;
  });
  run(javac, ['-encoding', 'UTF-8', '--release', '17', '-cp', gson, '-d', classes, ...jsonSources], 'Synthetic JSON boundary compilation failed');
  const repository = readFileSync(path.join(source, 'CouiRepository.kt'), 'utf8').replace(/\r\n/g, '\n');
  const models = readFileSync(path.join(source, 'CouiModels.kt'), 'utf8').replace(/\r\n/g, '\n');
  function between(text, start, end) {
    const first = text.indexOf(start), last = text.indexOf(end, first + start.length);
    assert.ok(first >= 0 && last > first, 'Missing production extraction boundary: ' + start);
    assert.equal(text.indexOf(start, first + 1), -1, 'Ambiguous production declaration: ' + start);
    return text.slice(first, last).trimEnd();
  }
  function registry(name) {
    const match = repository.match(new RegExp('(?:internal|private) val ' + name + ' = setOf[(][^]*?[)]', 'm'));
    assert.ok(match, 'Missing production endpoint registry: ' + name);
    return match[0];
  }
  const validator = between(repository, '    private fun validateBody(', '    private fun parseVehicles(');
  const routing = repository.match(/    private fun isVehicle\(id: String\): Boolean =[^\n]+/)[0];
  // Preserve complete actual validateBody and endpoint registries. Only unrelated command validation and Frame storage are boundaries.
  const boundary = path.join(temp, 'TireRepositoryBoundary.kt');
  writeFileSync(boundary, 'package io.github.lswlc33.zeehowebnext\nimport org.json.JSONObject\nimport org.json.JSONArray\n' +
    between(models, 'interface CouiRequestObservation', 'data class CouiBatteryAlert(') + '\n' +
    'internal object TireRepositoryBoundary {\n' +
    ' private data class Vehicle(val vin: String)\n private data class Frame(val vehicle: Vehicle?)\n' +
    ' private fun validSetting(command: String, parameter: String) = false\n' +
    registry('SETTING_COMMANDS') + '\n' + registry('VEHICLE_ENDPOINTS') + '\n' + registry('SIDE_EFFECT_ENDPOINTS') + '\n' +
    routing + '\n' + validator + '\n' +
    ' fun vehicleRoute(id: String) = isVehicle(id)\n' +
    ' fun validate(body: JSONObject?, setting: CouiTirePressurePolicy.Setting?) = validateBody("set_tire_sensor_setting", body, Frame(Vehicle("SYNTHETIC-VIN")), setting)\n}\n');
  const runtime = [classes, std, coroutines, annotations, gson].join(path.delimiter);
  const production = ['CouiEndpoints.kt','CouiMallEndpoints.kt', 'CouiTireSpeedPolicy.kt', 'vehicle/settings/CouiVehicleSettingPolicy.kt',
    'vehicle/settings/CouiTirePressurePolicy.kt', 'vehicle/settings/CouiTirePressureService.kt'].map(file => path.join(source, file));
  production.push(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleSettingsPolicy.kt'));
  run(java, ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-jvm-target', '17', '-classpath', runtime, '-d', classes, ...production, boundary,
    path.join(root, 'test/CouiTirePressureCloudContract.kt')], 'Production pressure Policy/Service compilation failed');
  run(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', runtime,
    'io.github.lswlc33.zeehowebnext.CouiTirePressureCloudContractKt'], 'Cloud tire pressure contract failed', 30000);
} finally {
  const resolved = path.resolve(temp);
  assert.equal(path.dirname(resolved), path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith(prefix));
  rmSync(resolved, { recursive: true, force: true });
}
