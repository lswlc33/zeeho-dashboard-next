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
const localProperties = readFileSync(path.join(root, 'app-shell/local.properties'), 'utf8');
const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || localProperties.match(/^sdk\.dir=(.+)$/m)?.[1].trim().replaceAll('\\:', ':').replaceAll('\\\\', '\\');
assert.ok(sdk, 'Missing local Android SDK');
const android = ['android-37.0', 'android-37'].map(version => path.join(sdk, 'platforms', version, 'android.jar')).find(existsSync);
assert.ok(android, 'Missing local compileSdk 37 android.jar');
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutine = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutine].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-nearby-android-compile-'));
try {
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const dependencies = [android, classes, std, annotations, coroutine,
    jar('androidx.lifecycle', 'lifecycle-common-jvm', '2.11.0')];
  for (const [group, name, version] of [
    ['androidx.compose.runtime', 'runtime-android', '1.11.2'],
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
  const projection = readFileSync(path.join(source, 'CouiWidgetCarProjection.kt'), 'utf8');
  const identity = projection.slice(projection.indexOf('internal fun couiWidgetIdentityMatches'), projection.indexOf('/** 后台任务'));
  writeFileSync(bridge, `package io.github.lswlc33.zeehowebnext
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
internal class CouiRepository {val state=MutableStateFlow(CouiState())}
internal object NativeStore {
 data class Session(val accountId:String,val token:String,val uid:String,val vin:String,val vehicleAccountId:String,val vehicleToken:String,val vehicleUid:String,val vehicleEpoch:Long){fun vehicleReady()=true}
 fun receiptSnapshot():Session?=null
 fun sameVehicle(context:Context,frame:Session)=false
}
` + identity);
  run(bin('javac'), ['-J-Dfile.encoding=UTF-8', '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8', '-encoding', 'UTF-8', '--release', '17', '-cp', android, '-d', classes, path.join(source, 'NearbyVehicle.java')], root);
  run(bin('java'), ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-Xplugin=' + jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20'),
    '-classpath', dependencies.join(path.delimiter), '-d', classes, path.join(source, 'CouiModels.kt'), path.join(source, 'CouiRangePolicy.kt'),
    path.join(source, 'CouiNearbyPolicy.kt'), path.join(source, 'CouiNearbyVehicle.kt'), bridge], root);
  console.log('PASS: production NearbyVehicle.java + nearby Kotlin compiled with Android 37, real AndroidX/Compose ABI and Compose 2.4.20 plugin; no Gradle');
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep), 'Cleanup must remain inside the temporary directory');
  rmSync(temp, { recursive: true, force: true });
}
