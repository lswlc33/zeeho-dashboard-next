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
const sign = page.slice(page.indexOf('    fun runSignIn()'), page.indexOf('    fun runQuick()'));
assert.match(sign, /service\.signIn\(\)/);
assert.doesNotMatch(sign, /runDaily|single\.complete|claimPrize/);
assert.match(sign, /runner\?\.isActive == true/);
assert.match(sign, /repository\.state\.value\.demo/);
assert.match(page, /DisposableEffect\(identity\) \{ onDispose \{ runner\?\.cancel\(\) \} \}/);
const card = page.slice(page.indexOf('item(key = "signin")'), page.indexOf('item(key = "blindbox")'));
assert.match(card, /onClick = \{ confirmSign = true \}/);
assert.match(card, /R\.string\.ctp_sign/);
assert.doesNotMatch(card, /cat_task_quick|confirmQuick/);
assert.match(page, /show = confirmSign[\s\S]*?cat_task_signin_confirm[\s\S]*?onClick = \{ confirmSign = false; runSignIn\(\) \}/);
const log = page.slice(page.indexOf('item(key = "log")'), page.indexOf('/** 一键完成的确认框'));
assert.ok(log.indexOf('R.string.cat_task_quick') < log.indexOf('R.string.cat_task_log_title'));
assert.match(log, /modifier = Modifier\.fillMaxWidth\(\)\.padding\(horizontal = 16\.dp\)/);
assert.match(log, /materialBackdrop = false/);
assert.match(page, /LaunchedEffect\(identity, revealLog\)[\s\S]*?withFrameNanos[\s\S]*?scrollToItem/);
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
const local = readFileSync(path.join(root, 'app-shell/local.properties'), 'utf8');
const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || local.match(/^sdk\.dir=(.+)$/m)?.[1].trim().replaceAll('\\:', ':').replaceAll('\\\\', '\\');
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
  run(bin('java'), ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
    '-Xplugin=' + artifact('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20'),
    '-classpath', dependencies.join(path.delimiter), '-d', classes, ...targets.map(file => path.join(source, file)),
    path.join(root, 'test/CouiTasksPolishContract.kt')]);
  console.log('PASS: 两个任务页及真实 TaskService 通过 Android 37 / Compose / COUI 2.1.0 定向编译');
  run(bin('java'), ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', dependencies.join(path.delimiter),
    'io.github.lswlc33.zeehowebnext.CouiTasksPolishContractKt']);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
