// 签到/任务页专项：真实生产 Kotlin 定向编译与离线协程回归；无 Gradle、设备、网络或真实账号。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const bin = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
function artifact(group, name, version, extension = 'jar') {
  const directory = path.join(cache, group, name);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const dir = path.join(directory, candidate, hash);
      const file = readdirSync(dir).find(file => file.endsWith('.' + extension) && !file.includes('-sources'));
      if (file) return path.join(dir, file);
    }
  }
  throw Error('Missing cached dependency: ' + group + ':' + name);
}
function run(command, args, cwd = root) {
  const result = spawnSync(command, args, { cwd, encoding: 'utf8', timeout: 60_000, maxBuffer: 4 * 1024 * 1024 });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status, 0, 'Tasks polish contract failed');
}
const page = readFileSync(path.join(source, 'CouiTasksPage.kt'), 'utf8');
const accountDefinition = readFileSync(path.join(source, 'CouiModels.kt'), 'utf8').match(/data class CouiAccount\([\s\S]*?\r?\n\)/)?.[0];
const accountIdentity = readFileSync(path.join(source, 'CouiAccountNamePolicy.kt'), 'utf8').match(/    fun sameIdentity\([\s\S]*?(?=\r?\n\r?\n    private fun clean)/)?.[0];
assert.ok(accountDefinition?.includes('confirmedName') && accountIdentity, 'Missing actual account metadata or identity policy');
const currentLine = page.split(/\r?\n/).find(line => line.trimStart().startsWith('fun isCurrent(): Boolean = '));
const previousLine = page.split(/\r?\n/).find(line => line.includes('if (repository.state.value.account == identity) {'));
const uiIdentityExpression = currentLine ? currentLine.trim().slice('fun isCurrent(): Boolean = '.length) : previousLine?.trim().slice(4, -3);
assert.ok(uiIdentityExpression, 'Missing production task-page identity predicate');
if (currentLine) {
  assert.ok(page.includes('remember(account?.id, account?.token, account?.userid, accountEpoch)'));
  const keyed = page.split(/\r?\n/).filter(line => line.includes(' by remember(identity'));
  assert.ok(keyed.length >= 11, 'Task identity state holders must stay covered');
  for (const line of keyed) assert.ok(line.includes('remember(identity, accountEpoch)'), 'Missing epoch state key: ' + line.trim());
  assert.ok(!page.includes('repository.state.value.account == identity') && !page.includes('repository.state.value.account != identity'), 'Every async result/confirmation gate must include the epoch predicate');
}
// 账号胶囊只切换本页查看目标：不得调用全局切换，且读写都把目标账号显式传下去。
const chip = page.slice(page.indexOf('item(key = "accounts")'), page.indexOf('val signData ='));
assert.ok(!page.includes('repository.selectAccount('), '任务页账号胶囊不得切换全局账号');
assert.ok(!chip.includes('selectAccount('), '账号胶囊不得复用首页的全局切号');
assert.match(page, /var viewingId by remember \{ mutableStateOf\(""\) \}/, '缺少本页查看目标状态');
assert.match(chip, /viewingId = target\.id/, '账号胶囊必须只改本页查看目标');
assert.match(page, /service\.read\(identity\)/);
assert.match(page, /service\.runDaily\(actualContent, identity\)/);
assert.match(page, /service\.claimPrize\(identity\)/);
assert.match(page, /single\.complete\(code, actualContent, identity\)/);

const sign = page.slice(page.indexOf('    fun runSignIn()'), page.indexOf('    fun runQuick()'));
assert.match(sign, /service\.signIn\(identity\)/);
assert.doesNotMatch(sign, /runDaily|single\.complete|claimPrize/);
assert.match(sign, /runner\?\.isActive == true/);
assert.match(sign, /repository\.state\.value\.demo/);
assert.match(page, /DisposableEffect\(identity, accountEpoch\)\s*\{\s*onDispose\s*\{\s*runner\?\.cancel\(\)\s+noticeJob\.cancel\(\)\s*\}\s*\}/);
assert.match(page, /val noticeJob = remember\(identity, accountEpoch\) \{ Job\(scope\.coroutineContext\[Job\]\) \}/);
const card = page.slice(page.indexOf('item(key = "signin")'), page.indexOf('item(key = "blindbox")'));
assert.match(card, /onClick = \{ confirmSign = true \}/);
assert.match(card, /R\.string\.ctp_sign/);
assert.doesNotMatch(card, /cat_task_quick|confirmQuick/);
assert.match(page, /show = confirmSign[\s\S]*?cat_task_signin_confirm[\s\S]*?onClick = \{ confirmSign = false; runSignIn\(\) \}/);
const log = page.slice(page.indexOf('item(key = "log")'), page.indexOf('/** 一键完成的确认框'));
assert.ok(log.indexOf('R.string.cat_task_quick') < log.indexOf('R.string.cat_task_log_title'));
assert.match(log, /modifier = Modifier\.fillMaxWidth\(\)\.padding\(horizontal = 16\.dp\)/);
assert.match(log, /materialBackdrop = false/);
assert.match(page, /LaunchedEffect\(identity(?:, accountEpoch)?, revealLog\)[\s\S]*?withFrameNanos[\s\S]*?scrollToItem/);
assert.match(page, /listState = listState/);
assert.match(page, /running = true\s+revealLog\+\+/);
assert.match(page, /running = false\s+revealLog\+\+/);
const sharedPage = readFileSync(path.join(source, 'CouiPage.kt'), 'utf8');
assert.match(sharedPage, /content\(\)[\s\S]*?item\(key = "coui_page_tail"\)/, '日志定位依赖共享列表尾部留白契约');
const resources = ['values', 'values-en'].map(locale => {
  const xml = readFileSync(path.join(root, 'app-shell/webnext/src/main/res', locale, 'strings_coui_tasks_polish.xml'), 'utf8');
  assert.match(xml, /^<\?xml[\s\S]*<resources>[\s\S]*<\/resources>\s*$/);
  return new Map([...xml.matchAll(/<string name="([^"]+)">([^<]+)<\/string>/g)].map(match => [match[1], match[2]]));
});
assert.deepEqual([...resources[0].keys()], [...resources[1].keys()]);
assert.equal(resources[0].get('ctp_sign'), '签到');
assert.equal(resources[1].get('ctp_sign'), 'Sign in');
for (const name of resources[0].keys()) assert.match(page, new RegExp('R\\.string\\.' + name + '\\b'));
console.log('PASS: 签到独立入口、原确认、一键按钮位置、日志定位与双语契约');
const std = artifact('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = artifact('org.jetbrains', 'annotations');
const coroutine = artifact('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const gson = artifact('com.google.code.gson', 'gson');
const compiler = [artifact('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  artifact('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), artifact('org.jetbrains.kotlin', 'kotlin-reflect'), coroutine].join(path.delimiter);
const local = path.join(root, 'app-shell/local.properties');
const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || (existsSync(local) ? readFileSync(local, 'utf8') : '').match(/^sdk\.dir=(.+)$/m)?.[1].trim().replaceAll('\\:', ':').replaceAll('\\\\', '\\');
assert.ok(sdk, 'Set ANDROID_HOME/ANDROID_SDK_ROOT or sdk.dir in app-shell/local.properties');
const android = ['android-37.0', 'android-37'].map(version => path.join(sdk, 'platforms', version, 'android.jar')).find(existsSync);
assert.ok(android, 'Missing local Android 37 SDK');
const temp = mkdtempSync(path.join(tmpdir(), 'coui-tasks-polish-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const javaFiles = [];
  const put = (relative, text) => {
    const file = path.join(temp, relative); mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); javaFiles.push(file);
  };
  for (const [relative, text] of Object.entries(jsonStubs)) put(relative, text);
  put('android/content/Context.java', 'package android.content; public class Context { public static final int MODE_PRIVATE=0; public Context getApplicationContext(){return this;} public String getString(int id){return "fixture-"+id;} public String getString(int id,Object...args){return "fixture-"+id;} private final SharedPreferences prefs=new SharedPreferences(); public SharedPreferences getSharedPreferences(String name,int mode){return prefs;} }');
  put('android/content/SharedPreferences.java', 'package android.content; import java.util.*; public class SharedPreferences { private final Map<String,String> data=new HashMap<>(); public String getString(String key,String fallback){return data.getOrDefault(key,fallback);} public Editor edit(){return new Editor();} public class Editor { public Editor putString(String key,String value){data.put(key,value);return this;} public boolean commit(){return true;} } }');
  const targets = ['CouiTasksPage.kt', 'CouiTasksPageSingle.kt', 'CouiTaskService.kt'];
  const resourceNames = [...new Set(targets.flatMap(file => [...readFileSync(path.join(source, file), 'utf8').matchAll(/R\.string\.(\w+)/g)].map(match => match[1])))];
  put('io/github/lswlc33/zeehowebnext/R.java', 'package io.github.lswlc33.zeehowebnext; public final class R { public static final class string {' + resourceNames.map((name, i) => 'public static final int ' + name + '=' + (i + 1) + ';').join('') + '} }');
  run(bin('javac'), ['-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '--release', '17', '-cp', gson, '-d', classes, ...javaFiles]);
  const dependencies = [classes, android, std, annotations, coroutine, gson];
  const ui = [
    ['androidx.compose.runtime', 'runtime-android'], ['androidx.compose.runtime', 'runtime-saveable-android'],
    ['androidx.compose.foundation', 'foundation-android'], ['androidx.compose.foundation', 'foundation-layout-android'],
    ...['ui', 'ui-unit', 'ui-geometry', 'ui-graphics', 'ui-text', 'ui-util'].map(name => ['androidx.compose.ui', name + '-android']),
    ['androidx.compose.animation', 'animation-android'], ['androidx.compose.animation', 'animation-core-android'],
    ...['coui-core', 'coui-ui', 'coui-preference', 'coui-icons', 'coui-squircle', 'coui-blur', 'coui-shader'].map(name => ['io.github.suqi8.coui.kmp', name + '-android']),
  ];
  for (const [group, name] of ui) {
    const directory = path.join(temp, name); mkdirSync(directory);
    run(bin('jar'), ['xf', artifact(group, name, group.startsWith('io.github.') ? '2.1.0' : '1.11.2', 'aar'), 'classes.jar'], directory);
    dependencies.push(path.join(directory, 'classes.jar'));
  }
  const uiIdentitySource = path.join(temp, 'TaskUiIdentity.kt');
  writeFileSync(uiIdentitySource, 'package io.github.lswlc33.zeehowebnext\n// Actual production account declaration, identity policy and page expression; no Compose runtime.\n' + accountDefinition + '\ninternal object CouiAccountNamePolicy {\n' + accountIdentity + '\n}\nfun actualTasksUiCurrent(repository: CouiRepository, identity: CouiAccount?, accountEpoch: Long): Boolean = ' + uiIdentityExpression + '\n');
  const block = (start, end) => {
    const from = page.indexOf(start), to = page.indexOf(end, from + start.length);
    assert.ok(from >= 0 && to > from, 'Missing production extraction boundary: ' + start);
    return page.slice(from, to);
  };
  const quickBody = block('    fun runQuick()', '    fun runPrize()');
  const prizeBody = block('    fun runPrize()', '    fun runOne(');
  const readHeader = '    LaunchedEffect(state.demo, identity, accountEpoch, refresh) {';
  const readBody = block(readHeader, '    // 日志始终').slice(readHeader.length).replace(/\r?\n    }\s*$/, '');
  const dispose = page.match(/DisposableEffect\(identity, accountEpoch\)\s*\{\s*onDispose\s*\{([\s\S]*?)\}\s*\}/);
  assert.ok(dispose, 'Missing actual task-page dispose body');
  const noticeJob = page.match(/val noticeJob = remember\(identity, accountEpoch\) \{ ([^\r\n]+) \}/)?.[1];
  const uiPublicationSource = path.join(temp, 'TaskPagePublicationProbe.kt');
  writeFileSync(uiPublicationSource, [
    'package io.github.lswlc33.zeehowebnext',
    'import android.content.Context',
    'import kotlinx.coroutines.*',
    '// Unchanged production runQuick/runPrize, read-effect body, identity predicate and dispose body.',
    '// Only Service Outcome, NativeStore IO and Snackbar are synthetic; no Compose runtime.',
    'internal class TaskPagePublicationProbe(val repository: CouiRepository, val scope: CoroutineScope, val context: Context, val service: TaskPublicationService, val snackbar: TaskNoticeProbe) {',
    '    val state = repository.state.value',
    '    val identity = state.account',
    '    val accountEpoch = state.accountEpoch',
    '    var snapshot: CouiTaskService.Snapshot? = null',
    '    var claimedToday = false',
    '    var prizeMessage: String? = null',
    '    var reading = false',
    '    var running = false',
    '    var runningCode = ""',
    '    var revealLog = 0',
    '    var content = "synthetic-confirmed-content"',
    '    var runner: Job? = null',
    ...(noticeJob ? ['    val noticeJob = ' + noticeJob] : []),
    '    val busy get() = reading || running || runningCode.isNotEmpty()',
    '    val logs = mutableListOf<Pair<String, List<Int>>>()',
    '    fun append(key: String?, ids: List<Int>) { if (key != null) logs += key to ids }',
    '    fun beijingDay() = "synthetic-day"',
    currentLine,
    quickBody, prizeBody,
    '    fun runInitialRead() { runner = scope.launch LaunchedEffect@ {' + readBody + '\n    } }',
    '    fun dispose() {' + dispose[1] + '}',
    '}',
  ].join('\n'));
  run(bin('java'), ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
    '-Xplugin=' + artifact('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20'),
    '-classpath', dependencies.join(path.delimiter), '-d', classes, ...targets.map(file => path.join(source, file)),
    path.join(root, 'test/CouiTasksPolishContract.kt'), uiIdentitySource, uiPublicationSource]);
  console.log('PASS: 两个任务页及真实 TaskService 通过 Android 37 / Compose / COUI 2.1.0 定向编译');
  run(bin('java'), ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', dependencies.join(path.delimiter),
    'io.github.lswlc33.zeehowebnext.CouiTasksPolishContractKt']);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
