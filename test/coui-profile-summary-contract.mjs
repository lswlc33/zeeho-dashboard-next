// Profile summary contract against the current shared page and Android host port.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sharedDir = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui');
const sourceDir = path.join(root, 'app-shell/webnext/src/main');
const read = relative => readFileSync(path.join(root, relative), 'utf8');
const page = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfilePage.kt');
const host = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt');
const sections = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSections.kt');
const models = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileModels.kt');
const androidHost = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidProfileHostPort.kt');
const checks = [
  [page, 'public fun SharedProfilePage('],
  [page, 'item("profile_notices")'],
  [page, 'item("user_card")'],
  [page, 'item("battery_card")'],
  [page, 'item("vehicle_props")'],
  [page, 'item("background_card")'],
  [page, 'item("login_card")'],
  [page, 'item("app_update")'],
  [host, 'public fun SharedProfileHost('],
  [host, 'val preview = profileFirstRunPreview('],
  [host, 'val model = preview ?: profileModelFromResponses('],
  [host, 'model = if (preview != null) model else model.copy(background = rememberProfileBackgroundModel(state))'],
  [host, 'avatar = avatar ?: { avatarModifier -> ProfileRemoteAvatar('],
  [host, 'repository.refreshProfile(month)'],
  [host, 'repository.featureIdentityCurrent(identity)'],
  [sections, 'internal fun ProfileBackgroundCard('],
  [androidHost, 'rememberAndroidProfileHostPort(repository: AppRepository)'],
  [androidHost, 'ProfileHostPort, ProfileSocialAvatarHost'],
  [androidHost, 'HomeVehicleImageCache.loadAvatar(host, url)'],
  [androidHost, 'repository.featureIdentityCurrent(identity)'],
];
for (const [source, expected] of checks) assert.ok(source.includes(expected), 'Missing shared profile contract: ' + expected);
assert.doesNotMatch(host + page + sections, /CouiDashboard|CouiProfileBackgroundCard|readProfileBackgroundSnapshot/);
console.log('PASS shared Profile page, Android host port and identity gated background wiring');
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
