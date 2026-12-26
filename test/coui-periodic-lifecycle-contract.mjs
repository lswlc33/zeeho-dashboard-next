// 真实生产轮询与外设会话桥接；只替换 Compose 调度、Lifecycle、Android Context 和无线边界。
import assert from 'node:assert/strict';
import { existsSync,readdirSync,mkdtempSync,mkdirSync,writeFileSync,readFileSync,rmSync } from 'node:fs';
import { homedir,tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import boundaries from './coui-nearby-auto-boundaries.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,artifact,version) {
 const dir=path.join(cache,group,artifact);
 for(const candidate of version?[version]:readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(dir,candidate))) {
   const file=path.join(dir,candidate,hash,`${artifact}-${candidate}.jar`);if(existsSync(file))return file;
  }
 throw Error('缺少本机缓存：'+artifact);
}
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const java=process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const temp=mkdtempSync(path.join(tmpdir(),'coui-periodic-'));const classes=path.join(temp,'classes');mkdirSync(classes);
function put(name,text){const p=path.join(temp,name);writeFileSync(p,text);return p;}
const stubs=[
 put('ComposeBoundary.kt',boundaries['ComposeBoundary.kt']),
 put('LifecycleBoundary.kt',`package androidx.lifecycle
import kotlinx.coroutines.*
class Lifecycle {
 enum class State {DESTROYED,INITIALIZED,CREATED,STARTED,RESUMED;fun isAtLeast(s:State)=ordinal>=s.ordinal}
 enum class Event {ON_CREATE,ON_START,ON_RESUME,ON_PAUSE,ON_STOP,ON_DESTROY}
 var currentState=State.RESUMED
 private val observers=mutableListOf<LifecycleEventObserver>()
 fun addObserver(o:LifecycleEventObserver){observers+=o;for((state,event) in listOf(State.CREATED to Event.ON_CREATE,State.STARTED to Event.ON_START,State.RESUMED to Event.ON_RESUME))if(currentState.isAtLeast(state))o.onStateChanged(this,event)}
 fun removeObserver(o:LifecycleEventObserver){observers-=o}
 fun emit(event:Event){currentState=when(event){Event.ON_CREATE,Event.ON_STOP->State.CREATED;Event.ON_START,Event.ON_PAUSE->State.STARTED;Event.ON_RESUME->State.RESUMED;Event.ON_DESTROY->State.DESTROYED};observers.toList().forEach{it.onStateChanged(this,event)}}
}
fun interface LifecycleEventObserver {fun onStateChanged(owner:Any?,event:Lifecycle.Event)}
class LifecycleOwner(val lifecycle:Lifecycle=Lifecycle())
suspend fun Lifecycle.repeatOnLifecycle(minimum:Lifecycle.State,block:suspend CoroutineScope.()->Unit):Unit=coroutineScope {
 var running:Job?=null
 val observer=LifecycleEventObserver {_,_->
  if(currentState.isAtLeast(minimum)){if(running?.isActive!=true)running=launch(block=block)}
  else {running?.cancel();running=null}
 }
 try { addObserver(observer);observer.onStateChanged(this@repeatOnLifecycle,Lifecycle.Event.ON_CREATE);awaitCancellation() }
 finally {removeObserver(observer);running?.cancel()}
}
`),
 put('Context.kt','package android.content\nclass Context {val applicationContext:Context get()=this}'),
 put('Locals.kt',`package androidx.compose.ui.platform
object LocalContext {val current=android.content.Context()}
`),
 put('LifecycleLocal.kt',`package androidx.lifecycle.compose
object LocalLifecycleOwner {var current=androidx.lifecycle.LifecycleOwner()}
`),
 put('ExternalBoundary.kt',`package io.github.lswlc33.zeehowebnext
import android.content.Context
internal data class CouiReply(val ok:Boolean=true,val value:Int=0)
internal data class CouiAccount(val id:String="synthetic-account",val token:String="synthetic-token",val userid:String="synthetic-user")
internal data class CouiVehicle(val ownerAccountId:String="synthetic-account",val vin:String="synthetic-vehicle")
internal data class CouiState(val identity:Int=1,val accountEpoch:Long=1,val vehicleEpoch:Long=1,
 val account:CouiAccount?=CouiAccount(),val accounts:List<CouiAccount> = listOf(CouiAccount()),val failedAccountIds:Set<String> = emptySet(),
 val demo:Boolean=false,val vehicle:CouiVehicle?=CouiVehicle(),val updatedAt:Long=0,
 val responses:Map<String,CouiReply> = emptyMap())
internal data class Identity(val vin:String)
internal fun CouiState.accessIdentity():Identity?=Identity("synthetic-vehicle-"+identity)
internal class CouiRepository(initial:CouiState){
 class Holder(var value:CouiState);val state=Holder(initial)
 var initializes=0;var refreshes=0
 suspend fun initialize(){initializes++}
 suspend fun refreshVisible(){refreshes++}
}
internal object NativeStore {class Session;fun receiptSnapshot():Session?=Session();fun sameVehicle(c:Context,s:Session)=true}
internal fun couiWidgetIdentityMatches(state:CouiState,s:NativeStore.Session)=true
internal class ExternalDeviceController(c:Context,vin:String?,guard:()->Boolean) {
 companion object {var created=0}
 var foreground=false;private set;var closed=false;var closes=0
 init {created++}
 fun setForeground(value:Boolean){if(!closed)foreground=value}
 fun refreshEnvironment(){}
 fun close(){closes++;closed=true;foreground=false}
}
`),
];
const polling=readFileSync(path.join(source,'CouiPagePolling.kt'),'utf8');
const external=readFileSync(path.join(source,'CouiExternalDeviceSession.kt'),'utf8');
const p=path.join(temp,'CouiPagePolling.kt'),e=path.join(temp,'CouiExternalDeviceSession.kt');
function execute(args,expectedFailure=false) {
 const result=spawnSync(java,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});if(result.error)throw result.error;
 if(expectedFailure){assert.notEqual(result.status,0,'旧行为必须被断言拒绝');assert.match(result.stdout+result.stderr,/PERIODIC_ASSERT/);}
 else {if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);assert.equal(result.status,0,'周期观察回归失败');}
}
function compile(a,b) {
 writeFileSync(p,a);writeFileSync(e,b);
 execute(['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect',
  '-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,...stubs,p,e,path.join(source,'CouiForegroundRefresh.kt'),path.join(source,'CouiVehicleSettingsSync.kt'),path.join(root,'test/CouiPeriodicLifecycleContract.kt')]);
}
const run=group=>['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,std,coroutines].join(path.delimiter),
 'io.github.lswlc33.zeehowebnext.CouiPeriodicLifecycleContractKt',...(group?[group]:[])];
try {
 const host=readFileSync(path.join(source,'CouiMainActivity.kt'),'utf8');
 assert.ok(host.includes('ZeehoCouiApp('), 'Current Compose host must launch the shared application');
 assert.ok(readFileSync(path.join(source,'CouiForegroundRefresh.kt'),'utf8').includes('CouiPagePolling(30_000') && readFileSync(path.join(source,'CouiForegroundRefresh.kt'),'utf8').includes('repository.refreshVisible()'), 'Retained foreground refresh component stays callable');
 const settings=readFileSync(path.join(source,'vehicle/settings/ui/CouiVehicleSettingsPage.kt'),'utf8');
 assert.ok(settings.includes('CouiVehicleSettingsSync(state, blocked = loading || writing || editorOpen || editorChoice != null || pending != null'), '设置页必须接入实际快照同步及草稿门禁');
 const projectionHost=readFileSync(path.join(source,'AndroidMediaHostPort.kt'),'utf8');
 assert.ok(projectionHost.includes('private val identityWatcher=scope.launch')&&projectionHost.includes('if(carLifeOwner?.let(::current)==false)'),'Projection identity supervision stays owned by the host, not the page');
 assert.ok(readFileSync(path.join(source,'CouiVehicleSettingsSync.kt'),'utf8').includes('CouiVehicleSettingsSync('), 'Retained vehicle settings snapshot sync remains implemented');
 const engine=readFileSync(path.join(root,'app-shell/webnext/src/main/java/com/example/carwithin/ProjectionService.kt'),'utf8');
 assert.ok(engine.includes('releaseForegroundIfIdle')&&engine.includes('stopSelf()'),'投送引擎的前台服务在空闲时自行释放');
 compile(polling,external);execute(run());
 const oldPoll=polling.replace('lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED)', 'run');assert.notEqual(oldPoll,polling);
 compile(oldPoll,external);execute(run('polling'),true);console.log('PASS：后台仍按秒读取的旧行为被拒绝');
 const oldExternal=external.replace('onDispose { lifecycle.removeObserver(observer) }','onDispose { lifecycle.removeObserver(observer); controller.close() }');assert.notEqual(oldExternal,external);
 compile(polling,oldExternal);execute(run('external'),true);console.log('PASS：owner 换绑永久关闭外设控制器的旧行为被拒绝');
} finally {assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});}
