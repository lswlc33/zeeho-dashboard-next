// 专属离线回归：编译实际 Repository / 验证策略 / 名称策略 / 存储；只替换 Android 和网络边界。
// 所有延迟、账号、车辆均为合成值，不运行 Gradle、不联网、不使用真实凭据。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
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
 for (const candidate of version ? [version] : readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for (const hash of readdirSync(path.join(dir,candidate))) {
   const file = path.join(dir,candidate,hash,artifact+'-'+candidate+'.jar'); if (existsSync(file)) return file;
  }
 throw Error('Missing local jar: '+artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const executable = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
const java = executable('java'), javac = executable('javac');
const sdk = process.env.NATIVE_ANDROID_JAR || 'E:/Android/Sdk/platforms/android-37.0/android.jar';
for (const file of [java,javac,sdk]) assert.ok(existsSync(file),'Missing local dependency: '+file);
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const gson = jar('com.google.code.gson','gson');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains','annotations');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-auth-performance-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const javaSources = [];
function put(relative,text) {
 const file = path.join(temp,relative); mkdirSync(path.dirname(file),{recursive:true}); writeFileSync(file,text);
 if (file.endsWith('.java')) javaSources.push(file); return file;
}
for (const [name,text] of Object.entries(jsonStubs)) put(name,text);
put('android/content/Context.java',String.raw`package android.content;
import java.io.File;
public class Context {
 private final File root; public Context(File root){this.root=root;getFilesDir().mkdirs();}
 public Context getApplicationContext(){return this;} public File getFilesDir(){return new File(root,"files");}
 public String getString(int id){return "fixture";}
}
`);
put('android/net/Uri.java',String.raw`package android.net;
import java.net.*;import java.nio.charset.StandardCharsets;
public class Uri {
 public static String decode(String text){return URLDecoder.decode(text,StandardCharsets.UTF_8);}
 public static String encode(String text){return URLEncoder.encode(text,StandardCharsets.UTF_8).replace("+","%20");}
}
`);
put('android/system/Os.java','package android.system; public class Os {public static void chmod(String p,int m){}}');
put('android/util/AtomicFile.java',String.raw`package android.util;
import java.io.*;import java.nio.file.*;
public class AtomicFile {
 private final File file; public AtomicFile(File file){this.file=file;}
 public FileInputStream openRead()throws IOException{return new FileInputStream(file);}
 public FileOutputStream startWrite()throws IOException{file.getParentFile().mkdirs();return new FileOutputStream(file+".new");}
 public void finishWrite(FileOutputStream out){try{out.close();Files.move(new File(file+".new").toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING);}catch(IOException e){throw new RuntimeException(e);}}
 public void failWrite(FileOutputStream out){try{out.close();Files.deleteIfExists(new File(file+".new").toPath());}catch(IOException e){throw new RuntimeException(e);}}
}
`);
put(pkg+'/AccountBackupCodec.java',readFileSync(path.join(source,'AccountBackupCodec.java'),'utf8'));
const boundaries = put('AccountNameBoundaries.kt',String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import org.json.JSONObject
internal object BuildConfig {const val DEBUG=true}
internal object R {object string {const val coui_repository_vehicle_list_unavailable=9001;const val coui_repository_vehicle_write_paused=9002;const val coui_demo_readonly=1;const val coui_no_data=2;
 const val cauth_cancelled=3;const val cauth_already_running=4;const val cauth_timeout=5
 const val cauth_expired=6;const val cauth_vehicle_failed=7;const val cauth_identity_failed=8;const val cauth_identity_mismatch=9
 const val coui_control_pending=10;const val coui_control_timeout=11
}}
internal object ApiClient {
 const val APP_ID="fixture";const val APP_SECRET="fixture";const val H5_APP_ID="fixture";const val H5_SECRET="fixture"
 fun unlockSecret(vin:String,flag:Int)="fixture"
 class Result {var ok=false;var auth=false;var data:Any?=null;var requestVin=""}
 fun tireSensorType(home:Result,items:Result,vin:String):String?="0"
}
internal class CouiMigrationFailure(val reason:String):Exception(reason)
internal data class CouiMigrationPlan(val accounts:List<CouiAccount>,val active:String,val selectedVin:String)
internal class CouiMigrationReport
// Migration execution is outside this auth/remote-control fixture boundary.
internal object CouiFullMigration {
 fun mergeSelection(plan:CouiMigrationPlan,merged:CouiAccountStorage.MigrationMerge):CouiAccountStorage.MigrationMerge =
  throw UnsupportedOperationException("Migration selection is outside the auth/remote-control fixture")
}
internal object CouiMigrationStore {
 fun recover(c:Context){}
 fun apply(c:Context,p:CouiMigrationPlan,s:CouiAccountStorage.Snapshot,ids:Map<String,String>,storage:CouiAccountStorage)=CouiMigrationReport()
}
internal fun restoreCouiRoutes(c:Context,accounts:List<CouiAccount>)=emptyList<CouiVehicle>()
internal object CouiVehicleStyle {fun clear(c:Context,vin:String){}}
internal object CouiVehicleArtStore {fun clear(c:Context,vin:String,channel3d:Boolean){}}
internal object CouiNativeFeed {fun apply(c:Context,s:CouiState,captured:NativeStore.Session){}}
internal object NativeStore {
 class Session(val accountId:String="",val token:String="",val uid:String="",val vin:String="",val vehicleAccountId:String="",val vehicleToken:String="",val vehicleUid:String="")
 private val docs=java.util.IdentityHashMap<Context,JSONObject>()
 fun snapshot(c:Context)=Session()
 fun updateSessionV2(c:Context,doc:JSONObject){docs[c]=JSONObject(doc.toString())}
 fun vehicleSession(c:Context,vin:String):Session? {val d=docs[c]?:return null;val rows=d.optJSONArray("vehicles")?:return null;for(i in 0 until rows.length()){val r=rows.getJSONObject(i);if(r.optString("vin")==vin)return Session(d.optString("accountId"),d.optString("token"),d.optString("uid"),vin,r.optString("accountId"),r.optString("token"),r.optString("uid"))};return null}
 fun <T> retentionLocked(c:Context,operation:java.util.concurrent.Callable<T>):T=operation.call()
 fun revokeRemovedAccount(c:Context,id:String){docs.remove(c)}
}
internal object AccountPool {const val KEY="fixture_accounts"}
internal object PanelStore {
 data class ReadState(val available:Boolean,val value:String?)
 fun readState(c:Context,key:String)=ReadState(true,get(c,key))
 private val docs=java.util.IdentityHashMap<Context,MutableMap<String,String>>()
 fun get(c:Context,key:String):String?=docs[c]?.get(key)
 fun put(c:Context,key:String,value:String):Boolean {docs.getOrPut(c){mutableMapOf()}[key]=value;return true}
}
// Recording boundary only: actual CouiNetworkLog adapter and Repository run below.
// Production journal lifecycle/redaction is tested separately with real AppLog.java.
internal object AppLog {
 data class Scope(val accountId:String,val source:String)
 class NetworkRequest(val scope:Scope,val api:String,val method:String,val path:String="") {
  val events=java.util.concurrent.CopyOnWriteArrayList<String>()
  @Volatile var disposition="pending"
  fun executing(){events+="executing"};fun sent(){events+="io_started"};fun headers(status:Int){events+="http:"+status}
  fun complete(code:String,ok:Boolean,unknown:Boolean){events+="complete:"+code+":"+ok+":"+unknown}
  fun failed(reason:String){events+="failed:"+reason};fun cancelled(){events+="cancelled"};fun timeout(){events+="timeout"};fun rejected(){events+="rejected"}
  fun adopted(){disposition="adopted";events+="adopted"};fun discarded(){disposition="discarded";events+="discarded"}
  fun detailHeaders(headers:Map<String,String>){if(headers.isNotEmpty())events+="headers:"+headers.size};fun detailBody(body:Any?){if(body!=null)events+="body"};fun detailResponse(body:Any?){if(body!=null)events+="response"}
 }
 val network=java.util.concurrent.CopyOnWriteArrayList<NetworkRequest>()
 fun account(c:Context,id:String,label:String,source:String)=Scope(id,source)
 fun application(c:Context?,source:String)=Scope("",source)
 fun startNetwork(scope:Scope,api:String,method:String,path:String="")=NetworkRequest(scope,api,method,path).also{network+=it}
 fun event(c:Context,a:String,b:String,d:String,e:String,f:String){}
}
// Background monitoring is outside this foreground repository/transport fixture.
internal object MonitorIdentity {
 fun barrier(c:Context,block:()->Unit) { synchronized(this) { block() } }
 fun removing(c:Context,id:String) {}
 fun published(c:Context,snapshot:CouiAccountStorage.Snapshot) {}
}
internal object CouiVehicleSettingPolicy {fun validButtonCode(command:String,n:Int)=n in 0..255}
`);
const runtime = [classes,gson,std,coroutines,annotations,sdk].join(path.delimiter);
const kotlin = ['CouiModels.kt', 'CouiRangePolicy.kt','CouiCredentials.kt','CouiAccountStorage.kt','CouiAccountRetention.kt','CouiAccountNamePolicy.kt','CouiNetworkLog.kt','vehicle/settings/CouiTirePressurePolicy.kt',
 'CouiRepository.kt','CouiVehicleAlerts.kt','CouiApi.kt','CouiAuthVerificationPolicy.kt','CouiEndpoints.kt','CouiMallEndpoints.kt','CouiTransport.kt','CouiStateCommit.kt',
 'CouiRemoteControlPolicy.kt','CouiSoundFrame.kt'].map(file=>path.join(source,file));
const commands = [
 {command:javac,args:['-encoding','UTF-8','-cp',[gson,sdk].join(path.delimiter),'-d',classes,...javaSources]},
 {command:java,args:['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,...kotlin,boundaries,path.join(root,'test/CouiAuthPerformanceContract.kt')]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiAuthPerformanceContractKt',path.join(temp,'fixtures')]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiRequestStabilityContractKt',path.join(temp,'stability')]},
];
commands[1].args.push(path.join(root,'test/CouiRequestStabilityContract.kt'));
if (process.argv[2]==='--prepare') {
 assert.ok(process.argv[3],'Provide command manifest');writeFileSync(process.argv[3],JSON.stringify({temp,commands},null,2));
 console.log('Prepared auth performance production regression:',process.argv[3]);
} else {
 try {for (const {command,args} of commands) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;if(result.stdout)process.stdout.write(result.stdout);
  if(result.status!==0)throw Error(result.stderr || 'Auth performance regression failed: '+result.status);
 }} finally {rmSync(temp,{recursive:true,force:true});}
}