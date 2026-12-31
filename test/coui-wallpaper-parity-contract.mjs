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
const executable=name=>process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')) : name;
const java=executable('java'), javac=executable('javac');
const localProperties=path.join(root,'app-shell/local.properties');
const sdkConfig=existsSync(localProperties)?readFileSync(localProperties,'utf8').match(/^sdk\.dir=(.+)$/m):null;
const sdk=(process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || sdkConfig?.[1]?.trim() || (existsSync('/opt/android-sdk')?'/opt/android-sdk':path.join(homedir(),'Android/Sdk'))).replaceAll('\\',path.sep);
const android=path.join(sdk,'platforms/android-37.0/android.jar');
for(const p of [android,...(process.env.JAVA_HOME?[java,javac]:[])]) assert.ok(existsSync(p),'缺少本机文件：'+p);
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
 nativeSources.push(put('io/github/lswlc33/zeehowebnext/AppLog.java',`package io.github.lswlc33.zeehowebnext;
 final class AppLog { static final class NetworkRequest {
 public void executing(){} public void sent(){} public void headers(int code){}
 public void complete(String code,boolean ok,boolean unknown){} public void failed(String reason){}
 public void cancelled(){} public void timeout(){} } }`));
 nativeSources.push(put('io/github/lswlc33/zeehowebnext/NetworkHttp.java',`package io.github.lswlc33.zeehowebnext;
 final class NetworkHttp { static AppLog.NetworkRequest start(String alias,String method){return new AppLog.NetworkRequest();} }`));
 const activity=readFileSync(path.join(src,'WallpaperActivity.java'),'utf8');
 const ids=[...new Set([...activity.matchAll(/R\.string\.(\w+)/g)].map(m=>m[1]))];
 nativeSources.push(put('io/github/lswlc33/zeehowebnext/R.java','package io.github.lswlc33.zeehowebnext; final class R {static final class string {'+ids.map((id,i)=>'static final int '+id+'='+(i+1)+';').join('')+'}}'));
 for(const name of ['WallpaperActivity.java','WallpaperLocalPackage.java','WallpaperWire.java','CouiWallpaperReceipt.java','CouiWallpaperManualRoute.java','vehiclelink/CastProfile.java','vehiclelink/CastErrors.java','vehiclelink/CastP2pLink.java','vehiclelink/CastStatusSocket.java','vehiclelink/EasyConnDiscovery.java','vehiclelink/PxcWire.java','vehiclelink/VehicleLinkPermissions.java','InstrumentSocketDiagnostics.java']) nativeSources.push(path.join(src,name));
 run(javac,['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',[android,gson].join(path.delimiter),'-d',classes,...nativeSources]);
 const runtimeSources=Object.entries(runtimeFixtures).map(([name,text])=>put(name,text));
 run(javac,['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','--release','17','-cp',[classes,android,gson].join(path.delimiter),'-d',classes,...runtimeSources,path.join(contract,'WallpaperNativeContract.java')]);
 run(java,['-Dfile.encoding=UTF-8','-Djava.awt.headless=true','-cp',[classes,gson,android].join(path.delimiter),'io.github.lswlc33.zeehowebnext.WallpaperNativeContract',path.join(temp,'packages')]);
 const repo=put('CouiRepository.kt',repositoryFixture);
 const sources=['CouiModels.kt','CouiRangePolicy.kt','CouiWallpaperCanvasPolicy.kt','WallpaperTransform.kt','WallpaperCloudReview.kt','CouiWallpaperIdentity.kt','CouiWallpaperCloudReceipt.kt'].map(n=>path.join(src,n));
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
 assert.ok(page.includes('guard = { publishingJob.ensureActive(); requestScope.checkCurrent(); check(wallCurrent('),'发布取消、页面租约与身份 guard 必须接入');
 assert.ok(editor.includes('withTimeout(30_000)') && upload.includes('continuation.invokeOnCancellation') && upload.includes('input.getAndSet(null)?.close()'),'裁剪超时取消关闭输入');
 assert.ok(activity.includes('prepareImages(handoff)') && activity.includes('confirmedGeneration') && activity.includes('CouiWallpaperReceipt.verified('),'本地打包、确认代次、成功回执已接线');
 assert.match(market, /val refresh = listReload != ui\.handledReload\s+ui\.handledReload = listReload[\s\S]*?api\.list\(api\.base\(\), token, filter, null, refresh = refresh\)/, '仅本次刷新绕过列表缓存');
 console.log('Wallpaper UI/lifetime wiring: 8 passed');
 const transfer=readFileSync(path.join(src,'WallpaperTransferJobs.java'),'utf8');
 const publisher=readFileSync(path.join(src,'CouiWallpaperPublish.kt'),'utf8');
 const lanSink=transfer.slice(transfer.indexOf('    private void log('),transfer.indexOf('    private String snapshot('));
 assert.ok(lanSink.includes('AppLog.application(app, "wallpaper-lan").withRun(j.ticket)')&&lanSink.includes('AppLog.event(j.logScope, "network"'),'LAN日志复用AppLog和随机任务关联ID');
 for(const key of ['transport','elapsedMs','bytes','fileBytes','attempt','httpStatus','redirects','requestWritten','timeout','error'])assert.ok(lanSink.includes('.put("'+key+'",'),'LAN阶段指标保留：'+key);
 for(const unsafe of ['j.vin','j.wifiSsid','j.spec','getMessage()','getAbsolutePath()','getName()'])assert.ok(!lanSink.includes(unsafe),'LAN导出不能读取敏感值：'+unsafe);
 assert.ok(transfer.includes('stage != WallpaperWire.Stage.SENDING')&&transfer.includes('op.diagnosticError = diagnosticFailure(failure)'),'LAN按ACK阶段节流且错误使用固定分类');
 const cancel=transfer.slice(transfer.indexOf('    private void cancelJob('),transfer.indexOf('    private static void deleteDirectory('));
 assert.ok(cancel.indexOf('log(j, j.operation, "cancelled"')<cancel.indexOf('j.cancelled = true'),'取消在代次失效前记录');
 const publishSink=page.slice(page.indexOf('diagnostic = { event ->'),page.indexOf('guard = { publishingJob.ensureActive();'));
 assert.ok(publishSink.includes('AppLog.event(publishLog, "network"')&&page.includes('"wallpaper-publish").withRun(java.util.UUID.randomUUID().toString())'),'发布复用AppLog并隔离随机run');
 for(const unsafe of ['owner.','row.','token','manifest','message','main.bytes','fileName'])assert.ok(!publishSink.includes(unsafe),'发布sink不能复制敏感输入：'+unsafe);
 assert.ok(publisher.includes('private val diagnostic: (Diagnostic) -> Unit')&&publisher.includes('diagnostic(event.copy(elapsedMs')&&!publisher.includes('diagnostic(failure'),'发布只传固定阶段和数值DTO');
 console.log('Wallpaper LAN/exportable diagnostics wiring: 8 contracts passed (static wiring only; publisher runtime covered separately)');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));
 rmSync(temp,{recursive:true,force:true});
}
