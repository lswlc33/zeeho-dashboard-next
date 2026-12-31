// 离线编译并执行完整生产 Repository / Storage / NamePolicy，替换 Android、网络与无关后台边界。
// 不访问真实账号或车辆，不运行 Gradle；--prepare 输出命令供 PowerShell 原生启动 JDK。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
// 登录验证资源从实际 XML 生成；独立编译不依赖 Gradle 生成的 R，也不替换验证策略。
const authResources = [...['strings_coui_auth_performance.xml', 'strings_coui_repository.xml'].map(name =>
 readFileSync(path.join(root, 'app-shell/webnext/src/main/res/values', name), 'utf8')).join('\n')
 .matchAll(/<string\s+name="([^"]+)"/g)].map(([_, key], index) => `const val ${key}=${1000 + index}`).join(';');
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
const temp = mkdtempSync(path.join(tmpdir(),'coui-account-name-contract-'));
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
 public File getBaseFile(){return file;}
 public void delete(){try{Files.deleteIfExists(file.toPath());Files.deleteIfExists(new File(file+".bak").toPath());}catch(IOException e){throw new RuntimeException(e);}}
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
internal class CouiApi : CouiTransport {
 data class Request(val endpoint:CouiEndpoint,val path:String,val query:Map<String,String>,val token:String,val body:JSONObject?=null,val basicAuth:Boolean=false,val observation:CouiRequestObservation?=null,val sideEffect:Boolean=false,val isCurrent:(()->Boolean)?=null)
 override suspend fun execute(request:Request):CouiReply {
  if(request.isCurrent?.invoke()==false)throw kotlinx.coroutines.CancellationException("HTTP request cancelled")
  return CouiReply(code="OFFLINE")
 }
}
internal object BuildConfig {const val DEBUG=true}
internal object R {object string {const val coui_demo_readonly=1;const val coui_no_data=2;const val coui_control_pending=3;const val coui_control_timeout=4;${authResources}}}
internal object ApiClient {
 const val APP_ID="fixture";const val APP_SECRET="fixture";const val H5_APP_ID="fixture";const val H5_SECRET="fixture"
 fun unlockSecret(vin:String,flag:Int)="fixture"
 class Result {var ok=false;var auth=false;var data:Any?=null;var requestVin=""}
 fun tireSensorType(home:Result,items:Result,vin:String):String?="0"
}
internal class CouiMigrationFailure(val reason:String):Exception(reason)
internal data class CouiMigrationPlan(val accounts:List<CouiAccount>,val active:String,val selectedVin:String)
internal class CouiMigrationReport
internal object CouiFullMigration {
 fun mergeSelection(plan:CouiMigrationPlan,merged:CouiAccountStorage.MigrationMerge)=merged
}
internal object CouiMigrationStore {
 fun recover(c:Context){}
 fun apply(c:Context,p:CouiMigrationPlan,s:CouiAccountStorage.Snapshot,ids:Map<String,String>,storage:CouiAccountStorage)=CouiMigrationReport()
}
internal fun restoreCouiRoutes(c:Context,accounts:List<CouiAccount>)=emptyList<CouiVehicle>()
internal object CouiVehicleStyle {fun clear(c:Context,vin:String){}}
internal object CouiVehicleArtStore {fun clear(c:Context,vin:String,channel3d:Boolean){}}
internal object MonitorIdentity {
 fun <T> barrier(c:Context,action:()->T):T=action()
 fun published(c:Context,s:CouiAccountStorage.Snapshot){AndroidKmpNativeAuth.publish(c,AndroidKmpNativeAuth.rejectedAccountIds(c,s))}
 fun removing(c:Context,id:String){}
}
internal object CouiNativeFeed {fun apply(c:Context,s:CouiState,captured:NativeStore.Session,trips:List<CouiDischargeTrip> = emptyList()){}}
// No retained-account fixture opts into dynamic ride estimation or a history service.
internal object CouiRangeStore {fun read(c:Context,s:NativeStore.Session)=CouiRangePreferences()}
internal object CouiDynamicRideHistory {suspend fun load(c:Context,s:CouiState,n:NativeStore.Session,now:Long,call:suspend (String,Map<String,String>,()->Boolean)->CouiReply):List<CouiDischargeTrip> = error("UNEXPECTED_DYNAMIC_HISTORY")}
internal object NativeStore {
 class Session(val accountId:String="",val token:String="",val uid:String="",val vin:String="",val vehicleAccountId:String="",val vehicleToken:String="",val vehicleUid:String="")
 fun snapshot(c:Context)=Session()
 fun sameVehicle(c:Context,captured:Session):Boolean {val current=vehicleSession(c,captured.vin) ?: return false;return current.accountId==captured.accountId&&current.token==captured.token&&current.uid==captured.uid&&current.vehicleAccountId==captured.vehicleAccountId&&current.vehicleToken==captured.vehicleToken&&current.vehicleUid==captured.vehicleUid}
 private val sessions=java.util.IdentityHashMap<Context,JSONObject>()
 private val updateCounts=java.util.IdentityHashMap<Context,Int>()
 fun updateCount(c:Context):Int=updateCounts[c]?:0
 fun updateSessionV2(c:Context,doc:JSONObject){updateCounts[c]=updateCount(c)+1;sessions[c]=JSONObject(doc.toString())}
 fun session(c:Context):JSONObject=sessions[c]?:JSONObject()
 fun vehicleSession(c:Context,vin:String):Session? {val d=session(c);val rows=d.optJSONArray("vehicles")?:return null;for(i in 0 until rows.length()){val r=rows.getJSONObject(i);if(r.optString("vin")==vin)return Session(d.optString("accountId"),d.optString("token"),d.optString("uid"),vin,r.optString("accountId"),r.optString("token"),r.optString("uid"))};return null}
 fun <T> retentionLocked(c:Context,operation:java.util.concurrent.Callable<T>):T=operation.call()
 fun revokeRemovedAccount(c:Context,id:String){val d=JSONObject(session(c).toString());if(d.optString("accountId")==id)d.put("token","").put("uid","");val rows=d.optJSONArray("vehicles")?:org.json.JSONArray();val kept=org.json.JSONArray();for(i in 0 until rows.length()){val r=rows.getJSONObject(i);if(r.optString("accountId")!=id)kept.put(r)};d.put("vehicles",kept);if(d.optString("vehicleAccountId")==id)d.put("vehicleToken","").put("vehicleUid","");sessions[c]=d}
}
internal object AccountPool {const val KEY="fixture_accounts"}
internal object PanelStore {
 data class ReadState(val available:Boolean,val value:String?)
 private val docs=java.util.IdentityHashMap<Context,MutableMap<String,String>>()
 private val unavailable=java.util.IdentityHashMap<Context,Boolean>()
 private val puts=java.util.IdentityHashMap<Context,Int>()
 fun setAvailable(c:Context,available:Boolean){unavailable[c]=!available}
 fun putCount(c:Context):Int=puts[c]?:0
 fun get(c:Context,key:String):String?=if(unavailable[c]==true)null else docs[c]?.get(key)
 fun readState(c:Context,key:String)=ReadState(unavailable[c]!=true,get(c,key))
 fun put(c:Context,key:String,value:String):Boolean {puts[c]=putCount(c)+1;if(unavailable[c]==true)return false;docs.getOrPut(c){mutableMapOf()}[key]=value;return true}
}
internal object AppLog {class Scope;fun account(c:Context,id:String,label:String,source:String)=Scope();fun event(c:Context,a:String,b:String,d:String,e:String,f:String){}}
internal object CouiNetworkLog {fun request(scope:AppLog.Scope,endpoint:CouiEndpoint)=object:CouiRequestObservation{}}
internal object CouiVehicleSettingPolicy {fun validButtonCode(command:String,n:Int)=n in 0..255}
`);
const runtime = [classes,gson,std,coroutines,annotations,sdk].join(path.delimiter);
const kotlin = ['CouiModels.kt', 'CouiRangePolicy.kt','CouiCredentials.kt','CouiAccountStorage.kt','CouiAccountRetention.kt','AndroidKmpNativeAuth.kt','vehicle/settings/CouiTirePressurePolicy.kt','vehicle/settings/CouiCustomDriveModePolicy.kt','CouiAccountNamePolicy.kt',
 'CouiRepository.kt','CouiVehicleAlerts.kt','CouiRemoteControlPolicy.kt','CouiSoundFrame.kt','CouiAuthVerificationPolicy.kt','CouiEndpoints.kt','CouiMallEndpoints.kt','CouiTransport.kt','CouiStateCommit.kt'].map(file=>path.join(source,file));
kotlin.push(path.join(root,'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomePageModel.kt'));
const commands = [
 {command:javac,args:['-encoding','UTF-8','-cp',[gson,sdk].join(path.delimiter),'-d',classes,...javaSources]},
 {command:java,args:['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,...kotlin,boundaries,path.join(root,'test/CouiAccountNameContract.kt')]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiAccountNameContractKt',path.join(temp,'fixtures')]},
];
if (process.argv[2]==='--prepare') {
 assert.ok(process.argv[3],'Provide command manifest');writeFileSync(process.argv[3],JSON.stringify({temp,commands},null,2));
 console.log('Prepared account name production regression:',process.argv[3]);
} else {
 try {for (const {command,args} of commands) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;if(result.stdout)process.stdout.write(result.stdout);
  if(result.status!==0)throw Error(result.stderr || 'Account name regression failed: '+result.status);
 }} finally {rmSync(temp,{recursive:true,force:true});}
}
