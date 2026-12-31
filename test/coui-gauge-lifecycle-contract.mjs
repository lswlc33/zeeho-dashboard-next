// 编译真实生命周期桥接；只替换 Compose 调度与 Lifecycle，不使用账号、手机或车辆数据。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync, readFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import boundaries from './coui-nearby-auto-boundaries.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiGaugeLifecycle.kt');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
 const folder = path.join(cache, group, artifact);
 for (const candidate of version ? [version] : readdirSync(folder).sort((a,b) => b.localeCompare(a,'en',{numeric:true})))
  for (const hash of readdirSync(path.join(folder, candidate))) {
   const file = path.join(folder, candidate, hash, `${artifact}-${candidate}.jar`);
   if (existsSync(file)) return file;
  }
 throw Error('缺少本机依赖缓存：' + artifact);
}
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'), coroutines].join(path.delimiter);
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java = path.join(javaHome,'bin',process.platform === 'win32' ? 'java.exe' : 'java');
const temp = mkdtempSync(path.join(tmpdir(),'coui-gauge-lifecycle-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const files = ['ComposeBoundary.kt','LifecycleBoundary.kt'].map(name => {
 const file = path.join(temp,name);
 const text = name === 'LifecycleBoundary.kt' ? boundaries[name].replace(
  'fun addObserver(observer:LifecycleEventObserver){observers+=observer}',
  'fun addObserver(observer:LifecycleEventObserver){observers+=observer;repeat(3){observer.onStateChanged(this,Lifecycle.Event.ON_RESUME)}}',
 ) : boundaries[name];
 writeFileSync(file,text); return file;
});
function execute(args, expectedFailure = false) {
 const result = spawnSync(java,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
 if(result.error) throw result.error;
 if(expectedFailure) {
  assert.notEqual(result.status,0,'修复前生命周期行为必须被拒绝');
  assert.match(result.stdout + result.stderr,/GAUGE_LIFETIME_ASSERT/);
 } else {
  if(result.stdout) process.stdout.write(result.stdout);
  if(result.stderr) process.stderr.write(result.stderr);
  assert.equal(result.status,0,'仪表生命周期契约失败');
 }
}
const generated = path.join(temp,'CouiGaugeLifecycle.kt');
const production = readFileSync(source,'utf8');
function compile(text) {
 writeFileSync(generated,text);
 execute(['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
  '-no-stdlib','-no-reflect','-classpath',[std,annotations,coroutines].join(path.delimiter),'-d',classes,
  ...files,generated,path.join(root,'test/CouiGaugeLifecycleContract.kt')]);
}
const runtime = ['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',
 [classes,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiGaugeLifecycleContractKt'];
try {
 compile(production); execute(runtime);
 const old = production.replace('onDispose { lifecycle.removeObserver(observer) }',
  'onDispose { lifecycle.removeObserver(observer); onRetired() }');
 assert.notEqual(old,production,'必须构造观察器换绑即拆链的旧行为');
 compile(old); execute(runtime,true);
 console.log('PASS：观察器换绑即拆链的旧行为被行为测试拒绝');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
 rmSync(temp,{recursive:true,force:true});
}
