// Synthetic JVM integration: production style resolution -> widget projection -> encoded image.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import widgetBoundaries from './coui-widget-nearby-boundaries.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(folder, candidate))) {
      const file = path.join(folder, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const javaHome = process.env.JAVA_HOME;
const binary = name => javaHome ? path.join(javaHome,'bin',name + (process.platform === 'win32' ? '.exe' : '')) : name;
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const gson = jar('com.google.code.gson','gson');
const coroutine = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations, coroutine,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect')].join(path.delimiter);
const boundaries = { ...jsonStubs, ...widgetBoundaries };
// Keep external IO synthetic, but compile the real style resolver below.
const fakeStyle = /internal object CouiVehicleStyle \{[\s\S]*?\n\}\n(?=internal object CouiVehicleArtStore)/;
assert.match(boundaries['WidgetNearbyBoundary.kt'], fakeStyle);
boundaries['WidgetNearbyBoundary.kt'] = boundaries['WidgetNearbyBoundary.kt'].replace(fakeStyle, '')
  .replace('fun stream(c:Context,vin:String,b:Boolean):File?=null',
    'var picture:File?=null; fun stream(c:Context,vin:String,channel3d:Boolean):File?=if(channel3d) null else picture; fun localUrlFor(vin:String,channel3d:Boolean)="https://fixture.invalid/local.glb"')
  .replace('var fail=false', 'var lastUrl=""; var fail=false')
  .replace('beforeLoad?.invoke();error?.let', 'lastUrl=url; Bitmap.pixel=url; beforeLoad?.invoke();error?.let');
boundaries['android/graphics/Bitmap.java'] = boundaries['android/graphics/Bitmap.java']
  .replace('public static boolean failCompress=false;', 'public static String pixel=""; public static boolean failCompress=false;')
  .replace('out.write(1);', 'out.write(pixel.getBytes(java.nio.charset.StandardCharsets.UTF_8));');
boundaries['android/graphics/BitmapFactory.java'] = boundaries['android/graphics/BitmapFactory.java']
  .replace('Options opts){return', 'Options opts) throws java.io.IOException {Bitmap.pixel=java.nio.file.Files.readString(java.nio.file.Path.of(name));return');
boundaries['android/content/Context.java'] = [
  'package android.content; import java.util.*;',
  'public class Context { public static final int MODE_PRIVATE=0;',
  'private final Context app; private final Map<String,SharedPreferences> files=new HashMap<>();',
  'public Context(){app=this;} public Context(Context app){this.app=app;}',
  'public Context getApplicationContext(){return app;}',
  'public SharedPreferences getSharedPreferences(String name,int mode){return app.files.computeIfAbsent(name,k->new SharedPreferences());}}',
].join('\n');
boundaries['android/content/SharedPreferences.java'] = [
  'package android.content; import java.util.*;',
  'public class SharedPreferences { private final Map<String,String> values=new HashMap<>();',
  'public String getString(String key,String fallback){return values.getOrDefault(key,fallback);}',
  'public Editor edit(){return new Editor();} public class Editor {',
  'private final Map<String,String> updates=new HashMap<>();',
  'public Editor putString(String key,String value){updates.put(key,value);return this;}',
  'public Editor remove(String key){updates.put(key,null);return this;}',
  'public boolean commit(){for(var entry:updates.entrySet()){if(entry.getValue()==null)values.remove(entry.getKey());else values.put(entry.getKey(),entry.getValue());}return true;}}}',
].join('\n');
boundaries['StyleTypes.kt'] = [
  'package io.github.lswlc33.zeehowebnext',
  'import android.content.Context',
  'internal object CouiAccountRetention {fun vehicleKey(c:Context,vin:String):String?=vin}',
  'internal data class CouiModelIdentity(val a:String,val b:String,val c:String,val d:String,val e:String,val f:String,val g:String,val h:String,val i:Long,val j:Long,val k:Boolean)',
  'internal object CouiVehicleRepo {data class Item(val id:String,val name:String,val file:String,val size:Long,val origin:String)}',
  'internal object CouiVehicleModelRepoCache {data class Entry(val id:String,val name:String,val file:String,val size:Long,val origin:String)}',
].join('\n');
const temp = mkdtempSync(path.join(tmpdir(),'coui-widget-official-art-'));
function run(command,args) {
  const result = spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
  if(result.error) throw result.error;
  if(result.stdout) process.stdout.write(result.stdout);
  if(result.status !== 0 && result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Official widget artwork contract failed');
}
try {
  const classes = path.join(temp,'classes'); mkdirSync(classes);
  const files = Object.entries(boundaries).map(([name,text]) => {
    const file=path.join(temp,name); mkdirSync(path.dirname(file),{recursive:true}); writeFileSync(file,text); return file;
  });
  run(binary('javac'),['-encoding','UTF-8','-cp',gson,'-d',classes,...files.filter(f=>f.endsWith('.java'))]);
  run(binary('java'),['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17',
    '-classpath',[classes,gson,std,annotations,coroutine].join(path.delimiter),'-d',classes,
    ...files.filter(f=>f.endsWith('.kt')),path.join(source,'CouiModels.kt'),path.join(source,'CouiRangePolicy.kt'),path.join(source,'CouiVehicleModelPageStyle.kt'),
    path.join(source,'CouiWidgetCarProjection.kt'),path.join(root,'test/CouiWidgetOfficialArtContract.kt')]);
  run(binary('java'),['-Djava.io.tmpdir='+temp,'-cp',[classes,gson,std,coroutine].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiWidgetOfficialArtContractKt']);
} finally { rmSync(temp,{recursive:true,force:true}); }
