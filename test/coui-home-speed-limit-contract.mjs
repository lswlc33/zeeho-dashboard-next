// 直接编译生产 Repository、身份与存储路径；仅替换 Android、网络及无关后台边界。
// 不重跑三击纯策略，也不代替设备 UI 验证；所有身份、凭据及 VIN 均为合成值。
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
// 确认调用来自生产弹层按钮；不执行 Compose，也不重复三击判定策略。
const homeSource = readFileSync(path.join(source, 'CouiHomePage.kt'), 'utf8');
const sheetStart = homeSource.indexOf('show = speedLimitRequest != null');
const nextSheet = homeSource.indexOf('CouiBottomSheet(', sheetStart + 1);
assert.ok(sheetStart >= 0 && nextSheet > sheetStart, '缺少生产限速确认弹层');
const sheet = homeSource.slice(sheetStart, nextSheet);
const clickAt = sheet.indexOf('onClick = {');
assert.ok(clickAt > 0, '缺少显式确认按钮');
assert.doesNotMatch(sheet.slice(0, clickAt), /repository\.(?:saveSetting|call|control)\s*\(/,
 '弹层构建及取消路径不得发出生产请求');
assert.match(sheet.slice(clickAt), /repository\.saveSetting\("71",\s*"1"\)\s*\{\s*homeIdentity\(repository\.state\.value\)\s*==\s*captured\s*\}/,
 '确认按钮必须绑定捕获身份并且只启用 71/1');
assert.equal((sheet.match(/repository\.saveSetting\s*\(/g) || []).length, 1,
 '一次确认不得额外设置 69 或实际速度值');
// 使用生产首页身份捕获函数原文，避免测试自行实现一份较弱的身份比较。
const homeIdentity = homeSource.match(/private fun homeIdentity\(state: CouiState\): List<String> \{[\s\S]*?\n\}/)?.[0];
assert.ok(homeIdentity, '缺少生产首页身份函数');
console.log('PASS home speed limit: 6 production confirmation/identity source checks');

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
const temp = mkdtempSync(path.join(tmpdir(),'coui-home-speed-limit-contract-'));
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
const boundaries = put('HomeSpeedLimitBoundaries.kt',String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import org.json.JSONObject
internal class CouiApi : CouiTransport {
 data class Request(val endpoint:CouiEndpoint,val path:String,val query:Map<String,String>,val token:String,val body:JSONObject?=null,val basicAuth:Boolean=false,val observation:CouiRequestObservation?=null,val sideEffect:Boolean=false,val isCurrent:(()->Boolean)?=null)
 override suspend fun execute(request:Request):CouiReply {
  if(request.isCurrent?.invoke()==false)throw kotlinx.coroutines.CancellationException("HTTP request cancelled")
  error("真实网络被禁用：必须注入离线 CouiTransport")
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
// Background monitoring is outside this foreground repository fixture.
internal object MonitorIdentity {
 fun barrier(c:Context,action:()->Unit)=synchronized(this){action()}
 fun published(c:Context,s:CouiAccountStorage.Snapshot){}
 fun removing(c:Context,id:String){}
}
internal object CouiNativeFeed {fun apply(c:Context,s:CouiState,captured:NativeStore.Session){}}
internal object NativeStore {
 class Session(val accountId:String="",val token:String="",val uid:String="",val vin:String="",val vehicleAccountId:String="",val vehicleToken:String="",val vehicleUid:String="")
 private val sessions=java.util.IdentityHashMap<Context,JSONObject>()
 private fun document(c:Context)=sessions[c]?:JSONObject()
 fun updateSessionV2(c:Context,doc:JSONObject){sessions[c]=JSONObject(doc.toString())}
 fun snapshot(c:Context):Session {val d=document(c);return Session(d.optString("accountId"),d.optString("token"),d.optString("uid"),d.optString("vin"),d.optString("vehicleAccountId"),d.optString("vehicleToken"),d.optString("vehicleUid"))}
 fun vehicleSession(c:Context,vin:String):Session? {
  val d=document(c);val rows=d.optJSONArray("vehicles")?:return null
  for(i in 0 until rows.length()){val r=rows.getJSONObject(i)
   if(r.optString("vin")==vin && CouiAccountRetention.vehicleAllowed(c,r.optString("accountId"),r.optString("token"),r.optString("uid"),vin))
    return Session(d.optString("accountId"),d.optString("token"),d.optString("uid"),vin,r.optString("accountId"),r.optString("token"),r.optString("uid"))
  };return null
 }
 // No native history queues run in this fixture; execute the retention operation synchronously.
 fun <T> retentionLocked(c:Context,operation:java.util.concurrent.Callable<T>):T=operation.call()
 fun revokeRemovedAccount(c:Context,id:String){
  val d=JSONObject(document(c).toString());val selected=d.optString("accountId")==id
  if(selected)d.put("accountId","coui_empty").put("token","").put("uid","")
  val rows=d.optJSONArray("vehicles")?:org.json.JSONArray();val kept=org.json.JSONArray()
  for(i in 0 until rows.length()){val r=rows.getJSONObject(i);if(r.optString("accountId")!=id)kept.put(r)}
  d.put("vehicles",kept)
  if(selected || d.optString("vehicleAccountId")==id)d.put("vin","").put("vehicleAccountId","").put("vehicleToken","").put("vehicleUid","")
  sessions[c]=d
 }
}
internal object AccountPool {const val KEY="fixture_accounts"}
internal object PanelStore {
 data class ReadState(val available:Boolean,val value:String?)
 fun readState(c:Context,key:String)=ReadState(true,get(c,key))
 private val docs=java.util.IdentityHashMap<Context,MutableMap<String,String>>()
 fun get(c:Context,key:String):String?=docs[c]?.get(key)
 fun put(c:Context,key:String,value:String):Boolean {docs.getOrPut(c){mutableMapOf()}[key]=value;return true}
}
internal object AppLog {class Scope;fun account(c:Context,id:String,label:String,source:String)=Scope();fun event(c:Context,a:String,b:String,d:String,e:String,f:String){}}
internal object CouiNetworkLog {fun request(scope:AppLog.Scope,endpoint:CouiEndpoint)=object:CouiRequestObservation{}}
internal object CouiVehicleSettingPolicy {fun validButtonCode(command:String,n:Int)=n in 0..255}
`);
const capturedIdentity = put('HomeSpeedLimitCapturedIdentity.kt', 'package io.github.lswlc33.zeehowebnext\n\n' + homeIdentity.replace('private fun homeIdentity', 'internal fun speedLimitCapturedIdentity'));
const runtime = [classes,gson,std,coroutines,annotations,sdk].join(path.delimiter);
const kotlin = ['CouiModels.kt', 'CouiRangePolicy.kt','CouiCredentials.kt','CouiAccountStorage.kt','CouiAccountRetention.kt','CouiAccountNamePolicy.kt',
 'CouiRepository.kt','CouiVehicleAlerts.kt','vehicle/settings/CouiTirePressurePolicy.kt','CouiRemoteControlPolicy.kt','CouiSoundFrame.kt','CouiAuthVerificationPolicy.kt','CouiEndpoints.kt','CouiMallEndpoints.kt','CouiTransport.kt','CouiStateCommit.kt'].map(file=>path.join(source,file));
const commands = [
 {command:javac,args:['-encoding','UTF-8','-cp',[gson,sdk].join(path.delimiter),'-d',classes,...javaSources]},
 {command:java,args:['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,...kotlin,boundaries,capturedIdentity,path.join(root,'test/CouiHomeSpeedLimitContract.kt')]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiHomeSpeedLimitContractKt',path.join(temp,'fixtures')]},
];
if (process.argv[2]==='--prepare') {
 assert.ok(process.argv[3],'Provide command manifest');writeFileSync(process.argv[3],JSON.stringify({temp,commands},null,2));
 console.log('Prepared home speed limit production regression:',process.argv[3]);
} else {
 try {for (const {command,args} of commands) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;if(result.stdout)process.stdout.write(result.stdout);
  if(result.status!==0)throw Error(result.stderr || 'Home speed limit regression failed: '+result.status);
 }} finally {rmSync(temp,{recursive:true,force:true});}
}
