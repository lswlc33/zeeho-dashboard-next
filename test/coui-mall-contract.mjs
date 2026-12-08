// Runs actual production mall models/session/journal with synthetic repository replies.
// Offline: cached Kotlin/Gson/coroutines only; no Gradle, Android build, HTTP, or account/device access.
import assert from 'node:assert/strict';
import { existsSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  assert.ok(existsSync(folder), 'Missing offline dependency cache: ' + artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    const directory = path.join(folder, candidate);
    if (!existsSync(directory)) continue;
    for (const hash of readdirSync(directory)) {
      const file = path.join(directory, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact + (version ? ' ' + version : ''));
}
const executable = name => process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', name + (process.platform === 'win32' ? '.exe' : '')) : name;
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const gson = jar('com.google.code.gson', 'gson');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations, coroutines,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-mall-contract-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
const put = (name, text) => {
  const file = path.join(temp, name);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, text);
  return file;
};
function run(command, args) {
  const result = spawnSync(command, args, { cwd: root, encoding: 'utf8', timeout: 90000, maxBuffer: 4 * 1024 * 1024, windowsHide: true });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  assert.equal(result.status, 0, result.stderr || 'Mall model/session contract failed');
}
try {
  const javaFiles = Object.entries(jsonStubs).map(([name, text]) => put(name, text));
  run(executable('javac'), ['--release', '17', '-encoding', 'UTF-8', '-cp', gson, '-d', classes, ...javaFiles]);
  // Only the state delegate boundary is replaced; no production session/model behavior is copied here.
  const compose = put('androidx/compose/runtime/State.kt', [
    'package androidx.compose.runtime',
    'import kotlin.reflect.KProperty',
    'class MutableState<T>(var value: T)',
    'fun <T> mutableStateOf(value: T): MutableState<T> = MutableState(value)',
    'operator fun <T> MutableState<T>.getValue(owner: Any?, property: KProperty<*>): T = value',
    'operator fun <T> MutableState<T>.setValue(owner: Any?, property: KProperty<*>, value: T) { this.value = value }',
  ].join('\n'));
  const runtime = [classes, std, annotations, gson, coroutines].join(path.delimiter);
  const production = ['CouiModels.kt', 'CouiRangePolicy.kt', 'CouiMallModels.kt', 'CouiMallWriteJournal.kt', 'CouiMallSession.kt'];
  run(executable('java'), ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', runtime, '-d', classes,
    ...production.map(file => path.join(source, file)), compose, path.join(root, 'test/CouiMallContract.kt')]);
  run(executable('java'), ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', runtime,
    'io.github.lswlc33.zeehowebnext.CouiMallContractKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)), path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-mall-contract-'));
  rmSync(temp, { recursive: true, force: true });
}
