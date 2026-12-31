// Runs production metadata, journal mirror and controller with synthetic JVM boundaries; no hardware/network.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync, readFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
import controller from './coui-controller-boundaries.mjs';
import logging from './coui-ble-log-boundaries.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const sdk = process.env.ANDROID_SDK_ROOT || process.env.ANDROID_HOME || 'E:/Android/Sdk';
const android = path.join(sdk, 'platforms/android-37.0/android.jar');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1/com.google.code.gson/gson');
const gson = readdirSync(cache).sort().reverse().flatMap(version => readdirSync(path.join(cache, version))
  .map(hash => path.join(cache, version, hash, 'gson-' + version + '.jar'))).find(existsSync);
assert.ok(gson && existsSync(android), 'Requires existing local Gson and Android SDK; never downloads');
const b = {...json, ...controller, ...logging};
b['android/content/Context.java'] = b['android/content/Context.java'].replace('public Context getApplicationContext()',
  'public java.io.File getFilesDir(){throw new AssertionError("journal disk I/O prohibited");} '
  + 'public String getPackageName(){return "synthetic-package";} '
  + 'public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();} '
  + 'public android.content.ContentResolver getContentResolver(){throw new AssertionError("provider access prohibited");} public Context getApplicationContext()');
b['android/content/pm/PackageManager.java'] = b['android/content/pm/PackageManager.java'].replace('public static final int',
  'public PackageInfo getPackageInfo(String name,int flags){return null;} public static final int');
b['android/os/Looper.java'] = b['android/os/Looper.java'].replace('public boolean closed;',
  'public static Looper getMainLooper(){return new Looper();} public boolean closed;');
b['io/github/lswlc33/zeehowebnext/NativeStore.java'] = b['io/github/lswlc33/zeehowebnext/NativeStore.java'].replace('static void reset()',
  'static String journalVehicle(String ignored){return "vehicle-000000000000";} '
  + 'static void journal(AppLog.Scope scope,String category,String title,String phase,String level,String detail){AppLog.event(scope,category,title,phase,level,detail);} static void reset()');
const read = name => readFileSync(path.join(source, name), 'utf8');
const journal = read('InductiveKeyJournal.java'), diagnostics = read('InductiveDiagnostics.java');
assert.ok(journal.includes('BleLogMetadata.project(new JSONObject(entry.json)') && journal.includes('AppLog.application(owner.app'), 'Journal application-only safe projection');
assert.ok(!journal.includes('scopeSession') && !journal.includes('ownerScope('), 'No account scope retained for BLE log mirror');
assert.ok(diagnostics.includes('AppLog.application(context') && diagnostics.includes('BleLogMetadata.project(details)'), 'Connection diagnostics share application-level export boundary');
assert.ok(journal.includes('FILE_BYTES = 1024 * 1024') && journal.includes('RETENTION_MS = 7 * 24 * 60 * 60_000L'), 'Existing BLE journal retention unchanged');
assert.ok(diagnostics.includes('MAX_RUNS = 16') && diagnostics.includes('MAX_EVENTS = 1024'), 'Existing diagnostic retention unchanged');
const manager = read('InductiveKeyManager.java'), ble = read('InductiveKeyBleClient.java');
assert.ok(manager.includes('void pair(int wantedGeneration) { pair(wantedGeneration, false); }') && manager.includes('void requestPairOnly(int wantedGeneration)'), 'Original pair and pair-only entries share admission');
const guard = manager.slice(manager.indexOf('private void pair(int wantedGeneration, boolean requestOnly)'), manager.indexOf('private void afterBind'));
for (const gate of ['readOnly', 'supported2', 'busy', 'wantedGeneration != 2', 'authorized()', 'materialReady()', 'identity.isEmpty()', 'Boolean.TRUE.equals(enabled)', 'nextOperation(observed)']) assert.ok(guard.includes(gate), 'Preserved pair gate: ' + gate);
const cloud = manager.slice(manager.indexOf('private void registerCloud'), manager.indexOf('void queryPairStatus'));
assert.ok(cloud.includes('if (pairRequestOnly)') && cloud.includes('else query(ticket, true)') && !cloud.includes('registrationVerified = true'), 'Only original pair auto-queries; request-only never verifies');
assert.ok(manager.includes('if (command == InductiveKeyCodec.BIND) markPairRequestStarted(ticket)') && ble.includes('listener::pairingRequested'), 'Initiation evidence follows transport/platform acceptance');
for (const stage of ['protocol_request','protocol_write','protocol_response','response_timeout']) assert.ok(manager.includes('event("' + stage + '"'), 'Handshake event: ' + stage);
for (const field of ['"newState", newState', '"previous", previous', '"durationMs", elapsed(op.startedAt)']) assert.ok(ble.includes(field), 'BLE receipt metadata: ' + field);
const notifyGuard = ble.slice(ble.indexOf('boolean accepted = actor.postAtTime('), ble.indexOf('private void receive(Run run, byte[] value)'));
assert.ok(notifyGuard.includes('catch (LinkageError failed)'), 'BLE notification thread survives a decoder class-initialization failure instead of killing the process');
const frameGuard = ble.slice(ble.indexOf('for (int n = 0; n < frames.size(); n++)'), ble.indexOf('private Pending begin('));
assert.ok(frameGuard.includes('catch (LinkageError failed)'), 'Frame delivery catches LinkageError, not only RuntimeException');
const temp = mkdtempSync(path.join(tmpdir(), 'coui-ble-log-contract-'));
try {
 const classes = path.join(temp, 'classes'); mkdirSync(classes);
 const fixtures = Object.entries(b).map(([name,text]) => { const file=path.join(temp,name); mkdirSync(path.dirname(file),{recursive:true}); writeFileSync(file,text); return file; });
 for (const [name,args] of [
  ['javac', ['-encoding','UTF-8','-cp',[gson,android].join(path.delimiter),'-d',classes,...fixtures,
   ...['BleLogMetadata.java','InductiveKeyJournal.java','CouiControllerProtocol.java','CouiControllerSession.java'].map(name=>path.join(source,name)),
   path.join(root,'test/CouiControllerContract.java'),path.join(root,'test/CouiBleLogContract.java')]],
  ['java', ['-Dfile.encoding=UTF-8','-cp',[classes,gson,android].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiBleLogContract']]
 ]) {
  const executable=path.join(javaHome,'bin',name+(process.platform==='win32'?'.exe':''));
  const result=spawnSync(executable,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout); if(result.stderr)process.stderr.write(result.stderr);
  assert.equal(result.status,0,name+' BLE logging contract');
 }
 console.log('COUI BLE log export/admission source contracts PASS; no real device/provider/account acceptance claimed');
} finally { assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep)); rmSync(temp,{recursive:true,force:true}); }
