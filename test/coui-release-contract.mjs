// Isolated real-CLI release contracts. Never signs or publishes a real artifact.
import assert from 'node:assert/strict';
import {spawn, spawnSync} from 'node:child_process';
import * as fs from 'node:fs';
import {createHash} from 'node:crypto';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath, pathToFileURL} from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const scratch = fs.mkdtempSync(path.join(tmpdir(), 'coui-release-contract-'));
const packageName = 'io.github.lswlc33.zeehocoui';
const certificate = '98ec534d668f192ebbafd210dad28ef84c673da9efe9e7d754cf4399d7bf32ea';
const notes = '修复发布流程校验。\n优化产物移交保护。';
// Optional read-only baseline exported from Git, for red-testing before concurrent fixes.
const toolsRoot = process.env.COUI_RELEASE_CONTRACT_TOOLS || path.join(root, 'tools');
const published = {versionCode: 41, versionName: '1.2.2', packageName};
const environment = Object.fromEntries(Object.entries(process.env).filter(([key]) =>
  !/^(COUI_|RELEASE_|JAVA_HOME$|NODE_OPTIONS$)/i.test(key)));
let serial = 0;
let passed = 0;
const failures = [];
const children = new Set();

function put(file, bytes) {
  fs.mkdirSync(path.dirname(file), {recursive: true});
  fs.writeFileSync(file, bytes);
}
function json(file, value) { put(file, JSON.stringify(value) + '\n'); }
function command(tool, args, cwd) {
  const result = spawnSync(tool, args, {cwd, env: environment, encoding: 'utf8', timeout: 10_000, windowsHide: true});
  if (result.error) throw result.error;
  assert.equal(result.status, 0, tool + ' ' + args.join(' ') + ': ' + result.stderr);
  return result.stdout.trim();
}
function copyTools(from, to) {
  fs.mkdirSync(to, {recursive: true});
  for (const entry of fs.readdirSync(from, {withFileTypes: true})) {
    if (entry.isDirectory()) copyTools(path.join(from, entry.name), path.join(to, entry.name));
    else if (entry.name.endsWith('.mjs')) {
      const source = path.join(from, entry.name), target = path.join(to, entry.name);
      fs.copyFileSync(source, target);
      assert.deepEqual(fs.readFileSync(target), fs.readFileSync(source), 'production tools must be byte copies');
    }
  }
}
// Valid stored ZIP with synthetic manifest/dex bytes, independent of any SDK.
function apk(label = 'first') {
  const locals = [], directory = []; let offset = 0;
  for (const [name, value] of [['AndroidManifest.xml', '<manifest/>'], ['classes.dex', 'synthetic-' + label]]) {
    const n = Buffer.from(name), data = Buffer.from(value), local = Buffer.alloc(30), central = Buffer.alloc(46);
    let crc = 0xffffffff;
    for (const byte of data) { crc ^= byte; for (let i = 0; i < 8; i++) crc = (crc >>> 1) ^ ((crc & 1) ? 0xedb88320 : 0); }
    crc = (crc ^ 0xffffffff) >>> 0;
    local.writeUInt32LE(0x04034b50); local.writeUInt16LE(20, 4); local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18); local.writeUInt32LE(data.length, 22); local.writeUInt16LE(n.length, 26);
    central.writeUInt32LE(0x02014b50); central.writeUInt16LE(20, 4); central.writeUInt16LE(20, 6);
    central.writeUInt32LE(crc, 16); central.writeUInt32LE(data.length, 20); central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(n.length, 28); central.writeUInt32LE(offset, 42);
    locals.push(local, n, data); directory.push(central, n); offset += local.length + n.length + data.length;
  }
  const entries = Buffer.concat(directory), end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50); end.writeUInt16LE(2, 8); end.writeUInt16LE(2, 10);
  end.writeUInt32LE(entries.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, entries, end]);
}

