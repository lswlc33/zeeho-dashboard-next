// Offline compilation of the real launcher shortcut policy; source wiring contracts only for Android/Compose.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sourceDir = path.join(root, 'app-shell/webnext/src/main');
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
const temp = mkdtempSync(path.join(tmpdir(), 'coui-shortcut-'));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
const source = path.join(sourceDir, 'java/io/github/lswlc33/zeehowebnext/CouiShortcutRequest.kt');
const contract = path.join(root, 'test/CouiShortcutContract.kt');
const read = name => readFileSync(path.join(sourceDir, 'java/io/github/lswlc33/zeehowebnext', name), 'utf8');
const activity = read('CouiMainActivity.kt');
assert.match(activity, /override fun onNewIntent[\s\S]*?acceptShortcut\(intent\)/);
assert.match(activity, /restore = savedInstanceState != null/);
assert.match(activity, /override fun onPause\(\)[\s\S]*?shortcutRequest\?\.cancel\(\)[\s\S]*?shortcutRequest = null/);
assert.match(activity, /setIntent\(Intent\(this, CouiMainActivity::class.java\)\.setAction\(Intent.ACTION_MAIN\)\)/);
const page = read('CouiShortcutPage.kt');
assert.match(page, /try \{ repository.refresh\(\) \}/);
assert.match(page, /fresh == null \|\| !fresh.ok \|\| fresh === before/);
assert.equal((page.match(/=== frozen.lockObservation/g) || []).length, 2);
assert.match(page, /NativeStore.sameVehicle\(context, frozen.session\)/);
assert.match(page, /NativeStore.receiptState\(frozen.session\) == 1/);
assert.match(page, /request.confirm\(command, shortcutIdentity\(repository.state.value\)\)/);
assert.match(page, /request.onCancel = \{ sendingJob\?\.cancel\(\) \}/);
const xml = readFileSync(path.join(sourceDir, 'res/xml/shortcuts.xml'), 'utf8');
assert.equal((xml.match(/<shortcut\s/g) || []).length, 4);
assert.ok(!/android:flags\s*=/.test(xml), 'Static shortcut intent XML cannot declare android:flags');
assert.ok(!/<extra|<data|token|VIN|userid|accountId/i.test(xml));
assert.match(xml, /shortcut.lock_control/);
const manifest = readFileSync(path.join(sourceDir, 'AndroidManifest.xml'), 'utf8');
assert.match(manifest, /android.app.shortcuts/);
assert.match(manifest, /android:launchMode="singleTop"/);
const legacy = read('ActionActivity.java');
const forward = legacy.indexOf('CouiLauncherShortcuts.forwardLegacy');
assert.ok(forward > 0 && forward < legacy.indexOf('String secret ='));
assert.match(read('CouiLauncherShortcuts.kt'), /removeDynamicShortcuts\(legacy\)/);
const zh = readFileSync(path.join(sourceDir, 'res/values/strings_shortcuts.xml'), 'utf8');
const en = readFileSync(path.join(sourceDir, 'res/values-en/strings_shortcuts.xml'), 'utf8');
const keys = text => [...text.matchAll(/<string name="([^"]+)"/g)].map(m=>m[1]).sort();
assert.deepEqual(keys(zh), keys(en));
const allResources = readdirSync(path.join(sourceDir, 'res/values')).filter(n=>n.endsWith('.xml')).map(n=>readFileSync(path.join(sourceDir,'res/values',n),'utf8')).join('\n');
for (const m of page.matchAll(/R.string.(\w+)/g)) assert.ok(allResources.includes('name="'+m[1]+'"'), 'Missing resource '+m[1]);
console.log('PASS shortcut cold/warm lifecycle wiring, fresh lock observation gates, sanitized metadata, legacy forwarding and bilingual resources (source contracts)');
const commands = [
  { command: java, args: ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [std, annotations].join(path.delimiter), '-d', classes, source, contract] },
  { command: java, args: ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', [classes, std].join(path.delimiter),
    'io.github.lswlc33.zeehowebnext.CouiShortcutContractKt'] },
];
if (process.argv[2] === '--prepare') {
  assert.ok(process.argv[3], 'Provide the command manifest path');
  writeFileSync(process.argv[3], JSON.stringify(commands, null, 2));
  console.log('Prepared offline compiler commands:', process.argv[3]);
} else {
  try {
    for (const {command, args} of commands) {
      const result = spawnSync(command, args, {encoding: 'utf8', timeout: 60000, maxBuffer: 2*1024*1024});
      if (result.error) throw result.error;
      if (result.stdout) process.stdout.write(result.stdout);
      if (result.stderr) process.stderr.write(result.stderr);
      assert.equal(result.status, 0, 'Kotlin shortcut regression failed');
    }
  } finally { rmSync(temp, {recursive: true, force: true}); }
}