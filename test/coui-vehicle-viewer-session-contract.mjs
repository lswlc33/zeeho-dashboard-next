// Execute production session/coroutines + generated HTML; Android/Compose lifecycle boundaries are synthetic.
// No network, Activity, WebGL, or real WebView input is exercised by this offline contract.
import assert from 'node:assert/strict';
import {existsSync,readdirSync,readFileSync,mkdtempSync,mkdirSync,rmSync,writeFileSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import vm from 'node:vm';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function artifact(group,name,version,suffix='.jar') {
 const directory=path.join(cache,group,name,version);
 for(const hash of readdirSync(directory))for(const file of readdirSync(path.join(directory,hash)))
  if(suffix==='.jar' ? file===name+'-'+version+suffix : file.endsWith(suffix))return path.join(directory,hash,file);
 throw Error('Missing cached artifact: '+group+':'+name+':'+version);
}
const java=path.join(process.env.JAVA_HOME||(process.platform==='win32'?'E:/Java/jdk-21.0.12.1+1':'/usr/lib/jvm/java-21-openjdk-arm64'),'bin',process.platform==='win32'?'java.exe':'java');
assert.ok(existsSync(java),'Missing local JDK: '+java);
const std=artifact('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=artifact('org.jetbrains','annotations','23.0.0');
const coroutines=artifact('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.11.0');
// Local dispatcher boundary avoids requiring an uncached coroutines-test dependency.
const compiler=[artifact('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 artifact('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),artifact('org.jetbrains.kotlin','kotlin-reflect','1.6.10'),coroutines].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-vehicle-viewer-session-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
function run(args,label) {
 const result=spawnSync(java,['-Dfile.encoding=UTF-8',...args],{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
 if(result.error)throw result.error;
 if(result.stderr)process.stderr.write(result.stderr);
 assert.equal(result.status,0,label+'\n'+result.stdout);
 return result.stdout;
}
const boundaries={
  "Runtime.kt": "package androidx.compose.runtime\nimport kotlin.reflect.KProperty\n@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE) annotation class Composable\nclass MutableState<T>(var value:T)\nfun <T> mutableStateOf(value:T)=MutableState(value)\nfun mutableIntStateOf(value:Int)=MutableState(value)\noperator fun <T> MutableState<T>.getValue(receiver:Any?,property:KProperty<*>):T=value\noperator fun <T> MutableState<T>.setValue(receiver:Any?,property:KProperty<*>,next:T) {value=next}\nclass CompositionLocal<T>(var current:T)\nfun <T> staticCompositionLocalOf(value:()->T)=CompositionLocal(value())\nclass DisposableEffectResult(val dispose:()->Unit)\nclass DisposableEffectScope {fun onDispose(dispose:()->Unit)=DisposableEffectResult(dispose)}\nclass ContractComposition {\n companion object {var current:ContractComposition?=null}\n private var cursor=0\n private val memory=mutableMapOf<Int,Pair<List<Any?>,Any?>>()\n private val effects=mutableMapOf<Int,Pair<List<Any?>,DisposableEffectResult>>()\n fun <T> render(block:()->T):T {cursor=0;current=this;return try {block()} finally {current=null}}\n @Suppress(\"UNCHECKED_CAST\") fun <T> remember(keys:List<Any?>,block:()->T):T {\n  val slot=cursor++;val old=memory[slot]\n  if(old!=null&&old.first==keys)return old.second as T\n  return block().also{memory[slot]=keys to it}\n }\n fun effect(keys:List<Any?>,block:DisposableEffectScope.()->DisposableEffectResult) {\n  val slot=cursor++;val old=effects[slot]\n  if(old!=null&&old.first==keys)return\n  old?.second?.dispose?.invoke();effects[slot]=keys to DisposableEffectScope().block()\n }\n fun dispose(){effects.values.toList().forEach{it.second.dispose()};effects.clear();memory.clear()}\n}\nfun <T> remember(vararg keys:Any?,calculation:()->T):T=checkNotNull(ContractComposition.current).remember(keys.toList(),calculation)\nfun DisposableEffect(vararg keys:Any?,effect:DisposableEffectScope.()->DisposableEffectResult) {checkNotNull(ContractComposition.current).effect(keys.toList(),effect)}\n",
  "Context.kt": "package android.content\nopen class Context {val applicationContext:Context get()=this}\n",
  "View.kt": "package android.view\nimport android.webkit.WebView\nclass ViewGroup {\n fun addView(view:WebView){view.parent=this}\n fun removeView(view:WebView){if(view.parent===this)view.parent=null}\n}\n",
  "WebView.kt": "package android.webkit\nclass WebView {\n fun evaluateJavascript(script:String,callback:Any?){}\n var parent:Any?=null;var touchListener:Any?=null\n var pauseCalls=0;var resumeCalls=0;var destroyCalls=0;var htmlLoads=0\n val releases=mutableListOf<String>()\n fun setOnTouchListener(listener:Any?){touchListener=listener}\n fun onPause(){pauseCalls++}\n fun onResume(){resumeCalls++}\n fun stopLoading(){releases+=\"stop\"}\n fun removeJavascriptInterface(name:String){releases+=\"bridge:\"+name}\n fun loadUrl(url:String){releases+=\"url:\"+url}\n fun destroy(){destroyCalls++}\n}\n",
  "Locals.kt": "package androidx.compose.ui.platform\nimport android.content.Context\nobject LocalContext {var current=Context()}\n",
  "Lifecycle.kt": "package androidx.lifecycle\nfun interface LifecycleEventObserver {fun onStateChanged(source:Any?,event:Any?)}\nclass Lifecycle {\n enum class State {DESTROYED,INITIALIZED,CREATED,STARTED,RESUMED;fun isAtLeast(other:State)=ordinal>=other.ordinal}\n var currentState=State.RESUMED\n private val observers=mutableListOf<LifecycleEventObserver>()\n val observerCount:Int get()=observers.size\n fun addObserver(observer:LifecycleEventObserver){observers+=observer}\n fun removeObserver(observer:LifecycleEventObserver){observers-=observer}\n fun moveTo(state:State){currentState=state;observers.toList().forEach{it.onStateChanged(null,null)}}\n}\n",
  "LifecycleLocal.kt": "package androidx.lifecycle.compose\nimport androidx.lifecycle.Lifecycle\nclass ContractLifecycleOwner(val lifecycle:Lifecycle=Lifecycle())\nobject LocalLifecycleOwner {var current=ContractLifecycleOwner()}\n",
  "AppBoundary.kt": "package io.github.lswlc33.zeehowebnext\nimport android.content.Context\nimport java.util.concurrent.ConcurrentHashMap\nimport java.util.concurrent.CopyOnWriteArrayList\nsealed interface ModelStatus {data object Loading:ModelStatus;data object Ready:ModelStatus;data class Failed(val failure:ModelFailure,val detail:String=\"\"):ModelStatus}\nenum class ModelFailure {NoUrl,BadUrl,NoWebGl,Renderer,Model,Timeout,Page}\nclass CouiPlatformWebViewLog(val label:String) {fun start(){};fun ready(){};fun error(){};fun stop(){}}\nclass CouiVehicleViewerRequests(context:Context,url:String,vin:String,val isCurrent:()->Boolean) {\n fun updateUrl(newUrl:String){}\n var closed=false;private set\n fun close(){closed=true}\n}\nobject CouiAccountRetention {\n val keys=ConcurrentHashMap<String,String>();val readThreads=CopyOnWriteArrayList<String>()\n @Volatile var beforeRead:((String)->Unit)?=null\n fun vehicleKey(context:Context,vin:String):String? {readThreads+=Thread.currentThread().name;beforeRead?.invoke(vin);return keys[vin]}\n}\n"
};

try {
 const real=process.argv.includes('--compile-real');
 let files,classpath=[std,annotations,coroutines],extra=[];
 if(real) {
  const platformCandidates=[process.env.ANDROID_HOME,process.env.ANDROID_SDK_ROOT,'/opt/android-sdk','E:/Android/Sdk','E:/Android/Sdk/cmdline-tools/latest/bin/AndroidSdk'].filter(Boolean)
   .flatMap(base=>{const platforms=path.join(base,'platforms');return existsSync(platforms)?readdirSync(platforms).filter(name=>name.startsWith('android-')).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})).map(name=>path.join(platforms,name,'android.jar')):[]});
  const android=platformCandidates.find(existsSync);assert.ok(android,'Missing cached Android platform jar');classpath.push(android);
  const jar=path.join(path.dirname(java),process.platform==='win32'?'jar.exe':'jar');
  for(const [group,name,version] of [
   ['androidx.compose.runtime','runtime-android','1.11.2'],['androidx.compose.ui','ui-android','1.11.2'],
   ['androidx.compose.ui','ui-unit-android','1.11.2'],['androidx.compose.ui','ui-geometry-android','1.11.2'],
   ['androidx.lifecycle','lifecycle-runtime-android','2.10.0'],['androidx.lifecycle','lifecycle-runtime-compose-android','2.10.0']]) {
   const archive=artifact(group,name,version,'.aar'),directory=path.join(temp,name);mkdirSync(directory);
   const result=spawnSync(jar,['xf',archive,'classes.jar'],{cwd:directory,encoding:'utf8',timeout:10000});
   assert.equal(result.status,0,result.stderr);classpath.push(path.join(directory,'classes.jar'));
  }
  classpath.push(artifact('androidx.lifecycle','lifecycle-common-jvm','2.10.0'));
  extra=['-Xplugin='+artifact('org.jetbrains.kotlin','kotlin-compose-compiler-plugin-embeddable','2.4.20')];
  files=[['AppBoundary.kt',boundaries['AppBoundary.kt']]];
 } else files=Object.entries(boundaries);
 if(!real) files.push(['ContractMain.kt',`@file:OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
package kotlinx.coroutines.test
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.internal.MainDispatcherFactory
private object ContractMain: MainCoroutineDispatcher() {
 lateinit var target: CoroutineDispatcher
 override val immediate:MainCoroutineDispatcher get()=this
 override fun isDispatchNeeded(context:CoroutineContext)=target.isDispatchNeeded(context)
 override fun dispatch(context:CoroutineContext,block:Runnable)=target.dispatch(context,block)
}
class ContractMainFactory: MainDispatcherFactory {
 override val loadPriority:Int get()=Int.MAX_VALUE
 override fun createDispatcher(allFactories:List<MainDispatcherFactory>):MainCoroutineDispatcher=ContractMain
}
fun Dispatchers.setMain(dispatcher:CoroutineDispatcher){ContractMain.target=dispatcher}
fun Dispatchers.resetMain(){}
`]);
 const boundaryFiles=files.map(([name,text])=>{const file=path.join(temp,name);writeFileSync(file,text);return file});
 const stage=readFileSync(path.join(source,'CouiVehicleModelPageStage.kt'),'utf8');
 const host=readFileSync(path.join(source,'AndroidMediaHostPort.kt'),'utf8');
 const previews=host.slice(host.indexOf('override fun VehicleArtworkPreview('), host.indexOf('private fun RenderArtwork('));
 assert.equal((previews.match(/RenderArtwork\(identity, modifier, hero = false/g)||[]).length,2,'Both preview overloads must request a non-hero stage');
 assert.match(host,/val retained = if \(hero && live && identity != null\) \{[\s\S]*?obtainViewerSession\(identity\.vin\)\s*\} else null/, 'Only Home may retain the dashboard viewer');
 assert.match(host,/retainedSession = retained,/, 'Model and paint previews must not reuse the Home WebView');
 assert.match(stage,/retainedSession \?: rememberCouiVehicleViewerSession\(vin\)/, 'Each preview owns a session scoped to its stage');
 const htmlSource=path.join(temp,'Html.kt');writeFileSync(htmlSource,'package io.github.lswlc33.zeehowebnext\n'+stage.slice(stage.indexOf('private const val BRIDGE_NAME')));
 const exportSource=path.join(temp,'HtmlExport.kt');writeFileSync(exportSource,'package io.github.lswlc33.zeehowebnext\nfun main(args:Array<String>){print(java.util.Base64.getEncoder().encodeToString(modelViewerHtml(args[0]).toByteArray()))}');
 const contracts=real?[]:[path.join(root,'test/CouiVehicleViewerSessionContract.kt')];
 const cp=classpath.join(path.delimiter);
 run(['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17',...extra,'-classpath',cp,'-d',classes,
  ...boundaryFiles,path.join(source,'CouiVehicleViewerSession.kt'),htmlSource,exportSource,...contracts],'Production viewer compile');
 if(!real){const services=path.join(classes,'META-INF/services');mkdirSync(services,{recursive:true});writeFileSync(path.join(services,'kotlinx.coroutines.internal.MainDispatcherFactory'),'kotlinx.coroutines.test.ContractMainFactory');}
  if(real) console.log('PASS production viewer session + HTML compile with Android, Compose 1.11.2, lifecycle 2.10.0 APIs (not device acceptance)');
 else {
  process.stdout.write(run(['-cp',[classes,...classpath].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiVehicleViewerSessionContractKt'],'Session lifecycle contract'));
  const signed='https://models.example.org/vehicle/synthetic.gltf?signature=fixture&x="</script><script>fixture</script>';
  const html=Buffer.from(run(['-cp',[classes,...classpath].join(path.delimiter),'io.github.lswlc33.zeehowebnext.HtmlExportKt',signed],'Production HTML export'),'base64').toString('utf8');
  const scripts=[...html.matchAll(/<script(?:\s[^>]*)?>([\s\S]*?)<\/script>/g)];
  assert.equal(scripts.length,2,'URL must not escape inline script');
  assert.match(scripts[1][0],/src="\/vehicle-viewer\/model-viewer-umd\.min\.js"/);
  assert.match(html,/script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'/);
  assert.doesNotMatch(html,/https:\/\/(?:unpkg\.com|cdn\.jsdelivr\.net)/);
  function boot(options={}) {
   const events=[],order=[],timers=[],windowEvents={},elements=[];
   class Viewer {
    constructor(){assert.equal(Viewer.dracoDecoderLocation,'https://coui-vehicle-art.local/vehicle-viewer/draco/1.5.6/');
     assert.equal(Viewer.ktx2TranscoderLocation,'https://coui-vehicle-art.local/vehicle-viewer/basis/2021-04-15-ba1c3e4/');
     assert.equal(Viewer.meshoptDecoderLocation,'https://coui-vehicle-art.local/vehicle-viewer/meshopt/0.18.1/meshopt_decoder.js');
     order.push('construct');this.attrs={};this.style={};this.listeners={};elements.push(this)}
    setAttribute(name,value){if(name==='src'){assert.deepEqual(Object.keys(this.listeners).sort(),['error','load','progress']);order.push('src')}this.attrs[name]=value}
    addEventListener(name,listener){this.listeners[name]=listener}
    emit(name,detail={}){this.listeners[name]?.({detail})}
   }
   const document={documentElement:{clientWidth:360,clientHeight:208},body:{appendChild(node){order.push('append')}},
    createElement(name){if(name==='canvas')return {getContext(){return options.noWebGl?null:{}}};return new Viewer()}};
   const window={innerWidth:360,innerHeight:208,WebGLRenderingContext:options.noWebGl?null:class {},customElements:{get(){return options.noScript?null:Viewer}},
    ZeehoModel:{state(value){events.push(value)}},addEventListener(name,listener){windowEvents[name]=listener}};
   vm.runInNewContext(scripts[0][1],{window,document,setTimeout(callback,ms){timers.push({callback,ms})}});
   window.__zeehoBoot();return {events,order,timers,windowEvents,elements,document};
  }
  const ready=boot(),view=ready.elements[0];
  assert.deepEqual(ready.order,['construct','src','append']);assert.equal(view.attrs.src,signed);
  assert.equal(view.attrs['touch-action'],'none');assert.equal(view.attrs['camera-orbit'],'0deg 90deg 2.6m');assert.equal(view.attrs['camera-target'],'0m auto auto');
  assert.equal(view.style.width,'360px');assert.equal(view.style.height,'208px');
  ready.document.documentElement.clientHeight=240;ready.windowEvents.resize();assert.equal(view.style.height,'240px');
  view.emit('progress',{totalProgress:.5});assert.equal(ready.events.at(-1),'progress:50');
  view.emit('load');const count=ready.events.length;view.emit('progress',{totalProgress:.75});assert.equal(ready.events.length,count);
  assert.equal(ready.events.at(-1),'ready');ready.timers.find(t=>t.ms===180000).callback();assert.equal(ready.events.at(-1),'ready');
  const timeout=boot();timeout.timers.find(t=>t.ms===180000).callback();assert.equal(timeout.events.at(-1),'error:timeout');
  timeout.elements[0].emit('error',{type:'network'});assert.equal(timeout.events.at(-1),'error:timeout');
  const failed=boot();failed.elements[0].emit('error',{type:'load'});assert.equal(failed.events.at(-1),'error:load');
  assert.equal(boot({noScript:true}).events.at(-1),'noscript');
  const noWebGl=boot({noWebGl:true});assert.equal(noWebGl.elements.length,0);assert.equal(noWebGl.events.at(-1),'nowebgl');
  for(const relative of ['model-viewer-umd.min.js','draco/1.5.6/draco_decoder.js','draco/1.5.6/draco_wasm_wrapper.js','draco/1.5.6/draco_decoder.wasm',
   'basis/2021-04-15-ba1c3e4/basis_transcoder.js','basis/2021-04-15-ba1c3e4/basis_transcoder.wasm','meshopt/0.18.1/meshopt_decoder.js'])
   assert.ok(existsSync(path.join(root,'app-shell/webnext/src/main/assets/vehicle-viewer',relative)),relative+' must be local');
  console.log('PASS generated local HTML: pinned decoder-before-element/src order, signed URL escaping, camera/touch-action-none, resize, progress/load/failure/timeout, seven source assets (offline DOM boundary)');
 }
} finally {rmSync(temp,{recursive:true,force:true})}
