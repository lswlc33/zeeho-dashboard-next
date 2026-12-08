// Offline execution of actual social helpers and CouiModels against synthetic rows and real StateFlow.
// No production files, existing fixtures, Gradle cache entries, Android/Compose runtime or network are modified.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonBoundary from './CouiMigrationJsonStubs.mjs';

const options = process.argv.slice(2);
const mutations = ['--without-account-epoch', '--without-row-dedup', '--without-key-clear', '--reset-keys-after-clear'];
assert.ok(options.length <= 1 && options.every(option => mutations.includes(option)), 'Unknown social runtime contract option');
const mutation = options[0] || '';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const social = readFileSync(path.join(source, 'CouiSocialSheet.kt'), 'utf8').replace(/\r\n/g, '\n');

function declaration(name, kind = 'fun', required = true) {
  const pattern = new RegExp('^(?:internal|private) ' + kind + ' ' + name + '(?=[\\s(])', 'gm');
  const matches = [...social.matchAll(pattern)];
  if (!required && matches.length === 0) return '';
  assert.equal(matches.length, 1, 'Missing or ambiguous production declaration: ' + name);
  const start = matches[0].index;
  const remainder = social.slice(start + matches[0][0].length);
  // Kotlin top-level declarations start at column zero; nested members stay inside their owner.
  // Preserve complete production expression/block bodies and reject unsupported dependencies at compile time.
  const boundary = /\n(?=@|\/\*\*|(?:(?:internal|private|public) )?(?:fun |class |data class |object |val |const val ))/.exec(remainder);
  const end = boundary ? start + matches[0][0].length + boundary.index : social.length;
  return social.slice(start, end).trimEnd();
}
const helpers = [declaration('socialSessionMatches'), declaration('socialAppendRows'), declaration('SocialRowKeyRegistry', 'class')];
assert.ok(helpers.every(text => text.startsWith('internal ')), 'The agreed helper entrypoints must remain internal');
// Opt-in sensitivity controls alter one expression in the temporary extracted copy only.
// They must FAIL the contract. A negative control is not a production defect reproduction.
function replaceOnce(index, before, after) {
  assert.equal(helpers[index].split(before).length - 1, 1, 'Missing/ambiguous mutation anchor: ' + mutation);
  helpers[index] = helpers[index].replace(before, after);
}
if (mutation === '--without-account-epoch') replaceOnce(0, 'state.accountEpoch == accountEpoch', 'true');
if (mutation === '--without-row-dedup') replaceOnce(1, 'id.isBlank() || seen.add(id)', 'true');
if (mutation === '--without-key-clear') replaceOnce(2, 'keysByRow.clear()', 'Unit');
if (mutation === '--reset-keys-after-clear') replaceOnce(2, 'keysByRow.clear()', 'keysByRow.clear()\n        nextKey = 0L');
if (mutation) console.log('INFO extracted-copy sensitivity control (expected failure): ' + mutation);
if (helpers.some(text => /\bsocialId\s*\(/.test(text))) helpers.push(declaration('socialId'));
const imports = [...social.matchAll(/^import (?:java\.|kotlin\.|org\.json\.)[^\n]+$/gm)].map(match => match[0]);
const generated = 'package io.github.lswlc33.zeehowebnext\n\nimport org.json.JSONObject\n' +
  [...new Set(imports)].filter(text => text !== 'import org.json.JSONObject').join('\n') + '\n\n' + helpers.join('\n\n') + '\n';

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(dir).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(dir, candidate))) {
      const file = path.join(dir, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing local jar: ' + artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const executable = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
const java = executable('java');
const javac = executable('javac');
assert.ok(existsSync(java) && existsSync(javac), 'Missing local Java/Javac: ' + javaHome);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains', 'annotations');
const gson = jar('com.google.code.gson', 'gson');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
const prefix = 'coui-social-session-runtime-';
const temp = mkdtempSync(path.join(tmpdir(), prefix));
function run(command, args, label, timeout = 120000) {
  const result = spawnSync(command, args, { encoding: 'utf8', timeout, maxBuffer: 2 * 1024 * 1024 });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.error || result.status !== 0) throw Error(label + ': ' + (result.error?.message || result.stderr || result.status));
}
try {
  const classes = path.join(temp, 'classes');
  mkdirSync(classes);
  const jsonSources = Object.entries(jsonBoundary).map(([relative, text]) => {
    const file = path.join(temp, relative);
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, text);
    return file;
  });
  run(javac, ['-encoding', 'UTF-8', '--release', '17', '-cp', gson, '-d', classes, ...jsonSources], 'Synthetic JSON boundary compilation failed');
  const extracted = path.join(temp, 'ExtractedSocialHelpers.kt');
  writeFileSync(extracted, generated);
  const fixture = path.join(root, 'test/CouiSocialSessionRuntimeContract.kt');
  const runtime = [classes, std, coroutines, annotations, gson].join(path.delimiter);
  run(java, ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', runtime, '-d', classes,
    path.join(source, 'CouiModels.kt'), path.join(source, 'CouiRangePolicy.kt'), extracted, fixture], 'Production social helper compilation failed');
  run(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', runtime,
    'io.github.lswlc33.zeehowebnext.CouiSocialSessionRuntimeContractKt'], 'Social helper contract failed', 30000);
} finally {
  const resolved = path.resolve(temp);
  assert.equal(path.dirname(resolved), path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith(prefix));
  rmSync(resolved, { recursive: true, force: true });
}
