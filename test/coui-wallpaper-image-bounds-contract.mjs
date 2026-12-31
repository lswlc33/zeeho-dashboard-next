// Executes unchanged extracted production functions. Android graphics and HTTPS use metadata-only fixtures.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const src = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const v of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true})))
    for (const hash of readdirSync(path.join(folder,v))) {
      const file = path.join(folder,v,hash,artifact+'-'+v+'.jar');
      if (existsSync(file)) return file;
    }
  throw Error('Missing cached jar: '+artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),
  jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const baseline = process.argv.includes('--baseline-head');
const temp = mkdtempSync(path.join(tmpdir(), 'coui-wallpaper-image-bounds-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (name,text) => { const file=path.join(temp,name); writeFileSync(file,text); return file; };
function run(args) {
  const result = spawnSync(java,args,{encoding:'utf8',windowsHide:true,timeout:90000,maxBuffer:3*1024*1024});
  if(result.error) throw result.error;
  if(result.stdout) process.stdout.write(result.stdout);
  if(result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Wallpaper production image contract failed');
}
try {
  let page = readFileSync(process.env.COUI_WALLPAPER_IMAGE_SOURCE || path.join(src,'CouiWallpaperPage.kt'),'utf8');
  if(baseline) {
    const old=spawnSync('git',['show','HEAD:app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiWallpaperPage.kt'],{cwd:root,encoding:'utf8',windowsHide:true});
    if(old.error) throw old.error;
    assert.equal(old.status,0,old.stderr); page=old.stdout;
  }
  page=page.replace(/\r\n/g,'\n');
  function extract(start,end) {
    const a=page.indexOf(start), b=page.indexOf(end,a);
    assert.ok(a>=0 && b>a,'Production extraction boundary changed: '+start);
    return page.slice(a,b);
  }
  const sources=[
    put('PublishImages.kt','package io.github.lswlc33.zeehowebnext\nimport android.content.Context\nimport org.json.JSONObject\nimport org.json.JSONArray\nimport java.net.URI\n'+
      extract('private fun wallAreaUrl(', 'internal fun couiWallpaperNativeSpec(')+
      extract('private fun wallPublishImages(', '/** 底部')+
      '\nprivate class WallRow\ninternal fun executePublishImages(raw:JSONObject, canvas:WallpaperCanvas)=wallPublishImages(Context(),WallRow(),raw,canvas,CouiFeatureRequestScope())\n'),
    put('Context.kt','package android.content\nclass Context'),
    put('Json.kt',"package org.json\nclass JSONObject { private val data=mutableMapOf<String,Any?>(); fun put(k:String,v:Any?):JSONObject {data[k]=v;return this}; fun opt(k:String)=data[k]; fun optString(k:String)=data[k]?.toString().orEmpty() }\nclass JSONArray { private val data=mutableListOf<Any?>(); constructor(); constructor(text:String) {error(\"STRING_JSON_NOT_USED\")}; fun put(v:Any?):JSONArray {data.add(v);return this}; fun length()=data.size; fun optJSONObject(i:Int)=data.getOrNull(i) as? JSONObject }\n"),
    put('UploadBoundary.kt','package io.github.lswlc33.zeehowebnext\ninternal object CouiWallpaperUpload { const val MAX_SOURCE_BYTES = 24 * 1024 * 1024; data class Image(val fileName:String,val bytes:ByteArray,val width:Int,val height:Int) }'),
    put('Graphics.kt',"package android.graphics\nimport java.io.InputStream\nimport java.io.OutputStream\nobject GraphicsFixture {\n var fail=\"\";var outputSize=16;var compressOk=true;var boundsDecodes=0;var pixelDecodes=0\n val events=mutableListOf<String>();val bitmaps=mutableListOf<Bitmap>();val rectangles=mutableListOf<RectF>();val encodings=mutableListOf<Pair<Bitmap.CompressFormat,Int>>()\n fun reset(){fail=\"\";outputSize=16;compressOk=true;boundsDecodes=0;pixelDecodes=0;events.clear();bitmaps.clear();rectangles.clear();encodings.clear()}\n fun step(name:String){events.add(name);if(fail==name)error(\"SYNTHETIC_\"+name)}\n}\nclass Bitmap(val width:Int,val height:Int,val kind:String) {\n var recycled=0\n init {GraphicsFixture.bitmaps.add(this)}\n enum class Config { ARGB_8888 };enum class CompressFormat { JPEG,PNG }\n fun recycle(){check(recycled++==0){\"DOUBLE_RECYCLE\"}}\n fun compress(format:CompressFormat,quality:Int,out:OutputStream):Boolean {GraphicsFixture.encodings.add(format to quality);GraphicsFixture.step(\"compress\");if(GraphicsFixture.compressOk)out.write(ByteArray(GraphicsFixture.outputSize));return GraphicsFixture.compressOk}\n companion object {\n  fun createScaledBitmap(source:Bitmap,width:Int,height:Int,filter:Boolean):Bitmap {GraphicsFixture.step(\"scaled\");return if(width==source.width&&height==source.height)source else Bitmap(width,height,\"scaled\")}\n  fun createBitmap(source:Bitmap,left:Int,top:Int,width:Int,height:Int):Bitmap {GraphicsFixture.step(\"create\");return if(left==0&&top==0&&width==source.width&&height==source.height)source else Bitmap(width,height,\"cropped\")}\n  fun createBitmap(width:Int,height:Int,config:Config):Bitmap {GraphicsFixture.step(\"create\");return Bitmap(width,height,\"target\")}\n }\n}\nobject BitmapFactory {\n class Options {var inJustDecodeBounds=false;var outWidth=-1;var outHeight=-1;var inSampleSize=1;var inPreferredConfig=Bitmap.Config.ARGB_8888}\n fun decodeStream(input:InputStream):Bitmap? {val bytes=input.readBytes();return decodeByteArray(bytes,0,bytes.size,null)}\n fun decodeByteArray(bytes:ByteArray,offset:Int,length:Int,options:Options?=null):Bitmap? {\n  val valid=length>=12&&java.nio.ByteBuffer.wrap(bytes,offset,12).int==0x53594E49\n  val w=if(valid)java.nio.ByteBuffer.wrap(bytes,offset+4,4).int else -1\n  val h=if(valid)java.nio.ByteBuffer.wrap(bytes,offset+8,4).int else -1\n  if(options?.inJustDecodeBounds==true){GraphicsFixture.boundsDecodes++;GraphicsFixture.step(\"bounds\");options.outWidth=w;options.outHeight=h;return null}\n  GraphicsFixture.pixelDecodes++;GraphicsFixture.step(\"pixel\")\n  return if(w>0&&h>0)Bitmap(w,h,\"decoded\") else null\n }\n}\nclass RectF(val left:Float,val top:Float,val right:Float,val bottom:Float)\nclass Paint(flags:Int) {companion object {const val FILTER_BITMAP_FLAG=2}}\nobject Color {const val BLACK=-16777216}\nclass Canvas(bitmap:Bitmap) {fun drawColor(color:Int){};fun drawBitmap(source:Bitmap,src:Any?,dest:RectF,paint:Paint){GraphicsFixture.rectangles.add(dest);GraphicsFixture.step(\"draw\")}}\n"),
    path.join(src,'CouiIo.kt'),path.join(src,'CouiWallpaperCanvasPolicy.kt'),path.join(src,'CouiFeatureRequestScope.kt'),path.join(root,'test/CouiWallpaperImageBoundsContract.kt')
  ];
  const javac = path.join(path.dirname(java),process.platform === 'win32' ? 'javac.exe' : 'javac');
  const compiled = spawnSync(javac,['-encoding','UTF-8','-d',classes,
    path.join(root,'test/CouiKotlinHttpLogStub.java'),path.join(src,'NetworkHttp.java')],
    {encoding:'utf8',windowsHide:true,timeout:60000});
  if(compiled.error) throw compiled.error;
  assert.equal(compiled.status,0,compiled.stderr || 'NetworkHttp fixture compile failed');
  const runtime=[classes,std,annotations].join(path.delimiter);
  console.log('Wallpaper image bounds: '+(baseline?'HEAD baseline':'working tree')+'; production function extracted unchanged; metadata-only Android/HTTPS fixtures');
  run(['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,...sources]);
  run(['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Xmx512m','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiWallpaperImageBoundsContractKt']);
} finally {
  const resolved=path.resolve(temp);
  assert.equal(path.dirname(resolved),path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith('coui-wallpaper-image-bounds-'));
  rmSync(resolved,{recursive:true,force:true});
}
