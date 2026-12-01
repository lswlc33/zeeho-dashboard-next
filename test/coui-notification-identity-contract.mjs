// Offline: compile real MessageNotifier / StatusFeed, with synthetic account and system boundaries only.
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, isAbsolute, join, relative } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = dirname(dirname(fileURLToPath(import.meta.url)));
const source = join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome = process.env.JAVA_HOME || (process.platform === 'win32' ? 'E:/Java/jdk-21.0.12.1+1' : '');
const monitor = process.argv.includes('--monitor');
const prefix = realpathSync(tmpdir());
const work = realpathSync(mkdtempSync(join(prefix, 'coui-notification-identity-')));
const put = (name, text) => { const file=join(work,name); mkdirSync(dirname(file),{recursive:true}); writeFileSync(file,text); return file; };
const store = readFileSync(join(source, 'NativeStore.java'), 'utf8');
function productionBlock(signature, sourceText = store) {
  const store = sourceText;
  const start=store.indexOf(signature); assert.ok(start>=0, 'Missing production contract');
  let depth=0, opened=false;
  for(let i=start;i<store.length;i++) {
    if(store[i]==='{'){depth++;opened=true;}
    if(store[i]==='}' && --depth===0 && opened) return store.slice(start,i+1);
  }
  throw Error('Unclosed production contract');
}
const fixture = readFileSync(join(root,'test/CouiNotificationIdentityContract.java'),'utf8')
  .replace('/* PRODUCTION_SESSION */',productionBlock('static final class Session {'))
  .replace('/* PRODUCTION_SAME_ACCOUNT */',productionBlock('static boolean sameAccount(Context c, Session s) {'))
  .replace('/* PRODUCTION_SAME_VEHICLE */',productionBlock('static boolean sameVehicle(Context c, Session s) {'))
  .replace('/* PRODUCTION_MONITOR_VEHICLE */',productionBlock('private static void monitorVehicle(', readFileSync(join(source, 'Notify.java'), 'utf8')).replace('private static void monitorVehicle(', 'static void monitorVehicle('))
  .replace('/* PRODUCTION_MONITOR_PROGRESS */',productionBlock('private static void monitorProgress(', readFileSync(join(source, 'Notify.java'), 'utf8')).replace('private static void monitorProgress(', 'static void monitorProgress('))
  .replace('/* PRODUCTION_RECEIPT_STATE */',productionBlock('static int receiptState(Session captured) {'))
  .replace('/* PRODUCTION_TIRE_FIELDS */', productionBlock('static void putTireFields(', readFileSync(join(source, 'Poller.java'), 'utf8')))
  .replace('/* PRODUCTION_NOTIFICATION_IDENTITY */', ['static String monitorMessageTag(', 'static String monitorVehicleTag(',
    'static String notificationKey(', 'static String digest(', 'static String routeProof(',
    'static boolean monitorRouteValid(', 'static void revokeRoute(', 'static boolean shouldCancelMonitorCard(',
    'static final class Progress {'].map(signature => productionBlock(signature,
      readFileSync(join(source, 'Notify.java'), 'utf8'))).join('\n'));