// Replace only the OS boundary, updating real production named ESM imports.
// Faults match final destination paths, never implementation-specific temp names.
async function preloadMain() {
  const fs = (await import('node:fs')).default;
  const cp = (await import('node:child_process')).default;
  const path = (await import('node:path')).default;
  const {syncBuiltinESMExports} = await import('node:module');
  const config = JSON.parse(process.env.COUI_CONTRACT_BOUNDARY);
  const read = fs.readFileSync, write = fs.writeFileSync, rename = fs.renameSync, unlink = fs.unlinkSync, spawn = cp.spawnSync;
  const log = event => fs.appendFileSync(config.log, JSON.stringify(event) + '\n');
  const same = (value, target) => typeof value === 'string' && path.resolve(value) === target;
  const result = stdout => ({status: 0, signal: null, stdout, stderr: ''});
  let barrierUsed = false;
  cp.spawnSync = function(tool, args, options) {
    if (config.barrier && !barrierUsed && args[0] === 'rev-parse') {
      barrierUsed = true;
      write(config.barrier.ready, 'ready');
      const deadline = Date.now() + 10_000;
      while (!fs.existsSync(config.barrier.release)) {
        if (Date.now() > deadline) throw Error('Contract barrier timed out');
        Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 5);
      }
    }
    const name = path.basename(String(tool)).toLowerCase();
    if (/^aapt2(?:\.exe)?$/.test(name) || String(tool) === config.nativeAapt) {
      log({kind: 'aapt', tool: String(tool), args});
      if (config.expectedAapt && path.resolve(String(tool)) !== config.expectedAapt)
        return {status: 9, stdout: '', stderr: 'unexpected aapt path'};
      if (args[0] !== 'dump') throw Error('Unexpected aapt invocation');
      return result(args[1] === 'badging'
        ? "package: name='" + config.apkPackage + "' versionCode='" + config.apkCode + "' versionName='" + config.apkName + "'\napplication-label:'几何面板'\n"
        : 'E: manifest (line=1)\n');
    }
    if (/^java(?:\.exe)?$/.test(name)) {
      log({kind: 'java', tool: String(tool), args});
      if (args[0] !== '-jar' || path.resolve(args[1]) !== config.signerJar)
        return {status: 9, stdout: '', stderr: 'unexpected apksigner jar'};
      return result('Signer #1 certificate SHA-256 digest: ' + config.certificate + '\n');
    }
    if (name !== 'git' && name !== 'git.exe' && name !== 'powershell.exe') throw Error('Unexpected real executable: ' + tool);
    return spawn.call(this, tool, args, options);
  };
  let firstCheckpoint = true, injected = false;
  fs.readFileSync = function(file, ...args) {
    const value = read.call(this, file, ...args);
    if (firstCheckpoint && same(file, config.checkpoint)) {
      firstCheckpoint = false;
      if (config.replaceReservation) {
        write(config.checkpoint, config.replaceReservation.checkpoint);
        if (config.replaceReservation.apk) write(config.outputApk, Buffer.from(config.replaceReservation.apk, 'base64'));
        if (config.replaceReservation.manifest) write(config.manifest, config.replaceReservation.manifest);
        log({kind: 'reservation-replaced'});
      }

    }
    return value;
  };
  fs.writeFileSync = function(file, ...args) {
    if ([config.outputApk, config.manifest, config.checkpoint].some(target => same(file, target)))
      log({kind: 'direct-write', target: path.resolve(file)});
    return write.call(this, file, ...args);
  };
  fs.renameSync = function(from, to) {
    if ([config.outputApk, config.manifest, config.checkpoint].some(target => same(to, target))) {
      log({kind: 'rename', target: path.resolve(to)});
      if (!injected && same(to, config.failRename)) {
        injected = true; log({kind: 'injected', target: path.resolve(to)});
        throw Object.assign(Error('COUI contract injected rename EIO'), {code: 'EIO'});
      }
    }
    const value = rename.call(this, from, to);
    if (same(to, config.crashAfterRename)) process.exit(87);
    return value;
  };
  fs.unlinkSync = function(file) {
    if (config.failUnlink && (config.failUnlink === 'backup' ? String(file).endsWith('.bak') : same(file, config.failUnlink))) {
      log({kind: 'cleanup-fault', target: String(file)});
      throw Object.assign(Error('COUI contract injected cleanup EIO'), {code: 'EIO'});
    }
    return unlink.call(this, file);
  };
  syncBuiltinESMExports();
}
const preloader = path.join(scratch, 'release-boundary.mjs');
put(preloader, 'await (' + preloadMain.toString() + ')();\n');

