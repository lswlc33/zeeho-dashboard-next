// Synthetic offline HTTP boundary: execute complete production Java classes, never real network or Gradle.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir, homedir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome=process.env.JAVA_HOME||'E:/Java/jdk-21.0.12.1+1';
const executable=name=>path.join(javaHome,'bin',name+(process.platform==='win32'?'.exe':''));
const java=executable('java'),javac=executable('javac');
for(const p of [java,javac]) assert.ok(existsSync(p),'A local JDK is required: '+p);
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1/com.google.code.gson/gson');
let gson;
for(const version of readdirSync(cache).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
 for(const hash of readdirSync(path.join(cache,version))) {
  const jar=path.join(cache,version,hash,'gson-'+version+'.jar');
  if(existsSync(jar)){gson=jar;break;}
 }
 if(gson)break;
}
assert.ok(gson,'A cached Gson jar is required; no dependency downloads');
const read=name=>readFileSync(path.join(src,name+'.java'),'utf8');
const owned=['InductiveUserSession','Notices','UpdateChecker','WallpaperActivity','WallpaperTransferJobs','WebCache','WebRequestBridge','WidgetCar','InductiveKeyCloud','MarketRoute','RemoteSources'];
for(const name of owned) {
 const text=read(name);
 assert.ok(!text.includes('AppLog.startRequest('),name+' must not use the legacy payload logger');
 assert.ok(!/Log\.[vdiwe]\([^;]*(?:getMessage\(|,\s*(?:e|failure|io|unavailable)\s*\))/.test(text),name+' must not log original exception text or stack traces');
}
for(const [name,alias] of [['InductiveUserSession','inductive_capabilities'],['WebRequestBridge','web_bridge'],['Notices','notices'],['UpdateChecker','app_update'],['WebCache','web_cache'],['WidgetCar','vehicle_art']])
 assert.ok(read(name).includes('NetworkHttp.open(')&&read(name).includes('"'+alias+'"'),name+' fixed metadata connection');
const remote=read('RemoteSources');
assert.ok(remote.includes('if (scope == null) return null;')&&remote.includes('AppLog.startMetadataRequest(scope, alias, method)'));
assert.ok(remote.indexOf('logHeaders(observation, code);')<remote.indexOf('if (!redirectCode(code))'));
const market=read('MarketRoute'),wallpaper=read('WallpaperActivity');
assert.ok(market.includes('NetworkHttp.start("market_doh", "GET")')&&market.includes('NetworkHttp.start("market_route", request.getMethod())'));
for(const policy of ['network.openConnection(','Proxy.NO_PROXY','setSSLSocketFactory(TlsHolder.FACTORY)','setHostnameVerifier(','observation.headers(status)','owner.disconnect()'])
 assert.ok(market.includes(policy),'Marketplace must retain route/TLS/response ownership: '+policy);
assert.ok(wallpaper.includes('NetworkHttp.start("wallpaper_original", "GET")')&&wallpaper.includes('openConnection(java.net.Proxy.NO_PROXY)'));
assert.ok(read('WallpaperTransferJobs').includes('httpStatus')&&read('InductiveKeyCloud').includes('cloud_response'),'Existing fixed lifecycle summaries remain covered');
const temp=mkdtempSync(path.join(tmpdir(),'coui-java-http-logging-')),classes=path.join(temp,'classes'),sources=[];
function put(relative,text){const p=path.join(temp,relative);mkdirSync(path.dirname(p),{recursive:true});writeFileSync(p,text);sources.push(p);}
function run(exe,args){const r=spawnSync(exe,args,{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024,windowsHide:true});if(r.error)throw r.error;assert.equal(r.status,0,r.stdout+'\n'+r.stderr);if(r.stdout)process.stdout.write(r.stdout);}
try {
 for(const [name,text] of Object.entries(jsonStubs))put(name,text);
 put('android/content/Context.java','package android.content; public class Context {}');
 put('android/webkit/JavascriptInterface.java','package android.webkit; public @interface JavascriptInterface {}');
 put('android/util/Log.java','package android.util; public class Log { public static int d(String t,String m){return 0;} public static int i(String t,String m){return 0;} public static int w(String t,String m){return 0;} }');
 put('io/github/lswlc33/zeehowebnext/AppLog.java',`package io.github.lswlc33.zeehowebnext;
import java.util.*;
final class AppLog {
 static final List<NetworkRequest> records=new ArrayList<>();
 static class Scope { Scope withRun(String id){return this;} }
 static Scope application(android.content.Context c,String s){return new Scope();}
 static void event(Scope s,String category,String title,String phase,String level,String detail){}
 static NetworkRequest startNetwork(Scope s,String alias,String method){NetworkRequest r=new NetworkRequest(alias,method);records.add(r);return r;}
 static Request startMetadataRequest(Scope s,String alias,String method){return new Request(startNetwork(s,alias,method));}
 static class Request {
  final NetworkRequest log; Request(NetworkRequest r){log=r;}
  void executing(){log.executing();} void sent(){log.sent();} void headers(int code){log.headers(code);}
  void finish(int http,String code,String message,boolean ok,boolean already,Object body){log.headers(http);log.complete(code,ok||already,true);}
  void failed(Throwable t){if(t instanceof java.net.SocketTimeoutException)log.timeout();else log.failed("transport_error");}
  void discard(String reason){log.cancelled();}
 }
 static class NetworkRequest {
  final String alias; String method,terminal=""; int status,terminals; boolean executed,sent,unknown;
  NetworkRequest(String a,String m){alias=a;method=m;}
  void method(String value){method=value;} void executing(){executed=true;} void sent(){sent=true;}
  void headers(int value){status=value;} synchronized void end(String kind){if(terminal.isEmpty()){terminal=kind;terminals++;}}
  void complete(String code,boolean ok,boolean businessUnknown){unknown=businessUnknown;end("complete");}
  void failed(String reason){end(reason);} void cancelled(){end("cancelled");} void timeout(){end("timeout");}
  public String toString(){return alias+":"+method+":"+status+":"+terminal;}
 }
}`);
 put('io/github/lswlc33/zeehowebnext/JavaHttpLoggingContract.java',`package io.github.lswlc33.zeehowebnext;
import java.io.*; import java.net.*; import java.nio.charset.StandardCharsets; import java.util.*; import org.json.*;
public final class JavaHttpLoggingContract {
 static final Deque<Fake> pending=new ArrayDeque<>(); static int assertions;
 static void check(boolean value,String message){assertions++;if(!value)throw new AssertionError(message);}
 static Fake next(int status,byte[] bytes)throws Exception{Fake f=new Fake(status,bytes);pending.add(f);AppLog.records.clear();return f;}
 static AppLog.NetworkRequest one(String alias,int status,String terminal){
  check(pending.isEmpty(),"all planned connections consumed");check(AppLog.records.size()==1,"exactly one observation");
  AppLog.NetworkRequest r=AppLog.records.get(0);check(r.alias.equals(alias),"fixed alias");check(r.status==status,"HTTP status retained");
  check(r.executed&&r.sent,"executing and sent stages");check(r.terminal.equals(terminal)&&r.terminals==1,"one terminal outcome");
  check(!r.toString().contains("fixture-secret"),"no synthetic sensitive value in metadata");return r;
 }
 static final class Fake extends HttpURLConnection {
  final byte[] bytes; final ByteArrayOutputStream written=new ByteArrayOutputStream(); int status,disconnects,inputs,closes,readBytes; String location=""; IOException readFailure,headerFailure;
  Fake(int status,byte[] bytes)throws Exception{super(new URL("https://fixture.invalid/synthetic"));this.status=status;this.bytes=bytes;}
  public void connect(){} public void disconnect(){disconnects++;} public boolean usingProxy(){return false;}
  public int getResponseCode()throws IOException{if(headerFailure!=null)throw headerFailure;return status;}
  public String getResponseMessage(){return "synthetic";}
  public String getHeaderField(String name){return "Location".equalsIgnoreCase(name)?location:"Content-Type".equalsIgnoreCase(name)?"application/octet-stream":null;}
  public InputStream getInputStream(){inputs++;return new InputStream(){int at;
   public int read()throws IOException{if(readFailure!=null)throw readFailure;if(at>=bytes.length)return -1;readBytes++;return bytes[at++]&255;}
   public int read(byte[] b,int off,int len)throws IOException{if(readFailure!=null)throw readFailure;if(at>=bytes.length)return -1;int n=Math.min(len,bytes.length-at);System.arraycopy(bytes,at,b,off,n);at+=n;readBytes+=n;return n;}
   public void close(){closes++;}
  };}
  public InputStream getErrorStream(){return getInputStream();}
  public OutputStream getOutputStream(){return written;}
 }
 public static void main(String[] ignored)throws Exception {
  URL.setURLStreamHandlerFactory(protocol->("http".equals(protocol)||"https".equals(protocol))?new URLStreamHandler(){protected URLConnection openConnection(URL url){if(pending.isEmpty())throw new AssertionError("unexpected HTTP");return pending.remove();}}:null);
  String url="https://fixture.invalid/private?token=fixture-secret";byte[] payload="fixture-secret".getBytes(StandardCharsets.UTF_8);
  Fake f=next(200,payload);check(RemoteSources.fetchTextOnce(url,64,1234).equals("fixture-secret"),"response unchanged");
  check(one("remote_source",200,"complete").unknown,"bytes-only business outcome unknown");check(f.disconnects==1&&f.closes==1&&f.getConnectTimeout()==1234&&f.getReadTimeout()==6000,"timeouts and lifecycle preserved");
  f=next(200,payload);RemoteSources.fetchTextOnce(url,64,1000,new AppLog.Scope());one("remote_source",200,"complete");check(f.disconnects==1,"scoped request not double wrapped");
  for(String label:new String[]{"APK download","panel artifact","notices manifest"}){
   AppLog.records.clear();AppLog.Request request=RemoteSources.startLog(new AppLog.Scope(),label,"GET",url,payload);request.sent();request.headers(204);request.finish(204,"","",false,false,null);
   one(label.equals("APK download")?"app_update":label.equals("panel artifact")?"web_cache":"notices",204,"complete");
  }
  f=next(206,new byte[300*1024]);check(RemoteSources.probeOnce(url)>0,"throughput sample");one("remote_source",206,"complete");check(f.readBytes==256*1024&&"bytes=0-262143".equals(f.getRequestProperty("Range")),"sample cap and range preserved");
  f=next(206,payload);check(RemoteSources.latencyOnce(url,false)>0,"header-only sample");one("remote_source",206,"complete");check(f.inputs==0&&f.disconnects==1,"latency must not open response body");
  f=next(200,payload);f.readFailure=new IOException("fixture-secret");try{RemoteSources.fetchTextOnce(url,64,1000);throw new AssertionError("read must fail");}catch(IOException expected){}one("remote_source",200,"transport_error");check(f.disconnects==1,"failure disconnected");
  f=next(0,payload);f.headerFailure=new SocketTimeoutException("fixture-secret");check(RemoteSources.latencyOnce(url,false)==-1,"timeout remains unknown");one("remote_source",0,"timeout");check(f.disconnects==1,"timeout disconnected");
  WebRequestBridge bridge=new WebRequestBridge(new android.content.Context(),Runnable::run);
  f=next(201,payload);JSONObject post=new JSONObject().put("id","post").put("url","https://tapi.zeehoev.com/synthetic?token=fixture-secret").put("method","POST").put("bodyB64",Base64.getEncoder().encodeToString(payload));
  check("true".equals(bridge.beginRequest(post.toString())),"bridge POST accepted");JSONObject result=new JSONArray(bridge.pollRequests()).getJSONObject(0);check(result.optInt("http")==201,"bridge HTTP result");
  check(one("web_bridge",201,"complete").method.equals("POST"),"actual method logged");check(Arrays.equals(f.written.toByteArray(),payload)&&f.disconnects==1,"request body and cleanup unchanged");
  f=next(200,payload);f.readFailure=new IOException("fixture-secret");bridge.beginRequest(new JSONObject().put("id","failure").put("url",url).toString());
  result=new JSONArray(bridge.pollRequests()).getJSONObject(0);check(result.optString("message").equals("transport_error")&&!result.toString().contains("fixture-secret"),"bridge fixed failure category");one("web_bridge",200,"transport_error");
  AppLog.records.clear();check("false".equals(bridge.beginRequest(new JSONObject().put("id","reject").put("url",url).put("method","POST").toString())),"untrusted writes rejected");check(AppLog.records.isEmpty(),"rejected bridge operation never opens HTTP");
  System.out.println("PASS Java HTTP metadata integration: "+assertions+" assertions (synthetic offline transport)");
 }
}`);
 for(const name of ['NetworkHttp','RemoteSources','WebRequestBridge'])sources.push(path.join(src,name+'.java'));
 run(javac,['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',gson,'-d',classes,...sources]);
 run(java,['-Dfile.encoding=UTF-8','-cp',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.JavaHttpLoggingContract']);
 const localProperties=path.join(root,'app-shell/local.properties');
 const sdkConfig=existsSync(localProperties)?readFileSync(localProperties,'utf8').match(/^sdk\.dir=(.+)$/m):null;
 const sdk=(process.env.ANDROID_HOME||sdkConfig?.[1]?.trim()||'E:/Android/Sdk').replaceAll('\\',path.sep);
 const android=path.join(sdk,'platforms/android-37.0/android.jar');
 assert.ok(existsSync(android),'A local Android SDK is required; no dependency downloads');
 const routeClasses=path.join(temp,'route-classes');
 run(javac,['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',android,'-d',routeClasses,
  path.join(temp,'io/github/lswlc33/zeehowebnext/AppLog.java'),path.join(src,'NetworkHttp.java'),path.join(src,'MarketRoute.java')]);
 console.log('PASS Java HTTP source boundaries: 11 owned production files; MarketRoute compiled against local Android SDK; custom Network/TLS and existing summaries retained');
} finally {rmSync(temp,{recursive:true,force:true});}
