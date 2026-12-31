// 用本机 Android SDK、真实 AndroidX/Compose ABI 和 Compose 插件定向编译；不运行 Gradle、不联网。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const bin = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
function artifact(group, name, version, extension) {
  const directory = path.join(cache, group, name);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, name + '-' + candidate + '.' + extension);
      if (existsSync(file)) return file;
      const variant = readdirSync(path.dirname(file)).find(name => name.endsWith('.' + extension));
      if (variant) return path.join(path.dirname(file), variant);
    }
  }
  throw Error('Missing local artifact: ' + group + ':' + name);
}
const jar = (group, name, version) => artifact(group, name, version, 'jar');
function run(command, args, cwd) {
  const result = spawnSync(command, args, { cwd, encoding: 'utf8', timeout: 60_000, maxBuffer: 4 * 1024 * 1024 });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status, 0, 'Targeted Android compilation failed');
}
const localFile = path.join(root, 'app-shell/local.properties');
const localProperties = existsSync(localFile) ? readFileSync(localFile, 'utf8') : '';
const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || localProperties.match(/^sdk\.dir=(.+)$/m)?.[1].trim().replaceAll('\\:', ':').replaceAll('\\\\', '\\');
assert.ok(sdk, 'Missing local Android SDK');
const android = ['android-37.0', 'android-37'].map(version => path.join(sdk, 'platforms', version, 'android.jar')).find(existsSync);
assert.ok(android, 'Missing local compileSdk 37 android.jar');
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutine = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutine].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-external-android-compile-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const dependencies = [android, classes, std, annotations, coroutine,
    jar('androidx.lifecycle', 'lifecycle-common-jvm', '2.11.0')];
  for (const [group, name, version] of [
    ['androidx.compose.runtime', 'runtime-android', '1.11.2'],
    ['androidx.compose.runtime', 'runtime-saveable-android', '1.11.2'],
    ['androidx.compose.foundation', 'foundation-android', '1.11.2'],
    ['androidx.compose.foundation', 'foundation-layout-android', '1.11.2'],
    ...['ui-unit', 'ui-geometry', 'ui-graphics', 'ui-text', 'ui-util'].map(name => ['androidx.compose.ui', name + '-android', '1.11.2']),
    ...['animation', 'animation-core'].map(name => ['androidx.compose.animation', name + '-android', '1.11.2']),
    ...['coui-core', 'coui-ui', 'coui-preference', 'coui-icons', 'coui-squircle', 'coui-blur', 'coui-shader'].map(name => ['io.github.suqi8.coui.kmp', name + '-android', '2.1.0']),
    ['androidx.compose.ui', 'ui-android', '1.11.2'],
    ['androidx.activity', 'activity-compose', '1.13.0'],
    ['androidx.activity', 'activity', '1.13.0'],
    ['androidx.lifecycle', 'lifecycle-runtime-compose-android', '2.11.0'],
    ['androidx.lifecycle', 'lifecycle-runtime-android', '2.11.0'],
  ]) {
    const dir = path.join(temp, name); mkdirSync(dir);
    run(bin('jar'), ['xf', artifact(group, name, version, 'aar'), 'classes.jar'], dir);
    dependencies.push(path.join(dir, 'classes.jar'));
  }
  // 只替换仓库和原生身份存储边界；生产身份匹配函数原样截取参与真实编译。
  const bridge = path.join(temp, 'CompileBoundary.kt');
  const targetFiles = ['ExternalDeviceModels.kt', 'ExternalDeviceProtocol.kt', 'ExternalDeviceController.kt', 'CouiExternalDeviceSession.kt', 'CouiExternalDevicesPage.kt'];
  const page = readFileSync(path.join(source, 'CouiExternalDevicesPage.kt'), 'utf8');
  const resourceNames = [...new Set([...page.matchAll(/R\.string\.(\w+)/g)].map(match => match[1]))];
  const resource = path.join(temp, 'R.java');
  writeFileSync(resource, 'package io.github.lswlc33.zeehowebnext; public final class R { public static final class string {' + resourceNames.map((name,i) => 'public static final int '+name+'='+(i+1)+';').join('') + '} }');
  const access = readFileSync(path.join(source, 'CouiAccessBridge.kt'), 'utf8');
  const accessFunction = access.slice(access.indexOf('internal fun CouiState.accessIdentity'), access.indexOf('/** 页面生命周期'));
  const types = readFileSync(path.join(source, 'CouiAccessSession.kt'), 'utf8');
  const identityType = types.slice(types.indexOf('internal data class CouiAccessIdentity'), types.indexOf('internal data class CouiAccessRequest'));
  const projection = readFileSync(path.join(source, 'CouiWidgetCarProjection.kt'), 'utf8');
  const identity = projection.slice(projection.indexOf('internal fun couiWidgetIdentityMatches'), projection.indexOf('/** 后台任务'));
  writeFileSync(bridge, `package io.github.lswlc33.zeehowebnext
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.LazyListScope
@Composable fun isWideWindow()=false
@Composable fun CouiPage(title:String,modifier:Modifier=Modifier,onBack:(()->Unit)?=null,wide:Boolean=false,overlays:@Composable ()->Unit={},content:LazyListScope.()->Unit) {}
@Composable fun CouiOverlayDialog(show:Boolean,modifier:Modifier=Modifier,title:String?=null,summary:String?=null,onDismissRequest:(()->Unit)?=null,customContent:(@Composable ()->Unit)?=null,content:@Composable ()->Unit) {}
@Composable internal fun SmallSecondaryButton(text:String,enabled:Boolean=true,onClick:()->Unit) {}
internal class CouiRepository {val state=MutableStateFlow(CouiState())}
internal object NativeStore {
 data class Session(val accountId:String,val token:String,val uid:String,val vin:String,val vehicleAccountId:String,val vehicleToken:String,val vehicleUid:String,val vehicleEpoch:Long){fun vehicleReady()=true}
 fun receiptSnapshot():Session?=null
 fun sameVehicle(context:Context,frame:Session)=false
}
` + identity + identityType + accessFunction);
  run(bin('javac'), ['-J-Dfile.encoding=UTF-8', '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8', '-encoding', 'UTF-8', '--release', '17', '-cp', android, '-d', classes, resource], root);
  run(bin('java'), ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20'),
    '-classpath', dependencies.join(path.delimiter), '-d', classes, path.join(source, 'CouiModels.kt'), path.join(source, 'CouiRangePolicy.kt'),
    path.join(source, 'CouiNearbyPolicy.kt'), ...targetFiles.map(file => path.join(source,file)), bridge], root);
  console.log('PASS: production external Controller/Store/Session/Page/Models/Protocol compiled with Android 37, real AndroidX/Compose/COUI 2.1.0 ABI; no Gradle (repository/store/UI shell boundaries only)');

  // Production Store remains the compiled class above; replace Android preferences/address validation only at JVM runtime.
  const fakeClasses = path.join(temp, 'memory-android'); mkdirSync(fakeClasses);
  const fakeSource = path.join(temp, 'memory-source'); mkdirSync(path.join(fakeSource, 'android/content'), {recursive:true}); mkdirSync(path.join(fakeSource, 'android/bluetooth'), {recursive:true});
  const fakes = {
    'android/content/SharedPreferences.java': 'package android.content; public interface SharedPreferences { String getString(String key,String fallback); Editor edit(); interface Editor { Editor putString(String key,String value); Editor remove(String key); boolean commit(); } }',
    'android/content/Context.java': 'package android.content; import java.util.*; public class Context { public static final int MODE_PRIVATE=0; public static boolean failWrites=false; private final Map<String,SharedPreferences> files=new HashMap<>(); public SharedPreferences getSharedPreferences(String name,int mode){return files.computeIfAbsent(name,k->new Prefs());} static class Prefs implements SharedPreferences { private final Map<String,String> values=new HashMap<>(); public String getString(String k,String fallback){return values.getOrDefault(k,fallback);} public Editor edit(){return new Edit();} class Edit implements Editor { private final Map<String,String> changes=new HashMap<>(); public Editor putString(String k,String v){changes.put(k,v);return this;} public Editor remove(String k){changes.put(k,null);return this;} public boolean commit(){if(failWrites)return false; changes.forEach((k,v)->{if(v==null)values.remove(k);else values.put(k,v);});return true;} } } }',
    'android/bluetooth/BluetoothAdapter.java': 'package android.bluetooth; public class BluetoothAdapter { public static boolean checkBluetoothAddress(String value){return value != null && value.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}");} }',
  };
  const fakeFiles = Object.entries(fakes).map(([name,text]) => {const file=path.join(fakeSource,name);writeFileSync(file,text);return file;});
  run(bin('javac'), ['-encoding','UTF-8','--release','17','-d',fakeClasses,...fakeFiles], root);
  const runtime = [fakeClasses, classes, android, std, annotations, coroutine];
  run(bin('java'), ['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-Xfriend-paths='+classes,'-classpath',runtime.join(path.delimiter),'-d',path.join(temp,'storage-contract'),path.join(root,'test/coui-external-storage-contract.kt')],root);
  run(bin('java'), ['-Dfile.encoding=UTF-8','-cp',[path.join(temp,'storage-contract'),...runtime].join(path.delimiter),'io.github.lswlc33.zeehowebnext.Coui_external_storage_contractKt'],root);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep), 'Cleanup must remain inside the temporary directory');
  rmSync(temp, { recursive: true, force: true });
}