function fixture({reserved = false} = {}) {
  const base = path.join(scratch, String(++serial));
  const repo = path.join(base, 'source repo with spaces');
  const artifacts = path.join(base, 'synthetic artifacts');
  const checkpoint = path.join(base, 'private state/checkpoint.json');
  const manifest = path.join(artifacts, 'app/version3.json');
  const outputApk = path.join(artifacts, 'app/zhbnext.apk');
  const inputApk = path.join(repo, 'app-shell/webnext/build/outputs/apk/release/webnext-release.apk');
  copyTools(toolsRoot, path.join(repo, 'tools'));
  put(path.join(repo, '.gitignore'), 'app-shell/webnext/build/\n');
  put(path.join(repo, 'app-shell/gradle.properties'), 'webnext.versionCode=42\nwebnext.versionName=1.2.3\n');
  put(path.join(repo, 'app-shell/release-notes-android.txt'), notes + '\n');
  command('git', ['init', '--quiet'], repo);
  command('git', ['add', '.'], repo);
  command('git', ['-c', 'user.name=Contract', '-c', 'user.email=contract@example.invalid', '-c', 'commit.gpgsign=false', 'commit', '--quiet', '-m', 'synthetic release fixture'], repo);
  const sourceCommit = command('git', ['rev-parse', 'HEAD'], repo);
  const reservation = {schema: 1, sequence: 7, apkCode: 42, versionName: '1.2.3', sourceCommit, state: 'reserved', at: '2026-01-01T00:00:00.000Z'};
  json(manifest, published); put(outputApk, apk('previous published')); put(inputApk, apk());
  if (reserved) json(checkpoint, reservation);
  const buildTools = path.join(base, 'SDK build tools');
  const nativeAapt = path.join(base, 'native host tools/custom-aapt');
  const javaHome = path.join(base, 'JDK home');
  const log = path.join(base, 'boundary.jsonl'); put(log, '');
  const config = {checkpoint, manifest, outputApk, log, nativeAapt, signerJar: path.join(buildTools, 'lib/apksigner.jar'),
    apkPackage: packageName, apkCode: 42, apkName: '1.2.3', certificate};
  const env = {...environment, COUI_RELEASE_CHECKPOINT: checkpoint, RELEASE_BUILD_TOOLS: buildTools, JAVA_HOME: javaHome};
  return {base, repo, artifacts, checkpoint, manifest, outputApk, inputApk, sourceCommit, reservation, buildTools, nativeAapt, config, env, log};
}
function invocation(f, mode, {env = {}, boundary = {}, inspect = false} = {}) {
  return {args: ['--import', pathToFileURL(preloader).href,
    path.join(f.repo, 'tools', inspect ? 'release-inspect.mjs' : 'release-android.mjs'),
    ...(inspect ? [f.inputApk] : [mode, f.artifacts])],
  options: {cwd: f.base, env: {...f.env, ...env, COUI_CONTRACT_BOUNDARY: JSON.stringify({...f.config, ...boundary})},
    encoding: 'utf8', timeout: 15_000, windowsHide: true}};
}
function run(f, mode, options) {
  const call = invocation(f, mode, options), result = spawnSync(process.execPath, call.args, call.options);
  if (result.error) throw result.error;
  return result;
}
function start(f, mode, options) {
  const call = invocation(f, mode, options), child = spawn(process.execPath, call.args, call.options);
  children.add(child);
  const done = new Promise((resolve, reject) => {
    let stdout = '', stderr = '';
    child.stdout.on('data', bytes => { stdout += bytes; }); child.stderr.on('data', bytes => { stderr += bytes; });
    child.on('error', reject); child.on('close', (status, signal) => {children.delete(child); resolve({status, signal, stdout, stderr});});
  });
  return {child, done};
}
function snapshot(f) {
  return [f.outputApk, f.manifest, f.checkpoint].map(file => fs.existsSync(file) ? fs.readFileSync(file) : null);
}
function unchanged(f, before, message) { assert.deepEqual(snapshot(f), before, message); }
function ok(result, message = 'CLI should succeed') { assert.equal(result.status, 0, message + '\n' + result.stderr); }
function rejected(result, message = 'CLI should reject') {
  assert.notEqual(result.status, 0, message + '\n' + result.stdout);
  assert.equal(result.signal ?? null, null, 'must reject normally, not crash/timeout');
}
function events(f) { return fs.readFileSync(f.log, 'utf8').trim().split('\n').filter(Boolean).map(line => JSON.parse(line)); }
async function test(name, body) {
  try { await body(); passed++; console.log('PASS ' + name); }
  catch (error) { failures.push(name); console.error('FAIL ' + name + '\n  ' + String(error.message).slice(0, 1500)); }
}

