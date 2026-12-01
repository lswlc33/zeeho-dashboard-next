// 离线执行完整生产 Publish；仅 HTTPS/图片边界替换为可控夹具，不连接真实网络、不启动 Gradle。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(folder,candidate))) {
      const file = path.join(folder,candidate,hash,artifact+'-'+candidate+'.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: '+artifact);
}
const executable = name => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME,'bin',name+(process.platform === 'win32'?'.exe':'')) : name;
const java = executable('java');
const javac = executable('javac');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const gson = jar('com.google.code.gson','gson');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-publish-cancellation-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const put = (file,text) => { const target=path.join(temp,file);mkdirSync(path.dirname(target),{recursive:true});writeFileSync(target,text);return target; };
const javaFiles = Object.entries(jsonStubs).map(([file,text])=>put(file,text));
javaFiles.push(put('androidx/annotation/WorkerThread.java','package androidx.annotation; public @interface WorkerThread {}'));
const images = put('PublishImageBoundary.kt',String.raw`package io.github.lswlc33.zeehowebnext
internal object CouiWallpaperUpload { data class Image(val fileName:String,val bytes:ByteArray,val width:Int,val height:Int) }
`);
const sourceDir = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const source = process.env.COUI_PUBLISH_SOURCE || path.join(sourceDir,'CouiWallpaperPublish.kt');
function run(executable,args) {
  const result=spawnSync(executable,args,{encoding:'utf8',timeout:60000,maxBuffer:3*1024*1024,windowsHide:true});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);
  assert.equal(result.status,0,result.stderr||'Publish regression failed');
}
try {
  run(javac,['-J-Duser.language=en','-J-Duser.country=US','-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles,
    path.join(root,'test/CouiKotlinHttpLogStub.java'),path.join(sourceDir,'NetworkHttp.java')]);
  const runtime=[classes,std,annotations,coroutines,gson].join(path.delimiter);
  run(java,['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',runtime,'-d',classes,
    source,path.join(sourceDir,'CouiFeatureRequestScope.kt'),path.join(sourceDir,'CouiWallpaperCanvasPolicy.kt'),images,path.join(root,'test/CouiWallpaperPublishCancellationContract.kt')]);
  run(java,['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiWallpaperPublishCancellationContractKt']);
} finally {
  const resolved=path.resolve(temp);
  assert.equal(path.dirname(resolved),path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith('coui-publish-cancellation-'));
  rmSync(resolved,{recursive:true,force:true});
}
