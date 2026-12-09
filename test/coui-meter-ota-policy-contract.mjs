// 离线编译并执行仪表 OTA 车型放行策略（MeterOtaPolicy + CouiModels + meterVehicleModel 提取物），只使用缓存里的 Gson/Kotlin 依赖。
// 不连接真实设备、账号或网络，不运行 Gradle；车型字符串全部为合成值。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const pkg = 'io/github/lswlc33/zeehowebnext';
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(dir).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(dir, candidate))) {
      const file = path.join(dir, candidate, hash, `${artifact}-${candidate}.jar`);
      if (existsSync(file)) return file;
    }
  }
  throw Error(`缺少已缓存依赖：${artifact}`);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const suffix = process.platform === 'win32' ? '.exe' : '';
const java = path.join(javaHome, 'bin', 'java' + suffix);
const javac = path.join(javaHome, 'bin', 'javac' + suffix);
const sdk = process.env.NATIVE_ANDROID_JAR || '/opt/android-sdk/platforms/android-37.0/android.jar';
for (const file of [java, javac, sdk]) assert.ok(existsSync(file), '缺少本机依赖：' + file);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const gson = jar('com.google.code.gson', 'gson');
const annotations = jar('org.jetbrains', 'annotations');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines]
  .join(path.delimiter);

const temp = mkdtempSync(path.join(tmpdir(), 'coui-meter-ota-policy-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
const javaSources = [];
function put(relative, text) {
  const file = path.join(temp, relative);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, text);
  if (file.endsWith('.java')) javaSources.push(file);
  return file;
}
function run(command, args) {
  const result = spawnSync(command, args, { encoding: 'utf8', timeout: 180_000, maxBuffer: 8 * 1024 * 1024 });
  if (result.error) throw result.error;
  if (result.status !== 0) throw Error(result.stdout + result.stderr);
  if (result.stdout) process.stdout.write(result.stdout);
}
try {
  for (const [name, text] of Object.entries(jsonStubs)) put(name, text);
  run(javac, ['-encoding', 'UTF-8', '-cp', [gson, sdk].join(path.delimiter), '-d', classes, ...javaSources]);

  // 只提取生产文件的车型读取函数（不引入该文件的 Android/Compose 依赖），保证测试与生产同一份实现。
  const controls = readFileSync(path.join(source, 'CouiAe5iMeterControls.kt'), 'utf8');
  const start = controls.indexOf('internal fun meterVehicleModel(');
  const end = controls.indexOf('\n}\n', start);
  assert.ok(start >= 0 && end > start, '找不到 meterVehicleModel 生产实现');
  const extracted = put(`${pkg}/MeterModelExtract.kt`,
    'package io.github.lswlc33.zeehowebnext\n\n' + controls.slice(start, end + 3));

  const runtime = [classes, gson, std, coroutines, annotations, sdk].join(path.delimiter);
  const sources = [path.join(source, 'CouiModels.kt'), path.join(source, 'MeterOtaPolicy.kt'),
    path.join(source, 'CouiRangePolicy.kt'), extracted, path.join(root, 'test/MeterOtaPolicyContract.kt')];
  run(java, ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17',
    '-classpath', [gson, std, coroutines, annotations, sdk].join(path.delimiter), '-d', classes, ...sources]);
  run(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
    '-cp', runtime, `${pkg}.MeterOtaPolicyContractKt`]);

  // 源码层约定：页面用策略判据，且不再保留「仅推包」设置与端口/固件版本文案。
  const page = readFileSync(path.join(source, 'CouiMeterOtaPage.kt'), 'utf8');
  const policy = readFileSync(path.join(source, 'MeterOtaPolicy.kt'), 'utf8');
  assert.match(page, /val phoneOtaAvailable = meterOtaVehicle\(state\)/);
  assert.doesNotMatch(page, /MeterPushSettings|cmota_push_only|cmota_settings/);
  assert.match(policy, /"AE4PROMY25"/);
  assert.match(policy, /"AE4IPRO\+"/);
  assert.doesNotMatch(policy, /"AE4MY25"|"AE4"|"AE4SE\+"|"AE3"/, '黑白屏配置与 AE3 不得进入放行表');
  for (const locale of ['values', 'values-en']) {
    const strings = readFileSync(path.join(root, 'app-shell/webnext/src/main/res', locale, 'strings_coui_meter_ota.xml'), 'utf8');
    assert.doesNotMatch(strings, /10086|10950|SW\.1\.01|Gemini|cmota_push_only|cmota_settings/,
      `${locale} 不应再出现端口/固件版本/平台/仅推包文案`);
    assert.match(strings, /cmota_flash/);
    assert.match(strings, /cmota_phone_ota/);
  }
  console.log('PASS meter OTA policy and copy contract');
} finally {
  rmSync(temp, { recursive: true, force: true });
}
