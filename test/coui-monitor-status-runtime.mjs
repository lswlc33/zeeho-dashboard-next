// Offline integration of the complete production NativeStore, StatusFeed and MonitorIdentity.
// Only Android/canonical persistence and unrelated side effects are boundaries.
import {mkdtempSync,mkdirSync,readFileSync,writeFileSync,readdirSync,rmSync,existsSync} from 'node:fs';
import {tmpdir,homedir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jars(dir){if(!existsSync(dir))return [];return readdirSync(dir,{withFileTypes:true}).flatMap(e=>e.isDirectory()?jars(path.join(dir,e.name)):e.name.endsWith('.jar')?[path.join(dir,e.name)]:[]);}
function latest(g,n){const found=jars(path.join(cache,g,n));if(!found.length)throw Error('Missing cached '+n);return found.sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))[0];}
const std=latest('org.jetbrains.kotlin','kotlin-stdlib'),gson=latest('com.google.code.gson','gson');
const compiler=[latest('org.jetbrains.kotlin','kotlin-compiler-embeddable'),std,latest('org.jetbrains.kotlin','kotlin-script-runtime'),latest('org.jetbrains.kotlin','kotlin-reflect'),latest('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm'),latest('org.jetbrains','annotations')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-monitor-status-')),classes=path.join(temp,'classes');mkdirSync(classes);
const exe=n=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',n+(process.platform==='win32'?'.exe':'')):n;
function put(n,t){const f=path.join(temp,n);mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,t);return f;}
function run(n,a){const r=spawnSync(exe(n),a,{encoding:'utf8',timeout:90000,maxBuffer:2e6});if(r.stdout)process.stdout.write(r.stdout);if(r.stderr)process.stderr.write(r.stderr);if(r.status!==0)throw Error(n+' failed: exit='+r.status+(r.error?', '+r.error.message:''));}
try {
 const boundaries=Object.entries(json).map(([n,t])=>put(n,t));
 boundaries.push(put('android/content/SharedPreferences.java',
 'package android.content; import java.util.*; public class SharedPreferences { public static volatile java.util.function.Consumer<SharedPreferences> beforeApply; private final Map<String,Object> values=new HashMap<>(); public interface OnSharedPreferenceChangeListener {void onSharedPreferenceChanged(SharedPreferences p,String k);} public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){} public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l){} public Map<String,?> getAll(){return new HashMap<>(values);} public boolean contains(String k){return values.containsKey(k);} public String getString(String k,String d){return (String)values.getOrDefault(k,d);} public boolean getBoolean(String k,boolean d){return (Boolean)values.getOrDefault(k,d);} public long getLong(String k,long d){return ((Number)values.getOrDefault(k,d)).longValue();} public int getInt(String k,int d){return ((Number)values.getOrDefault(k,d)).intValue();} public float getFloat(String k,float d){return ((Number)values.getOrDefault(k,d)).floatValue();} public Editor edit(){return new Editor();} public class Editor {private final Map<String,Object> changes=new HashMap<>();private boolean clear; public Editor putString(String k,String v){changes.put(k,v);return this;} public Editor putLong(String k,long v){changes.put(k,v);return this;} public Editor putInt(String k,int v){changes.put(k,v);return this;} public Editor putFloat(String k,float v){changes.put(k,v);return this;} public Editor putBoolean(String k,boolean v){changes.put(k,v);return this;} public Editor remove(String k){changes.put(k,null);return this;} public Editor clear(){clear=true;return this;} public boolean commit(){apply();return true;} public void apply(){var hook=beforeApply;if(hook!=null)hook.accept(SharedPreferences.this);if(clear)values.clear();for(var e:changes.entrySet()){if(e.getValue()==null)values.remove(e.getKey());else values.put(e.getKey(),e.getValue());}} } }'));
 boundaries.push(put('android/content/Context.java','package android.content; import java.io.*;import java.util.*; public class Context {public static final int MODE_PRIVATE=0;private final File root;private final Map<String,SharedPreferences> prefs=new HashMap<>();public Context(String p){root=new File(p);}public File getFilesDir(){return root;}public Context getApplicationContext(){return this;}public static class ApplicationInfo {public String dataDir;}public ApplicationInfo getApplicationInfo(){ApplicationInfo a=new ApplicationInfo();a.dataDir=root.getAbsolutePath();return a;}public SharedPreferences getSharedPreferences(String n,int m){return prefs.computeIfAbsent(n,k->new SharedPreferences());}}'));
 boundaries.push(put('android/content/ComponentName.java','package android.content;public class ComponentName {public ComponentName(Context c,Class<?> cls){}}'));
 boundaries.push(put('android/appwidget/AppWidgetManager.java','package android.appwidget;public class AppWidgetManager {public static AppWidgetManager getInstance(android.content.Context c){return new AppWidgetManager();}public int[] getAppWidgetIds(android.content.ComponentName n){return new int[0];}}'));
 boundaries.push(put('android/util/Log.java','package android.util;public class Log {public static int w(String t,String m){throw new AssertionError(m);}public static int d(String t,String m){return 0;}}'));
 run('javac',['--release','17','-encoding','UTF-8','-cp',gson,'-d',classes,...boundaries]);
 const cp=[classes,gson,std].join(path.delimiter);
 // One scheduling hook only, inserted in a temporary source copy after selection capture.
 // It changes no production validation/merge logic; the real commit must reject the old ticket.
 const original=readFileSync(path.join(source,'NativeStore.java'),'utf8');
 const capture='if (key.equals(source.vehicleKey)) return source;';
 if(original.split(capture).length!==2)throw Error('Missing unique source-capture scheduling seam');
 const native=put('io/github/lswlc33/zeehowebnext/NativeStore.java',original.replace(capture,
  'if (key.equals(source.vehicleKey)) { StatusProjectionHooks.afterSourceCapture(); return source; }'));
 const java=[path.join(root,'test/monitor/StatusProjectionBoundaries.java'),native,...['StatusFeed.java','HistoryClear.java'].map(n=>path.join(source,n))];
 run('java',['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',classes,path.join(source,'MonitorIdentity.kt'),path.join(root,'test/monitor/StatusProjectionDomain.kt'),path.join(root,'test/monitor/StatusProjectionTest.kt'),...java]);
 run('javac',['--release','17','-encoding','UTF-8','-cp',cp,'-d',classes,...java]);
 run('java',['-ea','-cp',cp,'io.github.lswlc33.zeehowebnext.StatusProjectionTest']);
} finally {rmSync(temp,{recursive:true,force:true});}
