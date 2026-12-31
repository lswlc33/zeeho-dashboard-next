// Synthetic execution of unmodified production battery/store and refresh-capture boundaries.
// Real coroutine dispatchers; fake Android/WebView/JSON edges. No device or performance claim.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonBoundary from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const read = name => readFileSync(path.join(source, name), 'utf8').replace(/\r\n/g, '\n');
const store = read('CouiBatteryStore.kt'), repository = read('CouiRepository.kt');
const mutation = process.argv[2] || '';
assert.ok(['', '--snapshot-on-main', '--json-on-main', '--without-final-receipt', '--without-final-generation', '--without-final-revision'].includes(mutation));
function between(text, start, end) {
  assert.equal(text.split(start).length - 1, 1, 'Missing/ambiguous start: ' + start);
  const offset = text.indexOf(start), finish = text.indexOf(end, offset + start.length);
  assert.ok(finish > offset, 'Missing end: ' + end);
  return text.slice(offset, finish);
}
let battery = store.slice(0, store.indexOf('\n@Composable')).replace(/^import androidx\.compose[^\n]*\n/gm, '');
assert.ok(battery.includes('private object CouiBatteryCalculator'));
if (mutation === '--json-on-main') battery = battery.replaceAll('withContext(Dispatchers.Default)', 'withContext(Dispatchers.Main.immediate)');
for (const [option, before] of [
  ['--without-final-receipt', 'NativeStore.receiptState(captured) != 1'],
  ['--without-final-generation', 'key.generation != BatteryHistory.generation()'],
  ['--without-final-revision', 'key.panelRevision != PanelStore.revision()'],
]) if (mutation === option) {
  const index = battery.lastIndexOf(before); assert.ok(index > 0);
  battery = battery.slice(0, index) + 'false' + battery.slice(index + before.length);
}
battery += '\ninternal suspend fun calculateBoundary(c: Context, l: ChargeLedger, o: JSONObject, n: JSONObject, s: Int) = CouiBatteryCalculator.calculate(c, l, o, n, s)\n';
let capture = between(repository, '        val nativeProjection = ', '        // 自动同步先给当前车辆出数');
if (mutation === '--snapshot-on-main') capture = capture.replace('withContext(Dispatchers.IO)', 'withContext(Dispatchers.Main.immediate)');
const frame = between(repository, '    private data class Frame(', '    // Scope ordering');
const gate = between(repository, '    private fun currentLocked(', '    private fun requireCurrentLocked(');
const refresh = 'package io.github.lswlc33.zeehowebnext\nimport android.content.Context\nimport kotlinx.coroutines.*\nimport kotlinx.coroutines.flow.MutableStateFlow\nimport kotlinx.coroutines.sync.Mutex\nimport kotlinx.coroutines.sync.withLock\n' +
  'internal class RefreshBoundary(val app: Context) {\n' + frame +
  ' val mutex = Mutex(); val mutableState = MutableStateFlow(CouiState()); var accountEpoch = 1L; var vehicleEpoch = 1L; var refreshEpoch = 1L; var completedRefresh = 0L\n' + gate +
  ' suspend fun refresh(run: Long = refreshEpoch) { val s=mutableState.value; val frame=Frame(accountEpoch,vehicleEpoch,s.account,s.vehicle,s.accounts.firstOrNull{it.id==s.vehicle?.ownerAccountId})\n' + capture + '\n }\n}\n';
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(dir, candidate))) {
      const file = path.join(dir, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing local jar: ' + artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const exe = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains','annotations'), gson = jar('com.google.code.gson','gson');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'), coroutines].join(path.delimiter);
const prefix = 'coui-battery-threading-', temp = mkdtempSync(path.join(tmpdir(), prefix));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
function put(relative, text) { const file=path.join(temp, relative); mkdirSync(path.dirname(file),{recursive:true}); writeFileSync(file,text); return file; }
function run(command, args, label, timeout=120000) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout,maxBuffer:2*1024*1024});
  if(result.stdout) process.stdout.write(result.stdout);
  if(result.error || result.status!==0) throw Error(label+': '+(result.error?.message || result.stderr || result.status));
}
try {
  const json = {...jsonBoundary};
  json['org/json/ContractJsonProbe.java'] = 'package org.json; public final class ContractJsonProbe { public static volatile java.util.function.Consumer<String> hook; public static void hit(String p) { java.util.function.Consumer<String> h=hook; if(h!=null) h.accept(p); } }';
  json['org/json/JSONArray.java'] = json['org/json/JSONArray.java']
    .replace('public JSONArray(String text) {', 'public JSONArray(String text) { ContractJsonProbe.hit("decode");')
    .replace('this(); for(Object value:values)', 'this(); ContractJsonProbe.hit("prepare"); for(Object value:values)')
    .replace('public String getString(int index)', 'public String optString(int index,String fallback) { Object v=opt(index); return v==null?fallback:String.valueOf(v); } public String getString(int index)');
  json['org/json/JSONObject.java'] = json['org/json/JSONObject.java']
    .replace('public JSONArray optJSONArray(String key) {', 'public JSONArray optJSONArray(String key) { if("samples".equals(key)) ContractJsonProbe.hit("source");');
  run(exe('javac'), ['-encoding','UTF-8','--release','17','-cp',gson,'-d',classes,...Object.entries(json).map(([name,text])=>put(name,text))], 'JSON boundary compile');
  const context = put('Context.kt','package android.content\nclass Context { val applicationContext: Context get() = this }\n');
  const clock = put('SystemClock.kt','package android.os\nobject SystemClock { var now=100L; fun elapsedRealtime()=now }\n');
  const main = put('ContractMain.kt',
    '@file:OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)\npackage kotlinx.coroutines.test\nimport kotlin.coroutines.CoroutineContext\nimport kotlinx.coroutines.*\nimport kotlinx.coroutines.internal.MainDispatcherFactory\n' +
    'private object ContractMain: MainCoroutineDispatcher() { lateinit var target: CoroutineDispatcher; override val immediate:MainCoroutineDispatcher get()=this; override fun isDispatchNeeded(context:CoroutineContext)=Thread.currentThread().name!="battery-main"; override fun dispatch(context:CoroutineContext,block:Runnable)=target.dispatch(context,block) }\n' +
    'class ContractMainFactory:MainDispatcherFactory { override val loadPriority:Int get()=Int.MAX_VALUE; override fun createDispatcher(allFactories:List<MainDispatcherFactory>):MainCoroutineDispatcher=ContractMain }\nfun Dispatchers.setMain(dispatcher:CoroutineDispatcher){ContractMain.target=dispatcher}\n');
  const fixtureText = readFileSync(path.join(root,'test/CouiBatteryThreadingContract.kt'),'utf8').replace(/\r\n/g, '\n');
  const webview = put('WebView.kt', fixtureText.split('// WEBVIEW BOUNDARY\n')[1].split('// END WEBVIEW BOUNDARY')[0]);
  const fixture = put('Contract.kt', fixtureText.split('// WEBVIEW BOUNDARY\n')[0]);
  const runtime = [classes,std,coroutines,annotations,gson].join(path.delimiter);
  run(exe('java'),['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,
    put('Battery.kt',battery),put('Refresh.kt',refresh),context,clock,main,webview,fixture], 'Production boundary compile');
  put('classes/META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory','kotlinx.coroutines.test.ContractMainFactory');
  if(mutation) console.log('INFO extracted-copy sensitivity control (expected failure): '+mutation);
  run(exe('java'),['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Dkotlinx.coroutines.io.parallelism=1',
    '-cp',runtime,'io.github.lswlc33.zeehowebnext.ContractKt'], 'Battery/refresh threading contract', 60000);
} finally {
  const resolved=path.resolve(temp); assert.equal(path.dirname(resolved),path.resolve(tmpdir())); assert.ok(path.basename(resolved).startsWith(prefix));
  rmSync(resolved,{recursive:true,force:true});
}