const stubs = {
 'android/content/Context.java': 'package android.content; public class Context { public static final int MODE_PRIVATE=0; private final java.util.Map<String,SharedPreferences> prefs=new java.util.HashMap<>(); public Context getApplicationContext(){return this;} public java.io.File getFilesDir(){return new java.io.File(System.getProperty("test.filesDir"));} public SharedPreferences getSharedPreferences(String name,int mode){return prefs.computeIfAbsent(name,k->new SharedPreferences());} }',
 'android/content/SharedPreferences.java': 'package android.content; import java.util.*; public class SharedPreferences { final Map<String,Object> data=new HashMap<>(); public String getString(String k,String d){return (String)data.getOrDefault(k,d);} public long getLong(String k,long d){return (long)data.getOrDefault(k,d);} public boolean contains(String k){return data.containsKey(k);} public Map<String,?> getAll(){return new HashMap<>(data);} public Editor edit(){return new Editor();} public class Editor {final Map<String,Object> set=new HashMap<>(); public Editor putString(String k,String v){set.put(k,v);return this;} public Editor putLong(String k,long v){set.put(k,v);return this;} public Editor remove(String k){set.put(k,null);return this;} public Editor clear(){data.clear();return this;} public void apply(){commit();} public boolean commit(){set.forEach((k,v)->{if(v==null)data.remove(k);else data.put(k,v);});return true;}} }',
 'android/util/Log.java': 'package android.util; public final class Log { public static int i(String t,String m){return 0;} public static int w(String t,String m){return 0;} public static int w(String t,String m,Throwable e){return 0;} }',
 'org/json/JSONObject.java': 'package org.json; import java.util.*; public class JSONObject { public static final Object NULL=new Object(); final Map<String,Object> values=new HashMap<>(); static final Map<String,Map<String,Object>> copies=new java.util.concurrent.ConcurrentHashMap<>(); public JSONObject(){} public JSONObject(String text){if(!copies.containsKey(text))throw new IllegalArgumentException(text);values.putAll(copies.get(text));} public String toString(){String k=java.util.UUID.randomUUID().toString();copies.put(k,new HashMap<>(values));return k;} public Object remove(String k){return values.remove(k);} public long optLong(String k){return optLong(k,0);} public boolean optBoolean(String k,boolean d){return opt(k) instanceof Boolean?(Boolean)opt(k):d;} public JSONObject put(String k,Object v){values.put(k,v);return this;} public Object opt(String k){return values.get(k);} public boolean has(String k){return values.containsKey(k);} public boolean isNull(String k){return !has(k)||opt(k)==NULL;} public String optString(String k){return optString(k,"");} public String optString(String k,String d){Object v=opt(k);return v==null||v==NULL?d:String.valueOf(v);} public long optLong(String k,long d){try{return Long.parseLong(optString(k));}catch(Exception e){return d;}} public int optInt(String k,int d){return (int)optLong(k,d);} public double optDouble(String k,double d){try{return Double.parseDouble(optString(k));}catch(Exception e){return d;}} public JSONObject optJSONObject(String k){return opt(k) instanceof JSONObject?(JSONObject)opt(k):null;} public JSONArray optJSONArray(String k){return opt(k) instanceof JSONArray?(JSONArray)opt(k):null;} }',
 'org/json/JSONArray.java': 'package org.json; import java.util.*; public class JSONArray { final List<Object> values=new ArrayList<>(); static final Map<String,List<Object>> copies=new HashMap<>(); public JSONArray(){} public JSONArray(String text){if(!"[]".equals(text))values.addAll(copies.get(text));} public String toString(){String k=UUID.randomUUID().toString();copies.put(k,new ArrayList<>(values));return k;} public JSONArray put(Object value){values.add(value);return this;} public int length(){return values.size();} public JSONObject optJSONObject(int i){Object v=i<values.size()?values.get(i):null;return v instanceof JSONObject?(JSONObject)v:null;} }',
};
function run(name,args) {
 const program = name+(process.platform==='win32'?'.exe':'');
 const result=spawnSync(javaHome ? join(javaHome,'bin',program) : program,args,{cwd:root,encoding:'utf8',timeout:60_000,maxBuffer:1024*1024});
 if(result.error) throw result.error;
 if(result.stdout) process.stdout.write(result.stdout);
 if(result.stderr) process.stderr.write(result.stderr);
 return result.status;
}
try {
 const classes=join(work,'classes');
 const inputs=Object.entries(stubs).map(([file,text])=>put(file,text));
 inputs.push(put('io/github/lswlc33/zeehowebnext/CouiNotificationIdentityContract.java',fixture));
 assert.equal(run('javac',['-J-Dstdout.encoding=UTF-8','-J-Dstderr.encoding=UTF-8','-encoding','UTF-8','--release','17','-d',classes,...inputs,...['MessageNotifier.java','StatusFeed.java','HistoryClear.java','PendingEvents.java','Alerts.java'].map(file=>join(source,file))]),0,'production compile');
 assert.equal(run('java',['-Dfile.encoding=UTF-8',`-Dtest.filesDir=${work}`,'-cp',classes,'io.github.lswlc33.zeehowebnext.CouiNotificationIdentityContract', ...(monitor ? ['--monitor'] : [])]),0,'notification identity contract');
} finally {
 const owned=relative(prefix,realpathSync(work));
 assert.ok(!isAbsolute(owned)&&/^coui-notification-identity-[\w-]+$/.test(owned));
 rmSync(work,{recursive:true,force:true});
}
