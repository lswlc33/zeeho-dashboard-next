// 提取生产页面实际时间表达式并编译生产 GaugePolicy；持续来帧时真实执行 Compose 状态边界。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync, readFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import boundaries from './coui-nearby-auto-boundaries.mjs';
import json from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
 const dir = path.join(cache,group,artifact);
 for (const candidate of version ? [version] : readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for (const hash of readdirSync(path.join(dir,candidate))) {
   const file=path.join(dir,candidate,hash,`${artifact}-${candidate}.jar`); if(existsSync(file)) return file;
  }
 throw Error('缺少本机缓存：'+artifact);
}
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const coroutines=jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const gson=jar('com.google.code.gson','gson');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const javaHome=process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const executable=name=>path.join(javaHome,'bin',name+(process.platform==='win32'?'.exe':''));
const temp=mkdtempSync(path.join(tmpdir(),'coui-gauge-clock-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
function put(name,text) { const file=path.join(temp,name);mkdirSync(path.dirname(file),{recursive:true});writeFileSync(file,text);return file; }
const fixtures=Object.entries(json).map(([name,text])=>put(name,text));
const compose=put('ComposeBoundary.kt',boundaries['ComposeBoundary.kt']);
const generated=path.join(temp,'GaugeClockAdapter.kt');
function execute(name,args,old=false) {
 const result=spawnSync(executable(name),args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
 if(result.error)throw result.error;
 if(old) {
  assert.notEqual(result.status,0,'旧版缓存时钟必须被连续数据行为测试拒绝');
  assert.match(result.stdout+result.stderr,/GAUGE_CLOCK_ASSERT/);
 } else {
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);
  assert.equal(result.status,0,'仪表显示时钟契约失败');
 }
}
const ui=readFileSync(path.join(source,'CouiGaugePage.kt'),'utf8');
const declaration=ui.match(/^    (?:val|var) now[^\n]+/m)?.[0].trim();
assert.ok(declaration,'必须提取生产页面实际显示时钟');
assert.ok(ui.includes('delay(1000); environmentRevision++'),'无新帧时保留秒级过期检查');
function compile(clock) {
 const cached=clock.includes('remember');
 const text=`package io.github.lswlc33.zeehowebnext
import androidx.compose.runtime.*
import org.json.JSONObject
internal data class GaugeClockRender(val renderedAt:Long,val speed:Double?,val soc:Double?,val mode:Double?,val status:String)
@Composable internal fun renderGaugeClock(value:JSONObject,environmentRevision:Int):GaugeClockRender {
 ${clock.replaceAll('System.currentTimeMillis()','GaugeClockProbe.currentTimeMillis()')}
 ${cached ? 'var previousPulse by remember { mutableIntStateOf(environmentRevision) }; if (previousPulse != environmentRevision) { previousPulse=environmentRevision; now=GaugeClockProbe.currentTimeMillis() }' : ''}
 return GaugeClockRender(now,CouiGaugePolicy.metric(value,"speedKph",now),CouiGaugePolicy.metric(value,"socPercent",now),CouiGaugePolicy.metric(value,"modeRaw",now),CouiGaugePolicy.status(value,now))
}
`;
 writeFileSync(generated,text);
 execute('java',['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
  '-no-stdlib','-no-reflect','-classpath',[classes,gson,std,annotations,coroutines].join(path.delimiter),'-d',classes,
  compose,generated,path.join(root,'test/CouiGaugeDisplayClockContract.kt')]);
}
const runtime=['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',
 [classes,gson,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiGaugeDisplayClockContractKt'];
try {
 execute('javac',['-encoding','UTF-8','-cp',gson,'-d',classes,...fixtures,path.join(source,'CouiGaugePolicy.java')]);
 compile(declaration);execute('java',runtime);
 compile('var now by remember { mutableLongStateOf(System.currentTimeMillis()) }');execute('java',runtime,true);
 console.log('PASS：秒级缓存时间导致的连续数据闪烁被行为测试检出');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});
}
