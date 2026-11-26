// 离线运行纯生产策略；从页面提取原注册表/格式化函数，临时资源夹具不依赖 Android 或 Compose。
// 不运行 Gradle，不访问网络、账号或车辆。--prepare 可交给 PowerShell 直接运行本机 JDK。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sourceRoot = path.join(root, 'app-shell/webnext/src/main');
const kotlinRoot = path.join(sourceRoot, 'java/io/github/lswlc33/zeehowebnext');
const read = file => readFileSync(file, 'utf8').replace(/\r\n/g, '\n');
const page = read(path.join(kotlinRoot, 'CouiVehicleSettingsPage.kt'));
const settings = read(path.join(kotlinRoot, 'CouiSettings.kt'));
function between(start, end) {
  const from = page.indexOf(start);
  const to = page.indexOf(end, from);
  assert.ok(from >= 0 && to > from, 'Missing production fixture boundary: ' + start);
  return page.slice(from, to);
}
const declarations = between('private enum class VehicleGroup', 'private data class PendingVehicleWrite');
const registry = between('private val vehicleSettings = listOf(', 'private fun buttonLabel');
const formatting = between('private fun optionLabel(', '/** 胎压警戒区间');
const fixture = (declarations + '\n' + registry + '\n' + formatting).replace(/^private /gm, 'internal ');
assert.match(page, /CouiSettingDisplayPolicy\.vehicleRows\(group\.name, rows, VehicleSetting::rowKey\)/);
assert.match(page, /CouiSettingDisplayPolicy\.vehicleGroups\(VehicleGroup\.entries, VehicleGroup::name\)/);
assert.equal((page.match(/for \(group in orderedGroups\)/g) || []).length, 2, 'Counts and rendering must share group order');
assert.equal((settings.match(/CouiSettingDisplayPolicy\.featureEntries/g) || []).length, 2, 'Settings and search must share order');
assert.equal((settings.match(/summary = settingFeatureSummary\(feature\)/g) || []).length, 2, 'Settings and search must share copy');
assert.doesNotMatch(formatting, /R\.string\.cv_(?:command_id|readonly_channel)/, 'No command/implementation descriptors');
const resolver = between('private fun resolveVehicleSetting(', 'private fun comparisonValue(');
assert.doesNotMatch(resolver, /cvp_power_gear|cvp_button_unknown/, 'No protocol gear or button codes in option labels');
assert.match(page, /sideChanges\.joinToString\([^\n]+settingFieldTitle\(it\)/, 'Side changes must use human feature names');
assert.match(page, /valueText = "\$\{draft\.roundToInt\(\)\}%"/, 'Slider end text contains only the value and unit');
assert.doesNotMatch(page, /summary = stringResource\(R\.string\.cvp_speed_outside, current\)/);

function stringsIn(file) {
  const result = new Map();
  for (const item of read(file).matchAll(/<string\b[^>]*name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
    assert.ok(!result.has(item[1]), 'Duplicate key: ' + item[1]);
    result.set(item[1], item[2].replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
      .replace(/&apos;/g, "'").replace(/&amp;/g, '&').replace(/\\n/g, '\n').replace(/\\'/g, "'").replace(/\\"/g, '"'));
  }
  return result;
}
const resources = new Map();
for (const file of readdirSync(path.join(sourceRoot, 'res/values')).filter(it => it.endsWith('.xml'))) {
  for (const [key, value] of stringsIn(path.join(sourceRoot, 'res/values', file))) {
    assert.ok(!resources.has(key), 'Duplicate default resource: ' + key);
    resources.set(key, value);
  }
}
const localized = ['values', 'values-en'].map(folder => stringsIn(path.join(sourceRoot, 'res', folder, 'strings_coui_setting_display.xml')));
assert.deepEqual([...localized[0].keys()].sort(), [...localized[1].keys()].sort(), 'Chinese and English keys must match');
for (const [key, value] of localized[0]) {
  const placeholders = text => (text.match(/%\d+\$[.\d]*[sdf]/g) || []).sort();
  assert.deepEqual(placeholders(value), placeholders(localized[1].get(key)), 'Localized formats: ' + key);
  for (const language of localized) assert.doesNotMatch(language.get(key), /\bcommond\b|\bset_property\b|\bv2\b/, 'No implementation copy: ' + key);
}
const contractPath = path.join(root, 'test/CouiSettingDisplayPolicyContract.kt');
const resourceIds = [...new Set([...fixture.matchAll(/R\.string\.(\w+)/g), ...read(contractPath).matchAll(/R\.string\.(\w+)/g)].map(it => it[1]))].sort();
for (const key of resourceIds) assert.ok(resources.has(key), 'Missing resource: ' + key);
const kotlinString = value => JSON.stringify(value).replace(/\$/g, '\\$');

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-setting-display-'));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
const fixturePath = path.join(temp, 'ProductionDisplayFixtures.kt');
const contextPath = path.join(temp, 'Context.kt');
const resourcePath = path.join(temp, 'R.kt');
writeFileSync(fixturePath, 'package io.github.lswlc33.zeehowebnext\n\n' + fixture);
writeFileSync(contextPath, 'package android.content\nclass Context {\n' +
  '  fun getString(id: Int, vararg args: Any): String = java.lang.String.format(java.util.Locale.ROOT, io.github.lswlc33.zeehowebnext.DisplayResources.strings.getValue(id), *args)\n}\n');
writeFileSync(resourcePath, 'package io.github.lswlc33.zeehowebnext\ninternal object R { object string {\n' +
  resourceIds.map((key,index) => 'const val ' + key + ': Int = ' + (index + 1)).join('\n') + '\n} }\n' +
  'internal object DisplayResources { val strings = mapOf(\n' +
  resourceIds.map((key,index) => (index + 1) + ' to ' + kotlinString(resources.get(key))).join(',\n') + '\n) }\n');
const commands = [
  {command: java, args: ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [std, annotations].join(path.delimiter),
    '-d', classes, path.join(kotlinRoot, 'CouiSettingDisplayPolicy.kt'), fixturePath, contextPath, resourcePath, contractPath]},
  {command: java, args: ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', [classes, std].join(path.delimiter),
    'io.github.lswlc33.zeehowebnext.CouiSettingDisplayPolicyContractKt']},
];
if (process.argv[2] === '--prepare') {
  assert.ok(process.argv[3], 'Provide a command manifest path');
  writeFileSync(process.argv[3], JSON.stringify({temp, commands}, null, 2));
  console.log('PASS 页面接线、双语资源与实现细节清理契约');
  console.log('Prepared offline compiler commands:', process.argv[3]);
} else {
  try {
    for (const {command, args} of commands) {
      const result = spawnSync(command, args, {encoding:'utf8', timeout:60000, maxBuffer:2*1024*1024});
      if (result.error) throw result.error;
      if (result.stdout) process.stdout.write(result.stdout);
      if (result.stderr) process.stderr.write(result.stderr);
      assert.equal(result.status, 0, 'Kotlin display contract failed');
    }
    console.log('PASS 页面接线、双语资源与实现细节清理契约');
  } finally { rmSync(temp, {recursive:true, force:true}); }
}
