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
const tirePatternLine=telemetrySource.split('\n').find(line=>line.includes('TIRE_NUMBER + ")')&&line.includes('\\z'));
assert.ok(tirePatternLine,'tire regex source line exists');
assert.ok(tirePatternLine.includes('\\\\}')&&!tirePatternLine.includes('\\\\s*}'),
 'Android ICU-safe tire regex escapes the literal object closing brace');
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
 const ui=readFileSync(path.join(source,'CouiGaugePage.kt'),'utf8');
 assert.ok(ui.includes('val tireTempA = metric("tireTempCA")')&&ui.includes('val tireTempB = metric("tireTempCB")'),'both tire temperatures reach UI');
 assert.ok(ui.includes('val frontTireText = stringResource(R.string.cg_tire_reading, withUnit(tireA, "kPa"), withUnit(tireTempA, "°C"))'),'front pressure and temperature are paired');
 assert.ok(ui.includes('val rearTireText = stringResource(R.string.cg_tire_reading, withUnit(tireB, "kPa"), withUnit(tireTempB, "°C"))'),'rear pressure and temperature are paired');
 const front=ui.indexOf('GaugeTireTile(stringResource(R.string.cg_tire_front), frontTireText, Modifier.weight(1f))');
 const rear=ui.indexOf('GaugeTireTile(stringResource(R.string.cg_tire_rear), rearTireText, Modifier.weight(1f))');
 assert.ok(front>0&&rear>front&&ui.slice(front,rear).split('\n').length===2,'one equal-width row: front left, rear right');
 assert.ok(ui.includes('autoSize = TextAutoSize.StepBased(')&&ui.includes('maxLines = 1'),'tire values fit a single line');
 assert.ok(ui.includes('        item(key = "tires") {'),'unknown tire data keeps its reserved row');
 for(const locale of ['values','values-en']) {
  const text=readFileSync(path.join(root,'app-shell/webnext/src/main/res',locale,'strings_coui_gauge.xml'),'utf8');
  assert.ok(text.includes('<string name="cg_tire_reading">%1$s · %2$s</string>'),'localized middle-dot format '+locale);
 }
 console.log('COUI tire paired display/source contracts PASS (layout reviewed statically; real UI unverified)');
} finally { rmSync(temp,{recursive:true,force:true}); }
