// Offline production MarketApi methods: synthetic HTTPS only, no Gradle or accounts.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,readdirSync,existsSync,mkdirSync,mkdtempSync,rmSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,name,version){const dir=path.join(cache,group,name);for(const v of version?[version]:readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))for(const hash of readdirSync(path.join(dir,v))){const file=path.join(dir,v,hash,`${name}-${v}.jar`);if(existsSync(file))return file;}throw Error(`Missing jar ${name}`);}
const java=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20'), annotations=jar('org.jetbrains','annotations'), gson=jar('com.google.code.gson','gson'), coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-market-request-')), classes=path.join(temp,'classes');mkdirSync(classes);
const put=(name,text)=>{const p=path.join(temp,name);mkdirSync(path.dirname(p),{recursive:true});writeFileSync(p,text);return p;};
function run(command,args){const r=spawnSync(command,args,{encoding:'utf8',timeout:90000,maxBuffer:2*1024*1024});if(r.error)throw r.error;if(r.stdout)process.stdout.write(r.stdout);assert.equal(r.status,0,r.stderr||'Market request regression failed');}
try{
 const files=Object.entries(jsonStubs).map(([n,t])=>put(n,t));
 files.push(put('android/content/Context.java','package android.content; public class Context { public static final int MODE_PRIVATE=0; public Context getApplicationContext(){return this;} public java.io.File getCacheDir(){java.io.File f=new java.io.File(System.getProperty("java.io.tmpdir"),"market-contract-"+System.identityHashCode(this));f.mkdirs();return f;} public Preferences getSharedPreferences(String n,int m){return new Preferences();} public static class Preferences { public String getString(String k,String d){return d;} } }'));
 files.push(path.join(root,'test/CouiKotlinHttpLogStub.java'),path.join(src,'NetworkHttp.java'));
 run(java('javac'),['-encoding','UTF-8','-cp',gson,'-d',classes,...files]);
 const source=readFileSync(path.join(src,'CouiWallpaperMarket.kt'),'utf8');
 const start=source.indexOf('private class MarketApi('),end=source.indexOf('private fun marketText(',start);assert.ok(start>=0&&end>start);
 const lease=path.join(src,'CouiFeatureRequestScope.kt');
 const header=`package io.github.lswlc33.zeehowebnext
import android.content.Context
import org.json.JSONObject
import org.json.JSONArray
import java.net.URL
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.CancellationException
private const val MARKET_SESSION_TTL_MS=1800000L
private const val MARKET_JSON_LIMIT=524288
private const val MARKET_BUNDLE_LIMIT=25165824
private const val MARKET_ID="[a-f0-9]{64}"
private const val MARKET_AUTHOR_ID="[a-f0-9]{32}"
private class MarketError(val status:Int,override val message:String=""):Exception(message)
private class MarketConfigError:Exception()
private class MarketHalt(val messageId:Int):Exception()
private object R { object string { const val mk_err_request=1 } }
private object MarketRoute { const val HOST="synthetic.invalid" }
private data class MarketItem(val id:String)
private data class MarketPage(val items:List<MarketItem>,val next:String?)
private fun marketItem(raw:JSONObject?):MarketItem?=null
private fun marketText(body:ByteArray)=String(body,StandardCharsets.UTF_8)
`;
 const factory=source.includes('private val requestScope: CouiFeatureRequestScope')?'private fun testApi(current:()->Boolean, lease:CouiFeatureRequestScope)=MarketApi(Context(),lease,current)':'private fun testApi(current:()->Boolean, lease:Any?)=MarketApi(Context(),current)';
 const fallback=existsSync(lease)?'':'private class CouiFeatureRequestScope { var isActive=true; fun close(){isActive=false} }';
 const unit=put('MarketRequestContract.kt',[header,source.slice(start,end),factory,fallback,readFileSync(path.join(root,'test/CouiMarketRequestScopeContract.kt'),'utf8')].join(String.fromCharCode(10)));
 const runtime=[classes,std,annotations,gson,coroutines].join(path.delimiter);
 run(java('java'),['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,unit,...(existsSync(lease)?[lease]:[])]);
 run(java('java'),['-cp',runtime,'io.github.lswlc33.zeehowebnext.MarketRequestContractKt']);
}finally{assert.equal(path.dirname(path.resolve(temp)),path.resolve(tmpdir()));assert.ok(path.basename(temp).startsWith('coui-market-request-'));rmSync(temp,{recursive:true,force:true});}
