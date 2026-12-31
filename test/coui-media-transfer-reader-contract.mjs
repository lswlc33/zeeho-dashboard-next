// Offline production-source compilation; Android boundaries never use accounts, vehicles, root or network.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true})))
    for (const hash of readdirSync(path.join(folder,candidate))) {
      const file = path.join(folder,candidate,hash,artifact+'-'+candidate+'.jar');
      if (existsSync(file)) return file;
    }
  throw Error('Missing cached jar: '+artifact);
}
const jdk = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java = path.join(jdk,'bin',process.platform === 'win32' ? 'java.exe' : 'java');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const sourceDir = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source = process.env.COUI_MEDIA_TRANSFER_SOURCE || path.join(sourceDir,'CouiMediaTransfer.kt');
const baselineHead = process.argv.includes('--baseline-head');
const allocationOnly = baselineHead || process.argv.includes('--allocation-only');
const temp = mkdtempSync(path.join(tmpdir(),'coui-media-transfer-contract-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (name,text) => { const file=path.join(temp,name);mkdirSync(path.dirname(file),{recursive:true});writeFileSync(file,text);return file; };
function run(args) {
  const result = spawnSync(java,args,{encoding:'utf8',timeout:90000,maxBuffer:3*1024*1024,windowsHide:true});
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Media transfer production contract failed');
}
try {
  let productionSource = source;
  if (baselineHead) {
    const old = spawnSync('git',['show','HEAD:app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMediaTransfer.kt'],
      {cwd:root,encoding:'utf8',windowsHide:true});
    if(old.error) throw old.error;
    assert.equal(old.status,0,old.stderr);
    productionSource = put('CouiMediaTransfer.kt',old.stdout);
  }
  const clip = readFileSync(path.join(sourceDir,'CouiAudioClip.kt'),'utf8').replace(/\r\n/g,'\n');
  const magicStart = clip.indexOf('    fun looksLikeAudio(');
  const magicEnd = clip.indexOf('\n    /**',magicStart);
  assert.ok(magicStart >= 0 && magicEnd > magicStart,'Production magic validation boundary changed');
  const boundaries = [
    put('Uri.kt',String.raw`package android.net
class Uri(val value:String) { companion object { fun fromFile(file:java.io.File)=Uri(file.toURI().toString()) } }
`),
    put('Context.kt',String.raw`package android.content
open class Context { val contentResolver=ContentResolver() }
class Cursor:java.io.Closeable { fun moveToFirst()=false; fun getString(index:Int):String?=null; override fun close() {} }
class ContentResolver {
 fun query(uri:android.net.Uri,p:Array<String>,s:String?,a:Array<String>?,sort:String?):Cursor?=null
 fun openInputStream(uri:android.net.Uri):java.io.InputStream?=error("UNEXPECTED_PROVIDER_READ")
 fun getType(uri:android.net.Uri):String?=null
}
`),
    put('OpenableColumns.kt','package android.provider\nobject OpenableColumns { const val DISPLAY_NAME="display_name" }'),
    put('Json.kt','package org.json\nclass JSONObject { fun put(key:String,value:Any?):JSONObject=this }'),
    put('Metadata.kt',String.raw`package android.media
class MediaMetadataRetriever {
 companion object {
  const val METADATA_KEY_DURATION=9
  var duration:String?="1000"; var sourceCalls=0; var released=0
  var failSource=false; var failExtract=false; var failRelease=false
  fun reset() { duration="1000";sourceCalls=0;released=0;failSource=false;failExtract=false;failRelease=false }
 }
 fun setDataSource(path:String) { sourceCalls++;if(failSource) error("SYNTHETIC_SOURCE_FAILURE") }
 fun setDataSource(context:android.content.Context,uri:android.net.Uri) { sourceCalls++;if(failSource) error("SYNTHETIC_SOURCE_FAILURE") }
 fun extractMetadata(key:Int):String? { if(failExtract) error("SYNTHETIC_METADATA_FAILURE");return duration }
 fun release() { released++;if(failRelease) error("SYNTHETIC_RELEASE_FAILURE") }
}
`),
    put('AudioBoundary.kt',String.raw`package io.github.lswlc33.zeehowebnext
internal object CouiAudioUpload { data class Picked(val bytes:ByteArray,val fileName:String,val mime:String,val sha256:String) }
internal class CouiReply
internal class CouiRepository { suspend fun call(method:String,body:org.json.JSONObject):CouiReply=error("NETWORK_DISABLED") }
internal fun ByteArray.sha256Hex():String=java.security.MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }
internal object CouiAudioClip {
`+clip.slice(magicStart,magicEnd)+'\n}'),
  ];
  const runtime=[classes,std,annotations,coroutines].join(path.delimiter);
  const contracts=[path.join(root,'test/CouiMediaTransferAllocationContract.kt')];
  if(!allocationOnly) contracts.push(path.join(root,'test/CouiMediaTransferReaderContract.kt'));
  run(['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect',
    '-jvm-target','17','-classpath',runtime,'-d',classes,productionSource,path.join(sourceDir,'CouiIo.kt'),...boundaries,...contracts]);
  const execute=name=>run(['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.'+name+'Kt']);
  execute('CouiMediaTransferAllocationContract');
  if(!allocationOnly) execute('CouiMediaTransferReaderContract');
} finally {
  assert.equal(path.dirname(path.resolve(temp)),path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-media-transfer-contract-'));
  rmSync(temp,{recursive:true,force:true});
}
