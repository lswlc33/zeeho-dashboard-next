// Synthetic, offline privacy checks. No Android app, real account, vehicle, or network access.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const directory = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/';
const names = ['CaptureProxy.java','CaptureLog.java','AutoCaptureService.java','AutoTaskJobService.java','StatusFeed.java',
  'MainActivity.java','CouiMarketChallenge.kt','CouiVehicleModelPageStage.kt','CouiVehicleViewerSession.kt','PanelStore.java','CouiAudioClip.kt','CouiAudioTranscode.kt'];
const sources = Object.fromEntries(names.map(name => [name, readFileSync(path.join(root,directory,name),'utf8').replace(/\r\n/g,'\n')]));
let assertions=0, logSites=0, captureSites=0;
function check(condition,message) { assertions++; assert.ok(condition,message); }
// Complete argument expressions, including multiline calls and nested methods.
function calls(source,pattern) {
  const result=[];
  for (const match of source.matchAll(pattern)) {
    const start=match.index+match[0].length;
    let depth=0, quote='', escaped=false, segment=start;
    const args=[];
    for(let index=start;index<source.length;index++) {
      const ch=source[index];
      if(quote) { if(escaped) escaped=false; else if(ch==='\\') escaped=true; else if(ch===quote) quote=''; continue; }
      if(ch==='"'||ch==="'") { quote=ch; continue; }
      if(ch==='('||ch==='['||ch==='{') depth++;
      else if(ch===')'&&depth===0) { args.push(source.slice(segment,index).trim()); result.push({args,line:source.slice(0,match.index).split('\n').length}); break; }
      else if(ch===')'||ch===']'||ch==='}') depth--;
      else if(ch===','&&depth===0) { args.push(source.slice(segment,index).trim()); segment=index+1; }
    }
  }
  return result;
}
function expressions(text) { return text.replace(/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'/g,'""')
  .replace(/modelEventDiagnostic\(value\)/g,'fixedModelState').replace(/TARGET_HOST\.equalsIgnoreCase\(host\)/g,'targetPredicate')
  .replace(/\bSystemClock\.elapsedRealtime\(\)\s*-\s*t\b/g,'nativeElapsedMillis'); }
const unsafe=/\.(?:getMessage|getDescription|message|sourceId|header|getHost)\s*\(|\.(?:url|path|detail|description)\b|\b(?:maskUrl|maskFirstLine|headerDigest|bodyDigest)\s*\(/;
for(const [name,source] of Object.entries(sources)) {
  for(const call of calls(source,/\bLog\.[vdiwe]\s*\(/g)) {
    logSites++; const where=name+':'+call.line, expression=expressions(call.args[1]);
    check(call.args.length===2,where+': no Throwable overload');
    check(!unsafe.test(expression),where+': no raw exception, URL, console or diagnostic text');
    check(!/\b(?:vin|baseUrl|url|value)\b/.test(expression),where+': no identity/URL value');
    check(!/\bmessage\b(?!\s*\.\s*(?:messageLevel|lineNumber)\s*\()/.test(expression),where+': no free-form error message');
    check(!/\b(?:e|failure|t)\b(?!\s*\.\s*(?:getClass|javaClass|length))/.test(expression),where+': no raw exception object');
    check(!/control\.account|result\.message/.test(expression),where+': no task account/result text');
  }
  for(const call of calls(source,/\bCaptureLog\.add\s*\(/g)) {
    captureSites++; const expression=expressions(call.args.at(-1));
    check(!unsafe.test(expression),name+':'+call.line+': fixed capture fields only');
    check(!/\b(?:host|path|first|message|baseUrl|vin)\b/.test(expression),name+':'+call.line+': no packet/identity text');
  }
}
check(logSites>=40&&captureSites>=35,'Scanner covers all assigned real sinks');
check(!/\bLog\.[vdiwe]\s*\(/.test(sources['CaptureLog.java']),'No private capture record mirrored to Logcat');
check(sources['CaptureLog.java'].includes('Set.of("session", "ui", "service", "vpn", "capture")'),'Keep lifecycle app-journal whitelist');
check(!/(?:maskUrl|maskFirstLine|headerDigest|bodyDigest)\(/.test(sources['CaptureProxy.java']),'Remove helpers that retain URL path/userinfo/fragment or payload keys');
check(sources['CaptureProxy.java'].includes('accept(token, uid, "plain")')&&sources['CaptureProxy.java'].includes('accept(token, uid, "https")'),'Capture source labels use fixed call sites');
check(sources['CaptureProxy.java'].includes('cb.onCaptured(t, id);'),'Keep exact capture callback');
check(sources['CaptureProxy.java'].includes('writeRequest(uout, host, req, reqBody);')&&sources['CaptureProxy.java'].includes('writeResponse(cout, resp, respBody);'),'Keep HTTPS forwarding');
check(sources['AutoCaptureService.java'].includes('NativeStore.setCaptureState(this, "error", message);')&&sources['AutoCaptureService.java'].includes('Notify.captureFailed(this, message)'),'Keep user-facing capture failure detail');
check(/error\.errorCode\s*\+\s*" mainFrame="\s*\+\s*request\.isForMainFrame/.test(sources['CouiMarketChallenge.kt']),'Keep real error code/main-frame flag');
check(sources['CouiMarketChallenge.kt'].includes('error.primaryError')&&sources['CouiMarketChallenge.kt'].includes('handler.cancel()'),'Keep SSL error code and cancel');
check(sources['MainActivity.java'].includes('"console level=" + m.messageLevel() + " line=" + m.lineNumber()'),'Legacy console exposes only enum/line number');
check(sources['CouiVehicleModelPageStage.kt'].includes('session.obtainView(url, vin) { requests, report ->')
  &&sources['CouiVehicleModelPageStage.kt'].includes('runCatching { report(parseModelEvent(value.orEmpty())) }'),
  'Keep full parsed model UI state/detail through the session report callback');
check(sources['PanelStore.java'].includes('throw failure;'),'Recovery remains a business failure');
const stage=sources['CouiVehicleModelPageStage.kt'];
const viewerSession=sources['CouiVehicleViewerSession.kt'];
function block(start,end) { const first=stage.indexOf(start),last=stage.indexOf(end,first+start.length); assert.ok(first>=0&&last>first,'Model extraction boundary: '+start); return stage.slice(first,last).trim(); }
const modelProduction=[block('internal enum class ModelFailure','\n\n/** 3D 展台状态'),block('internal sealed interface ModelStatus','\n\n/**'),
  block('internal fun parseModelEvent','\n\n/** Logcat'),block('internal fun modelEventDiagnostic','\n\n/** 拼进 JS')].join('\n\n');
const platformSource=sources['CouiMarketChallenge.kt'];
const lifecycleStart=platformSource.indexOf('internal class CouiPlatformWebViewLog');
const lifecycleEnd=platformSource.indexOf('\n\n/**\n * 渲染人机验证',lifecycleStart);
check(lifecycleStart>=0&&lifecycleEnd>lifecycleStart,'Extract real instance lifecycle recorder');
const lifecycleProduction=platformSource.slice(lifecycleStart,lifecycleEnd);
check(platformSource.includes('CouiPlatformWebViewLog("market_challenge")')&&viewerSession.includes('CouiPlatformWebViewLog("model_webview")'),'Only fixed platform aliases');
check(platformSource.includes('if (siteKey.isNotEmpty()) {\n            platformLog.start()'),'Local-only challenge does not start a remote session');
check(platformSource.includes('if (request.isForMainFrame) platformLog.error()'),'Challenge resources are not journaled individually');
// The retained model WebView belongs to its session; page detachment only releases the attachment.
check(stage.includes('onDispose { latestGesture.reset(); session.detach(attachment) }')
  &&stage.includes('onRelease = { session.detach(attachment) }'),'Model hosts detach their session attachment');
check(viewerSession.includes('onDispose { lifecycle.removeObserver(observer); session.close() }'),
  'Model owner disposal closes the retained session');
check(/fun close\(\) \{[^}]*releaseContent\(\)/.test(viewerSession)
  &&/private fun releaseContent\(\) \{[\s\S]*?platformLog\?\.stop\(\)/.test(viewerSession)
  &&platformSource.includes('platformLogRef[0]?.stop()'),'Each actual instance has owner disposal stop');
check(lifecycleProduction.includes('AppLog.networkPlatform(null, alias, stage)'),'Application scope only, no account/VIN binding');
const pkg='io/github/lswlc33/zeehowebnext/';
const generated={'PrivacyModel.kt':String.raw`package io.github.lswlc33.zeehowebnext
private object R { object string {
 const val vm_reason_no_url=1; const val vm_reason_bad_url=2; const val vm_reason_webview=3
 const val vm_reason_renderer=4; const val vm_reason_model=5; const val vm_reason_timeout=6
} }
`+modelProduction+'\n\n'+lifecycleProduction+String.raw`
fun main() {
 CapturePrivacyContract.run()
 AppLog.platform.clear()
 val dormant=CouiPlatformWebViewLog("market_challenge")
 dormant.ready(); dormant.error(); dormant.stop(); dormant.start()
 check(AppLog.platform.isEmpty())
 val session=CouiPlatformWebViewLog("model_webview")
 session.start(); session.start()
 val threads=(1..12).map { Thread { session.ready(); session.error() } }
 threads.forEach { it.start() }; threads.forEach { it.join() }
 session.stop(); session.stop(); session.ready(); session.error(); session.start()
 check(AppLog.platform==listOf("model_webview:start","model_webview:ready","model_webview:error","model_webview:stop"))
 check(AppLog.applicationScopeOnly)
 println("platform session boundary: deduplicated concurrent stages; unstarted/late callbacks silent")
 val cases=mapOf<String?,String>(null to "loading","" to "loading","webgl" to "loading","script" to "loading",
  // Download completion stays loading until the renderer emits ready.
  "progress:33" to "loading","progress:100" to "loading","ready" to "ready","nowebgl" to "failed:NoWebGl",
  "renderer" to "failed:Renderer","noscript" to "failed:Renderer","notupgraded" to "failed:Renderer",
  "error:timeout" to "failed:Timeout","error:" to "failed:Model")
 for((input,expected) in cases) check(modelEventDiagnostic(input)==expected)
 val secret="https://SYNTH_USER:SYNTH_PASS@model.invalid/SYNTH_PATH?token=SYNTH_TOKEN#SYNTH_FRAGMENT"
 for(input in listOf("error:$secret","progress:$secret",secret,"error:\n$secret")) {
  val diagnostic=modelEventDiagnostic(input)
  check(diagnostic in setOf("failed:Model","loading"))
  check(!diagnostic.contains("SYNTH_")&&!diagnostic.contains("https://"))
 }
 val failed=parseModelEvent("error:$secret") as ModelStatus.Failed
 check(failed.failure==ModelFailure.Model&&failed.detail==secret)
 check(parseModelEvent("ready")==ModelStatus.Ready)
 check((parseModelEvent("error:") as ModelStatus.Failed).detail=="unknown")
 println("model diagnostic boundary: fixed states; hostile detail stays in UI only")
}
`};
const javaSources={...jsonStubs,[pkg+'CaptureProxy.java']:sources['CaptureProxy.java'],[pkg+'CaptureLog.java']:sources['CaptureLog.java'],
 'android/content/Context.java':String.raw`package android.content;
public class Context {
 private final java.io.File directory; public Context(java.io.File directory){this.directory=directory;}
 public Context getApplicationContext(){return this;} public java.io.File getFilesDir(){return directory;}
 public String getPackageName(){return "synthetic.privacy.contract";}
 public android.content.pm.PackageManager getPackageManager(){return new android.content.pm.PackageManager();}
}`,
 'android/content/pm/PackageManager.java':'package android.content.pm; public class PackageManager { public PackageInfo getPackageInfo(String name,int flags){return new PackageInfo();} }',
 'android/content/pm/PackageInfo.java':'package android.content.pm; public class PackageInfo { public String versionName="0.synthetic"; }',
 'android/os/Build.java':'package android.os; public class Build { public static class VERSION { public static int SDK_INT=35; } }',
 'android/util/Log.java':String.raw`package android.util;
public class Log {
 public static final java.util.List<String> lines=new java.util.ArrayList<>();
 private static int add(String level,String tag,String text){lines.add(level+":"+tag+":"+text);return 0;}
 public static int i(String tag,String text){return add("i",tag,text);}
 public static int w(String tag,String text){return add("w",tag,text);}
 public static int w(String tag,String text,Throwable error){return add("w",tag,text+":"+error);}
 public static int e(String tag,String text){return add("e",tag,text);}
}`,
 [pkg+'AppLog.java']:String.raw`package io.github.lswlc33.zeehowebnext;
public class AppLog {
 public static class Scope{}
 public static final java.util.List<String> platform=new java.util.ArrayList<>();
 public static boolean applicationScopeOnly=true;
 public static void networkPlatform(Scope scope,String alias,String stage){applicationScopeOnly&=scope==null;platform.add(alias+":"+stage);}
 // Identity sanitizer deliberately proves callers/boundaries do not depend on central scrubbing.
 public static String sanitize(String value){return value;}
}`,
 [pkg+'NativeStore.java']:String.raw`package io.github.lswlc33.zeehowebnext;
public class NativeStore {
 public static final java.util.List<String> journal=new java.util.ArrayList<>();
 public static Object snapshot(android.content.Context context){return new Object();}
 public static AppLog.Scope journalScope(android.content.Context context,Object snapshot,String source){return new AppLog.Scope();}
 public static AppLog.Scope withRun(AppLog.Scope scope,String run){return scope;}
 public static void journal(AppLog.Scope scope,String kind,String title,String stage,String level,String text){journal.add(kind+":"+stage+":"+level+":"+text);}
}`,
 [pkg+'CaptureTlsKey.java']:'package io.github.lswlc33.zeehowebnext; public class CaptureTlsKey { public static javax.net.ssl.SSLContext create(){throw new AssertionError("TLS/network must not start");} }',
 [pkg+'CapturePrivacyContract.java']:String.raw`package io.github.lswlc33.zeehowebnext;
import android.content.Context;
import android.util.Log;
import java.io.*;
import java.lang.reflect.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
public class CapturePrivacyContract {
 private static int checks;
 private static final String TOKEN="SYNTH_PRIVATE_TOKEN_0042",UID="SYNTH_PRIVATE_ACCOUNT_0042";
 private static final String PRIVATE="http://SYNTH_USER:SYNTH_PASS@capture.invalid/SYNTH_PATH?token="+TOKEN+"#SYNTH_FRAGMENT";
 private static void check(boolean ok,String description){checks++;if(!ok)throw new AssertionError(description);}
 private static Method method(Class<?> type,String name,Class<?>... arguments)throws Exception{Method result=type.getDeclaredMethod(name,arguments);result.setAccessible(true);return result;}
 private static Object parse(Class<?> type,String head)throws Exception{return method(type,"parse",String.class).invoke(null,head);}
 private static byte[] bytes(String text){return text.getBytes(StandardCharsets.UTF_8);}
 private static void privateAbsent(String text){for(String secret:new String[]{TOKEN,UID,"SYNTH_USER","SYNTH_PASS","SYNTH_PATH","SYNTH_FRAGMENT","SYNTH_VIN","SYNTH_COOKIE","SYNTH_HEADER","SYNTH_JSON_KEY"})check(!text.contains(secret),"synthetic secret escaped into diagnostics");}
 public static void run()throws Exception{
  Path directory=Files.createTempDirectory("coui-capture-privacy-");
  try{
   Context context=new Context(directory.toFile()); CaptureLog.begin(context,"synthetic run");
   Log.lines.clear();NativeStore.journal.clear();
   for(String tag:new String[]{"conn","connect","plain","h5-plain","extract","https-req","https-resp","h5-https","plain-fail","conn-fail","mitm","proxy"})CaptureLog.add(context,tag,"synthetic packet="+PRIVATE);
   check(Log.lines.isEmpty(),"packet diagnostics must not reach Logcat");
   check(NativeStore.journal.isEmpty(),"packet diagnostics must not become app network events");
   check(CaptureLog.read(context).contains("synthetic packet="),"private diagnostics remain available");
   CaptureLog.Sink obsolete=CaptureLog.capture(context);CaptureLog.clearStored(context);
   CaptureLog.add(context,obsolete,"service","obsolete callback");
   check(CaptureLog.read(context).isEmpty(),"clear suppresses late callback file resurrection");
   check(NativeStore.journal.isEmpty(),"clear suppresses late callback journal resurrection");
   CaptureLog.begin(context,"new synthetic run");CaptureLog.add(context,obsolete,"service","obsolete callback after new run");
   check(!CaptureLog.read(context).contains("obsolete callback"),"new run rejects prior epoch");
   Log.lines.clear();NativeStore.journal.clear();
   for(String tag:new String[]{"ui","service","vpn","capture"})CaptureLog.add(context,tag,"safe fixed stage");
   check(NativeStore.journal.size()==4,"keep lifecycle journal events");check(Log.lines.isEmpty(),"no duplicate lifecycle Logcat output");
   List<String> callbacks=new ArrayList<>();
   CaptureProxy proxy=new CaptureProxy(context,new CaptureProxy.Callback(){
    public void onCaptured(String token,String uid){callbacks.add(token+":"+uid);}
    public void onError(String text){throw new AssertionError("unexpected callback");}
   });
   Class<?> request=Class.forName(CaptureProxy.class.getName()+"$Req"),response=Class.forName(CaptureProxy.class.getName()+"$Resp");
   String head="GET /h5/baseInfo?userId="+UID+" HTTP/1.1\r\nAuthorization: Bearer "+TOKEN+"\r\nCookie: SYNTH_COOKIE=value\r\nX-SYNTH_HEADER: value\r\n\r\n";
   Object req=parse(request,head),resp=parse(response,"HTTP/1.1 200 OK\r\nSet-Cookie: first=1\r\nSet-Cookie: token="+TOKEN+"; Path=/\r\n\r\n");
   byte[] body=bytes("{\"data\":{\"id\":\""+UID+"\",\"SYNTH_JSON_KEY\":\"SYNTH_VIN\"}}");
   Method token=method(CaptureProxy.class,"extractToken",request,response,byte[].class),uid=method(CaptureProxy.class,"extractUid",request,response,byte[].class);
   check(TOKEN.equals(token.invoke(null,req,resp,body)),"authorization extraction unchanged");check(UID.equals(uid.invoke(null,req,resp,body)),"query UID extraction unchanged");
   Object empty=parse(request,"GET /h5/baseInfo HTTP/1.1\r\n\r\n");
   check(TOKEN.equals(token.invoke(null,empty,resp,body)),"all Set-Cookie entries available for extraction");check(UID.equals(uid.invoke(null,empty,resp,body)),"JSON data.id extraction unchanged");
   Object query=parse(request,"GET /h5/baseInfo?token="+TOKEN+"&userId="+UID+" HTTP/1.1\r\n\r\n");
   check(TOKEN.equals(token.invoke(null,query,resp,body)),"query token extraction unchanged");
   Object zipped=parse(response,"HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\n\r\n");
   ByteArrayOutputStream gzipBytes=new ByteArrayOutputStream();try(GZIPOutputStream gzip=new GZIPOutputStream(gzipBytes)){gzip.write(body);}
   check(UID.equals(uid.invoke(null,empty,zipped,gzipBytes.toByteArray())),"gzip JSON UID extraction unchanged");
   ByteArrayOutputStream requestBytes=new ByteArrayOutputStream();
   method(CaptureProxy.class,"writeRequest",OutputStream.class,String.class,request,byte[].class).invoke(proxy,requestBytes,"capture.invalid",req,new byte[0]);
   String forwarded=requestBytes.toString(StandardCharsets.ISO_8859_1);
   check(forwarded.contains(TOKEN)&&forwarded.contains(UID)&&forwarded.contains("SYNTH_COOKIE")&&forwarded.contains("X-SYNTH_HEADER"),"business request credentials/headers remain intact");
   ByteArrayOutputStream responseBytes=new ByteArrayOutputStream();method(CaptureProxy.class,"writeResponse",OutputStream.class,response,byte[].class).invoke(proxy,responseBytes,resp,body);
   String returned=responseBytes.toString(StandardCharsets.ISO_8859_1);
   check(returned.contains("Set-Cookie: first=1")&&returned.contains("Set-Cookie: token="+TOKEN)&&returned.contains(UID),"response cookies/body remain intact");
   Method accept=method(CaptureProxy.class,"accept",String.class,String.class,String.class);
   accept.invoke(proxy,"short","","plain");check(callbacks.isEmpty(),"invalid token rejected");
   accept.invoke(proxy,TOKEN,UID,"plain");accept.invoke(proxy,TOKEN,UID,"https");check(callbacks.equals(List.of(TOKEN+":"+UID)),"capture callback exact and one-shot");
   int[] protectionCalls={0};
   CaptureProxy guarded=new CaptureProxy(context,new CaptureProxy.Callback(){
    public void onCaptured(String token,String uid){throw new AssertionError("unexpected capture");}public void onError(String text){throw new AssertionError("unexpected callback");}
   },socket->{protectionCalls[0]++;throw new IllegalStateException(PRIVATE+" SYNTH_VIN");});
   method(CaptureProxy.class,"handlePlain",Socket.class,BufferedInputStream.class,OutputStream.class,String.class).invoke(guarded,new Socket(),new BufferedInputStream(new ByteArrayInputStream(new byte[0])),new ByteArrayOutputStream(),"GET "+PRIVATE+" HTTP/1.1\r\nAuthorization: Bearer "+TOKEN+"\r\n\r\n");
   check(protectionCalls[0]==1,"synthetic exception happens before outbound connect");check(Log.lines.stream().anyMatch(line->line.contains("IllegalStateException")),"safe exception type diagnosable");
   privateAbsent(CaptureLog.read(context)+String.join("\n",Log.lines)+String.join("\n",NativeStore.journal));
   CaptureLog.Sink ending=CaptureLog.capture(context);CaptureLog.clearStored(context);CaptureLog.withSink(ending,()->CaptureLog.add(context,"capture","late success"));
   check(CaptureLog.read(context).isEmpty(),"thread-bound late success cannot revive cleared log");
   System.out.println("capture privacy/forwarding: "+checks+" assertions; synthetic only, zero network connects");
  }finally{try(var paths=Files.walk(directory)){for(Path item:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(item);}}
 }
}`,
};
const compiled=compileKotlinOffline({sources:[],generated,javaSources,mainClass:'io.github.lswlc33.zeehowebnext.PrivacyModelKt',prefix:'coui-logcat-privacy-'});
try{process.stdout.write(compiled.run());}finally{compiled.dispose();}
console.log('logcat privacy contract: '+logSites+' Logcat + '+captureSites+' capture sites, '+assertions+' source assertions');
