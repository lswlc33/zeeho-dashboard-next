// 生产投影/身份guard/BLE函数隔离执行；只需本机JDK和现有依赖缓存，不用旧树、不运行Gradle。
import assert from 'node:assert/strict';
import {existsSync,readdirSync,mkdtempSync,mkdirSync,rmSync,writeFileSync,readFileSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import boundaries from './coui-widget-nearby-boundaries.mjs';
import nearbyAutoBoundaries from './coui-nearby-auto-boundaries.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
 const directory=path.join(cache,group,artifact);
 for(const candidate of version?[version]:readdirSync(directory).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(directory,candidate))) {
   const file=path.join(directory,candidate,hash,artifact+'-'+candidate+'.jar'); if(existsSync(file)) return file;
  }
 throw Error('Missing cached jar: '+artifact);
}
const javaHome=process.env.JAVA_HOME;
const java=javaHome?path.join(javaHome,'bin',process.platform==='win32'?'java.exe':'java'):'java';
const javac=javaHome?path.join(javaHome,'bin',process.platform==='win32'?'javac.exe':'javac'):'javac';
const jdkProbe=spawnSync(javac,['-version'],{encoding:'utf8'});
assert.ok(!jdkProbe.error && jdkProbe.status===0,'需要本机 JDK：请设置 JAVA_HOME 或将 javac 加入 PATH；无需旧仓库。');
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const gson=jar('com.google.code.gson','gson');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),
 jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);

const coroutine=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const temp=mkdtempSync(path.join(tmpdir(),'coui-widget-nearby-contract-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
const sources=[];
for(const [file,text] of Object.entries({...jsonStubs,...boundaries,...nearbyAutoBoundaries})) {
 const full=path.join(temp,file);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text);sources.push(full);
}
const widget=readFileSync(path.join(source,'WidgetCar.java'),'utf8');
assert.match(widget,/final Context app = c\.getApplicationContext\(\)/,'旧桥异步入口只保存appContext');
assert.match(widget,/CUSTOM_IO\.execute\(\(\) -> applyCustom\(app,/,'旧桥队列不捕获Activity context');
const home=readFileSync(path.join(source,'CouiHomePage.kt'),'utf8');
assert.match(home,/syncCouiWidgetCar\(context, state\) \{ repository\.state\.value \}/,'首页传入repository provider');
const mediaHost=readFileSync(path.join(source,'AndroidMediaHostPort.kt'),'utf8');
const saveArtwork=mediaHost.slice(mediaHost.indexOf("override suspend fun saveArtwork"),mediaHost.indexOf("override suspend fun copyText"));
assert.match(saveArtwork,/CouiVehicleStyle\.write[\s\S]*if \(!written\) return false[\s\S]*scope\.launch[\s\S]*projectWidgetCar\(app, frame, choice,/, '仅在保存成功后由宿主同步所选立绘');
assert.match(saveArtwork,/now\.accountEpoch == identity\.accountEpoch &&\s*now\.vehicleEpoch == identity\.vehicleEpoch && nativeMatches\(frame, now\)/, '核对共享仓库代次及原生会话');
const commands=[
 {command:javac,args:['-encoding','UTF-8','-cp',gson,'-d',classes,...sources.filter(x=>x.endsWith('.java'))]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
  '-no-stdlib','-no-reflect','-classpath',[classes,gson,std,annotations,coroutine].join(path.delimiter),'-d',classes,
  path.join(source,'CouiModels.kt'),path.join(source,'CouiRangePolicy.kt'),path.join(source,'CouiWidgetCarProjection.kt'),path.join(source,'CouiNearbyVehicle.kt'),path.join(source,'CouiNearbyPolicy.kt'),
  ...sources.filter(x=>x.endsWith('.kt')),path.join(root,'test/CouiWidgetNearbyContract.kt'),path.join(root,'test/CouiNearbyAutoContract.kt')]},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,gson,std,coroutine].join(path.delimiter),
  'io.github.lswlc33.zeehowebnext.CouiWidgetNearbyContractKt']},
 {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,gson,std,coroutine].join(path.delimiter),
  'io.github.lswlc33.zeehowebnext.CouiNearbyAutoContractKt']},
];
if(process.argv[2]==='--prepare'){
 assert.ok(process.argv[3],'Provide command manifest path');writeFileSync(process.argv[3],JSON.stringify(commands,null,2));console.log('Prepared offline commands:',process.argv[3]);
}else{
 try {for(const {command,args} of commands){const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);assert.equal(result.status,0,'Widget/Nearby contract failed');}}
 finally {assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep),'Cleanup must remain in the temporary directory');rmSync(temp,{recursive:true,force:true});}
}
