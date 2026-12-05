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
// Check the production route and invoked bodies: orphaned helpers/settings must not pass.
const kotlinCode = text => text.replace(/("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')|\/\/[^\r\n]*|\/\*[\s\S]*?\*\//g, (match, literal) => literal ?? '');
function blockAfter(text, pattern, label) {
 const match = pattern.exec(text);
 assert.ok(match, label);
 const start = match.index + match[0].length;
 const tokens = /"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[{}]/g;
 tokens.lastIndex = start;
 let depth = 1;
 for (let token; (token = tokens.exec(text));) {
  if (token[0] === '{') depth++;
  if (token[0] === '}' && --depth === 0) return text.slice(start, token.index);
 }
 assert.fail(label + ' has an unclosed body');
}
const functionBody = (text, name) => blockAfter(kotlinCode(text), new RegExp('\\bfun\\s+' + name + '\\s*\\([\\s\\S]*?\\)\\s*\\{'), name + ' body');
function assertGaugeIntegration(files) {
 const main = kotlinCode(files.main), dashboard = functionBody(files.dashboard, 'CouiDashboard');
 const route = blockAfter(kotlinCode(files.details), /if\s*\(\s*id\s*==\s*"gauge"\s*\)\s*\{/, 'Feature gauge branch');
 const page = functionBody(files.ui, 'CouiGaugePage');
 const settings = functionBody(files.settings, 'CouiGaugeSettingsPage');
 assert.match(main, /CouiDashboard\(repository,/, 'Activity invokes the production dashboard');
 assert.match(dashboard, /val externalController = rememberCouiExternalDeviceController\(state, repository\)/);
 assert.match(dashboard, /val externalDevices by externalController\.state\.collectAsState\(\)/);
 assert.equal((dashboard.match(/rememberCouiExternalDeviceController\(/g) || []).length, 1, 'Dashboard owns one external controller');
 assert.match(dashboard, /CouiFeaturePage\(id, repository, \{[^}]*\}, modifier, externalDevices,\s*onOpenExternalDevices = \{ openRoute\("external_devices"\) \}/, 'Dashboard forwards its live singleton state and external route');
 assert.match(route, /CouiGaugePage\(repository,[\s\S]*externalDevices = externalDevices,[\s\S]*onOpenExternalDevices = onOpenExternalDevices/, 'Gauge receives the existing external state and navigation callback');
 assert.match(route, /\breturn\b/, 'Gauge route does not fall through to the generic page');
 assert.match(kotlinCode(files.ui), /fun CouiGaugePage\([\s\S]*?externalDevices:\s*ExternalDevicesState/);
 assert.doesNotMatch(page, /\brememberCouiExternalDeviceController\s*\(/, 'Gauge reuses the dashboard controller');
 assert.match(page, /val preferences by rememberGaugePreferences\(\)/, 'Gauge observes settings changes');
 const actions = blockAfter(page, /actions\s*=\s*\{/, 'Gauge top bar actions');
 assert.match(actions, /IconButton\(onClick = \{ settingsOpen = true \}\)\s*\{\s*Icon\(COUIIcons\.Settings,/, 'Settings icon opens the settings page');
 const openSettings = blockAfter(page, /if\s*\(settingsOpen\)\s*\{/, 'Gauge settings branch');
 assert.match(openSettings, /CouiGaugeSettingsPage\(onBack = \{ settingsOpen = false \}/);
 assert.match(openSettings, /onOpenExternalDevices = \{[\s\S]*stop\(reason = "page_disposed"\); onOpenExternalDevices\(\)/, 'External navigation retires the gauge session');
 assert.match(page, /BackHandler\(enabled = !settingsOpen\)/, 'Settings retains its own back handling');
 assert.match(settings, /draftFormula = preferences\.powerFormula\s+showFormulaDialog = true/, 'Formula row opens the dialog with current preferences');
 assert.match(settings, /CouiOverlayLifetime\s*\{\s*OverlayInputDialog\(\s*show = showFormulaDialog,/, 'Reached settings page renders the managed input dialog');
 assert.match(settings, /onClick = onOpenExternalDevices/, 'Reached settings page forwards external navigation');
 assert.match(page, /GaugeSpeedDial\(speedText,/, 'Gauge calls the arc dial with the selected formatted speed');
 const dial = functionBody(files.ui, 'GaugeSpeedDial');
 assert.match(dial, /Canvas\(/);
 assert.equal((dial.match(/\bdrawArc\(/g) || []).length, 2, 'Dial draws track and live arcs');
 assert.match(dial, /StrokeCap\.Round/);
 const tiles = /val vehicleTiles = listOf\(([\s\S]*?)\n\s*\)/.exec(page)?.[1];
 assert.ok(tiles, 'Gauge constructs live vehicle tiles');
 assert.equal((tiles.match(/\bGaugeTile\(/g) || []).length, 6, 'Vehicle panel has six tiles');
 for (const key of ['cg_soc', 'cg_temperature', 'cg_mode', 'cg_voltage', 'cg_current_calculated', 'cg_power_calculated']) assert.ok(tiles.includes('R.string.' + key), key);
 assert.match(page, /GaugeTileGrid\(vehicleTiles\)/, 'Gauge renders the six vehicle tiles');
 assert.match(functionBody(files.ui, 'GaugeTileGrid'), /tiles\.chunked\(3\)[\s\S]*GaugeMetricTile\(tile, Modifier\.weight\(1f\)\)/, 'Grid renders three equal-width cells per row');
 assert.match(page, /CouiGaugePowerPolicy\.evaluate\(preferences\.powerFormula,/, 'Saved formula feeds live power');
 assert.match(page, /val externalDevice = externalDevices\.telemetryDevice/);
 assert.match(page, /DashboardTelemetryPolicy\.aggregate\(\s*vehicleCandidates = emptyList\(\), external = externalDevices\.dashboardTelemetryReadings\(\)/, 'External panel consumes external readings without vehicle fallback');
 const external = blockAfter(page, /if\s*\(externalDevice != null\) item\(key = "external-telemetry"\)\s*\{/, 'External telemetry panel');
 assert.match(external, /GaugeTileGrid\(listOf\(/);
 for (const metric of ['voltage_v', 'current_a', 'power_w', 'temperature_c', 'delta_voltage_v']) assert.ok(external.includes('external("' + metric + '")'), metric + ' comes from external telemetry');
 assert.match(external, /GaugeTile\(stringResource\(R\.string\.cext_voltage\), externalNumber\(external\("voltage_v"\), 2, externalUnknown\)\)/, 'gauge voltage matches the normal external label and precision');
 assert.match(external, /GaugeTile\(stringResource\(R\.string\.cext_current\), externalNumber\(external\("current_a"\), 2, externalUnknown\)\)/, 'gauge current matches the normal external label and precision');
 assert.match(external, /GaugeTile\(stringResource\(R\.string\.cext_power\), externalNumber\(external\("power_w"\), 0, externalUnknown\)\)/, 'gauge power matches the normal external label and precision');
 assert.match(external, /GaugeTile\(stringResource\(R\.string\.cext_temperature\), externalNumber\(external\("temperature_c"\), 1, externalUnknown\)\)/, 'gauge temperature matches the normal external label and precision');
 assert.match(external, /GaugeTile\(stringResource\(R\.string\.cext_delta\), externalNumber\(externalDeltaMillivolts\(external\("delta_voltage_v"\)\), 0, externalUnknown\)\)/, 'gauge cell delta uses the normal mV label and integer precision');
 assert.doesNotMatch(external, /withUnit\(external\("delta_voltage_v"\), "V"\)/, 'gauge cannot render the cell delta as raw volts');
 const topBar = blockAfter(page, /topBarContainer\s*=\s*\{\s*topBar\s*->/, 'Pinned gauge top bar');
 assert.match(topBar, /topBar\(\)[\s\S]*TopTips\(text = topTipMessage, visible = topTipVisible, actionText = topTipAction, onAction = topTipClick,/, 'Connection status and recovery actions are pinned TopTips');
 assert.match(page, /var requested by remember\(identity\) \{ mutableStateOf\(true\) \}/, 'Entry arms automatic connection for the current identity');
 assert.match(page, /LaunchedEffect\(requested, resumed, permission, bluetooth, identity\)\s*\{\s*if \(requested && resumed && permission && bluetooth && session == null && !preparing\) connect\(\)/, 'Automatic connection stays foreground and environment guarded');
 assert.match(page, /val linked = CouiGaugePolicy\.linked\(projection\) && resumed/);
 const gpsGate = /val gpsActive = ([\s\S]*?)(?=\n\s*(?:val|var|fun|DisposableEffect)\b)/.exec(page)?.[1] || '';
 for (const gate of ['preferences.useGpsAbove45', 'fineLocation', 'gpsAvailable', 'linked', 'vehicleSpeed != null']) assert.ok(gpsGate.includes(gate), 'GPS sampling gate includes ' + gate);
 assert.match(gpsGate, /vehicleSpeed\s*>=\s*45(?:\.0)?(?![\d.])/, 'GPS subscription preserves the policy 45 km/h inclusive boundary');
 assert.match(page, /rememberCouiGaugeGps\(gpsActive, identity\)/, 'Gauge invokes identity-bound GPS subscription');
 assert.match(page, /CouiGaugePolicy\.gpsSpeed\(gpsActive, vehicleSpeed, gpsSample\?\.metersPerSecond,\s*gpsSample\?\.elapsedMs \?: 0L, SystemClock\.elapsedRealtime\(\)\)/, 'GPS policy freshness uses the monotonic sample clock');
 assert.match(page, /val gpsFormat = [^\n]*minimumFractionDigits = 1; maximumFractionDigits = 1/, 'GPS display keeps exactly one decimal');
 assert.match(page, /val speedText = gpsSpeed\?\.let \{ gpsFormat\.format\(it\) \} \?: (?:number\()?vehicleSpeed/, 'Dial speed falls back to vehicle and formats selected GPS');
 assert.match(page, /if\s*\(gpsSpeed != null\)[\s\S]*Text\(stringResource\(R\.string\.cg_gps_badge\)/, 'Selected GPS speed shows its GPS badge');
}
const integration = Object.fromEntries(Object.entries({
 main: readFileSync(path.join(source, 'CouiMainActivity.kt'), 'utf8'),
 dashboard: readFileSync(path.join(source, 'CouiDashboard.kt'), 'utf8'),
 details, ui,
 settings: readFileSync(path.join(source, 'CouiGaugeSettingsPage.kt'), 'utf8'),
}).map(([name, text]) => [name, kotlinCode(text)]));
assertGaugeIntegration(integration);
// Mutate strings only: never replace production files, even for the old-page regression.
const mutations = [
 ['old page body with unused new helpers/settings', 'ui', functionBody(ui, 'CouiGaugePage'), '\n Text("Legacy gauge")\n'],
 ['lost dashboard singleton', 'dashboard', 'modifier, externalDevices,', 'modifier, ExternalDevicesState(),'],
 ['lost feature forwarding', 'details', 'externalDevices = externalDevices,', 'externalDevices = ExternalDevicesState(),'],
 ['orphaned arc helper', 'ui', /GaugeSpeedDial\(speedText,[^\n]*/, '// $&'],
 ['missing dial arc', 'ui', 'drawArc(', 'retiredArc('],
 ['orphaned grid helper', 'ui', 'GaugeTileGrid(vehicleTiles)', '// GaugeTileGrid(vehicleTiles)'],
 ['two-column grid', 'ui', 'tiles.chunked(3)', 'tiles.chunked(2)'],
 ['settings icon no longer opens', 'ui', 'onClick = { settingsOpen = true }', 'onClick = { settingsOpen = false }'],
 ['orphaned settings source', 'ui', 'CouiGaugeSettingsPage(onBack', 'RetiredSettingsPage(onBack'],
 ['missing formula input dialog', 'settings', 'OverlayInputDialog(', 'RetiredInputDialog('],
 ['lost external telemetry feed', 'ui', 'externalDevices.dashboardTelemetryReadings()', 'emptyMap()'],
 ['external delta rendered as raw volts', 'ui', 'externalDeltaMillivolts(external("delta_voltage_v"))', 'external("delta_voltage_v")'],
 ['orphaned TopTips import', 'ui', 'TopTips(text = topTipMessage', 'RetiredTips(text = topTipMessage'],
 ['manual-only connection rollback', 'ui', 'var requested by remember(identity) { mutableStateOf(true) }', 'var requested by remember(identity) { mutableStateOf(false) }'],
 ['GPS threshold below policy', 'ui', /vehicleSpeed\s*>=\s*45(?:\.0)?(?![\d.])/, 'vehicleSpeed >= 44.9'],
 ['GPS uses wall clock', 'ui', 'SystemClock.elapsedRealtime()', 'System.currentTimeMillis()'],
 ['GPS badge no longer rendered', 'ui', 'R.string.cg_gps_badge', 'R.string.cg_speed_note'],
];
for (const [label, file, before, after] of mutations) {
 const changed = integration[file].replace(before, after);
 assert.ok(changed !== integration[file], 'Mutation must apply: ' + label);
 assert.throws(() => assertGaugeIntegration({...integration, [file]: changed}), assert.AssertionError, 'Regression must fail: ' + label);
}
console.log('COUI gauge production route/component contracts PASS; ' + mutations.length + ' in-memory regressions rejected');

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
for (const [code, label] of [[0, 'assist'], [1, 'eco'], [2, 'street'], [3, 'sport'], [4, 'park'], [5, 'hold']]) {
 assert.ok(ui.includes(code+' -> R.string.ride_gear_'+label), 'Gauge label for display code '+code);
 const notify=readFileSync(path.join(source,'Notify.java'),'utf8');
 assert.ok(notify.includes('case '+code+': gearRes = R.string.ride_gear_'+label+'; break;'), 'Notification label for display code '+code);
}
const btDebug=readFileSync(path.join(source,'BtDebugLog.java'),'utf8');
assert.ok(btDebug.includes('case 4: return "P";') && btDebug.includes('case 5: return "驻车";'), 'Diagnostics share the parking and hill-hold labels');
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
for (const locale of ['values','values-en']) {
 assert.ok(resource(locale).includes('<string name="ride_gear_park">P</string>'), 'Parking is P in '+locale);
 assert.ok(/32 (驻车|Hill hold)/.test(resource(locale)) && /34 P/.test(resource(locale)), 'Mode note lists hill hold and parking separately in '+locale);
}
assert.equal(new Set(cn).size,cn.length,'No duplicate strings');
assert.deepEqual([...cn].sort(),[...en].sort(),'Bilingual resources are complete');
const lampUi = readFileSync(path.join(source,'CouiGaugeLightTips.kt'),'utf8');
for(const [,key] of (ui + lampUi).matchAll(/R[.]string[.](cg_\w+)/g)) assert.ok(cn.includes(key),'Missing gauge string '+key);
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
