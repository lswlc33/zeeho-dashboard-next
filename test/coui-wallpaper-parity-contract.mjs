// 离线执行生产壁纸策略、串行云回执、PNG 打包、协议与回执生命周期；不运行 Gradle/网络/真机。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import {javaFixtures,runtimeFixtures,repositoryFixture} from './coui-wallpaper-parity/fixtures.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const contract=path.join(root,'test/coui-wallpaper-parity');
const cache=path.join(process.env.GRADLE_USER_HOME || path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,artifact,version) {
 const base=path.join(cache,group,artifact);
 for(const v of version?[version]:readdirSync(base).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(base,v))) {
   const file=path.join(base,v,hash,artifact+'-'+v+'.jar'); if(existsSync(file)) return file;
  }
 throw Error('缺少本机依赖：'+group+':'+artifact);
}
const javaHome=process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java=path.join(javaHome,'bin/java.exe'), javac=path.join(javaHome,'bin/javac.exe');
const sdkConfig=readFileSync(path.join(root,'app-shell/local.properties'),'utf8').match(/^sdk\.dir=(.+)$/m);
const sdk=(process.env.ANDROID_HOME || sdkConfig?.[1]?.trim() || 'E:/Android/Sdk').replaceAll('\\',path.sep);
const android=path.join(sdk,'platforms/android-37.0/android.jar');
for(const p of [java,javac,android]) assert.ok(existsSync(p),'缺少本机文件：'+p);
const gson=jar('com.google.code.gson','gson');
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm','1.11.0');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-wallpaper-contract-'));
const classes=path.join(temp,'classes'); mkdirSync(classes);
function put(relative,text) { const p=path.join(temp,relative); mkdirSync(path.dirname(p),{recursive:true});writeFileSync(p,text);return p; }
function run(executable,args) {
 const result=spawnSync(executable,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024,windowsHide:true});
 if(result.error) throw result.error;
 if(result.stdout) process.stdout.write(result.stdout);
 if(result.status!==0) throw Error(result.stderr || '退出码 '+result.status);
}
try {
 const nativeSources=[];
 const jsonBoundary={...jsonStubs,
  'org/json/JSONException.java':'package org.json; public class JSONException extends RuntimeException { public JSONException(String message){super(message);} }',
  'org/json/JSONObject.java':jsonStubs['org/json/JSONObject.java'].replace('public Object opt(String key)', 'public Object get(String key) { if(!has(key)) throw new JSONException("missing "+key); return opt(key); } public Object opt(String key)'),
 };
 for(const [name,text] of Object.entries({...jsonBoundary,...javaFixtures})) nativeSources.push(put(name,text));
 const activity=readFileSync(path.join(src,'WallpaperActivity.java'),'utf8');
 const ids=[...new Set([...activity.matchAll(/R\.string\.(\w+)/g)].map(m=>m[1]))];
 nativeSources.push(put('io/github/lswlc33/zeehowebnext/R.java','package io.github.lswlc33.zeehowebnext; final class R {static final class string {'+ids.map((id,i)=>'static final int '+id+'='+(i+1)+';').join('')+'}}'));
 for(const name of ['WallpaperActivity.java','WallpaperLocalPackage.java','WallpaperWire.java','CouiWallpaperReceipt.java','CouiWallpaperManualRoute.java','cast/CastProfile.java','cast/CastErrors.java']) nativeSources.push(path.join(src,name));
 run(javac,['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',[android,gson].join(path.delimiter),'-d',classes,...nativeSources]);
 const runtimeSources=Object.entries(runtimeFixtures).map(([name,text])=>put(name,text));
 run(javac,['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',[classes,android,gson].join(path.delimiter),'-d',classes,...runtimeSources,path.join(contract,'WallpaperNativeContract.java')]);
 run(java,['-Dfile.encoding=UTF-8','-Djava.awt.headless=true','-cp',[classes,gson,android].join(path.delimiter),'io.github.lswlc33.zeehowebnext.WallpaperNativeContract',path.join(temp,'packages')]);
 const repo=put('CouiRepository.kt',repositoryFixture);
 const sources=['CouiModels.kt','CouiWallpaperCanvasPolicy.kt','WallpaperTransform.kt','WallpaperCloudReview.kt','CouiWallpaperIdentity.kt','CouiWallpaperCloudReceipt.kt'].map(n=>path.join(src,n));
 const classpath=[classes,android,gson,std,annotations,coroutines].join(path.delimiter);
 run(java,['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',classpath,'-d',classes,...sources,repo,path.join(contract,'CouiWallpaperContract.kt'),path.join(contract,'WallpaperTransformContract.kt')]);
 run(java,['-Dfile.encoding=UTF-8','-cp',classpath,'io.github.lswlc33.zeehowebnext.CouiWallpaperContractKt']);
 run(java,['-Dfile.encoding=UTF-8','-cp',classpath,'io.github.lswlc33.zeehowebnext.WallpaperTransformContractKt']);
 // 只有 UI/生命周期接线用源码契约，算法/回执/协议/打包均执行上方生产代码。
 const market=readFileSync(path.join(src,'CouiWallpaperMarket.kt'),'utf8');
 const page=readFileSync(path.join(src,'CouiWallpaperPage.kt'),'utf8');
 const editor=readFileSync(path.join(src,'CouiWallpaperEditor.kt'),'utf8');
 const upload=readFileSync(path.join(src,'CouiWallpaperUpload.kt'),'utf8');
 assert.ok(!page.includes("if (!sent.ok)"),"所有壁纸云写必须判 ok && data!==false");
 assert.ok(!market.includes('repository.call("wallpaper_use"') && !market.includes('repository.call("wallpaper_progress"'),'商城应用必须走原生 VERIFY');
 assert.ok(market.includes('if (shared) {') && market.includes('couiWallpaperLocalIntent(') && market.includes('syncVerifiedWallpaper('),'共享/车主均接入原生结果');
 assert.ok(page.includes('CouiWallpaperReceipt.reconcile(') && page.includes('CouiWallpaperReceipt.deleted(') && page.includes('CouiWallpaperReceipt.clear('),'列表确认/删除/默认清理已接线');
 assert.ok(page.includes('guard = { publishingJob.ensureActive(); check(wallCurrent('),'发布取消 guard 必须接入');
 assert.ok(editor.includes('withTimeout(30_000)') && upload.includes('continuation.invokeOnCancellation') && upload.includes('input.getAndSet(null)?.close()'),'裁剪超时取消关闭输入');
 assert.ok(activity.includes('prepareImages(handoff)') && activity.includes('confirmedGeneration') && activity.includes('CouiWallpaperReceipt.verified('),'本地打包、确认代次、成功回执已接线');
 console.log('Wallpaper UI/lifetime wiring: 7 passed');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));
 rmSync(temp,{recursive:true,force:true});
}
