// Offline production code, cached jars only; fake URL connections never open sockets or real accounts.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const javaOnly=process.argv.includes('--java-only');
const pkg='io/github/lswlc33/zeehowebnext';
const source=path.join(root,'app-shell/webnext/src/main/java',pkg);
const directOwners=new Set(['ApiClient.java','CouiApi.kt','NetworkHttp.java','InductiveKeyCloud.java','MarketRoute.java','Notices.java','RemoteSources.java','UpdateChecker.java','WallpaperActivity.java','WallpaperTransferJobs.java','WebCache.java','WidgetCar.java']);
function sourceCoverage(directory) {
 for(const entry of readdirSync(directory,{withFileTypes:true})) {
  const file=path.join(directory,entry.name);
  if(entry.isDirectory()) { sourceCoverage(file); continue; }
  if(!/\.(?:java|kt)$/.test(entry.name))continue;
  const text=readFileSync(file,'utf8');
  if(/\.openConnection\s*\(/.test(text))assert.ok(directOwners.has(entry.name),'Unreviewed direct connection: '+path.relative(source,file));
  assert.ok(!/AppLog\.startRequest\s*\(/.test(text),'Production HTTP must use the metadata-only boundary: '+entry.name);
 }
}
sourceCoverage(source);
// This local TCP page may emit fixed session metadata, never packet logs or synthetic HTTP.
const meterPage=readFileSync(path.join(source,'CouiMeterOtaPage.kt'),'utf8');
const otaStart=meterPage.indexOf('    fun pushPhoneOta() {');
const otaEnd=meterPage.indexOf('\n    BackHandler(',otaStart);
assert.ok(otaStart>=0&&otaEnd>otaStart,'Real phone OTA entry must be available for the logging boundary guard');
const otaFlow=meterPage.slice(otaStart,otaEnd);
const otaCalls=[...otaFlow.matchAll(/AppLog\.networkPlatform\(([^\n]+)\)/g)];
assert.ok(otaCalls.length>0,'Local phone OTA lifecycle must reach the user journal');
const otaStages=new Set(['start','ready','install_requested','error','cancelled','outcome_unknown','stop']);
for(const [,args] of otaCalls) {
 assert.match(args,/^logScope, "meter_phone_ota", (?:"[a-z_]+"|if \(started\) "[a-z_]+" else "[a-z_]+")$/,'Only frozen scope and fixed metadata may enter the TCP journal');
 for(const [,stage]of [...args.matchAll(/"([a-z_]+)"/g)].slice(1))assert.ok(otaStages.has(stage),'Unknown local OTA phase: '+stage);
}
assert.doesNotMatch(otaFlow,/AppLog\.(?:startNetwork|startRequest|startMetadataRequest)\s*\(/,'Local TCP must not create HTTP request rows');
const packetLoop=otaFlow.match(/client\.push\([\s\S]*?\}\s*finally\s*\{\s*started = client\.started/);
assert.ok(packetLoop,'Existing protocol push callback must remain present');
assert.doesNotMatch(packetLoop[0],/AppLog\./,'Protocol packets and progress updates must not flood the journal');
console.log('PASS local TCP OTA journal source boundary: fixed metadata only; no fake HTTP or packet logs');
console.log('PASS production HTTP source coverage: every direct open reviewed; no legacy raw request observer');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,artifact,version) {
 const dir=path.join(cache,group,artifact);
 for(const v of version?[version]:readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(dir,v))) {const file=path.join(dir,v,hash,artifact+'-'+v+'.jar');if(existsSync(file))return file;}
 throw Error('Missing cached jar: '+artifact);
}
const javaHome=process.env.JAVA_HOME||'E:/Java/jdk-21.0.12.1+1';
const java=path.join(javaHome,'bin',process.platform==='win32'?'java.exe':'java');
const javac=path.join(javaHome,'bin',process.platform==='win32'?'javac.exe':'javac');
const gson=jar('com.google.code.gson','gson');
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const annotations=jar('org.jetbrains','annotations');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,coroutines,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-network-log-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
const fixtures=path.join(temp,'fixtures');mkdirSync(fixtures);
const p='package io.github.lswlc33.zeehowebnext;';
const mocks={...jsonStubs,
 'org/json/JSONException.java':'package org.json; public class JSONException extends RuntimeException {public JSONException(String value){super(value);}}',
 'android/content/Context.java':'package android.content; public class Context {public static final int MODE_PRIVATE=0; private final java.io.File file; private final java.util.Map<String,Prefs> stores=new java.util.HashMap<>(); public Context(java.io.File file){this.file=file;file.mkdirs();} public Context getApplicationContext(){return this;} public java.io.File getFilesDir(){return file;} public Prefs getSharedPreferences(String name,int mode){return stores.computeIfAbsent(name,k->new Prefs());} public static class Prefs {private final java.util.Map<String,Long> values=new java.util.HashMap<>(); public long getLong(String key,long fallback){return values.getOrDefault(key,fallback);} public Prefs edit(){return this;} public Prefs putLong(String key,long value){values.put(key,value);return this;} public void apply(){} } }',
 'android/net/Uri.java':'package android.net;public class Uri {public static String decode(String text){return java.net.URLDecoder.decode(text,java.nio.charset.StandardCharsets.UTF_8);}}',
 'android/system/Os.java':'package android.system;public class Os {public static void rename(String a,String b)throws java.io.IOException{java.nio.file.Files.move(java.nio.file.Path.of(a),java.nio.file.Path.of(b),java.nio.file.StandardCopyOption.REPLACE_EXISTING);}}',
 'android/util/JsonToken.java':'package android.util;public enum JsonToken { END_DOCUMENT, OTHER }',
 'android/util/JsonReader.java':String.raw`package android.util;public class JsonReader implements java.io.Closeable {
 private final com.google.gson.stream.JsonReader reader;public JsonReader(java.io.Reader input){reader=new com.google.gson.stream.JsonReader(input);}
 public void setLenient(boolean b){reader.setLenient(b);}public void beginArray()throws java.io.IOException{reader.beginArray();}public void endArray()throws java.io.IOException{reader.endArray();}
 public void beginObject()throws java.io.IOException{reader.beginObject();}public void endObject()throws java.io.IOException{reader.endObject();}public boolean hasNext()throws java.io.IOException{return reader.hasNext();}
 public String nextName()throws java.io.IOException{return reader.nextName();}public void skipValue()throws java.io.IOException{reader.skipValue();}
 public JsonToken peek()throws java.io.IOException{return reader.peek().name().equals("END_DOCUMENT")?JsonToken.END_DOCUMENT:JsonToken.OTHER;}
 public void close()throws java.io.IOException{reader.close();}}
`,
 [pkg+'/NativeStore.java']:p+'final class NativeStore {static class Session {String accountId="synthetic-account";}}',
 [pkg+'/PanelStore.java']:p+'final class PanelStore {static String get(android.content.Context c,String key){return null;}}',
 [pkg+'/LocalStorageJobs.java']:p+'final class LocalStorageJobs {static void redactLegacyDiag(android.content.Context c){}static void clearLegacyDiag(android.content.Context c){}}',
 [pkg+'/NotifyLog.java']:p+'final class NotifyLog {static void clearStored(android.content.Context c){}}',
 [pkg+'/CaptureLog.java']:p+'final class CaptureLog {static void clearAppLogDiagnostics(android.content.Context c){}}',
 [pkg+'/InductiveDiagnostics.java']:p+'final class InductiveDiagnostics {static void clearAppLogDiagnostics(android.content.Context c){}}',
 [pkg+'/cast/CastService.java']:'package io.github.lswlc33.zeehowebnext.cast;public class CastService {public static void clearAppLogDiagnostics(){}}',
 [pkg+'/ApiClient.java']:p+'public class ApiClient {public static final String APP_ID="synthetic-app",APP_SECRET="synthetic-secret",H5_APP_ID="synthetic-h5",H5_SECRET="synthetic-h5-secret";public static String unlockSecret(String vin,int flag){return "synthetic";}}'
};
// Gson test substitutes must throw the same parse exception category as Android org.json.
for (const type of ['JSONObject','JSONArray']) {
 const key='org/json/'+type+'.java';
 const getter=type==='JSONObject'?'getAsJsonObject':'getAsJsonArray';
 mocks[key]=mocks[key].replace('value=JsonParser.parseString(text).'+getter+'();',
  'try { value=JsonParser.parseString(text).'+getter+'(); } catch (RuntimeException invalid) { throw new JSONException("synthetic invalid JSON"); }');
}
const javaSources=[];
for(const [file,text]of Object.entries(mocks)){const target=path.join(temp,file);mkdirSync(path.dirname(target),{recursive:true});writeFileSync(target,text);javaSources.push(target);}
function run(command,args){const result=spawnSync(command,args,{encoding:'utf8',timeout:60_000,maxBuffer:2*1024*1024});if(result.error)throw result.error;if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);assert.equal(result.status,0,'offline network log regression');}
try {
 run(javac,['-encoding','UTF-8','-cp',gson,'-d',classes,...javaSources,path.join(source,'AppLog.java'),path.join(source,'NetworkHttp.java'),path.join(root,'test/CouiNetworkLogPrivacyContract.java')]);
 run(java,['-Dfile.encoding=UTF-8','-cp',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiNetworkLogPrivacyContract',fixtures]);
 if (!javaOnly) {
 const runtime=[classes,gson,std,coroutines,annotations].join(path.delimiter);
 run(java,['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,
  ...['CouiModels.kt', 'CouiRangePolicy.kt','CouiEndpoints.kt','CouiMallEndpoints.kt','CouiTransport.kt','CouiApi.kt','CouiCredentials.kt','CouiNetworkLog.kt'].map(file=>path.join(source,file)),path.join(root,'test/CouiNetworkLogTransportContract.kt')]);
 run(java,['-Dfile.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiNetworkLogTransportContractKt']);
 }
} finally {assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep+'coui-network-log-'));rmSync(temp,{recursive:true,force:true});}
