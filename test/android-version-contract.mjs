import assert from 'node:assert/strict';
import {spawnSync} from 'node:child_process';
import {copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {nextVersion,planVersion} from '../tools/android-version.mjs';
for (const [before,impact,after] of [
 ['0.1.1','patch','0.1.2'], ['0.1.1','minor','0.2.0'], ['0.1.1','major','1.0.0'],
 ['0.1.98','patch','0.2.0'], ['0.1.99','patch','0.2.0'], ['0.98.98','patch','1.0.0'],
 ['0.98.1','minor','1.0.0'], ['99.98.98','patch','100.0.0'],
]) assert.equal(nextVersion(before,impact),after);
assert.deepEqual(planVersion({versionName:'0.1.1',versionCode:2},'minor',[{versionName:'0.1.2',apkCode:8,state:'reserved'}]),{versionName:'0.2.0',versionCode:9});
assert.deepEqual(planVersion({versionName:'0.1.1',versionCode:2},'patch',[{versionName:'0.2.0',versionCode:7}]),{versionName:'0.2.1',versionCode:8});
for(const version of ['1.2','1.2.100','1.100.0','1.02.3','-1.2.3'])assert.throws(()=>nextVersion(version,'patch'));
assert.throws(()=>nextVersion('1.2.3','other'));
assert.throws(()=>planVersion({versionName:'1.0.0',versionCode:2100000000},'patch'));
assert.throws(()=>planVersion({versionName:'1.0.0',versionCode:2},'patch',[{apkCode:'3'}]));
// 原样复制生产CLI并运行真实plan子进程，隔离默认目录、环境变量和检查点，禁止碰真实版本源。
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const realGradle = path.join(root, 'app-shell/gradle.properties');
const beforeGradle = readFileSync(realGradle);
const temporaryRoot = path.resolve(tmpdir());
const fixture = mkdtempSync(path.join(temporaryRoot, 'coui-version-cli-'));
const fixtureRoot = path.join(fixture, 'repo with spaces');
const fixtureTool = path.join(fixtureRoot, 'tools/android-version.mjs');
const fixtureGradle = path.join(fixtureRoot, 'app-shell/gradle.properties');
const sourceText = 'webnext.versionCode=3\r\nwebnext.versionName=0.1.98\r\n';
const sourceVersion = {versionCode: 3, versionName: '0.1.98'};
const env = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
  !['COUI_PUBLISHED_MANIFEST', 'COUI_RELEASE_CHECKPOINT'].includes(key.toUpperCase())));

function writeManifest(name, value) {
  const file = path.join(fixture, name);
  mkdirSync(path.dirname(file), {recursive: true});
  writeFileSync(file, JSON.stringify(value) + '\n');
  return file;
}
function runPlan(args = [], overrides = {}) {
  const result = spawnSync(process.execPath, [fixtureTool, 'plan', 'patch', ...args], {
    cwd: fixture,
    env: {...env, ...overrides},
    encoding: 'utf8',
    timeout: 10_000,
    windowsHide: true,
  });
  if (result.error) throw result.error;
  assert.equal(readFileSync(fixtureGradle, 'utf8'), sourceText, 'plan不能改写临时版本源');
  return result;
}
function assertPlan(result, expected, description) {
  assert.equal(result.status, 0, description + ': ' + result.stderr);
  assert.equal(result.stderr, '', description + '不应输出错误');
  assert.deepEqual(JSON.parse(result.stdout), {
    impact: 'patch', source: sourceVersion, next: expected, changed: false,
  }, description);
}

try {
  mkdirSync(path.dirname(fixtureTool), {recursive: true});
  mkdirSync(path.dirname(fixtureGradle), {recursive: true});
  copyFileSync(path.join(root, 'tools/android-version.mjs'), fixtureTool);
  writeFileSync(fixtureGradle, sourceText);

  // 无ENV、无显式路径、无兄弟产物时必须拒绝，不能输出一个未核对高水位的计划。
  const missing = runPlan();
  assert.notEqual(missing.status, 0, '缺少已发布清单必须拒绝plan');
  assert.match(missing.stderr, /找不到已发布清单/);
  assert.equal(missing.stdout, '', '拒绝时不能输出版本计划');

  writeManifest('zeeho-3d-models/app/version3.json', {versionName: '1.2.3', versionCode: 40});
  assertPlan(runPlan(), {versionName: '1.2.4', versionCode: 41}, '默认兄弟清单高水位');

  const published = writeManifest('outside worktree/published explicit.json', {versionName: '2.4.98', versionCode: 80});
  const missingManifest = path.join(fixture, 'missing-manifest.json');
  assertPlan(runPlan(['--published', published], {COUI_PUBLISHED_MANIFEST: missingManifest}),
    {versionName: '2.5.0', versionCode: 81}, '显式清单覆盖缺失ENV并支持跨worktree路径');

  const configured = writeManifest('published env.json', {versionName: '3.98.98', versionCode: 90});
  assertPlan(runPlan([], {COUI_PUBLISHED_MANIFEST: configured}),
    {versionName: '4.0.0', versionCode: 91}, 'ENV清单优先于兄弟产物并按99进位');

  const checkpoint = writeManifest('checkpoint.json', {versionName: '2.0.0', apkCode: 120, state: 'reserved'});
  assertPlan(runPlan([], {COUI_PUBLISHED_MANIFEST: configured, COUI_RELEASE_CHECKPOINT: checkpoint}),
    {versionName: '4.0.0', versionCode: 121}, 'ENV发布版本与checkpoint构建号分别取最高值');

  const invalidConfigured = runPlan([], {COUI_PUBLISHED_MANIFEST: missingManifest});
  assert.notEqual(invalidConfigured.status, 0, '指定ENV清单缺失时不能悄悄退回兄弟产物');
  assert.match(invalidConfigured.stderr, /找不到已发布清单/);
  assert.equal(invalidConfigured.stdout, '', '缺失ENV清单不能输出版本计划');
} finally {
  // 只清理由本测试创建的tmp子目录；即便CLI失败也核对真实gradle未变。
  try {
    assert.equal(path.dirname(path.resolve(fixture)), temporaryRoot);
    assert.ok(path.basename(fixture).startsWith('coui-version-cli-'));
    rmSync(fixture, {recursive: true, force: true});
  } finally {
    assert.deepEqual(readFileSync(realGradle), beforeGradle, 'CLI契约不能修改真实gradle.properties');
  }
}
console.log('PASS Android version: 18 unit cases + 6 real plan CLI cases; missing manifest, sibling/explicit/ENV/checkpoint high water; gradle unchanged');
