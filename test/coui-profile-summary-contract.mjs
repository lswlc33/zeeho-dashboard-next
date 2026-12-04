// 离线编译并执行 Profile 实际使用的 Kotlin 纯策略；不运行 Gradle、不访问设备和真实账号。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sourceDir = path.join(root, 'app-shell/webnext/src/main');
const dashboard = readFileSync(path.join(sourceDir, 'java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt'), 'utf8');
const reader = dashboard.slice(dashboard.indexOf('private fun readProfileBackgroundSnapshot'), dashboard.indexOf('private fun daysBetween'));
const sharedProfile = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfilePage.kt'), 'utf8');
assert.ok(sharedProfile.includes('item("background_card") { backgroundContent() }') &&
  dashboard.includes('SharedProfilePage(') && dashboard.includes('backgroundContent = {') &&
  dashboard.includes('CouiProfileBackgroundCard('), 'The Profile tab must render the real Android background status card through the shared page');
for (const source of ['NativeStore.autoTime(context)', 'NativeStore.autoTaskPool(context)', 'NativeStore.autoTaskSettings(context, it.id)',
  'NativeStore.notifyGroupIds()', 'NativeStore.notifyOn(context, group)', 'BackgroundProtection.snapshot(context)',
  'RootSupervisor.status(context)', 'root?.opt("rootGranted") as? Boolean', 'Notify.allowed(context)',
  'isIgnoringBatteryOptimizations(context.packageName)', 'AlarmScheduler.exactAllowed(context)',
  'it.enabled && it.granted && it.attached', 'NativeStore.sameAccount(context, session)', 'NativeStore.sameVehicle(context, session)']) {
  assert.ok(reader.includes(source), 'Production adapter lost real source: ' + source);
}
assert.ok(reader.includes('root?.optString("state") == "checking") null'), 'Pending root checks must remain unverified');
assert.ok(!reader.includes('RootSupervisor.request'), 'Reading a summary must not request root');
const card = readFileSync(path.join(sourceDir, 'java/io/github/lswlc33/zeehowebnext/CouiProfileBackgroundCard.kt'), 'utf8');
assert.ok(card.includes('CardListGroup'), 'Use existing COUI grouped preferences');
assert.equal((card.match(/BackgroundPreference\(/g) || []).length - 1, 3, 'Keep three background entry rows');
assert.ok(card.includes('endActions = { BackgroundStatusTag(status, label) }'), 'Each row needs its right-aligned status');
assert.ok(card.includes('Icon(icon, null, Modifier.size(24.dp), tint = COUITheme.colorScheme.labelPrimary)'), 'Use bare, theme-tinted feature icons');
assert.ok(!card.includes('.background('), 'Do not draw a background behind feature icons');
for (const expected of ['R.drawable.ic_background_sync', 'COUIIcons.Tasks', 'COUIIcons.Alarm',
  'guardIndicator(guard)', 'taskIndicator(tasks)', 'notificationIndicator(notifications, notificationsAllowed)',
  'onOpen("background")', 'onOpen("automation")', 'onOpen("notifications")']) {
  assert.ok(card.includes(expected), 'Background card lost: ' + expected);
}
const localeStrings = ['values', 'values-en'].map(locale => {
  const xml = readFileSync(path.join(sourceDir, 'res', locale, 'strings_coui_profile_summary.xml'), 'utf8');
  return new Map([...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)].map(match => [match[1], match[2]]));
});
assert.deepEqual([...localeStrings[0].keys()].sort(), [...localeStrings[1].keys()].sort(), 'Bilingual resource keys must match');
for (const key of localeStrings[0].keys()) {
  const formats = localeStrings.map(strings => (strings.get(key).match(/%[1-9]\$[ds]/g) || []).sort());
  assert.deepEqual(formats[0], formats[1], 'Bilingual format arguments must match: ' + key);
}
assert.equal(localeStrings[0].get('cps_guard_root'), 'ROOT');
assert.equal(localeStrings[1].get('cps_guard_root'), 'ROOT');
for (const key of ['cps_guard_unknown_short', 'cps_guard_running', 'cps_guard_scheduled']) {
  assert.equal([...localeStrings[0].get(key)].length, 3, 'Compact Chinese guard status: ' + key);
}
for (const match of (dashboard + card).matchAll(/R\.string\.(cps_\w+)/g)) assert.ok(localeStrings[0].has(match[1]), 'Missing summary resource: ' + match[1]);
for (const locale of ['values', 'values-en']) {
  const dir = path.join(sourceDir, 'res', locale);
  const resources = readdirSync(dir).filter(file => file.endsWith('.xml')).map(file => readFileSync(path.join(dir, file), 'utf8')).join('\n');
  for (const match of card.matchAll(/R\.string\.(\w+)/g)) {
    assert.ok(resources.includes(`name="${match[1]}"`), `Missing ${locale} label: ${match[1]}`);
  }
}
console.log('PASS Profile 接线及中英资源契约');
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
const temp = mkdtempSync(path.join(tmpdir(), 'coui-profile-summary-'));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
const source = path.join(sourceDir, 'java/io/github/lswlc33/zeehowebnext/CouiProfileSummary.kt');
const contract = path.join(root, 'test/CouiProfileSummaryContract.kt');
const commands = [
  { command: java, args: ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-classpath', [std, annotations].join(path.delimiter), '-d', classes, source, contract] },
  { command: java, args: ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', [classes, std].join(path.delimiter),
    'io.github.lswlc33.zeehowebnext.CouiProfileSummaryContractKt'] },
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
      assert.equal(result.status, 0, 'Kotlin Profile summary regression failed');
    }
  } finally { rmSync(temp, {recursive: true, force: true}); }
}