try {
  await test('inspect CLI honors RELEASE_BUILD_TOOLS', () => {
    const f = fixture();
    ok(run(f, '', {inspect: true, boundary: {expectedAapt: path.join(f.buildTools, process.platform === 'win32' ? 'aapt2.exe' : 'aapt2')}}));
    assert.equal(events(f).filter(event => event.kind === 'aapt').length, 2);
  });
  await test('stage honors RELEASE_BUILD_TOOLS for aapt and signer', () => {
    const f = fixture({reserved: true});
    ok(run(f, 'stage', {boundary: {expectedAapt: path.join(f.buildTools, process.platform === 'win32' ? 'aapt2.exe' : 'aapt2')}}));
  });
  await test('native RELEASE_AAPT2 is independent of SDK apksigner.jar', () => {
    const f = fixture({reserved: true});
    const options = {env: {RELEASE_AAPT2: f.nativeAapt}, boundary: {expectedAapt: f.nativeAapt}};
    ok(run(f, '', {...options, inspect: true})); ok(run(f, 'stage', options));
    assert.equal(events(f).filter(event => event.kind === 'java').length, 1);
  });
  await test('legacy build-tools default remains usable', () => {
    const f = fixture();
    ok(run(f, '', {inspect: true, env: {RELEASE_BUILD_TOOLS: ''},
      boundary: {expectedAapt: path.resolve(f.base, 'E:/Android/Sdk/build-tools/37.0.0', process.platform === 'win32' ? 'aapt2.exe' : 'aapt2')}}));
  });

  for (const mode of ['check', 'reserve', 'stage']) {
    const invalid = [
      ['missing default manifest', null],
      ['malformed JSON', '{broken'],
      ['missing versionCode', {versionName: '1.2.2'}],
      ['string versionCode', {...published, versionCode: '41'}],
      ['zero versionCode', {...published, versionCode: 0}],
      ['negative versionCode', {...published, versionCode: -1}],
      ['fractional versionCode', {...published, versionCode: 41.5}],
      ['unsafe versionCode', {...published, versionCode: 9007199254740992}],
      ['Android versionCode overflow', {...published, versionCode: 2100000001}],
      ['missing versionName', {versionCode: 41}],
      ['invalid versionName', {...published, versionName: '1.2'}],
      ['noncanonical versionName', {...published, versionName: '1.02.2'}],
      ['package conflict', {...published, packageName: 'invalid.synthetic.channel'}],
    ];
    for (const [label, value] of invalid) await test(mode + ' rejects ' + label + ' without side effects', () => {
      const f = fixture({reserved: mode === 'stage'});
      if (value === null) fs.unlinkSync(f.manifest);
      else if (typeof value === 'string') put(f.manifest, value);
      else json(f.manifest, value);
      const before = snapshot(f);
      rejected(run(f, mode)); unchanged(f, before, 'invalid published input cannot reserve or modify artifacts');
    });
    await test(mode + ' refuses missing explicit COUI_PUBLISHED_MANIFEST without fallback', () => {
      const f = fixture({reserved: mode === 'stage'}), before = snapshot(f);
      rejected(run(f, mode, {env: {COUI_PUBLISHED_MANIFEST: path.join(f.base, 'absent explicit.json')}}));
      unchanged(f, before, 'valid default manifest must not hide a missing configured manifest');
    });
    await test(mode + ' validates the explicit published manifest rather than default', () => {
      const f = fixture({reserved: mode === 'stage'}), explicit = path.join(f.base, 'outside published.json');
      json(explicit, {...published, packageName: 'invalid.synthetic.channel'});
      const before = snapshot(f);
      rejected(run(f, mode, {env: {COUI_PUBLISHED_MANIFEST: explicit}})); unchanged(f, before);
    });
  }
  await test('check and reserve accept explicit published manifest when default is absent', () => {
    const f = fixture(), explicit = path.join(f.base, 'outside published.json');
    json(explicit, published); fs.unlinkSync(f.manifest);
    const checked = run(f, 'check', {env: {COUI_PUBLISHED_MANIFEST: explicit}}); ok(checked);
    assert.deepEqual(JSON.parse(checked.stdout).published, {versionCode: 41, versionName: '1.2.2'});
    ok(run(f, 'reserve', {env: {COUI_PUBLISHED_MANIFEST: explicit}}));
    assert.equal(JSON.parse(fs.readFileSync(f.checkpoint)).apkCode, 42);
  });
  await test('explicit published high water takes precedence over the default', () => {
    const f = fixture(), explicit = path.join(f.base, 'higher published.json');
    json(explicit, {versionCode: 100, versionName: '2.0.0', packageName});
    const before = snapshot(f), env = {COUI_PUBLISHED_MANIFEST: explicit};
    const checked = run(f, 'check', {env}); ok(checked);
    assert.deepEqual(JSON.parse(checked.stdout).published, {versionCode: 100, versionName: '2.0.0'});
    assert.equal(JSON.parse(checked.stdout).nextVersionCodeAtLeast, 101);
    rejected(run(f, 'reserve', {env}), 'explicit published high water must prevent reuse'); unchanged(f, before);
  });
  await test('stage accepts explicit published manifest and creates a missing output manifest', () => {
    const f = fixture({reserved: true}), explicit = path.join(f.base, 'published input.json');
    json(explicit, published); fs.unlinkSync(f.manifest);
    ok(run(f, 'stage', {env: {COUI_PUBLISHED_MANIFEST: explicit}}));
    assert.equal(JSON.parse(fs.readFileSync(f.manifest)).versionCode, 42);
    assert.deepEqual(JSON.parse(fs.readFileSync(explicit)), published, 'published input is read-only');
  });
  await test('normal reserve and stage preserve exact metadata and artifact digest', () => {
    const f = fixture(); const before = snapshot(f);
    const check = run(f, 'check'); ok(check); unchanged(f, before, 'check must be read-only');
    assert.deepEqual(JSON.parse(check.stdout).source, {versionCode: 42, versionName: '1.2.3'});
    ok(run(f, 'reserve'));
    const reserved = JSON.parse(fs.readFileSync(f.checkpoint));
    assert.equal(reserved.sourceCommit, f.sourceCommit); assert.equal(reserved.state, 'reserved');
    assert.equal(reserved.apkCode, 42); assert.equal(reserved.versionName, '1.2.3');
    const reservedBytes = snapshot(f);
    rejected(run(f, 'reserve'), 'same version may never be reserved twice'); unchanged(f, reservedBytes);
    const staged = run(f, 'stage'); ok(staged);
    const bytes = fs.readFileSync(f.inputApk), sha256 = createHash('sha256').update(bytes).digest('hex');
    const expected = {versionCode: 42, versionName: '1.2.3',
      url: 'https://lswlc33.github.io/zeeho-3d-models/app/zhbnext.apk', notes, packageName, sha256, size: bytes.length};
    assert.deepEqual(JSON.parse(staged.stdout), expected);
    assert.deepEqual(JSON.parse(fs.readFileSync(f.manifest)), expected);
    assert.deepEqual(fs.readFileSync(f.outputApk), bytes);
    const checkpoint = JSON.parse(fs.readFileSync(f.checkpoint));
    assert.equal(checkpoint.sequence, reserved.sequence); assert.equal(checkpoint.sourceCommit, f.sourceCommit);
    assert.equal(checkpoint.state, 'staged'); assert.equal(checkpoint.sha256, sha256); assert.equal(checkpoint.size, bytes.length);
    const delivered = snapshot(f);
    rejected(run(f, 'stage'), 'same reservation may never be staged twice'); unchanged(f, delivered);
    rejected(run(f, 'reserve'), 'staged version remains consumed'); unchanged(f, delivered);
  });
  await test('stage publishes all three files through temporary-file renames', () => {
    const f = fixture({reserved: true}); ok(run(f, 'stage'));
    const trace = events(f);
    assert.equal(trace.filter(event => event.kind === 'direct-write').length, 0, 'must not write final artifacts/checkpoint in place');
    for (const target of [f.outputApk, f.manifest, f.checkpoint])
      assert.ok(trace.some(event => event.kind === 'rename' && event.target === target), 'missing atomic rename for ' + target);
  });
  for (const mode of ['reserve', 'stage']) await test(mode + ' rejects a dirty source tree', () => {
    const f = fixture({reserved: mode === 'stage'});
    put(path.join(f.repo, 'app-shell/release-notes-android.txt'), notes + '\n修复未提交源码。\n');
    const before = snapshot(f); rejected(run(f, mode)); unchanged(f, before);
  });
  await test('stage rejects a reservation from a different sourceCommit', () => {
    const f = fixture({reserved: true}); json(f.checkpoint, {...f.reservation, sourceCommit: '0'.repeat(40)});
    const before = snapshot(f); rejected(run(f, 'stage')); unchanged(f, before);
  });
  for (const [label, override] of [
    ['old APK versionCode', {apkCode: 41}], ['old APK versionName', {apkName: '1.2.2'}],
    ['wrong APK package', {apkPackage: 'invalid.synthetic.apk'}], ['wrong certificate', {certificate: '0'.repeat(64)}],
  ]) await test('stage rejects ' + label + ' before modifying artifacts', () => {
    const f = fixture({reserved: true}), before = snapshot(f);
    rejected(run(f, 'stage', {boundary: override})); unchanged(f, before);
  });
  for (const [label, change] of [
    ['staged state', {state: 'staged'}], ['versionName', {versionName: '9.8.7'}],
    ['sourceCommit', {sourceCommit: '0'.repeat(40)}], ['apkCode', {apkCode: 43}],
  ]) await test('stage rereads reservation under lock: changed ' + label, () => {
    const f = fixture({reserved: true});
    const replacement = JSON.stringify({...f.reservation, ...change}) + '\n';
    const deliveredApk = apk('already delivered by another publisher');
    const deliveredManifest = JSON.stringify({...published, marker: 'correct prior delivery'}) + '\n';
    const expected = [deliveredApk, Buffer.from(deliveredManifest), Buffer.from(replacement)];
    const result = run(f, 'stage', {boundary: {replaceReservation: {checkpoint: replacement,
      apk: deliveredApk.toString('base64'), manifest: deliveredManifest}}});
    assert.ok(events(f).some(event => event.kind === 'reservation-replaced'), 'must exercise the race');
    rejected(result); unchanged(f, expected, 'stale reservation cannot overwrite a correct handoff');
  });
  for (const targetName of ['manifest', 'checkpoint']) await test('rollback and retry after ' + targetName + ' final rename EIO', () => {
    const f = fixture({reserved: true}), before = snapshot(f);
    const result = run(f, 'stage', {boundary: {failRename: f[targetName]}});
    assert.equal(events(f).filter(event => event.kind === 'injected').length, 1, 'fault must actually be injected');
    rejected(result); assert.match(result.stderr, /COUI contract injected rename EIO/);
    unchanged(f, before, 'APK, manifest AND checkpoint must retain their original bytes');
    ok(run(f, 'stage'), 'a rolled-back transaction must remain retryable');
    assert.equal(JSON.parse(fs.readFileSync(f.checkpoint)).state, 'staged');
  });
  await test('two concurrent stages sharing a checkpoint cannot overwrite the winning handoff', async () => {
    const f = fixture({reserved: true});
    const ready = path.join(f.base, 'loser.ready'), release = path.join(f.base, 'loser.release');
    const loser = start(f, 'stage', {boundary: {barrier: {ready, release}}});
    try {
      const deadline = Date.now() + 5000;
      while (!fs.existsSync(ready)) {
        assert.ok(Date.now() < deadline, 'second stage did not reach the checkpoint barrier');
        await new Promise(resolve => setTimeout(resolve, 5));
      }
      ok(run(f, 'stage'), 'first stage should win while second holds a stale snapshot');
      const winner = snapshot(f);
      put(f.inputApk, apk('different loser payload'));
      put(release, 'continue');
      const result = await loser.done;
      rejected(result, 'second stage must reject a consumed reservation');
      assert.doesNotMatch(result.stderr, /barrier timed out|Sequence lock held/, 'lock timeout must not masquerade as a stale-reservation rejection');
      unchanged(f, winner, 'losing stage must leave winning APK/manifest/checkpoint byte-identical');
    } finally {
      put(release, 'continue');
      if (children.has(loser.child)) { loser.child.kill(); await loser.done; }
    }
  });
  for (const targetName of ['outputJournal', 'checkpointJournal', 'outputApk', 'manifest', 'checkpoint']) await test('recover interrupted stage after ' + targetName + ' replacement', () => {
    const f = fixture({reserved: true});
    f.outputJournal = path.join(f.artifacts, '.state/android-stage-transaction.json');
    f.checkpointJournal = f.checkpoint + '.stage-transaction.json';
    const interrupted = run(f, 'stage', {boundary: {crashAfterRename: f[targetName]}});
    assert.equal(interrupted.status, 87, 'must terminate after the real destination rename');
    const partial = snapshot(f);
    for (const mode of ['check', 'reserve']) {
      rejected(run(f, mode), 'incomplete journal must block ' + mode); unchanged(f, partial);
    }
    const otherCheckpoint = path.join(f.base, 'different state/checkpoint.json');
    json(otherCheckpoint, {...f.reservation, sequence: 8});
    const otherBefore = fs.readFileSync(otherCheckpoint);
    rejected(run(f, 'stage', {env: {COUI_RELEASE_CHECKPOINT: otherCheckpoint}}), 'different checkpoint must not bypass directory transaction');
    unchanged(f, partial); assert.deepEqual(fs.readFileSync(otherCheckpoint), otherBefore);
    const resumed = run(f, 'stage');
    ok(resumed, 'interrupted transaction must recover and report success');
    if (targetName === 'checkpoint') unchanged(f, partial, 'committed handoff survives cleanup');
    assert.equal(JSON.parse(fs.readFileSync(f.checkpoint)).state, 'staged');
    assert.deepEqual(fs.readFileSync(f.outputApk), fs.readFileSync(f.inputApk));
    ok(run(f, 'check'), 'recovery must clear the journal');
  });
  for (const fault of ['backup', 'checkpointJournal', 'outputJournal']) await test('committed stage remains successful after persistent ' + fault + ' cleanup failure', () => {
    const f = fixture({reserved: true});
    const journals = {checkpointJournal: f.checkpoint + '.stage-transaction.json', outputJournal: path.join(f.artifacts, '.state/android-stage-transaction.json')};
    const result = run(f, 'stage', {boundary: {failUnlink: journals[fault] || fault}});
    ok(result); assert.ok(events(f).some(event => event.kind === 'cleanup-fault'), 'must inject cleanup failure');
    assert.match(result.stderr, /清理失败/);
    assert.equal(JSON.parse(fs.readFileSync(f.checkpoint)).state, 'staged');
    assert.equal(JSON.parse(result.stdout).sha256, createHash('sha256').update(fs.readFileSync(f.inputApk)).digest('hex'));
    assert.deepEqual(fs.readFileSync(f.outputApk), fs.readFileSync(f.inputApk));
    const committed = snapshot(f);
    if (fault !== 'backup') {
      rejected(run(f, 'check'), 'pending journal retirement must block next reservation');
      ok(run(f, 'stage'), 'retry clears remaining journals and reports completed handoff');
    }
    unchanged(f, committed); ok(run(f, 'check'));
  });
  console.log('RESULT ' + passed + ' passed, ' + failures.length + ' failed');
} finally {
  for (const child of children) child.kill();
  assert.equal(path.dirname(path.resolve(scratch)), path.resolve(tmpdir()));
  assert.ok(path.basename(scratch).startsWith('coui-release-contract-'));
  fs.rmSync(scratch, {recursive: true, force: true});
}
if (failures.length) process.exitCode = 1;
