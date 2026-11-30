// Offline only: execute production modifier/node and policy against small Compose API boundaries.
// This checks event ownership/lifetime and scroll math; it is not Android dispatch or device evidence.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const base = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(base).sort((a,b) => b.localeCompare(a, 'en', {numeric:true}))) {
    for (const hash of readdirSync(path.join(base, candidate))) {
      const file = path.join(base, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-hero-pager-gesture-'));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
const boundaries = {
  'Runtime.kt': `package androidx.compose.runtime
import kotlin.reflect.KProperty
class State<T>(val value:T)
operator fun <T> State<T>.getValue(receiver:Any?, property:KProperty<*>):T=value
fun <T> rememberUpdatedState(value:T)=State(value)
fun <T> remember(calculation:()->T)=calculation()
`,
  'Modifier.kt': `package androidx.compose.ui
interface Modifier {
 interface Element:Modifier
 open class Node { open fun onDetach() {} }
 fun then(other:Modifier):Modifier=if(this===Companion) other else Combined(this,other)
 companion object:Modifier
}
private class Combined(val outer:Modifier,val inner:Modifier):Modifier
fun Modifier.elements():List<Modifier.Element> = when(this) {
 is Modifier.Element -> listOf(this)
 is Combined -> outer.elements()+inner.elements()
 else -> emptyList()
}
fun Modifier.composed(factory:Modifier.()->Modifier):Modifier=factory(this)
`,
  'Pointer.kt': `package androidx.compose.ui.input.pointer
class PointerInputChange(val id:Int,val pressed:Boolean,var consumed:Boolean=false,val x:Float=0f,val y:Float=0f)
class PointerEvent(val changes:List<PointerInputChange>)
enum class PointerEventPass { Initial, Main, Final }
`,
  'Node.kt': `package androidx.compose.ui.node
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
abstract class ModifierNodeElement<N:Modifier.Node>:Modifier.Element {
 abstract fun create():N
 abstract fun update(node:N)
 abstract fun InspectorInfo.inspectableProperties()
}
interface PointerInputModifierNode {
 fun onPointerEvent(pointerEvent:PointerEvent,pass:PointerEventPass,bounds:IntSize)
 fun onCancelPointerInput()
}
`,
  'Inspector.kt': `package androidx.compose.ui.platform
class InspectorInfo { var name:String="" }
`,
  'Geometry.kt': `package androidx.compose.ui.geometry
data class Offset(val x:Float,val y:Float) { companion object { val Zero=Offset(0f,0f) } }
`,
  'Unit.kt': `package androidx.compose.ui.unit
data class IntSize(val width:Int,val height:Int)
data class Velocity(val x:Float,val y:Float)
`,
  'NestedScroll.kt': `package androidx.compose.ui.input.nestedscroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
enum class NestedScrollSource { UserInput, SideEffect }
interface NestedScrollConnection {
 fun onPreScroll(available:Offset,source:NestedScrollSource):Offset=Offset.Zero
 suspend fun onPreFling(available:Velocity):Velocity=Velocity(0f,0f)
}
class TestNestedScrollElement(val connection:NestedScrollConnection):Modifier.Element
fun Modifier.nestedScroll(connection:NestedScrollConnection):Modifier=this.then(TestNestedScrollElement(connection))
`,
};
try {
  if (process.argv.includes('--compile-real')) {
    const compose = [];
    const jarTool = path.join(path.dirname(java), process.platform === 'win32' ? 'jar.exe' : 'jar');
    for (const [group, artifact] of [
      ['androidx.compose.ui', 'ui-android'], ['androidx.compose.ui', 'ui-unit-android'],
      ['androidx.compose.ui', 'ui-geometry-android'], ['androidx.compose.runtime', 'runtime-android'],
    ]) {
      const directory = path.join(cache, group, artifact, '1.11.2');
      const archive = readdirSync(directory).flatMap(hash => readdirSync(path.join(directory, hash))
        .filter(name => name.endsWith('.aar')).map(name => path.join(directory, hash, name)))[0];
      assert.ok(archive, 'Missing cached Compose 1.11.2 AAR: ' + artifact);
      const unpacked = path.join(temp, artifact); mkdirSync(unpacked);
      const unpack = spawnSync(jarTool, ['xf', archive, 'classes.jar'], {cwd:unpacked, encoding:'utf8', timeout:10000});
      assert.equal(unpack.status, 0, unpack.stderr || 'Unable to extract ' + artifact);
      compose.push(path.join(unpacked, 'classes.jar'));
    }
    const result = spawnSync(java, ['-Dfile.encoding=UTF-8', '-cp', compiler,
      'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
      '-Xplugin=' + jar('org.jetbrains.kotlin', 'kotlin-compose-compiler-plugin-embeddable', '2.4.20'),
      '-classpath', [std, annotations, coroutines, ...compose].join(path.delimiter), '-d', classes,
      path.join(source, 'CouiHorizontalPagerGesturePolicy.kt'), path.join(source, 'CouiHorizontalPagerGestureIsolation.kt')],
      {encoding:'utf8', timeout:60000, maxBuffer:4*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Production modifier failed compilation with real Compose APIs');
    console.log('PASS production gesture files compile with real Compose 1.11.2 APIs + Compose compiler 2.4.20 (not device acceptance)');
  } else {
  const files = Object.entries(boundaries).map(([name, text]) => {
    const file = path.join(temp, name); writeFileSync(file, text); return file;
  });
  const commands = [
    ['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
      '-classpath', [std, annotations, coroutines].join(path.delimiter), '-d', classes, ...files,
      path.join(source, 'CouiHorizontalPagerGesturePolicy.kt'), path.join(source, 'CouiHorizontalPagerGestureIsolation.kt'),
      path.join(root, 'test/CouiHeroPagerGestureContract.kt')],
    ['-cp', [classes, std, coroutines].join(path.delimiter), 'io.github.lswlc33.zeehowebnext.CouiHeroPagerGestureContractKt'],
  ];
  for (const args of commands) {
    const result = spawnSync(java, ['-Dfile.encoding=UTF-8', ...args], {encoding:'utf8', timeout:60000, maxBuffer:4*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, 'Hero pager gesture contract failed');
  }
  }
} finally { rmSync(temp, {recursive:true, force:true}); }
