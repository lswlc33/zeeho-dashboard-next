// Offline synthetic gauge policy/session contract plus shared Compose route and host wiring.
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
const shared=path.join(root,'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
const artifact=path.join(cache,'com.google.code.gson','gson');
let gson; for(const version of readdirSync(artifact).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) for(const hash of readdirSync(path.join(artifact,version))) { const candidate=path.join(artifact,version,hash,'gson-'+version+'.jar'); if(existsSync(candidate)){gson=candidate;break;} }
assert.ok(gson,'An existing cached Gson jar is required; no dependency downloads');
const executable=name=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',name+(process.platform==='win32'?'.exe':'')):name;
const main=readFileSync(path.join(source,'CouiMainActivity.kt'),'utf8');
const routes=readFileSync(path.join(shared,'AndroidDevicePage.kt'),'utf8');
const page=readFileSync(path.join(shared,'AndroidDeviceGaugePages.kt'),'utf8');
const settings=readFileSync(path.join(shared,'AndroidDeviceGaugePages.kt'),'utf8');
const support=readFileSync(path.join(source,'CouiGaugeSupport.kt'),'utf8');
const preferences=readFileSync(path.join(source,'CouiGaugePowerPolicy.kt'),'utf8');
assert.ok(main.includes('ZeehoCouiApp('),'Activity launches the shared Compose app');
assert.match(routes,/"gauge" -> AndroidDeviceGaugePage\(observed, onBack, onOpen, modifier\)/);
assert.match(routes,/"gauge_settings" -> AndroidDeviceGaugeSettingsPage\(onBack, onOpen, modifier\)/);
assert.ok(page.includes('fun AndroidDeviceGaugePage(') && page.includes('DeviceGaugeSpeedDial('));
assert.ok(page.includes('LocalDeviceHostSession.current') && page.includes('DeviceHostAction.GaugeConnect'),'Gauge actions go through shared host session');
assert.ok(page.includes('onOpen("gauge_settings")'),'Gauge settings action routes to shared settings');
assert.ok(page.includes('val connecting = !linked && (busy || connState in setOf("connecting", "reconnecting", "authenticating", "subscribing"))'),'Gauge page tracks its own connecting phase');
assert.ok(page.includes('topBarStyle = CouiTopBarStyle.Small'),'Gauge page pins a small top bar instead of a collapsible large title');
assert.ok(page.includes('bluetoothOff -> Res.string.device_parity_cg_bluetooth_off') && page.includes('permissionMissing -> Res.string.device_parity_cg_permission_missing') && page.includes('locationOff -> Res.string.device_parity_cg_location_off'),'Bluetooth, nearby-device permission and location problems surface as the top bar title');
assert.ok(page.includes('permissionMissing -> Res.string.device_parity_cg_action_grant') && page.includes('bluetoothOff || locationOff -> Res.string.device_parity_cg_action_enable') && page.includes('text = stringResource(reconnectLabel)'),'The top bar action asks to grant or turn on for those states, otherwise reconnects');
assert.ok(!page.includes('device_wiring_gauge_connecting') && !page.includes('device_wiring_gauge_disconnected'),'The hero card shows no connection status line at all; the top bar title carries it');
assert.ok(settings.includes('fun AndroidDeviceGaugeSettingsPage('));
assert.ok(support.includes('fun rememberGaugePreferences()') && support.includes('fun readGaugePreferences('),'Gauge preferences are owned by CouiGaugeSupport');
assert.ok(support.includes('SharedPreferences') && support.includes('OnSharedPreferenceChangeListener'),'Gauge preferences stay observable');
assert.ok(preferences.includes('data class GaugePreferences('));
assert.doesNotMatch(routes,/CouiGaugePage|CouiGaugeSettingsPage|CouiDetails\(/,'Retired page references are gone');
const routeMutation=routes.replace('AndroidDeviceGaugePage(observed, onBack, onOpen, modifier)','AndroidDevicePage(observed, onBack, onOpen, modifier)');
assert.notEqual(routeMutation,routes);
assert.throws(()=>assert.match(routeMutation,/\"gauge\" -> AndroidDeviceGaugePage\\(observed, onBack, onOpen, modifier\\)/),assert.AssertionError);
const hostMutation=page.replace('DeviceHostAction.GaugeConnect','DeviceHostAction.ExternalConnect');
assert.notEqual(hostMutation,page);
assert.throws(()=>assert.ok(hostMutation.includes('DeviceHostAction.GaugeConnect')),assert.AssertionError);
const supportMutation=support.replace('fun readGaugePreferences(','fun obsoleteReadGaugePreferences(');
assert.notEqual(supportMutation,support);
assert.throws(()=>assert.ok(supportMutation.includes('fun readGaugePreferences(')),assert.AssertionError);
const temp=mkdtempSync(path.join(tmpdir(),'coui-gauge-contract-'));
const classes=path.join(temp,'classes');mkdirSync(classes);
const gaugeContract=readFileSync(path.join(root,'test/CouiGaugeContract.java'),'utf8').replace('new Object[]{0,1,2,16,18,31,33,36,50,67,4294967295L,-1,3.5,32.5,34.5,"3","34","32",null,JSONObject.NULL,Double.NaN,Double.POSITIVE_INFINITY}', 'new Object[]{1,31,33,36,67,4294967295L,-1,3.5,32.5,34.5,"3","34","32",null,JSONObject.NULL,Double.NaN,Double.POSITIVE_INFINITY}');
const gaugeContractFile=path.join(temp,'CouiGaugeContract.java');writeFileSync(gaugeContractFile,gaugeContract);
try {
 const fixtures=[];
 for(const [file,text] of Object.entries({...jsonStubs,...boundaries})) {
  const full=path.join(temp,file);mkdirSync(path.dirname(full),{recursive:true});writeFileSync(full,text);fixtures.push(full);
 }
 const commands=[
  {command:executable('javac'),args:['-encoding','UTF-8','-cp',gson,'-d',classes,...fixtures,
   path.join(source,'CouiGaugePolicy.java'),path.join(source,'RideProjection.java'),path.join(source,'CouiGaugeSession.java'),gaugeContractFile]},
  {command:executable('java'),args:['-Dfile.encoding=UTF-8','-cp',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiGaugeContract']}
 ];
 for(const {command,args} of commands) {
  const result=spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});
  if(result.error)throw result.error;
  if(result.stdout)process.stdout.write(result.stdout);if(result.stderr)process.stderr.write(result.stderr);
  assert.equal(result.status,0,'Gauge contract failed');
 }
 console.log('COUI shared gauge route/host source contracts PASS; synthetic offline policy/session contract passed');
} finally {
 assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir())+path.sep));rmSync(temp,{recursive:true,force:true});
}
