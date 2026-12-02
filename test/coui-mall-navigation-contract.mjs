// Executes the production mall navigation helper using only cached Kotlin/JDK artifacts.
// All destinations are synthetic; no repository, tokens, accounts or network are available.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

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
const java = path.join(javaHome, 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local Java: ' + javaHome);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);
let resourceChecks = 0;
function resourceMap(locale) {
  const xml = readFileSync(path.join(root, 'app-shell/webnext/src/main/res', locale, 'strings_coui_mall.xml'), 'utf8');
  const result = new Map();
  for (const match of xml.matchAll(new RegExp('<string name="(cmall_[a-z0-9_]+)">([^]*?)</string>', 'g'))) {
    assert.ok(!result.has(match[1]), 'Duplicate resource: ' + match[1]); resourceChecks++;
    assert.ok(match[2].trim(), 'Blank resource: ' + match[1]); resourceChecks++;
    result.set(match[1], match[2]);
  }
  return result;
}
const zh = resourceMap('values'), en = resourceMap('values-en');
assert.deepEqual([...zh.keys()].sort(), [...en.keys()].sort()); resourceChecks++;
for (const [key, value] of zh) {
  assert.deepEqual([...value.matchAll(/%[0-9]+[$][ds]/g)].map(match => match[0]).sort(),
    [...en.get(key).matchAll(/%[0-9]+[$][ds]/g)].map(match => match[0]).sort(), 'Format arguments differ: ' + key); resourceChecks++;
}
const page = readFileSync(path.join(source, 'CouiMallPage.kt'), 'utf8');
for (const match of page.matchAll(/R[.]string[.](cmall_[a-z0-9_]+)/g)) {
  assert.ok(zh.has(match[1]) && en.has(match[1]), 'Missing referenced bilingual resource: ' + match[1]); resourceChecks++;
}
assert.ok(page.includes('mallWriteJournal(context)') && page.includes('journal = journal'), 'UI binds persistent uncertainty journal'); resourceChecks++;
assert.ok(page.includes('session::reconcileWrites'), 'Unknown writes expose reconciliation'); resourceChecks++;
assert.ok(page.includes('val canWrite = !session.busy && !session.writeUncertain && !session.orderUncertain'), 'Mutation controls respect unknown outcomes'); resourceChecks++;
const models = readFileSync(path.join(source, 'CouiMallModels.kt'), 'utf8');
const declarations = ['internal enum class CouiMallScreen', 'internal data class CouiMallDestination'].map(start => {
  const rows = models.split(String.fromCharCode(10)).filter(line => line.startsWith(start));
  assert.equal(rows.length, 1, 'Unique production route declaration: ' + start);
  return rows[0];
}).join(String.fromCharCode(10));
const prefix = 'coui-mall-navigation-';
const temp = mkdtempSync(path.join(tmpdir(), prefix));
function run(args, label) {
  const result = spawnSync(java, args, { encoding: 'utf8', timeout: 60000, maxBuffer: 2 * 1024 * 1024 });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  if (result.error || result.status !== 0) throw Error(label + ': ' + (result.error?.message || result.status));
}
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const boundary = path.join(temp, 'MallRouteBoundary.kt');
  writeFileSync(boundary, ['package io.github.lswlc33.zeehowebnext', declarations, ''].join(String.fromCharCode(10)));
  const runtime = [classes, std, annotations].join(path.delimiter);
  run(['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-jvm-target', '17', '-classpath', runtime, '-d', classes, boundary, path.join(source, 'CouiMallNavigation.kt'),
    path.join(root, 'test/CouiMallNavigationContract.kt')], 'Production mall navigation compilation failed');
  run(['-Dfile.encoding=UTF-8', '-cp', runtime, 'io.github.lswlc33.zeehowebnext.CouiMallNavigationContractKt'], 'Mall navigation contract failed');
  console.log('Mall resources/UI boundary: ' + resourceChecks + ' offline checks passed (' + zh.size + ' bilingual keys)');
} finally {
  const resolved = path.resolve(temp);
  assert.equal(path.dirname(resolved), path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith(prefix));
  rmSync(resolved, { recursive: true, force: true });
}
