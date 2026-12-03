// Compiles the production file-private network block without Compose; never opens real network or accounts.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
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
const executable = name => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME,'bin',name+(process.platform === 'win32'?'.exe':'')) : name;
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const gson = jar('com.google.code.gson','gson');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'),
  jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const sourcePath = process.env.COUI_AUDIO_MARKET_SOURCE || path.join(root,
  'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAudioMarketPage.kt');
const source = readFileSync(sourcePath,'utf8');
const marketRoute = readFileSync(path.join(path.dirname(sourcePath), 'MarketRoute.java'), 'utf8');
const marketHost = marketRoute.match(/static final String HOST = "([a-z0-9.-]+)";/)?.[1];
assert.ok(marketHost, 'Production market host missing');
const start = source.indexOf('private object MarketAudioDownloader {');
const end = source.indexOf('/** 时长格式化',start);
assert.ok(start >= 0 && end > start,'Production audio network helper boundaries changed; inspect and update this harness.');
const previewStart = source.indexOf('private class MarketAudioPreviewLog(');
const previewEnd = source.indexOf('/** 只接受安全的 HTTPS', previewStart);
assert.ok(previewStart >= 0 && previewEnd > previewStart, 'Production preview log helper boundary changed.');
const production = source.slice(previewStart, previewEnd) + '\n' + source.slice(start,end);
assert.equal((production.match(/private fun fetchAudioHidden\(/g)||[]).length,1);
const temp = mkdtempSync(path.join(tmpdir(),'coui-audio-market-http-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (name,text) => { const file = path.join(temp,name); mkdirSync(path.dirname(file),{recursive:true});writeFileSync(file,text);return file; };
function run(command,args) {
  const result = spawnSync(command,args,{encoding:'utf8',timeout:90000,maxBuffer:3*1024*1024,windowsHide:true});
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  assert.equal(result.status,0,result.stderr || 'Audio HTTP contract failed');
}
try {
  const javaFiles = Object.entries(jsonStubs).map(([name,text]) => put(name,
    name.endsWith('/JSONArray.java') ? text.replace('public String getString(int index)',
      'public String optString(int index) { Object v=opt(index);return v==null?"":String.valueOf(v); } public String getString(int index)') : text));
  javaFiles.push(put('android/content/Context.java','package android.content; public class Context {}'));
  javaFiles.push(path.join(root,'test/CouiKotlinHttpLogStub.java'),
    path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/NetworkHttp.java'));
  run(executable('javac'),['-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles]);
  const boundary = [
    'package io.github.lswlc33.zeehowebnext',
    'import android.content.Context',
    'import org.json.JSONObject',
    'import java.net.HttpURLConnection',
    'import java.net.URI',
    'import java.net.URL',
    'import java.util.concurrent.CancellationException',
    `internal object MarketRoute { const val HOST = "${marketHost}" }`,
    'internal object CouiAudioUpload { const val MAX_BYTES=200*1024; data class Picked(val bytes:ByteArray,val fileName:String,val mime:String,val sha256:String) }',
    'internal object CouiAudioTranscode { fun transcode(c:Context,p:CouiAudioUpload.Picked,max:Int):CouiAudioUpload.Picked? = p.copy(bytes=p.bytes.copyOf(max)) }',
    'internal fun ByteArray.sha256Hex():String = java.security.MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }',
  ].join('\n');
  const unit = put('AudioMarketHttp.kt',boundary+'\n'+production+'\n'+readFileSync(path.join(root,'test/CouiAudioMarketHttpContract.kt'),'utf8'));
  const runtime = [classes,std,annotations,gson].join(path.delimiter);
  run(executable('java'),['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,unit,path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiFeatureRequestScope.kt')]);
  run(executable('java'),['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,
    'io.github.lswlc33.zeehowebnext.AudioMarketHttpKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)),path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-audio-market-http-'));
  rmSync(temp,{recursive:true,force:true});
}
