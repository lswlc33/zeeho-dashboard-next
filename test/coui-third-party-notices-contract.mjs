// 许可证专项离线契约：实际资产 + 隔离副本；不联网、不运行 Gradle、不改正式资产。
import assert from 'node:assert/strict';
import { cpSync, existsSync, mkdtempSync, readFileSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const tool = path.join(root, 'tools/coui-third-party-notices.mjs');
const assets = path.join(root, 'app-shell/webnext/src/main/assets/third-party-notices');
const viewerAssets = path.join(root, 'app-shell/webnext/src/main/assets/vehicle-viewer');
const browserManifest = JSON.parse(readFileSync(path.join(assets, 'vehicle-viewer-assets.json'), 'utf8'));
const reviewPath = path.join(root, 'tools/coui-third-party-notices-review.json');
const inventory = JSON.parse(readFileSync(path.join(assets, 'inventory.json'), 'utf8'));
const review = JSON.parse(readFileSync(reviewPath, 'utf8'));
const report = readFileSync(path.join(assets, 'THIRD-PARTY-NOTICES.txt'), 'utf8');
const temp = mkdtempSync(path.join(tmpdir(), 'coui-notices-contract-'));
let checks = 0;
function check(label, fn) { fn(); checks++; console.log('PASS ' + label); }
function invoke(args, { ok = true, contains } = {}) {
  const result = spawnSync(process.execPath, [tool, ...args], {
    encoding: 'utf8', timeout: 30000, windowsHide: true, maxBuffer: 2 * 1024 * 1024,
  });
  assert.ifError(result.error);
  const output = result.stdout + result.stderr;
  if (ok) assert.equal(result.status, 0, output);
  else assert.notEqual(result.status, 0, '应拒绝该材料：' + output);
  if (contains) assert.match(output, contains);
  return output;
}
function isolated(name) {
  const target = path.join(temp, name); cpSync(assets, target, { recursive: true }); return target;
}
function mutateInventory(out, fn) {
  const file = path.join(out, 'inventory.json');
  const value = JSON.parse(readFileSync(file, 'utf8')); fn(value); writeFileSync(file, JSON.stringify(value));
}
function python(code, args) {
  const r = spawnSync(process.env.COUI_NOTICES_PYTHON || 'python', ['-X', 'utf8', '-c', code, ...args], {
    encoding: 'utf8', timeout: 30000, windowsHide: true,
  });
  assert.ifError(r.error); assert.equal(r.status, 0, r.stderr);
}
try {
  check('冻结资产可离线复核', () => invoke(['check']));
  check('计数及第一方归属准确', () => {
    assert.equal(inventory.rawRows, 121);
    assert.equal(inventory.uniqueArtifacts, 121);
    assert.equal(inventory.duplicateRows, 0);
    assert.equal(inventory.components.filter(c => c.kind === 'third-party').length, 120);
    const own = inventory.components.filter(c => c.kind === 'first-party');
    assert.equal(own.length, 1); assert.equal(own[0].coordinate, 'io.github.lswlc33:zeeho-native-shared:1.0.0');
    assert.equal(own[0].review, undefined); assert.deepEqual(own[0].pomChain, []);
    assert.equal(Object.keys(review.components).length, 120);
    assert.deepEqual(inventory.unresolved, []); assert.equal(inventory.status, 'complete');
  });
  check('复合许可和必要 NOTICE 原文确实留存', () => {
    for (const expression of ['MIT AND Apache-2.0', 'Apache-2.0 AND MPL-2.0', 'Apache-2.0 AND BSD-3-Clause AND BSL-1.0']) assert.ok(report.includes(expression));
    for (const term of ['Boost Software License', 'Stephen Colebourne', 'QOS.ch', 'Mozilla Public License', 'Copyright 2021 Google LLC', 'kotlinx.serialization library.', 'kotlinx-io library.']) assert.ok(report.includes(term), term);
    for (const id of ['org.maplibre.gl:android-sdk:13.8.0', 'com.google.code.gson:gson:2.10.1', 'com.jakewharton.timber:timber:5.0.1', 'org.bouncycastle:bcprov-jdk18on:1.87']) assert.ok(report.includes(id), id);
    assert.ok(report.startsWith('几何面板 / Third-party notices'));
    assert.ok(!report.includes('\uFFFD'));
    const psl = inventory.documents['okhttp-PSL-SOURCE'];
    const source = readFileSync(path.join(assets, psl.file), 'utf8');
    assert.match(source, /Mozilla Public/); assert.match(source, /VERSION: 2024-11-26/);
  });
  check('父 POM 继承证据保留', () => {
    const guava = inventory.components.find(c => c.coordinate === 'com.google.guava:listenablefuture:1.0');
    assert.equal(guava.pomChain[0].declaredLicenses.length, 0);
    assert.equal(guava.pomChain[1].coordinate, 'com.google.guava:guava-parent:26.0-android');
    const slf4j = inventory.components.find(c => c.coordinate === 'org.slf4j:slf4j-api:2.0.19');
    assert.equal(slf4j.pomChain.at(-1).coordinate, 'org.slf4j:slf4j-bom:2.0.19');
    assert.ok(slf4j.artifacts[0].embeddedNotices.some(n => n.entry === 'META-INF/LICENSE.txt'));
  });
  check('只有 POM 名称而未经复核的新组件仍阻断', () => {
    const out = isolated('unknown-component');
    mutateInventory(out, v => {
      const c = structuredClone(v.components.find(c => c.kind === 'third-party'));
      c.coordinate = 'example.fixture:unreviewed:1.0.0';
      for (const a of c.artifacts) a.coordinate = c.coordinate;
      delete c.review; v.components.push(c); v.uniqueArtifacts += c.artifacts.length; v.rawRows += c.artifacts.length;
    });
    invoke(['generate', '--out', out], { ok: false, contains: /未逐坐标复核/ });
    const result = JSON.parse(readFileSync(path.join(out, 'inventory.json'), 'utf8'));
    assert.equal(result.status, 'blocked');
  });
  check('缺少完整许可文本即拒绝', () => {
    const out = isolated('missing-license');
    unlinkSync(path.join(out, inventory.documents['kotlin-boost-LICENSE'].file));
    invoke(['check', '--out', out], { ok: false });
  });
  check('POM 原文遭改写即拒绝', () => {
    const out = isolated('changed-pom');
    const c = inventory.components.find(c => c.kind === 'third-party');
    const file = path.join(out, c.pomChain[0].file); writeFileSync(file, readFileSync(file, 'utf8') + '\n<!-- changed -->');
    invoke(['check', '--out', out], { ok: false, contains: /哈希或长度不匹配/ });
  });
  check('artifact 内容偏离已复核哈希即拒绝', () => {
    const out = isolated('changed-artifact');
    mutateInventory(out, v => { v.components.find(c => c.kind === 'third-party').artifacts[0].sha256 = '0'.repeat(64); });
    invoke(['generate', '--out', out], { ok: false, contains: /artifact 内容与复核记录不同/ });
  });
  check('未知组件不能假冒第一方排除', () => {
    const out = isolated('fake-first-party');
    mutateInventory(out, v => { v.components.find(c => c.kind === 'third-party').kind = 'first-party'; });
    invoke(['check', '--out', out], { ok: false, contains: /第一方\/第三方分类无效/ });
  });
  check('重复记录和错误计数即拒绝', () => {
    const out = isolated('wrong-count');
    mutateInventory(out, v => { v.uniqueArtifacts++; });
    invoke(['check', '--out', out], { ok: false, contains: /计数不一致/ });
  });
  check('Windows 本机路径不能入包且 HTTPS 不误报', () => {
    const out = isolated('local-path'); writeFileSync(path.join(out, 'extra.txt'), 'C:\\Users\\fixture\\build\\classes');
    invoke(['check', '--out', out], { ok: false, contains: /本机绝对路径/ });
  });
  check('UTF-8 替换字符即拒绝', () => {
    const out = isolated('replacement-character'); writeFileSync(path.join(out, 'extra.txt'), '\uFFFD');
    invoke(['check', '--out', out], { ok: false, contains: /U\+FFFD/ });
  });
  check('与本次完整 runtime 清单不一致即拒绝', () => {
    const runtime = path.join(temp, 'wrong-runtime.json');
    const archive = path.join(temp, 'empty.jar');
    python('import sys,zipfile\nwith zipfile.ZipFile(sys.argv[1],"w") as z:z.writestr("empty.txt","fixture")', [archive]);
    writeFileSync(runtime, JSON.stringify([{ group: 'example.fixture', name: 'fixture', version: '1.0.0', artifact: 'fixture', classifier: null, type: 'jar', file: archive }]));
    invoke(['check', '--runtime', runtime], { ok: false, contains: /runtime artifact 清单\/哈希与 notices 不一致/ });
    const row = { group: 'io.github.lswlc33', name: 'zeeho-native-shared', version: '1.0.0', artifact: 'fixture', type: 'jar', file: archive };
    writeFileSync(runtime, JSON.stringify([row]));
    invoke(['check', '--runtime', runtime], { ok: false, contains: /第一方模块来源不在本项目/ });
  });
  const apk = path.join(temp, 'synthetic.apk');
  const makeZip = [
    'import json,sys,pathlib,zipfile',
    'sources=[(pathlib.Path(sys.argv[1]),"assets/third-party-notices/"),(pathlib.Path(sys.argv[3]),"assets/vehicle-viewer/")]',
    'spec=json.loads(sys.argv[4]) if len(sys.argv)>4 else {}',
    'omitted=set(spec.get("omit",[])); extras=spec.get("extras",{})',
    'excluded_browser={"draco_decoder.js","basis_transcoder.js","basis_transcoder.wasm"}',
    'with zipfile.ZipFile(sys.argv[2],"w",zipfile.ZIP_DEFLATED) as z:',
    ' for p,prefix in sources:',
    '  for f in p.rglob("*"):',
    '   if not f.is_file(): continue',
    '   rel=f.relative_to(p)',
    '   if rel.name in excluded_browser or rel.name=="inventory.json" or any(part in ("poms","texts") for part in rel.parts[:-1]): continue',
    '   if rel.as_posix() in omitted: continue',
    '   z.write(f,prefix+rel.as_posix())',
    ' for arc,src in extras.items(): z.write(src,arc)',
  ].join('\n');
  check('APK 资产逐文件字节一致才通过（合成 ZIP，不是实包验收）', () => {
    python(makeZip, [assets, apk, viewerAssets]); invoke(['check', '--apk', apk]);
  });
  check('APK 缺少任何一份打包证据则拒绝', () => {
    python(makeZip, [assets, apk, viewerAssets, JSON.stringify({ omit: ['THIRD-PARTY-NOTICES.txt'] })]);
    invoke(['check', '--apk', apk], { ok: false, contains: /APK notices 资产集合不一致/ });
  });
  check('APK 混入陈旧许可文本则拒绝', () => {
    const stale = path.join(temp, 'stale-notice.txt'); writeFileSync(stale, 'fixture');
    python(makeZip, [assets, apk, viewerAssets, JSON.stringify({ extras: { 'assets/third-party-notices/old-notice.txt': stale } })]);
    invoke(['check', '--apk', apk], { ok: false, contains: /APK notices 资产集合不一致/ });
  });
  check('APK 同名文件字节不同则拒绝', () => {
    const stale = path.join(temp, 'stale-notice.txt');
    python(makeZip, [assets, apk, viewerAssets, JSON.stringify({ omit: ['THIRD-PARTY-NOTICES.txt'], extras: { 'assets/third-party-notices/THIRD-PARTY-NOTICES.txt': stale } })]);
    invoke(['check', '--apk', apk], { ok: false, contains: /APK 中许可材料字节不同/ });
  });
  check('浏览器运行时与 Maven 计数分开且许可已进入报告', () => {
    assert.equal(browserManifest.resources.length, 7); assert.equal(browserManifest.documents.length, 14);
    assert.equal(browserManifest.components.length, 13);
    for (const ref of browserManifest.resources) assert.ok(report.includes(ref.sha256));
    for (const component of browserManifest.components) assert.ok(report.includes(component.id + '@' + component.version));
  });
  check('缺少浏览器原始许可即拒绝', () => {
    const out = isolated('browser-license-missing');
    unlinkSync(path.join(out, browserManifest.documents[0].path.replace('third-party-notices/', '')));
    invoke(['check', '--out', out], { ok: false, contains: /浏览器许可材料集合不一致/ });
  });
  check('浏览器资源清单哈希改变即拒绝', () => {
    const out = isolated('browser-hash'); const file = path.join(out, 'vehicle-viewer-assets.json');
    const manifest = JSON.parse(readFileSync(file, 'utf8')); manifest.resources[0].sha256 = '0'.repeat(64);
    writeFileSync(file, JSON.stringify(manifest));
    invoke(['check', '--out', out], { ok: false, contains: /浏览器资源哈希或长度不匹配/ });
  });
  check('APK 缺少解码器或脚本字节错误即拒绝', () => {
    const local = path.join(temp, 'browser-runtime'); cpSync(viewerAssets, local, { recursive: true });
    const resource = path.join(local, 'meshopt/0.18.1/meshopt_decoder.js');
    writeFileSync(resource, 'fixture'); python(makeZip, [assets, apk, local]);
    invoke(['check', '--apk', apk], { ok: false, contains: /APK 浏览器资源哈希或长度不匹配/ });
    unlinkSync(resource); python(makeZip, [assets, apk, local]);
    invoke(['check', '--apk', apk], { ok: false, contains: /APK 浏览器运行时资产集合不一致/ });
  });
  console.log(`第三方许可证专项契约：${checks} 项通过；未运行 Gradle、设备测试或发布。`);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep + 'coui-notices-contract-'));
  rmSync(temp, { recursive: true, force: true });
}
