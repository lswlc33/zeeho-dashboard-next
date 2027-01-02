// Production widget configuration/delete callbacks + MonitorIdentity; only Android/storage boundaries are synthetic.
import assert from 'node:assert/strict';
import {mkdtempSync, mkdirSync, readFileSync, writeFileSync, readdirSync, rmSync, existsSync} from 'node:fs';
import {tmpdir, homedir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jars(dir) { return existsSync(dir) ? readdirSync(dir, {withFileTypes:true}).flatMap(e => e.isDirectory() ? jars(path.join(dir,e.name)) : e.name.endsWith('.jar') ? [path.join(dir,e.name)] : []) : []; }
function latest(group, name) { const found=jars(path.join(cache,group,name)); assert.ok(found.length, 'Missing cached '+name); return found.sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))[0]; }
const std=latest('org.jetbrains.kotlin','kotlin-stdlib'), gson=latest('com.google.code.gson','gson');
const compiler=[latest('org.jetbrains.kotlin','kotlin-compiler-embeddable'),std,latest('org.jetbrains.kotlin','kotlin-script-runtime'),latest('org.jetbrains.kotlin','kotlin-reflect'),latest('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm'),latest('org.jetbrains','annotations')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-monitor-widget-authority-')), classes=path.join(temp,'classes'); mkdirSync(classes);
const exe=n=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',n+(process.platform==='win32'?'.exe':'')):n;
const put=(n,t)=>{ const f=path.join(temp,n); mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,t);return f; };
function run(name,args) { const r=spawnSync(exe(name),args,{encoding:'utf8',timeout:90_000,maxBuffer:2e6});if(r.stdout)process.stdout.write(r.stdout);if(r.stderr)process.stderr.write(r.stderr);assert.equal(r.status,0,name+' failed: '+(r.error?.message||r.signal||r.status)); }
const store=readFileSync(path.join(source,'NativeStore.java'),'utf8');
function productionBlock(signature,text=store) { const start=text.indexOf(signature);assert.ok(start>=0,'Missing production '+signature);let depth=0,open=false;for(let i=start;i<text.length;i++){if(text[i]==='{'){depth++;open=true;}if(text[i]==='}'&&--depth===0&&open)return text.slice(start,i+1);}throw Error('Unclosed '+signature); }
try {
 const stubs=Object.entries(json).map(([n,t])=>put(n,t));
 stubs.push(put('android/content/SharedPreferences.java',
 'package android.content; import java.util.*; public class SharedPreferences { public static volatile Runnable onApply; final Map<String,Object> values=new java.util.concurrent.ConcurrentHashMap<>(); public long getLong(String k,long d){return (Long)values.getOrDefault(k,d);}public int getInt(String k,int d){return (Integer)values.getOrDefault(k,d);}public boolean getBoolean(String k,boolean d){return (Boolean)values.getOrDefault(k,d);}public String getString(String k,String d){return (String)values.getOrDefault(k,d);}public Map<String,?> getAll(){return new HashMap<>(values);}public boolean contains(String k){return values.containsKey(k);}public Editor edit(){return new Editor();}public class Editor {final Map<String,Object> edits=new HashMap<>();public Editor putString(String k,String v){edits.put(k,v);return this;}public Editor putBoolean(String k,boolean v){edits.put(k,v);return this;}public Editor putInt(String k,int v){edits.put(k,v);return this;}public Editor putLong(String k,long v){edits.put(k,v);return this;}public Editor remove(String k){edits.put(k,null);return this;}public boolean commit(){apply();return true;}public void apply(){edits.forEach((k,v)->{if(v==null)values.remove(k);else values.put(k,v);});Runnable hook=onApply;if(hook!=null)hook.run();}} }'));
 stubs.push(put('android/content/Context.java',
 'package android.content; public class Context {public static final int MODE_PRIVATE=0;final java.io.File files;final java.util.Map<String,SharedPreferences> prefs=new java.util.concurrent.ConcurrentHashMap<>();public Context(String p){files=new java.io.File(p);}public String getString(int id){return "synthetic-"+id;}public java.io.File getFilesDir(){return files;}public Context getApplicationContext(){return this;}public SharedPreferences getSharedPreferences(String n,int m){return prefs.computeIfAbsent(n,k->new SharedPreferences());}}'));
 stubs.push(put('android/appwidget/AppWidgetProvider.java','package android.appwidget;import android.content.Context;public class AppWidgetProvider {public void onDeleted(Context c,int[] ids){}}'));
 run('javac',['--release','17','-encoding','UTF-8','-cp',gson,'-d',classes,...stubs]);
 const helpers=['static final class Session {','private static String widgetKey(','private static Object widgetValue(','private static String wGet(','private static int wGetInt(','private static boolean wGetBool(','static boolean widgetBound(','static void setWidgetFor(','private static int parseInt(','static String widgetVin(','static void setWidgetVin(Context c, String vin)','static void setWidgetVin(Context c, int id, String vin)','static String widgetEffectiveVin(Context c, int id)','static void clearWidgetConfig(',
   'static boolean widgetToggle(',
   'static int widgetDark(',
   'static boolean widgetShowTime(',
   'static int widgetTimeMode(',
   'static int widgetTap(',
   'static boolean widgetStatsHidden(',
   'static String widgetAccent(',
   'static int widgetTripKm(',
   'static int widgetReserveKm(',
   'static boolean widgetShowName(',
   'private static String statsKey(',
   'static int statSlots(',
   'static java.util.List<String> widgetStats(Context c, int id, String size, boolean charging)',
   'static boolean setWidgetStats(Context c, int id, String size, boolean charging,',
 ].map(s=>productionBlock(s)).join('\n');
 const constants=store.match(/private static final String K_W_\w+ = "[^"\n]+";/g).join('\n');
 const stats=path.join(source,'WidgetStats.java');
 const policy=path.join(root,'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/WidgetStudioPolicy.kt');
 const labels=new Set([...readFileSync(stats,'utf8').matchAll(/R\.string\.(\w+)/g)].map(m=>m[1]));
 const resources='class R {static class string {'+[...labels].map((n,i)=>'static final int '+n+'='+i+';').join('')+'}}';
 const widget=readFileSync(path.join(source,'BaseWidget.java'),'utf8');
 const size=productionBlock('enum Size {',readFileSync(path.join(source,'WidgetTheme.java'),'utf8'));
 const config=['static final class Config {','static Config configFor(','public void onDeleted('].map(s=>productionBlock(s,widget)).join('\n');
 const boundary=put('io/github/lswlc33/zeehowebnext/WidgetAuthorityBoundaries.java',
 'package io.github.lswlc33.zeehowebnext;import android.content.*;import android.appwidget.AppWidgetProvider;import java.util.*;import io.github.lswlc33.zeehocoui.surfaces.*;class NativeStore {'+
 'static final Object LOCK=new Object();static boolean enabled=true;static Session receipt;static final Set<Integer> bound=new LinkedHashSet<>();static final Map<String,Session> routes=new LinkedHashMap<>();'+constants+'\n'+helpers+
 'static boolean authFailed(Context c){return false;}static boolean hideSeatStatusFor(Context c,String vin){return false;}static boolean hideSeatCushionFor(Context c,String vin){return false;}static String vehicleName(Context c,String vin){return "Synthetic";}'+
 'static int[] widgetIds(Context c){return bound.stream().mapToInt(Integer::intValue).toArray();}static Session snapshot(Context c){synchronized(LOCK){return receipt;}}static Session receiptSnapshot(){return receipt;}static Session vehicleSession(Context c,String vin){synchronized(LOCK){return routes.get(vin);}}static String vin(Context c){synchronized(LOCK){return receipt.vin;}}static boolean backgroundEnabled(Context c){return enabled;}static SharedPreferences sp(Context c){return c.getSharedPreferences("webnext_native",0);}static String safe(String s){return s==null?"":s;}static AppLog.Scope journalScope(Context c,Session s,String src){return new AppLog.Scope();}static void accepted(AppLog.Scope s,String a,String b){}static String journalVehicle(String v){return v;}static void journal(AppLog.Scope s,String a,String b,String d,String e,String f){} }'+
 resources+'class AppLog {static class Scope{}}class WidgetTheme {'+size+'}'+
 'class BaseWidget extends AppWidgetProvider {static boolean lightTextFor(Context c,int d){return false;}'+config+'}');
 const domain=put('WidgetAuthorityDomain.kt',readFileSync(path.join(root,'test/monitor/VinPollingDomain.kt'),'utf8').replace('fun monitorSnapshot(c: Context) = latest','var coldPublish = false\n    fun monitorSnapshot(c: Context): CouiAccountStorage.Snapshot? { if (coldPublish) { coldPublish = false; latest?.let { MonitorIdentity.published(c, it) } }; return latest }'));
 const cp=[classes,gson,std].join(path.delimiter);
 const test=put('WidgetAuthorityTest.kt',readFileSync(path.join(root,'test/monitor/WidgetAuthorityTest.kt'),'utf8'));
 run('java',['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',classes,path.join(source,'MonitorIdentity.kt'),policy,domain,test,boundary,stats]);
 run('javac',['--release','17','-encoding','UTF-8','-cp',cp,'-d',classes,boundary,stats]);
 run('java',['-ea','-cp',cp,'io.github.lswlc33.zeehowebnext.WidgetAuthorityTest',...process.argv.slice(2)]);
} finally { rmSync(temp,{recursive:true,force:true}); }
