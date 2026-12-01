// Offline synthetic policy/actor contract; no Gradle, hardware, account or network access.
import assert from 'node:assert/strict';
import {existsSync,readdirSync,mkdtempSync,mkdirSync,rmSync,writeFileSync,readFileSync} from 'node:fs';
import {homedir,tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import boundaries from './coui-gauge-boundaries.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
const artifact=path.join(cache,'com.google.code.gson','gson');
let gson;
for(const version of readdirSync(artifact).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
 for(const hash of readdirSync(path.join(artifact,version))) {
  const candidate=path.join(artifact,version,hash,'gson-'+version+'.jar');
  if(existsSync(candidate)){gson=candidate;break;}
 }
 if(gson)break;
}
assert.ok(gson,'An existing cached Gson jar is required; no dependency downloads');
const executable=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
const ui=readFileSync(path.join(source,'CouiGaugePage.kt'),'utf8');
const details=readFileSync(path.join(source,'CouiDetails.kt'),'utf8');
assert.ok(!/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/.test(ui),'No accidental control characters');
assert.ok(ui.includes('fun CouiGaugePage(') && readFileSync(path.join(source,'CouiHomePage.kt'),'utf8').includes('onOpen("gauge")'),'Home route exposes COUI gauge');
assert.ok(ui.includes('ObserveCouiGaugeLifecycle(identity, lifecycle') && ui.includes('if (!resumed) stop(clearRequest = false, reason = \"background\")'),'Background transition closes transport while retaining explicit user request');
assert.ok(ui.includes('onRetired = {') && ui.includes('\"page_disposed\" else \"identity_changed\"'),'Page disposal and identity replacement retire subscription with an explicit reason');
assert.ok(ui.includes('serial != attempt') && ui.includes('NativeStore.receiptState(frame)'),'Late snapshot and callbacks are identity bound');
assert.ok(ui.includes('couiWidgetIdentityMatches(current, frame)'),'Existing account and vehicle owner guard reused');
assert.ok(ui.includes('ActivityResultContracts.RequestPermission()') && ui.includes('ACTION_REQUEST_ENABLE'),'Permission and Bluetooth entry are actionable');
assert.ok(!ui.includes('optDouble(') && !ui.includes('optInt('),'UI cannot default a missing sensor to zero');
assert.equal((ui.match(/held[.]start[(][)]/g)||[]).length,1,'One explicit connection startup site');
assert.ok(ui.includes('mutableStateOf(true)') && ui.includes('LaunchedEffect(resumed, permission, bluetooth, identity)'), 'Page entry and eligible foreground environment arm automatic connection');
assert.ok(ui.includes('remember(identity) { mutableStateOf(true) }') && ui.includes('LaunchedEffect(requested, resumed, permission, bluetooth, identity)'),'Recovery intent belongs to current page identity');
assert.ok(ui.includes('if (requested && resumed && permission && bluetooth && session == null && !preparing) connect()'),'Resume requires prior user request, foreground and current environment');
assert.ok(ui.includes('if (clearRequest) requested = false') && ui.includes('(!permission || !bluetooth) && (requested || preparing || session != null)'),'Explicit stop and permission/adapter loss revoke recovery');
assert.ok(ui.includes('gaugeMode(CouiGaugePolicy.gearCode(CouiGaugePolicy.metric(projection, "modeRaw", now)))'),'Gauge labels use exact code parser and independent sample freshness');
for (const file of ['RideProjection.java','InductiveUserSession.java','Notify.java','BtDebugLog.java']) {
 const text=readFileSync(path.join(source,file),'utf8');
 assert.ok(text.includes('CouiGaugePolicy.gearCode('),file+' shares exact raw parser');
 assert.ok(!/mode\s*&\s*0x0f/.test(text),file+' cannot alias low bits as a mode');
}
assert.ok(ui.includes('permissionDenied = !granted') && ui.includes('StartActivityForResult()) { environmentRevision++ }'),'Permission callback records denial for settings recovery; guarded effect owns auto-connect');
assert.ok(ui.includes('TopTips(text = topTipMessage') && ui.includes('topBarContainer = { topBar ->'),'Connection prompts use pinned COUI TopTips');
assert.ok(ui.includes('terminalFailure && (failureReason.contains("timeout"') && ui.includes('terminalFailure -> ({ if (resumed && !busy) requested = true })'),'Timeout/retry presentation applies only after terminal failure; retry uses the guarded connection effect');
assert.ok(ui.includes('if (permissionDenied) context.startActivity') && ui.includes('R.string.cg_open_settings'),'Denied permission keeps an actionable settings path');
assert.ok(!ui.includes('Text(stringResource(status)') && !ui.includes('BasicComponent(title = stringResource(R.string.cg_permission)'),'Connection prompts do not remain in gauge cards');
const resource=locale=>readFileSync(path.join(root,'app-shell/webnext/src/main/res',locale,'strings_coui_gauge.xml'),'utf8');
const keys=text=>[...text.matchAll(/<string name="([^"]+)"/g)].map(x=>x[1]);
const cn=keys(resource('values')),en=keys(resource('values-en'));
assert.equal(new Set(cn).size,cn.length,'No duplicate strings');
assert.deepEqual([...cn].sort(),[...en].sort(),'Bilingual resources are complete');
for(const [,key] of ui.matchAll(/R[.]string[.](cg_\w+)/g)) assert.ok(cn.includes(key),'Missing gauge string '+key);
const temp=mkdtempSync(path.join(tmpdir(),'coui-gauge-contract-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
try {
 const fixtures=[];
 for(const [file,text] of Object.entries({...jsonStubs,...boundaries})) {
  const full=path.join(temp,file);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text);fixtures.push(full);
 }
 const commands=[
  {command:executable('javac'),args:['-encoding','UTF-8','-cp',gson,'-d',classes,...fixtures,
   path.join(source,'CouiGaugePolicy.java'),path.join(source,'RideProjection.java'),path.join(source,'CouiGaugeSession.java'),path.join(root,'test/CouiGaugeContract.java')]},
  {command:executable('java'),args:['-Dfile.encoding=UTF-8','-cp',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiGaugeContract']}
 ];
 for(const {command,args} of commands) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Gauge contract failed');
 }
 console.log('COUI gauge route/lifecycle/bilingual source contracts PASS ('+cn.length+' strings per locale)');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});
}
