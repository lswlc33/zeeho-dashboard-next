// 共享页（KMP）仪表版本判据契约：从生产 AndroidDeviceMeterControls.kt 提取 meterVersionAtLeast 后离线编译执行，
// 用独立真值表核对它与 Android 侧 MeterDisplayWire.atLeast 同规则（含 WS.2.33 与非法版本边界）。
// 只使用 Gradle 缓存里的 Kotlin 依赖，不运行 Gradle、不访问网络、不依赖 Android SDK。
// 用法：JAVA_HOME=... GRADLE_USER_HOME=... node test/coui-meter-version-kotlin-parity.mjs
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const shared = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceMeterControls.kt');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  assert.ok(existsSync(dir), '缺少已缓存依赖目录：' + dir + '（设置 GRADLE_USER_HOME）');
  for (const candidate of version ? [version] : readdirSync(dir).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(dir, candidate))) {
      const file = path.join(dir, candidate, hash, `${artifact}-${candidate}.jar`);
      if (existsSync(file)) return file;
    }
  }
  throw Error(`缺少已缓存依赖：${artifact}`);
}

const javaHome = process.env.JAVA_HOME;
const suffix = process.platform === 'win32' ? '.exe' : '';
const java = javaHome ? path.join(javaHome, 'bin', 'java' + suffix) : 'java';
if (javaHome) assert.ok(existsSync(java), '缺少本机 JDK：' + java);

const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);

function run(args) {
  const result = spawnSync(java, ['-Dfile.encoding=UTF-8', ...args], { encoding: 'utf8', timeout: 180_000, maxBuffer: 8 * 1024 * 1024 });
  if (result.error) throw Error('无法执行 ' + java + '：' + result.error.message);
  assert.equal(result.status, 0, result.stdout + result.stderr);
  if (result.stdout) process.stdout.write(result.stdout);
}

// 只提取生产文件的判据函数，不引入该文件的 Compose/KMP 依赖，保证测试与生产是同一份实现。
const production = readFileSync(shared, 'utf8');
const start = production.indexOf('internal fun meterVersionAtLeast(');
const end = production.indexOf('\n}\n', start);
assert.ok(start >= 0 && end > start, '找不到 meterVersionAtLeast 生产实现');

// 独立真值表：cards ≥2.00、audio ≥2.02、key ≥2.03、gesture ≥2.04，主版本优先。
const truthTable = `private data class Expectation(val version: String?, val cards: Boolean, val audio: Boolean, val key: Boolean, val gesture: Boolean)

private fun check(condition: Boolean, label: String) { checks++; if (!condition) throw AssertionError(label) }
private var checks = 0

fun main() {
    val table = listOf(
        Expectation("WS.1.99", false, false, false, false),
        Expectation("WS.2.00", true, false, false, false),
        Expectation("WS.2.01", true, false, false, false),
        Expectation("WS.2.02", true, true, false, false),
        Expectation("WS.2.03", true, true, true, false),
        Expectation("WS.2.04", true, true, true, true),
        Expectation("WS.2.05", true, true, true, true),
        Expectation("WS.2.32", true, true, true, true),
        Expectation("WS.2.33", true, true, true, true),
        Expectation("WS.2.34", true, true, true, true),
        Expectation("WS.2.100", true, true, true, true),
        Expectation("WS.3.00", true, true, true, true),
    )
    for (row in table) {
        check(meterVersionAtLeast(row.version, 2, 0) == row.cards, "speed cards on " + row.version)
        check(meterVersionAtLeast(row.version, 2, 2) == row.audio, "offline audio on " + row.version)
        check(meterVersionAtLeast(row.version, 2, 3) == row.key, "custom keys on " + row.version)
        check(meterVersionAtLeast(row.version, 2, 4) == row.gesture, "speed display gestures on " + row.version)
    }
    val invalid = listOf<String?>(null, "", "WS.2", "2.33", "WS.2.", "WS.x.yy", "ws.2.33", " WS.2.33", "WS.2.33 ", "WS.2.33\\n",
        "AE5I WS.2.33", "WS.99999999999999999999.1")
    for (version in invalid) {
        check(!meterVersionAtLeast(version, 0, 0), "invalid version must stay unsupported: " + version)
        check(!meterVersionAtLeast(version, 2, 4), "invalid version must stay unsupported: " + version)
    }
    check(!meterVersionAtLeast("WS.2.99", 2, 100), "minor version alone cannot pass a higher minor")
    check(meterVersionAtLeast("WS.3.00", 2, 100), "major version dominates the minor version")
    println("Kotlin meter version parity: " + checks + " assertions, 0 failed")
}
`;

const temp = mkdtempSync(path.join(tmpdir(), 'coui-meter-version-parity-'));
try {
  const source = path.join(temp, 'KotlinParity.kt');
  const classes = path.join(temp, 'classes');
  mkdirSync(classes, { recursive: true });
  writeFileSync(source, 'package io.github.lswlc33.zeehowebnext\n\n' + production.slice(start, end + 3) + '\n' + truthTable);
  run(['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-classpath', [std, annotations].join(path.delimiter), '-d', classes, source]);
  run(['-cp', [classes, std].join(path.delimiter), 'io.github.lswlc33.zeehowebnext.KotlinParityKt']);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
