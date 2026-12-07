// 独立复审回归：执行实际 Home 的隐私门禁、异步限速回调、身份和用户名选择函数。
// 复用已有离线 Android/Compose/网络边界；所有账号、车辆与权限均为合成值。
// node test/coui-home-lifecycle-review-contract.mjs [--verify-regressions]
// --verify-regressions 仅在临时生成源码中回退四处修复，要求各旧行为被测试拒绝。
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import base from './coui-widget-nearby-boundaries.mjs';
import automatic from './coui-nearby-auto-boundaries.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const home = readFileSync(path.join(source, 'CouiHomePage.kt'), 'utf8').replace(/\r\n/g, '\n');
const scratch = mkdtempSync(path.join(tmpdir(), 'coui-home-lifecycle-review-'));
let prepared;
function execute(command, args, acceptFailure = false) {
  const result = spawnSync(command, args, {cwd: root, encoding: 'utf8', timeout: 60000, maxBuffer: 4 * 1024 * 1024});
  if (result.error) throw result.error;
  if (!acceptFailure) assert.equal(result.status, 0, result.stdout + result.stderr);
  return result;
}
function declaration(text, marker) {
  const start = text.indexOf(marker);
  assert.ok(start >= 0, '找不到生产声明：' + marker);
  const open = text.indexOf('{', start);
  let depth = 1;
  for (let index = open + 1; index < text.length; index++) {
    if (text[index] === '{') depth++;
    if (text[index] === '}' && --depth === 0) return text.slice(start, index + 1);
  }
  throw Error('生产声明未闭合：' + marker);
}
function put(directory, name, text) {
  const target = path.join(directory, name);
  mkdirSync(path.dirname(target), {recursive: true});
  writeFileSync(target, text);
  return target;
}
function adapters(input) {
  const call = input.match(/^    val nearby = (.+)$/m)?.[1];
  const location = input.match(/^    val locationVisibility = (.+\r?\n        else rememberCouiMapVisibility\([^\r\n]+\))$/m)?.[1];
  const readOnly = input.match(/^    val readOnly = (previewMode[^\r\n]+)$/m)?.[1];
  assert.ok(call?.includes('rememberCouiNearbyVehicle(') && location && readOnly, '必须提取实际 Home 的预览和 Nearby 隐私分支');
  const sheetAt = input.indexOf('show = speedLimitRequest != null');
  assert.ok(sheetAt >= 0, '必须找到实际限速确认面板');
  const nextSheet = input.indexOf('CouiBottomSheet(', sheetAt + 1);
  const sheet = input.slice(sheetAt, nextSheet < 0 ? undefined : nextSheet);
  const handler = declaration(sheet, 'scope.launch {');
  const visibility = input.match(/internal data class CouiMapVisibility\([\s\S]*?\n\)/)?.[0];
  assert.ok(visibility, '必须提取实际地图可见性状态');
  return `package io.github.lswlc33.zeehowebnext
import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
private object LocalCouiAppFeedback { val current: ReviewFeedback? = null }
private class ReviewFeedback { suspend fun showSnackbar(message: String) {} }
${visibility}
${declaration(input, 'internal fun rememberCouiMapVisibility(')}
${declaration(input, 'private fun homeIdentity(')}
${declaration(input, 'internal fun homeAccountLabel(')}
internal fun reviewIdentity(state:CouiState)=homeIdentity(state)
internal data class ReviewHomeFrame(val visibility:CouiMapVisibility,val nearby:CouiNearbyState?)
internal fun reviewHomeFrame(state:CouiState,repository:CouiRepository,active:Boolean):ReviewHomeFrame {
 val previewMode=couiPreviewMode(state.accountsLoaded,state.accounts.size,state.selectedVin)
 val readOnly=${readOnly}
 val locationVisibility=${location}
 val nearby=${call}
 return ReviewHomeFrame(locationVisibility,nearby)
}
// 仅延迟偏好存储边界；上面的读状态 composable 与调用门禁均为生产原文。
internal object CouiLocationPrivacy {
 val revision=kotlinx.coroutines.flow.MutableStateFlow(0L)
 var savedShown=true
 suspend fun read(c:Context,k:String,i:List<String>):Boolean{delay(1);return savedShown}
 suspend fun write(c:Context,k:String,i:List<String>,shown:Boolean):Boolean{savedShown=shown;return true}
}
internal class ReviewSpeedUi(val repository:CouiRepository,val context:Context) {
 val captured=homeIdentity(repository.state.value)
 var speedLimitRequest:List<String>?=captured
 var enablingSpeedLimit=true
 val notices=mutableListOf<Pair<String,String>>()
 private val snackbar=object {suspend fun showSnackbar(text:String){notices+=repository.state.value.selectedVin to text}}
 fun start(scope:CoroutineScope):Job=${handler}
}
`;
}
try {
  const manifest = path.join(scratch, 'commands.json');
  execute(process.execPath, [path.join(root, 'test/coui-account-name-contract.mjs'), '--prepare', manifest]);
  prepared = JSON.parse(readFileSync(manifest, 'utf8'));
  const {temp, commands} = prepared;
  const javaFiles = [];
  const kotlinFiles = [];
  const boundaries = {...base, ...automatic};
  // 共用账号契约的真实文件存储 Context，并补入 Nearby 所需的权限边界。
  javaFiles.push(put(temp, 'android/content/Context.java', `package android.content;
import java.io.File;import java.util.*;
public class Context {
 public static final int MODE_PRIVATE=0;
 public static final Map<String,Boolean> preferences=new HashMap<>();
 public static final Set<String> granted=new HashSet<>();
 private final File root;
 public Context(){this(new File(System.getProperty("java.io.tmpdir"),"coui-review-unused-context"));}
 public Context(File root){this.root=root;getFilesDir().mkdirs();}
 public Context getApplicationContext(){return this;}
 public File getFilesDir(){return new File(root,"files");}
 public String getString(int id){return "fixture-"+id;}
 public int checkSelfPermission(String p){return granted.contains(p)?0:-1;}
 public SharedPreferences getSharedPreferences(String name,int mode){return new SharedPreferences();}
 public static class SharedPreferences {
  public boolean getBoolean(String k,boolean fallback){return preferences.getOrDefault(k,fallback);}
  public Editor edit(){return new Editor();}
 }
 public static class Editor {
  private String key;private boolean value;
  public Editor putBoolean(String k,boolean v){key=k;value=v;return this;}
  public boolean commit(){preferences.put(key,value);return true;}
 }
}`));
  javaFiles.push(put(temp, 'android/content/pm/PackageManager.java', boundaries['android/content/pm/PackageManager.java']));
  for (const name of ['ComposeBoundary.kt', 'AndroidOsBoundary.kt', 'ComposeUiBoundary.kt',
    'ActivityContractBoundary.kt', 'ActivityComposeBoundary.kt', 'LifecycleBoundary.kt', 'LifecycleComposeBoundary.kt']) {
    let text = boundaries[name];
    assert.ok(text, '缺少既有替身：' + name);
    if (name === 'ComposeBoundary.kt') text += `
fun rememberCoroutineScope()=remember{CoroutineScope(SupervisorJob()+ComposeProbe)}
fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsState()=mutableStateOf(value)
`;
    kotlinFiles.push(put(temp, name, text));
  }
  kotlinFiles.push(put(temp, 'ReviewToast.kt', `package android.widget
class Toast {fun show(){};companion object {const val LENGTH_SHORT=0;fun makeText(c:android.content.Context,id:Int,d:Int)=Toast()}}
`));
  kotlinFiles.push(put(temp, 'ReviewStrings.kt', `package androidx.compose.ui.res
fun stringResource(id:Int,vararg args:Any):String=when(id){
 io.github.lswlc33.zeehowebnext.R.string.chf_account_number -> "账号"+args.single()
 io.github.lswlc33.zeehowebnext.R.string.chf_account -> "账号"
 else -> "fixture-"+id
}
`));
  const projection = readFileSync(path.join(source, 'CouiWidgetCarProjection.kt'), 'utf8');
  const scanner = declaration(boundaries['WidgetNearbyBoundary.kt'], 'internal class NearbyVehicle(');
  kotlinFiles.push(put(temp, 'ReviewNearby.kt', `package io.github.lswlc33.zeehowebnext
import android.content.Context
import android.os.Handler
${scanner}
${declaration(projection, 'internal fun couiWidgetIdentityMatches(')}
`));
  const boundaryPath = path.join(temp, 'AccountNameBoundaries.kt');
  let boundary = readFileSync(boundaryPath, 'utf8');
  const originalNative = declaration(boundary, 'internal object NativeStore {');
  // Keep account-fixture V2 documents, owner routes and retention APIs per Context.
  // Widget active-session/receipt hooks remain available for Nearby assertions.
  const accountNativeStart = originalNative.indexOf('private val sessions=');
  assert.ok(accountNativeStart >= 0, 'Missing account-fixture NativeStore document boundary');
  const native = declaration(base['WidgetNearbyBoundary.kt'], 'internal object NativeStore {')
    .replace(/\}$/, originalNative.slice(accountNativeStart, -1) + '\n}');
  boundary = boundary.replace(originalNative, native);
  const resourceKeys = [...new Set([...adapters(home).matchAll(/R\.string\.(\w+)/g)].map(match => match[1]))];
  boundary = boundary.replace('const val coui_no_data=2', 'const val coui_no_data=2;' +
    resourceKeys.map((key, index) => `const val ${key}=${index + 10}`).join(';'));
  // These Home tests do not exercise range estimation or native telemetry persistence.
  // Keep those existing repository dependencies as inert, synthetic boundaries.
  boundary = boundary.replace('fun apply(c:Context,s:CouiState,captured:NativeStore.Session)',
    'fun apply(c:Context,s:CouiState,captured:NativeStore.Session,trips:List<CouiDischargeTrip> = emptyList())');
  boundary += '\n' + [
    'data class CouiDischargeTrip(val endedAt:Long = 0)',
    'internal data class ReviewRangePreferences(val mode:String = "rated")',
    'internal object CouiRangeStore { fun read(c:Context,s:NativeStore.Session) = ReviewRangePreferences() }',
    'internal object CouiDynamicRideHistory { suspend fun load(c:Context,s:CouiState,captured:NativeStore.Session,now:Long,request:suspend (String,Map<String,String>,()->Boolean)->CouiReply):List<CouiDischargeTrip> = emptyList() }',
  ].join('\n');
  writeFileSync(boundaryPath, boundary);
  const generated = put(temp, 'ReviewHomeAdapters.kt', adapters(home));
  commands[0].args.push(...javaFiles.filter(file => !commands[0].args.includes(file)));
  commands[1].args = commands[1].args.filter(file => !file.endsWith('CouiAccountNameContract.kt'));
  commands[1].args.push(...kotlinFiles, generated, path.join(source, 'CouiNearbyVehicle.kt'),
    path.join(source, 'CouiNearbyPolicy.kt'), path.join(source, 'CouiPreviewPolicy.kt'),
    path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomePageModel.kt'),
    path.join(root, 'test/CouiHomeLifecycleReviewContract.kt'));
  commands[2].args[commands[2].args.length - 2] = 'io.github.lswlc33.zeehowebnext.CouiHomeLifecycleReviewContractKt';
  execute(commands[0].command, commands[0].args);
  function compile(input) {
    writeFileSync(generated, adapters(input));
    execute(commands[1].command, commands[1].args);
  }
  function run(group = 'all', acceptFailure = false) {
    return execute(commands[2].command, [...commands[2].args, group], acceptFailure);
  }
  compile(home);
  process.stdout.write(run().stdout);
  if (process.argv.includes('--verify-regressions')) {
    const mutations = [
      ['隐私读取前误弹或误扫', 'nearby', text => text.replace(/locationVisibility\.ready\s*&&\s*/, '')],
      ['回读后跨车提示', 'speed-switch', text => text.replace(/if \(homeIdentity\(repository\.state\.value\) != captured\) return@launch/, '')],
      ['同车往返旧提示复活', 'speed-roundtrip', text => text.replace(/state\.(?:accountEpoch|vehicleEpoch)\.toString\(\),\s*/g, '')],
      ['旧档案盖过持久用户名', 'names', text => {
        const line = '    if (account.confirmedName.isNotBlank()) return account.confirmedName\n';
        assert.ok(text.includes(line));
        return text.replace(line, '').replace('        if (legacy.isNotBlank()) return legacy\n    }',
          '        if (legacy.isNotBlank()) return legacy\n    }\n' + line.trimEnd());
      }],
    ];
    for (const [label, group, mutate] of mutations) {
      const old = mutate(home);
      assert.notEqual(old, home, '未成功构造修复前行为：' + label);
      compile(old);
      const result = run(group, true);
      assert.notEqual(result.status, 0, '旧行为未被测试发现：' + label);
      assert.match(result.stdout + result.stderr, /REVIEW_ASSERT:/, '必须因行为断言失败：' + label);
      console.log('PASS 修复前行为被拒绝：' + label);
    }
    compile(home);
    process.stdout.write(run().stdout);
  }
} finally {
  for (const directory of [prepared?.temp, scratch].filter(Boolean)) {
    assert.equal(path.dirname(path.resolve(directory)), path.resolve(tmpdir()), '清理目标必须是系统临时目录的直接子目录');
    assert.match(path.basename(directory), /^coui-(?:account-name-contract|home-lifecycle-review)-/);
    rmSync(directory, {recursive: true, force: true});
  }
}
