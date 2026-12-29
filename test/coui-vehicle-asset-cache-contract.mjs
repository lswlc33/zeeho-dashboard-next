import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

// Offline: compile the production core, validation, HTTP framing and Android facade.
// Only android.content.Context and the existing logging fixture are replaced.
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const cache=path.join(process.env.GRADLE_USER_HOME || path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jar(group,artifact,version) {
 const folder=path.join(cache,group,artifact);
 for(const candidate of version?[version]:readdirSync(folder).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
  for(const hash of readdirSync(path.join(folder,candidate))) {
   const result=path.join(folder,candidate,hash,artifact+'-'+candidate+'.jar');
   if(existsSync(result))return result;
  }
 }
 throw Error('Missing offline compiler jar: '+artifact);
}
const jdk=process.env.JAVA_HOME || (process.platform==='win32'?'E:/Java/jdk-21.0.12.1+1':'/usr/lib/jvm/java-21-openjdk-arm64');
const java=path.join(jdk,'bin',process.platform==='win32'?'java.exe':'java');
const javac=path.join(jdk,'bin',process.platform==='win32'?'javac.exe':'javac');
const std=jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations=jar('org.jetbrains','annotations');
const compiler=[jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
 jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),
 jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-vehicle-asset-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
function run(command,args) {
 const r=spawnSync(command,args,{cwd:root,encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});
 if(r.error)throw r.error;
 if(r.stdout)process.stdout.write(r.stdout);
 if(r.stderr)process.stderr.write(r.stderr);
 assert.equal(r.status,0,'Offline compiler/contract subprocess failed');
}
try {
 const context=path.join(temp,'Context.kt');
 writeFileSync(context,'package android.content\nopen class Context(val filesDir: java.io.File) { val applicationContext get() = this }\n');
 const src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
 run(javac,['-d',classes,path.join(root,'test/CouiKotlinHttpLogStub.java'),path.join(src,'NetworkHttp.java')]);
 run(java,['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17',
  '-classpath',[classes,std,annotations].join(path.delimiter),'-d',classes,context,
  ...['CouiVehicleAssetCache.kt','CouiVehicleAssetDiskCache.kt','CouiVehicleAssetValidation.kt'].map(f=>path.join(src,f)),
  path.join(root,'test/CouiVehicleAssetCacheContract.kt')]);
 const args=['-cp',[classes,std,annotations].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiVehicleAssetCacheContractKt'];
 run(java,args);
 const persistent=path.join(temp,'persisted');
 run(java,[...args,'seed',persistent]);
 run(java,[...args,'restart',persistent]);
 // Production transport keeps the offline injection behind the private facade boundary.
 const production=readFileSync(path.join(src,'CouiVehicleAssetCache.kt'),'utf8');
 assert.match(production,/private object VehicleAssetHttps/);
 assert.match(production,/NetworkHttp\.start\("vehicle_asset_cache", "GET"\)/);
 assert.match(production,/addresses\.all\(VehicleAssetUrls::isPublic\)/);
 assert.match(production,/val address = addresses\.sortedBy \{[^}]+\}\.first\(\)/);
 assert.match(production,/InetSocketAddress\(address, 443\)/);
 assert.match(production,/endpointIdentificationAlgorithm = "HTTPS"/);
 assert.match(production,/require\(headers.status == 200\)/);
 assert.doesNotMatch(production,/Authorization:|Cookie:|openConnection\(|followRedirects|println\(/);
 console.log('Production pinned DNS/TLS/no-redirect/no-account header boundary: OK');
} finally {rmSync(temp,{recursive:true,force:true})}
