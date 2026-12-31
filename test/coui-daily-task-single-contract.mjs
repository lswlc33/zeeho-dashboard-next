// 签到/每日任务：单条完成确认与真实执行链契约。
// 静态检查 + 生产 Kotlin 执行器的定向编译与合成宿主回归；不含真实账号、网络、设备或 iOS 构建。
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const read = relative => readFileSync(path.join(root, relative), 'utf8');
const page = read(ui + 'AndroidSystemTaskCapturePages.kt');
const runner = read(ui + 'TaskActionRunner.kt');
const confirmation = read(ui + 'TaskConfirmation.kt');
const host = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidSystemHostPort.kt');
let assertions = 0;
const has = (source, pattern, message) => { assert.match(source, pattern, message); assertions++; };
const lacks = (source, pattern, message) => { assert.doesNotMatch(source, pattern, message); assertions++; };

// 1. 单项确认分支：标题/正文/输入框都由所选任务决定，不再落到「一键完成」else。
const dialog = page.slice(page.indexOf('val confirmKind = taskConfirmKind('), page.indexOf('DialogButtonBar('));
assert.ok(dialog.length > 0, 'missing task confirmation dialog'); assertions++;
has(dialog, /TaskConfirmKind\.Quick -> stringResource\(Res\.string\.asp_cat_task_quick\)/, 'quick keeps its own title');
has(dialog, /TaskConfirmKind\.SinglePost -> stringResource\(Res\.string\.asp_cat_task_single_post_confirm\)/, 'single post copy');
has(dialog, /TaskConfirmKind\.SingleLike -> stringResource\(Res\.string\.asp_cat_task_single_like_confirm\)/, 'single like copy');
has(dialog, /TaskConfirmKind\.SingleShare -> stringResource\(Res\.string\.asp_cat_task_single_share_confirm\)/, 'single share copy');
has(dialog, /else -> stringResource\(Res\.string\.asp_cat_task_single_title, taskName\.ifBlank \{ taskCode \}\)/, 'single title names the task');
has(dialog, /if \(confirmKind\.showsContent\) InputPreference\(/, 'content input follows the kind');
has(page, /enabled = ready && confirmKind\.supported && !busy/, 'unsupported single task cannot be confirmed');
assert.equal((dialog.match(/asp_cat_task_quick_confirm/g) || []).length, 1, 'one-click body must not be reused for a single task'); assertions++;

// 2. ask() 只给 sign 准备票据；单条/一键/盲盒不得降级成签到。
const ask = page.slice(page.indexOf('    fun ask(action: String) {'), page.indexOf('    suspend fun noteText('));
assert.ok(ask.length > 0, 'missing ask()'); assertions++;
has(ask, /if \(action != "task\.sign"\) \{ confirmation = action; return \}/, 'non-sign actions only open the dialog');
has(ask, /prepareFeatureWrite\(identity, "signin"\)/, 'sign-in still prepares its ticket');
const afterSignGuard = ask.slice(ask.indexOf('if (action != "task.sign")'));
lacks(afterSignGuard, /confirmation = action\s*\n\s*else if/, 'no legacy sign-in fallback');
lacks(ask, /native \|\| action != "task\.sign"/, 'legacy action routing removed');

// 3. 确认后按所选任务执行，并回读刷新；页面传给平台的 code 必须来自按钮。
has(page, /else scope\.launch \{ runRepositoryAction\(action\) \}/, 'repository host runs the real task action');
has(page, /"task\.single" -> runner\.complete\(taskCode, content\.ifBlank \{ defaultPost \}\)/, 'single task uses the selected code');
has(page, /"task\.quick" -> runner\.completeAll\(content\.ifBlank \{ defaultPost \}\)/, 'quick runs every pending task');
has(page, /"task\.claim" -> runner\.claimPrize\(\)/, 'blind box has its own action');
has(page, /taskName = task\.name; ask\("task\.single"\)/, 'button captures the selected task name');
has(page, /session\.run\(action, systemArgs\("content"[\s\S]*?"code" to JsonPrimitive\(taskCode\)/, 'native host receives the selected code');
has(page, /loadCloud\(\)/, 'repository host reloads after execution');

// 4. 执行器本身：真实端点、单次 prepare/confirm、任务表回读，禁止伪造成功。
has(runner, /suspend fun complete\(code: String, content: String\): List<TaskNote>/, 'single entry');
has(runner, /"1026" -> notes \+= like\(\)/, 'like mapping');
has(runner, /"1024" -> notes \+= share\(\)/, 'share mapping');
has(runner, /"1023" -> notes \+= post\(content\)/, 'post mapping');
has(runner, /notes \+= verify\(code\)/, 'completion always verified');
has(runner, /completeFlag/, 'completion uses the server task flag');
has(runner, /post_like/, 'like write');
has(runner, /post_share/, 'share write');
has(runner, /adjust_by_share/, 'share points read');
has(runner, /post_publish/, 'post write');
has(runner, /post_delete/, 'safe delete');
has(runner, /PostRetained/, 'ambiguous post retained');
has(runner, /signin_prize/, 'blind box write');
lacks(runner, /[^A-Za-z]Text\(|Composable|LocalContext|android\./, 'runner stays platform-neutral');

// 5. Android 原生单条动作也按选中项回读并给结论。
has(host, /if \(action == "task\.single"\)[\s\S]*?completeFlag[\s\S]*?cat_task_verified/, 'native single readback');
has(host, /"task\.sign", "task\.quick", "task\.claim", "task\.single"/, 'native action wired');

// 6. 双语资源：新增键两边都有、格式占位一致、页面确实引用。
const resourcesBase = 'app-shell/composeApp/src/commonMain/composeResources/';
function resourceMap(locale) {
  const values = new Map();
  for (const file of readdirSync(path.join(root, resourcesBase + locale)).filter(name => name.endsWith('.xml'))) {
    for (const match of read(resourcesBase + locale + '/' + file).matchAll(/<string name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
      assert.ok(!values.has(match[1]), 'duplicate ' + locale + ' ' + match[1]);
      values.set(match[1], match[2]);
    }
  }
  return values;
}
const en = resourceMap('values');
const zh = resourceMap('values-zh');
for (const key of ['asp_cat_task_single_title', 'asp_cat_task_single_post_confirm', 'asp_cat_task_single_like_confirm',
  'asp_cat_task_single_share_confirm', 'asp_cat_task_single_unsupported',
  'asp_cat_task_note_signed', 'asp_cat_task_note_sign_failed', 'asp_cat_task_note_already', 'asp_cat_task_note_not_listed',
  'asp_cat_task_note_read_failed', 'asp_cat_task_note_auth', 'asp_cat_task_note_stale', 'asp_cat_task_note_square_failed',
  'asp_cat_task_note_write_failed', 'asp_cat_task_note_post_published', 'asp_cat_task_note_post_deleted',
  'asp_cat_task_note_post_retained', 'asp_cat_task_note_post_baseline_failed', 'asp_cat_task_note_verified',
  'asp_cat_task_note_verify_failed', 'asp_cat_task_note_claimed', 'asp_cat_task_note_claim_failed']) {
  assert.ok(en.has(key) && zh.has(key), 'missing bilingual task resource: ' + key); assertions++;
}
assert.notEqual(en.get('asp_cat_task_single_title'), en.get('asp_cat_task_quick'), 'single title must differ from one-click'); assertions++;
assert.match(en.get('asp_cat_task_single_title'), /%1\$s/); assert.match(zh.get('asp_cat_task_single_title'), /%1\$s/); assertions += 2;
for (const [key, value] of en) {
  if (!key.startsWith('asp_cat_task_')) continue;
  const placeholders = text => [...text.matchAll(/%\d+\$[sd]/g)].map(match => match[0]).sort();
  assert.deepEqual(placeholders(value), placeholders(zh.get(key)), 'placeholder mismatch: ' + key); assertions++;
}
for (const key of ['asp_cat_task_single_title', 'asp_cat_task_single_post_confirm', 'asp_cat_task_single_like_confirm',
  'asp_cat_task_single_share_confirm', 'asp_cat_task_single_unsupported', 'asp_cat_task_note_verified',
  'asp_cat_task_note_verify_failed']) {
  assert.ok(page.includes('Res.string.' + key), 'page must reference ' + key); assertions++;
}
for (const key of ['asp_cat_task_note_signed', 'asp_cat_task_note_sign_failed', 'asp_cat_task_note_already',
  'asp_cat_task_note_not_listed', 'asp_cat_task_note_read_failed', 'asp_cat_task_note_auth', 'asp_cat_task_note_stale',
  'asp_cat_task_note_square_failed', 'asp_cat_task_note_write_failed', 'asp_cat_task_note_post_published',
  'asp_cat_task_note_post_deleted', 'asp_cat_task_note_post_retained', 'asp_cat_task_note_post_baseline_failed',
  'asp_cat_task_note_claimed', 'asp_cat_task_note_claim_failed']) {
  assert.ok(page.includes('Res.string.' + key), 'note mapping missing ' + key); assertions++;
}

// 7. 生产执行器定向编译 + 合成宿主运行。
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', 'java') : 'java';
function artifact(group, name, version, extension = 'jar') {
  const directory = path.join(cache, group, name);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const directory2 = path.join(directory, candidate, hash);
      const file = readdirSync(directory2).find(entry => entry.endsWith('.' + extension) && !entry.includes('-sources') && !entry.includes('-all'));
      if (file) return path.join(directory2, file);
    }
  }
  throw new Error('Missing cached dependency: ' + group + ':' + name);
}
function run(command, args) {
  const result = spawnSync(command, args, { cwd: root, encoding: 'utf8', timeout: 180_000, maxBuffer: 8 * 1024 * 1024 });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status, 0, 'daily task single contract failed');
}
const compiler = [
  artifact('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'),
  artifact('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20'),
  artifact('org.jetbrains', 'annotations'),
  artifact('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'),
  artifact('org.jetbrains.kotlin', 'kotlin-reflect'),
  artifact('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.11.0'),
  artifact('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm', '1.12.0'),
  artifact('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm', '1.12.0'),
].join(path.delimiter);
const runtime = [
  artifact('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20'),
  artifact('org.jetbrains', 'annotations'),
  artifact('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm', '1.11.0'),
  artifact('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm', '1.12.0'),
  artifact('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm', '1.12.0'),
].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-daily-task-single-'));
try {
  const classes = path.join(temp, 'classes');
  mkdirSync(classes);
  const stub = path.join(temp, 'AppReplyStub.kt');
  writeFileSync(stub, `package io.github.lswlc33.zeehocoui.data

import kotlinx.serialization.json.*

/** Minimal synthetic declaration for the pure runner probe; the app compiles the real AppReply. */
data class AppReply(
    val ok: Boolean = false, val code: String = "", val message: String = "",
    val data: JsonElement? = null, val http: Int = 0, val auth: Boolean = false,
    val retained: Boolean = false, val stale: Boolean = false,
) {
    val live: Boolean get() = ok && !auth && !retained && !stale
    fun obj(): JsonObject = data as? JsonObject ?: JsonObject(emptyMap())
}
`);
  run(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
    'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
    '-classpath', runtime, '-d', classes,
    stub,
    path.join(root, ui + 'TaskActionRunner.kt'),
    path.join(root, ui + 'TaskConfirmation.kt'),
    path.join(root, 'test/CouiTaskRunnerProbe.kt')]);
  run(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp',
    classes + path.delimiter + runtime, 'io.github.lswlc33.zeehocoui.ui.CouiTaskRunnerProbeKt']);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
console.log('PASS: 单条任务确认分支、真实执行器与双语文案契约（' + assertions + ' 项静态断言 + 合成宿主执行回归）');