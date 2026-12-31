// 用本机已有 JDK/Kotlin/Gson 离线执行；无 Gradle、网络、ADB 或真实账号。
// Kotlin 账号存储/迁移事务不改写；Java 账本执行生产 migration 方法，Android/JSON 为测试边界。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const pkg = 'io/github/lswlc33/zeehowebnext';
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const v of (version ? [version] : readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))) {
    for (const hash of readdirSync(path.join(dir,v))) for (const file of readdirSync(path.join(dir,v,hash)))
      if (file === artifact + '-' + v + '.jar') return path.join(dir,v,hash,file);
  }
  throw Error('Missing cached jar: ' + artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const executableSuffix = process.platform === 'win32' ? '.exe' : '';
const java = path.join(javaHome,'bin/java'+executableSuffix), javac = path.join(javaHome,'bin/javac'+executableSuffix);
const sdk = process.env.NATIVE_ANDROID_JAR || 'E:/Android/Sdk/platforms/android-37.0/android.jar';
for (const file of [java,javac,sdk]) assert.ok(existsSync(file),'Missing local dependency: '+file);
const gson = jar('com.google.code.gson','gson');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'),
 jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm'), jar('org.jetbrains','annotations')];
const separator = path.delimiter;
const temp = mkdtempSync(path.join(tmpdir(),'coui-migration-contract-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const sources = [];
const commandManifest = process.argv[2] === '--prepare' ? process.argv[3] : null;
const deferredCommands = [];
function put(relative, text) {
 const full = path.join(temp,relative);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text); sources.push(full);return full;
}
function run(command,args) {
 if (commandManifest) { deferredCommands.push({command,args}); return; }
 const result=spawnSync(command,args,{encoding:'utf8',maxBuffer:4*1024*1024,timeout:120000});
 if(result.error) throw result.error;
 if(result.stdout) process.stdout.write(result.stdout);
 if(result.status!==0) throw Error(result.stderr || ('Command failed with status '+result.status));
}
// 扫描字符串、注释和字符常量后抽取原方法，避免用测试重写实际算法。
function method(text, signature) {
 const start=text.indexOf(signature);assert.ok(start>=0,signature);
 let begin=text.indexOf('{',start), depth=0, mode='';
 for(let i=begin;i<text.length;i++) {
  const c=text[i],n=text[i+1];
  if(mode==='line'){if(c==='\n')mode='';continue;}
  if(mode==='block'){if(c==='*'&&n==='/'){mode='';i++;}continue;}
  if(mode==='"'||mode==="'"){if(c==='\\'){i++;continue;}if(c===mode)mode='';continue;}
  if(c==='/'&&n==='/'){mode='line';i++;continue;}
  if(c==='/'&&n==='*'){mode='block';i++;continue;}
  if(c==='"'||c==="'"){mode=c;continue;}
  if(c==='{')depth++;
  if(c==='}'&&--depth===0)return text.slice(start,i+1);
 }
 throw Error('Unclosed production method: '+signature);
}
try {
 for(const [name,text] of Object.entries(jsonStubs)) put(name,text);
 put('android/content/SharedPreferences.java',String.raw`package android.content;
import java.util.*;
public interface SharedPreferences {
 Map<String,?> getAll(); boolean contains(String key); String getString(String key,String fallback); long getLong(String key,long fallback); boolean getBoolean(String key,boolean fallback);
 Editor edit();
 interface Editor { Editor putStringSet(String k,java.util.Set<String> v); Editor putString(String k,String v); Editor putBoolean(String k,boolean v); Editor putInt(String k,int v); Editor putLong(String k,long v); Editor putFloat(String k,float v); Editor remove(String k); boolean commit(); void apply(); }
}
`);
 put('android/content/Context.java',String.raw`package android.content;
import java.io.*;import java.util.*;
public class Context {
 public static final int MODE_PRIVATE=0;
 private final File root; private final Map<String,Prefs> values=new HashMap<>();
 public Context(File root){this.root=root;getFilesDir().mkdirs();getNoBackupFilesDir().mkdirs();getCacheDir().mkdirs();}
 public Context getApplicationContext(){return this;}
 public File getFilesDir(){return new File(root,"files");} public File getNoBackupFilesDir(){return new File(root,"no_backup");} public File getCacheDir(){return new File(root,"cache");}
 public SharedPreferences getSharedPreferences(String name,int flags){return values.computeIfAbsent(name,k->new Prefs());}
 public android.content.pm.PackageManager getPackageManager(){throw new UnsupportedOperationException();}
 public ContentResolver getContentResolver(){throw new UnsupportedOperationException();}
 public void failPreferenceCommit(String name){((Prefs)getSharedPreferences(name,0)).failNext=true;}
 public int preferenceCommits(){return values.values().stream().mapToInt(p->p.commits).sum();}
 static final class Prefs implements SharedPreferences {
  Map<String,Object> values=new LinkedHashMap<>();int commits;boolean failNext;
  public Map<String,?> getAll(){return new LinkedHashMap<>(values);} public boolean contains(String k){return values.containsKey(k);}
  public String getString(String k,String d){Object v=values.get(k);return v instanceof String?(String)v:d;}
  public long getLong(String k,long d){Object v=values.get(k);return v instanceof Long?(Long)v:d;}
  public boolean getBoolean(String k,boolean d){Object v=values.get(k);return v instanceof Boolean?(Boolean)v:d;}
  public Editor edit(){return new Editor(){Map<String,Object> next=new LinkedHashMap<>(values);
   public Editor putStringSet(String k,java.util.Set<String> v){next.put(k,v);return this;}public Editor putString(String k,String v){next.put(k,v);return this;}public Editor putBoolean(String k,boolean v){next.put(k,v);return this;}
   public Editor putInt(String k,int v){next.put(k,v);return this;}public Editor putLong(String k,long v){next.put(k,v);return this;}public Editor putFloat(String k,float v){next.put(k,v);return this;}
   public Editor remove(String k){next.remove(k);return this;}public boolean commit(){values=next;commits++;boolean fail=failNext;failNext=false;return !fail;}
   // apply publishes memory immediately; commits/failNext model explicit synchronous migration commits only.
   public void apply(){values=next;}
  };}
 }
}
`);
 put('android/system/Os.java','package android.system; public class Os { public static void chmod(String path,int mode){} }');
 put('android/util/AtomicFile.java',String.raw`package android.util;
import java.io.*;import java.nio.file.*;
public class AtomicFile {
 public static String failStartName="",failStartAfterName=""; public static int failedStarts; public static Runnable failureObserver;
 private final File file;public AtomicFile(File file){this.file=file;}
 public File getBaseFile(){return file;}
 public void delete(){try{Files.deleteIfExists(file.toPath());Files.deleteIfExists(new File(file+".bak").toPath());}catch(IOException e){throw new RuntimeException(e);}}
 public FileInputStream openRead()throws IOException{return new FileInputStream(file);}
 public FileOutputStream startWrite()throws IOException{
  if(file.getName().equals(failStartName)){failStartName=failStartAfterName;failStartAfterName="";failedStarts++;if(failureObserver!=null)failureObserver.run();throw new IOException("SYNTHETIC_ATOMIC_START_FAILURE");}
  file.getParentFile().mkdirs();return new FileOutputStream(file+".new");
 }
 public void finishWrite(FileOutputStream out){try{out.close();Files.move(new File(file+".new").toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);}catch(IOException e){throw new RuntimeException(e);}}
 public void failWrite(FileOutputStream out){try{out.close();Files.deleteIfExists(new File(file+".new").toPath());}catch(IOException e){throw new RuntimeException(e);}}
}
`);
 put(pkg+'/PanelStore.java',String.raw`package io.github.lswlc33.zeehowebnext;
import android.content.Context;import java.util.*;import org.json.*;
public class PanelStore {
 public static int commits; public static boolean failNext;
 private static final Map<Context,Map<String,String>> values=new IdentityHashMap<>();
 public static String get(Context c,String key){return values.computeIfAbsent(c,k->new LinkedHashMap<>()).get(key);}
 public static class ReadState { public final boolean available=true; public final String value; ReadState(String v){value=v;} }
 public static ReadState readState(Context c,String key){return new ReadState(get(c,key));}
 public static boolean commit(Context c,String text){commits++;if(failNext){failNext=false;return false;}
  Map<String,String> data=values.computeIfAbsent(c,k->new LinkedHashMap<>());JSONObject t=new JSONObject(text);JSONObject p=t.getJSONObject("puts");
  for(Iterator<String> i=p.keys();i.hasNext();){String k=i.next();data.put(k,p.getString(k));}
  JSONArray removes=t.getJSONArray("removes");for(int i=0;i<removes.length();i++)data.remove(removes.getString(i));return true;}
}
`);
 put(pkg+'/RideStore.java','package io.github.lswlc33.zeehowebnext; public class RideStore { public static <T>T migrationLocked(java.util.concurrent.Callable<T> c)throws Exception{return c.call();} }');
  put(pkg+'/AccountPool.java','package io.github.lswlc33.zeehowebnext; public class AccountPool { public static final String KEY="zeeho.accounts.v1"; }');
 put(pkg+'/BatteryHistory.java',String.raw`package io.github.lswlc33.zeehowebnext;
import java.io.*;import java.nio.file.*;import java.util.concurrent.*;
public class BatteryHistory {
 public static <T>T migrationLocked(Callable<T> operation)throws Exception{return operation.call();}
 public static int prepareMigration(File source,File current,File output)throws Exception{Files.copy(source.toPath(),output.toPath());return 1;}
}
`);
 put(pkg+'/BatteryReading.java','package io.github.lswlc33.zeehowebnext; class BatteryReading { static double number(Object v){return v instanceof Number?((Number)v).doubleValue():Double.NaN;} static boolean complete(int soc,double v,double a){return soc>=0&&soc<=100&&Double.isFinite(v)&&Double.isFinite(a);} }');
 put(pkg+'/ApiClient.java', 'package io.github.lswlc33.zeehowebnext; public class ApiClient { public static final String APP_ID="fixture-app",APP_SECRET="fixture-app-secret",H5_APP_ID="fixture-h5",H5_SECRET="fixture-h5-secret"; public static String unlockSecret(String vin,int flag){return "fixture";} }');
 put(pkg+'/AccountBackupCodec.java',readFileSync(path.join(source,'AccountBackupCodec.java'),'utf8'));
  put(pkg+'/FullMigrationArchive.java',readFileSync(path.join(source,'FullMigrationArchive.java'),'utf8'));
 // NativeStore remains the offline UI boundary; canonical grants/barriers execute real MonitorIdentity below.
 put(pkg+'/AppState.java',readFileSync(path.join(source,'AppState.java'),'utf8'));
 put(pkg+'/NativeStore.java',String.raw`package io.github.lswlc33.zeehowebnext;
public class NativeStore {
 public static final Object LOCK=new Object();
 static class Session {
  public String accountId,token,uid,vin,name,vehicleAccountId,vehicleToken,vehicleUid; public long epoch,vehicleEpoch;
  Session(String a,String b,String c,String d,String e,String f,String g,String h,long i,long j){
   accountId=a;token=b;uid=c;vin=d;name=e;vehicleAccountId=f;vehicleToken=g;vehicleUid=h;epoch=i;vehicleEpoch=j;
  }
  public boolean vehicleReady(){return vin!=null&&!vin.isEmpty()&&vehicleToken!=null&&!vehicleToken.isEmpty()&&vehicleUid!=null&&!vehicleUid.isEmpty();}
 }
 private static final java.util.Map<android.content.Context,Session> sessions=new java.util.IdentityHashMap<>();
 public static void setVehicleSession(android.content.Context c,Session s){sessions.put(c,s);}
 public static Session vehicleSession(android.content.Context c,String vin){return sessions.get(c);}
 // No desktop widget is registered by these migration fixtures.
 public static int[] widgetIds(android.content.Context c){return new int[0];}
 public static String widgetEffectiveVin(android.content.Context c,int id){return "";}
 public static Session snapshot(android.content.Context c){return sessions.getOrDefault(c,new Session("","","","","","","","",0,0));}
 public static boolean backgroundEnabled(android.content.Context c){return c.getSharedPreferences("webnext_native",0).getBoolean("background",true);}
 // No foreground UI receipt is published by this migration-only harness.
 public static Session receiptSnapshot(){return null;}
}
`);
  put(pkg+'/InductiveVehicle.java','package io.github.lswlc33.zeehowebnext; public class InductiveVehicle { static void restore(org.json.JSONObject r,String a,String b,String c){} }');
  put(pkg+'/InductiveVault.java','package io.github.lswlc33.zeehowebnext; public class InductiveVault { static String prepareMigration(android.content.Context c,NativeStore.Session s,org.json.JSONObject r,java.io.File f) throws Exception { java.nio.file.Files.writeString(f.toPath(),"synthetic-resealed-vault");return "inductive-"+"b".repeat(64)+".vault"; } }');
 const charge=readFileSync(path.join(source,'ChargeLog.java'),'utf8');
 const methods=['static <T> T migrationLocked(', 'static String migrationName(', 'static JSONObject migrationFloor(', 'static int prepareMigration(',
 'private static long readFloor(', 'private static long readClearAllFloor(', 'private static long readFloorRevision(',
 'private static boolean validLedger(', 'private static boolean validSegment(', 'private static boolean validPoint('].map(sig=>method(charge,sig));
 put(pkg+'/ChargeLog.java','package io.github.lswlc33.zeehowebnext;\nimport java.io.*;import java.nio.file.*;import java.nio.charset.*;import java.security.*;import java.util.*;import org.json.*;\npublic class ChargeLog { private static final Object HISTORY_IO=new Object();private static final String FLOOR_FILE="floor.json";private static final int VERSION=3,V2_VERSION=2,MAX_POINTS=600;private static final long MAX_HISTORY_BYTES=2*1024*1024;\n'+methods.join('\n')+String.raw`
 private static JSONObject readLedger(File f,boolean persist){if(!f.exists())return new JSONObject();try{JSONObject j=new JSONObject(Files.readString(f.toPath()));return validLedger(j)?j:null;}catch(Exception e){return null;}}
}
`);
 run(javac,['-encoding','UTF-8','-cp',[gson,sdk].join(separator),'-d',classes,...sources]);
 const kotlin=['CouiModels.kt', 'CouiRangePolicy.kt','CouiCredentials.kt','CouiAccountStorage.kt','CouiAccountRetention.kt','AndroidKmpNativeAuth.kt','MonitorIdentity.kt','CouiMigrationStore.kt','CouiFullMigration.kt'].map(name=>path.join(source,name));
 run(java,['-cp',compiler.join(separator),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',[classes,gson,sdk,std].join(separator),'-d',classes,...kotlin,path.join(root,'test/CouiMigrationContract.kt')]);
 run(java,['-cp',[classes,gson,std].join(separator),'io.github.lswlc33.zeehowebnext.CouiMigrationContractKt',path.join(temp,'fixtures')]);
} finally {
 if (commandManifest) writeFileSync(commandManifest,JSON.stringify({temp,commands:deferredCommands}));
 else rmSync(temp,{recursive:true,force:true});
}
