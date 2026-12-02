// Compiles the complete production upload and request scope; all HTTP and accounts are synthetic.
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
const temp = mkdtempSync(path.join(tmpdir(),'coui-audio-upload-http-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (name,text) => { const file = path.join(temp,name); mkdirSync(path.dirname(file),{recursive:true});writeFileSync(file,text);return file; };
function run(command,args) {
  const result = spawnSync(command,args,{encoding:'utf8',timeout:90000,maxBuffer:3*1024*1024,windowsHide:true});
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  assert.equal(result.status,0,result.stderr || 'Audio upload HTTP contract failed');
}
try {
  const javaFiles = Object.entries(jsonStubs).map(([name,text]) => put(name,
    name.endsWith('/JSONArray.java') ? text.replace('public String getString(int index)',
      'public String optString(int index) { Object v=opt(index);return v==null?"":String.valueOf(v); } public String getString(int index)') : text));
  const androidStubs = {
    'android/content/Context.java': 'package android.content; import java.util.*; import android.net.Uri; public class Context { public static final int MODE_PRIVATE=0; private final Map<String,Preferences> stores=new HashMap<>(); public Resolver getContentResolver(){return new Resolver();} public Preferences getSharedPreferences(String name,int mode){return stores.computeIfAbsent(name,k->new Preferences());} public static class Preferences { private final Map<String,Boolean> values=new HashMap<>(); public boolean getBoolean(String key,boolean fallback){return values.getOrDefault(key,fallback);} public Preferences edit(){return this;} public Preferences putBoolean(String key,boolean value){values.put(key,value);return this;} public boolean commit(){return true;} } public static class Resolver { public String getType(Uri uri){return "audio/mpeg";} public java.io.InputStream openInputStream(Uri uri){return new java.io.ByteArrayInputStream(new byte[]{1});} public Cursor query(Uri uri,String[] fields,String a,String[] b,String c){return new Cursor();} } public static class Cursor implements AutoCloseable { public boolean moveToFirst(){return true;} public String getString(int i){return "synthetic.mp3";} public void close(){} } }',
    'android/net/Uri.java': 'package android.net; public class Uri {}',
    'androidx/annotation/WorkerThread.java': 'package androidx.annotation; public @interface WorkerThread {}',
    'android/provider/OpenableColumns.java': 'package android.provider; public class OpenableColumns { public static final String DISPLAY_NAME="display_name"; }',
    'io/github/lswlc33/zeehowebnext/NativeStore.java': 'package io.github.lswlc33.zeehowebnext; public class NativeStore { public static final Object LOCK=new Object(); }',
  };
  javaFiles.push(...Object.entries(androidStubs).map(([name,text]) => put(name,text)));
  javaFiles.push(path.join(root,'test/CouiKotlinHttpLogStub.java'),
    path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/NetworkHttp.java'));
  run(executable('javac'),['-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles]);
  const unit = path.join(root,'test/CouiAudioUploadHttpContract.kt');
  const production = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAudioUpload.kt');
  const media = readFileSync(path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiMediaPages.kt'),'utf8');
  const callback = media.slice(media.indexOf('        val requested = pickerIdentity'), media.indexOf('    DisposableEffect(player)')).trimEnd().replace(/\n    }$/, '');
  const effectStart = media.indexOf('    LaunchedEffect(selectedUri, identity, audioSourceGeneration) {');
  const effectEnd = media.indexOf('    // End local audio source load.',effectStart);
  assert.ok(effectStart >= 0 && effectEnd > effectStart, 'Production source load boundaries changed');
  const effect = media.slice(effectStart,effectEnd).replace(/^.*\{\r?\n/, '').trimEnd().replace(/\n    }$/, '');
  const send = media.match(/enabled = (!busy && !audioUploadBusy[^\n]+),/)[1];
  let selection = readFileSync(path.join(root,'test/CouiAudioSelectionContract.kt'),'utf8');
  selection = selection.replace('/* PRODUCTION_PICKER_CALLBACK */',callback).replace('/* PRODUCTION_SOURCE_LOAD */',effect).replace('/* PRODUCTION_SEND_ENABLED */',send);
  const selectionUnit = put('AudioSelection.kt',selection);
  const runtime = [classes,std,annotations,gson].join(path.delimiter);
  run(executable('java'),['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,unit,production,selectionUnit,path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiFeatureRequestScope.kt')]);
  run(executable('java'),['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,
    'io.github.lswlc33.zeehowebnext.CouiAudioUploadHttpContractKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)),path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-audio-upload-http-'));
  rmSync(temp,{recursive:true,force:true});
}
