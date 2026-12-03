// 离线执行完整生产 Publish；仅 HTTPS/图片边界替换为可控夹具，不连接真实网络、不启动 Gradle。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(folder,candidate))) {
      const file = path.join(folder,candidate,hash,artifact+'-'+candidate+'.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: '+artifact);
}
const executable = name => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME,'bin',name+(process.platform === 'win32'?'.exe':'')) : name;
const java = executable('java');
const javac = executable('javac');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const gson = jar('com.google.code.gson','gson');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-publish-cancellation-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (file,text) => { const target=path.join(temp,file);mkdirSync(path.dirname(target),{recursive:true});writeFileSync(target,text);return target; };
const javaFiles = Object.entries(jsonStubs).map(([file,text])=>put(file,file.endsWith("JSONObject.java") ? text.replace("public Object opt(String key)", 'public Object get(String key) { if(!has(key)) throw new IllegalStateException("missing"); return opt(key); } public Object opt(String key)') : text));
javaFiles.push(put('androidx/annotation/WorkerThread.java','package androidx.annotation; public @interface WorkerThread {}'));

const src = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
javaFiles.push(put('android/content/Context.java', 'package android.content; public class Context { public <T> T getSystemService(Class<T> c){return null;} }'));
const android='/opt/android-sdk/platforms/android-37.0/android.jar';
const original=readFileSync(path.join(src,'CouiWallpaperTransfer.kt'),'utf8');
// Compile the complete production controller; Compose rendering below it is outside this lifecycle regression.
const body=original.slice(original.indexOf('internal class WallpaperTransferInput'),original.indexOf('\n@Composable'));
const imports=original.slice(0,original.indexOf('internal class WallpaperTransferInput')).split('\n').filter(l=>!l.startsWith('import ')|| /^import (kotlinx|org.json|java\.|android.content\.|android.os\.|androidx.compose.runtime.(getValue|setValue|mutableStateOf|mutableIntStateOf)$)/.test(l)).join('\n');
const controller=put('CouiWallpaperTransfer.kt',imports+body);
const stubs=put('TransferBoundaries.kt',String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
internal class WallpaperIdentity(val vin:String="SYNTHETIC-VIN") { val session=Session(); class Session { val vehicleEpoch=1L } }
internal object R { object string { const val cwt_prepare_first=1 } }
internal object WallpaperActivity { class Spec { val wifiAddress="SYNTHETIC-WIFI"; val carIp="192.168.0.1"; val profile:Profile?=Profile(); companion object { fun parse(s:String)=Spec() } }; class Profile { val ssid="SYNTHETIC"; val password="SYNTHETIC" } }
internal object CouiWallpaperReceipt { fun verified(c:Context,s:WallpaperIdentity.Session,id:String):Any?=null; fun consume(r:Any,s:WallpaperIdentity.Session,id:String)=false }
internal class WallpaperTransferJobs(c:Context,h:NativeHost) {
 interface NativeHost { fun current():Boolean; fun foreground():Boolean; fun allowAuto():Boolean; fun openWifiSettings():Boolean = true }
 fun begin(a:String?,v:String,e:Long,s:String)="synthetic-ticket"
 fun cancel(a:String?,t:String) {}
 fun poll(a:String?,t:String)="{\"ticket\":\"synthetic-ticket\",\"status\":\"ready\"}"
 fun action(a:String?,t:String,s:String,m:Boolean)="{\"accepted\":true}"
 fun prepareNative(t:String,s:String,m:String?,p:String?)="{\"accepted\":true}"
 fun resumed(){}; fun close(){}
}
`);
const state=put('ComposeState.kt',String.raw`package androidx.compose.runtime
import kotlin.reflect.KProperty
class State<T>(var value:T)
fun <T> mutableStateOf(v:T)=State(v)
fun mutableIntStateOf(v:Int)=State(v)
operator fun <T> State<T>.getValue(o:Any?,p:KProperty<*>)=value
operator fun <T> State<T>.setValue(o:Any?,p:KProperty<*>,v:T){value=v}
`);
function run(exe,args) { const result=spawnSync(exe,args,{encoding:'utf8',timeout:60000,maxBuffer:3*1024*1024});if(result.stdout)process.stdout.write(result.stdout);assert.equal(result.status,0,result.stderr); }
try {
 run(javac,['-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles]);
 const runtime=[classes,std,annotations,coroutines,gson,android].join(path.delimiter);
 run(java,['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',runtime,'-d',classes,controller,stubs,state,path.join(root,'test/CouiWallpaperTransferLifecycleContract.kt')]);
 run(java,['-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiWallpaperTransferLifecycleContractKt']);
} finally { assert.equal(path.dirname(path.resolve(temp)),path.resolve(tmpdir())); rmSync(temp,{recursive:true,force:true}); }
