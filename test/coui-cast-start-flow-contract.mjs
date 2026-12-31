// Compile and execute only the production cast start gate with the local Kotlin cache.
// Synthetic owners and callback outcomes keep this an offline helper contract, not Android acceptance.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sourceRoot = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source = path.join(sourceRoot, 'CouiCastStartFlow.kt');
const contract = path.join(root, 'test/CouiCastStartFlowContract.kt');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');

function jar(group, artifact, version) {
  const base = path.join(cache, group, artifact);
  if (!existsSync(base)) throw Error('Missing cached jar: ' + group + ':' + artifact + ':' + (version || 'cached'));
  const candidates = version ? [version] : readdirSync(base).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }));
  for (const candidate of candidates) {
    const versionDir = path.join(base, candidate);
    if (!existsSync(versionDir)) continue;
    for (const hash of readdirSync(versionDir)) {
      const file = path.join(versionDir, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + group + ':' + artifact + ':' + (version || 'latest'));
}

const javaHome = process.env.JAVA_HOME || (process.platform === 'win32' ? 'E:/Java/jdk-21.0.12.1+1' : '');
const java = javaHome ? path.join(javaHome, 'bin', process.platform === 'win32' ? 'java.exe' : 'java') : 'java';
if (javaHome) assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [
  jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'),
  stdlib,
  annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'),
  jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm'),
].join(path.delimiter);

const temp = mkdtempSync(path.join(tmpdir(), 'coui-cast-start-flow-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
function run(args, label) {
  const result = spawnSync(java, args, { encoding: 'utf8', timeout: 60000, maxBuffer: 2 * 1024 * 1024, windowsHide: true });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status, 0, label + ' failed');
}

try {
  run([
    '-Dfile.encoding=UTF-8',
    '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17',
    '-classpath', [stdlib, annotations].join(path.delimiter),
    '-d', classes,
    source,
    contract,
  ], 'Kotlin cast start flow compilation');
  run([
    '-Dfile.encoding=UTF-8',
    '-cp', [classes, stdlib].join(path.delimiter),
    'io.github.lswlc33.zeehowebnext.CouiCastStartFlowContract',
  ], 'Kotlin cast start flow behavior contract');
} finally {
  rmSync(temp, { recursive: true, force: true });
}
