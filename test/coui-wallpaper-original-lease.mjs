// Compile the full production wallPublishImages with synthetic HTTPS and graphics boundaries.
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
function jar(group,name,version){const dir=path.join(cache,group,name);for(const v of version?[version]:readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))for(const hash of readdirSync(path.join(dir,v))){const f=path.join(dir,v,hash,name+'-'+v+'.jar');if(existsSync(f))return f;}throw Error('Missing jar '+name);}
const java=n=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',n+(process.platform==='win32'?'.exe':'')):n;
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20'),ann=jar('org.jetbrains','annotations'),gson=jar('com.google.code.gson','gson'),coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,ann,jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-wallpaper-original-')),classes=path.join(temp,'classes');mkdirSync(classes);
const put=(n,t)=>{const f=path.join(temp,n);mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,t);return f;};
function run(cmd,args,quiet=false){const r=spawnSync(cmd,args,{cwd:root,encoding:'utf8',timeout:90000,maxBuffer:3*1024*1024});if(r.error)throw r.error;if(r.stdout&&!quiet)process.stdout.write(r.stdout);assert.equal(r.status,0,r.stderr||'Original image regression failed');return r.stdout;}
try{
 const files=Object.entries(jsonStubs).map(([n,t])=>put(n,t));
 files.push(put('android/content/Context.java','package android.content; public class Context {}'),path.join(root,'test/CouiKotlinHttpLogStub.java'),path.join(src,'NetworkHttp.java'));
 run(java('javac'),['-encoding','UTF-8','-cp',gson,'-d',classes,...files]);
 let source=readFileSync(path.join(src,'CouiWallpaperPage.kt'),'utf8');
 if(process.argv.includes('--baseline'))source=run('git',['show','HEAD:app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperPage.kt'],true);
 const start=source.indexOf('private fun wallPublishImages('),end=source.indexOf('/** 底部实际操作按钮',start);assert.ok(start>=0&&end>start,'Production function boundaries');
 const fn=source.slice(start,end);
 const wrapper='private fun images(lease:CouiFeatureRequestScope)=wallPublishImages(Context(),WallRow(),JSONObject(),WallpaperCanvas(1024,600)'+(fn.includes('requestScope: CouiFeatureRequestScope')?',lease':'')+')';
 const boundary=put('GraphicsBoundary.kt',String.raw`package android.graphics
object GraphicsFixture { var encoded:()->Unit={} }
class Bitmap(val width:Int=32,val height:Int=32) {
 enum class Config { ARGB_8888 }; enum class CompressFormat { JPEG }
 fun compress(format:CompressFormat,quality:Int,out:java.io.OutputStream):Boolean { out.write(byteArrayOf(1,2,3));GraphicsFixture.encoded();return true }
 fun recycle()=Unit
 companion object { fun createBitmap(width:Int,height:Int,config:Config)=Bitmap(width,height) }
}
object BitmapFactory {
 class Options { var inJustDecodeBounds=false;var outWidth=32;var outHeight=32 }
 fun decodeByteArray(bytes:ByteArray,offset:Int,count:Int,options:Options?=null):Bitmap?=if(options?.inJustDecodeBounds==true)null else Bitmap()
}
class Canvas(bitmap:Bitmap){fun drawColor(color:Int)=Unit;fun drawBitmap(source:Bitmap,src:Any?,dst:RectF,paint:Paint)=Unit}
object Color { const val BLACK=0 }
class RectF(left:Float,top:Float,right:Float,bottom:Float)
class Paint(flags:Int){companion object{const val FILTER_BITMAP_FLAG=1}}
`);
 const unit=put('WallpaperOriginalContract.kt',String.raw`package io.github.lswlc33.zeehowebnext
import android.content.Context
import org.json.JSONObject
import java.net.*
import java.io.*
import java.util.concurrent.CancellationException
private class WallRow
private fun wallAreaUrl(raw:JSONObject,area:Int)="https://original-fixture.invalid/"+if(area==2)"main" else "speed"
private fun wallImageUrls(raw:JSONObject)=emptyList<String>()
internal object CouiWallpaperUpload { const val MAX_SOURCE_BYTES=4*1024*1024;data class Image(val fileName:String,val bytes:ByteArray,val width:Int,val height:Int) }
`+fn+String.fromCharCode(10)+wrapper+String.fromCharCode(10)+readFileSync(path.join(root,'test/CouiWallpaperOriginalLeaseContract.kt'),'utf8'));
 const runtime=[classes,std,ann,gson,coroutines].join(path.delimiter);
 run(java('java'),['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,unit,boundary,path.join(src,'CouiFeatureRequestScope.kt'),path.join(src,'CouiWallpaperCanvasPolicy.kt'),path.join(src,'CouiIo.kt')]);
 run(java('java'),['-cp',runtime,'io.github.lswlc33.zeehowebnext.WallpaperOriginalContractKt']);
}finally{assert.equal(path.dirname(path.resolve(temp)),path.resolve(tmpdir()));assert.ok(path.basename(temp).startsWith('coui-wallpaper-original-'));rmSync(temp,{recursive:true,force:true});}
