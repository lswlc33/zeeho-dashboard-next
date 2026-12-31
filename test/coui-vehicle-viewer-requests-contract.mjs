import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

// Offline JVM test of the real request adapter and URL validator. No network or user data.
// Android WebView/asset plumbing, current-owner lookup and cache transport are controlled fixtures;
// the disk cache/production HTTP boundary have their own independent contract runner.
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const cache=path.join(process.env.GRADLE_USER_HOME || path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,artifact,version) {
 const folder=path.join(cache,group,artifact);
 for(const candidate of version?[version]:readdirSync(folder).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
  for(const hash of readdirSync(path.join(folder,candidate))) {
   const result=path.join(folder,candidate,hash,artifact+'-'+candidate+'.jar');
   if(existsSync(result))return result;
  }
 }
 throw Error('Missing offline compiler jar: '+artifact);
}
const jdk=process.env.JAVA_HOME || (process.platform==='win32'?'E:/Java/jdk-21.0.12.1+1':'/usr/lib/jvm/java-21-openjdk-arm64');
const java=path.join(jdk,'bin',process.platform==='win32'?'java.exe':'java');
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const gson=jar('com.google.code.gson','gson');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),
 jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-viewer-requests-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
function run(command,args) {
 const r=spawnSync(command,args,{cwd:root,encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
 if(r.error)throw r.error;
 if(r.stdout)process.stdout.write(r.stdout);
 if(r.stderr)process.stderr.write(r.stderr);
 assert.equal(r.status,0,'Offline request-adapter subprocess failed');
}
const stubs={
 'RepoJson.kt':'package org.json\nclass JSONObject(text:String) { fun optJSONArray(key:String):JSONArray?=null;fun optString(key:String):String="";fun optLong(key:String,default:Long):Long=default }\nclass JSONArray { fun length()=0; fun optJSONObject(index:Int):JSONObject?=null }\n',
 'RepoHttp.kt':'package io.github.lswlc33.zeehowebnext\nobject NetworkHttp { fun open(url:java.net.URL,operation:String):java.net.HttpURLConnection = error("No repository probe network in contract") }\n',
 'Context.kt':'package android.content\nopen class Context(val filesDir:java.io.File,val assets:android.content.res.AssetManager) { val applicationContext:Context get()=this }\n',
 'Assets.kt':'package android.content.res\nclass AssetManager(val root:java.io.File) { val opens=java.util.concurrent.atomic.AtomicInteger(); val closes=java.util.concurrent.atomic.AtomicInteger(); fun open(name:String):java.io.InputStream { opens.incrementAndGet();return object:java.io.FilterInputStream(java.io.File(root,name).inputStream()) { private var ended=false;override fun close(){ if(!ended){ended=true;closes.incrementAndGet();super.close()} } } } }\n',
 'Uri.kt':'package android.net\nclass Uri private constructor(private val value:String) { override fun toString()=value;companion object { fun parse(value:String)=Uri(value) } }\n',
 'Web.kt':'package android.webkit\ninterface WebResourceRequest { val url:android.net.Uri;val method:String;val isForMainFrame:Boolean }\nclass WebResourceResponse(val mimeType:String,val encoding:String?,val statusCode:Int,val reasonPhrase:String,val responseHeaders:Map<String,String>,val data:java.io.InputStream)\n',
 'Json.kt':'package android.util\ntypealias JsonReader=com.google.gson.stream.JsonReader\ntypealias JsonToken=com.google.gson.stream.JsonToken\n',
 'Boundary.kt': [
  'package io.github.lswlc33.zeehowebnext',
  'import android.content.Context',
  'import java.io.File',
  'internal enum class VehicleAssetKind(val limit:Long) { Image(3L*1024*1024), Model(60L*1024*1024), Resource(60L*1024*1024) }',
  'internal object CouiVehicleAssetCache {',
  ' val presets=java.util.concurrent.ConcurrentHashMap<String,File>()',
  ' fun cachedPreset(context:Context,rawUrl:String):File?=presets[rawUrl]',
  ' fun storePreset(context:Context,rawUrl:String,bytes:ByteArray):Boolean {',
  '  presets[rawUrl]=File.createTempFile("preset-", ".glb", context.filesDir).apply { writeBytes(bytes) }',
  '  return true',
  ' }',
  ' enum class Kind { Image,Model,Resource }',
  ' val files=java.util.concurrent.ConcurrentHashMap<String,File>()',
  ' val calls=java.util.Collections.synchronizedList(mutableListOf<Pair<String,Kind>>())',
  ' @Volatile var before:(()->Unit)?=null',
  ' fun file(context:Context,rawUrl:String,kind:Kind,timeoutMillis:Long=120_000):File? { calls.add(rawUrl to kind);before?.invoke();return files[rawUrl] }',
  '}',
  'internal object CouiAccountRetention { @Volatile var owner:String?="synthetic-owner";val lookups=java.util.concurrent.atomic.AtomicInteger();fun vehicleKey(context:Context,vin:String):String? {lookups.incrementAndGet();return owner} }',
  'internal object CouiVehicleArtStore { @Volatile var saved:File?=null;@Volatile var before:(()->Unit)?=null;val reads=java.util.concurrent.atomic.AtomicInteger();fun localUrlFor(vin:String,channel3d:Boolean)="https://coui-vehicle-art.local/"+(if(channel3d)"3d/" else "pic/")+vin;fun stream(context:Context,vin:String,channel3d:Boolean):File? {reads.incrementAndGet();before?.invoke();return saved} }',
 ].join('\n'),
};
try {
 const stubPaths=Object.entries(stubs).map(([name,text])=>{const file=path.join(temp,name);writeFileSync(file,text);return file});
 const src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
 const production=readFileSync(path.join(src,'CouiVehicleViewerRequests.kt'),'utf8');
 assert.doesNotMatch(production,/openConnection\(|HttpURLConnection|java\.net\.URL\(|println\(|Authorization|Cookie:/);
 run(java,['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17',
  '-classpath',[classes,std,annotations,gson].join(path.delimiter),'-d',classes,...stubPaths,
  path.join(src,'CouiVehicleViewerRequests.kt'),path.join(src,'CouiVehicleAssetValidation.kt'),
  path.join(src,'CouiVehicleModelBody.kt'),path.join(src,'CouiVehicleModelAsset.kt'),path.join(src,'CouiVehicleRepo.kt'),
  path.join(root,'test/CouiVehicleModelRepoContract.kt'),
  path.join(root,'test/CouiVehicleViewerRequestsContract.kt'),path.join(root,'test/CouiVehicleModelBodyContract.kt')]);
 run(java,['-cp',[classes,std,annotations,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiVehicleViewerRequestsContractKt',
  path.join(root,'app-shell/webnext/src/main/assets')]);
} finally {rmSync(temp,{recursive:true,force:true})}
