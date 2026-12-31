// Synthetic production decoder/policy contract. Requires an existing native-shared JVM build; no downloads.
import assert from 'node:assert/strict';
import {existsSync,readdirSync,mkdtempSync,mkdirSync,rmSync,writeFileSync,readFileSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const telemetrySource=readFileSync(path.join(source,'InductiveKeyTelemetry.java'),'utf8');

const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function cachedJar(group,name) {
 const folder=path.join(cache,group,name);
 for(const version of readdirSync(folder).sort((a,b)=>b.localeCompare(a,'en',{numeric:true})))
  for(const hash of readdirSync(path.join(folder,version))) {
   const jar=path.join(folder,version,hash,name+'-'+version+'.jar');
   if(existsSync(jar))return jar;
  }
 assert.fail('Required cached artifact missing: '+name);
}
const shared=path.join(root,'native-shared/build/classes/kotlin/jvm/main');
assert.ok(existsSync(path.join(shared,'io/github/lswlc33/zeehoshared/SharedByteProtocol.class')),
 'Build existing native-shared JVM classes with :native-shared:compileKotlinJvm before this contract');
const dependencies=[cachedJar('com.google.code.gson','gson'),cachedJar('org.jetbrains.kotlin','kotlin-stdlib'),shared];
const executable=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
const temp=mkdtempSync(path.join(tmpdir(),'coui-tire-contract-'));
try {
 const fixtures=[];
 for(const [file,text]of Object.entries(jsonStubs)) {
  const full=path.join(temp,file);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text);fixtures.push(full);
 }
 const classes=path.join(temp,'classes');mkdirSync(classes);
 for(const [command,args]of [
  [executable('javac'),['-encoding','UTF-8','-cp',dependencies.join(path.delimiter),'-d',classes,...fixtures,
   ...['InductiveKeyCodec.java','InductiveKeyTelemetry.java','CouiGaugePolicy.java'].map(file=>path.join(source,file)),path.join(root,'test/CouiTireContract.java')]],
  [executable('java'),['-Dfile.encoding=UTF-8','-cp',[classes,...dependencies].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiTireContract']]
 ]) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Tire decoder/policy contract failed');
 }
 const telemetry=readFileSync(path.join(source,'InductiveKeyTelemetry.java'),'utf8');
assert.ok(!/java\.util\.regex\.(?:Pattern|Matcher)/.test(telemetry),'tire decoder must not compile a static regex: Android libcore rejected the old pattern and the ExceptionInInitializerError killed the BLE notification thread');
assert.ok(telemetry.includes('private static String[] tireRecord(String text)'),'tire decoder uses the deterministic cursor parser');
assert.ok(!/Pattern\s*\.\s*compile/.test(telemetry),'no Pattern.compile left in the tire decoder');
const ui=readFileSync(path.join(root,'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceGaugePages.kt'),'utf8');
 const tirePage=readFileSync(path.join(root,'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceTirePage.kt'),'utf8');
 assert.ok(ui.includes('item("tires")'),'gauge keeps the reserved tire row');
 for (const token of ['metric("tireKpaA")?.div(100)','metric("tireTempCA")','metric("tireKpaB")?.div(100)','metric("tireTempCB")']) assert.ok(ui.includes(token), token+' reaches the shared gauge UI');
 assert.ok(tirePage.includes('tire_stats_24h') && tirePage.includes('tire_stats_7d'),'tire history keeps both periods');
 assert.ok(tirePage.includes('tire_monitor'),'tire page reads live monitoring');
 assert.ok(tirePage.includes('androidDeviceTireWheels'),'tire decoder output is mapped to shared wheels');
 for(const locale of ['values','values-en']) {
  const text=readFileSync(path.join(root,'app-shell/webnext/src/main/res',locale,'strings_coui_gauge.xml'),'utf8');
  assert.ok(text.includes('cg_tire_front') && text.includes('cg_tire_rear'),'localized wheel labels '+locale);
 }
 console.log('COUI tire paired display/source contracts PASS (shared gauge and tire pages; real UI unverified)');
} finally { rmSync(temp,{recursive:true,force:true}); }
