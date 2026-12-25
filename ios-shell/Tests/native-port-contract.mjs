// Offline source checks only; not Swift execution or Apple compilation.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {existsSync,readFileSync,readdirSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {resolve,dirname} from 'node:path';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
const read=p=>readFileSync(resolve(root,p),'utf8');
let assertions=0;
const has=(s,m)=>{assert.ok(s.includes(m),'missing: '+m);assertions++};
const not=(s,m)=>{assert.ok(!s.includes(m),'forbidden: '+m);assertions++};
const shared=readdirSync(resolve(root,'Shared')).filter(x=>x.endsWith('.swift'));
const widgets=readdirSync(resolve(root,'Widgets')).filter(x=>x.endsWith('.swift'));
assert.equal(shared.length,14);assert.equal(widgets.length,6);assertions+=2;
for(const f of shared)for(const m of ['import Dashboard','import ZeehoCoui','WebBridge','IOSBridge','IOSStore'])not(read('Shared/'+f),m);
const group=read('Shared/AppGroup.swift');has(group,'group.io.github.lswlc33.zeehocoui.ios');
const appEntitlements=read('Entitlements/App.entitlements');has(appEntitlements,'io.github.lswlc33.zeehocoui.widgets');not(appEntitlements,'io.github.lswlc33.zeehocoui.private');
const appInfo=read('ZeehoCouiApp/Info.plist');has(appInfo,'ZeehoLegacyPrivateKeychainAccessGroup');not(appInfo,'ZeehoPrivateKeychainAccessGroup');
const widgetInfo=read('Widgets/Info.plist');not(widgetInfo,'ZeehoPrivateKeychainAccessGroup');not(widgetInfo,'ZeehoLegacyPrivateKeychainAccessGroup');
const keychainStore=read('../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/KeychainAppStore.kt');
const activeKeychainQuery=keychainStore.split('private fun keychainQuery()')[1].split('private fun legacyWidgetKeychainQuery()')[0];
not(activeKeychainQuery,'kSecAttrAccessGroup');has(keychainStore,'legacyPrivateKeychainQueryOrNull');has(keychainStore,'SECURE_STORE_KEYCHAIN_READ_-34018');has(keychainStore,'contentEquals(bytes)');has(keychainStore,'iosCanRecoverOrphanedManifest');has(keychainStore,'deleteManifest(keychainQuery())');
not(group,'group.io.github.lswlc33.dashboard');has(group,'ALTAppGroups');has(group,'com.apple.security.application-groups');has(group,'legacyPrefix');
// Extract actual Swift schema declarations, not a duplicate hardcoded allowlist.
const settingsModel=read('Shared/SystemWidgetSettings.swift');
const coding=settingsModel.match(/private enum CodingKeys[^\n]*\{ case ([^}]+)\}/);
assert.ok(coding);assertions++;
const encodedKeys=coding[1].split(',').map(x=>x.trim()).sort();
const store=read('Shared/SystemSnapshotStore.swift');
const settingsReader=store.split('private static func settings(at root:')[1].split('public static func write(')[0];
const guardKeys=settingsReader.match(/Set\(shape.keys\).isSubset\(of: \[([\s\S]*?)\]\)/);
assert.ok(guardKeys);assertions++;
const allowedKeys=[...guardKeys[1].matchAll(/"([^"]+)"/g)].map(x=>x[1]).sort();
assert.deepEqual(allowedKeys,encodedKeys,'all Codable fields must survive strict disk read whitelist');assertions++;
assert.ok(allowedKeys.includes('statsHidden'));assertions++;
has(settingsReader,'JSONDecoder().decode(SystemWidgetSettings.self, from: data).validated()');
has(read('Tests/SystemSurfaceModelTests.swift'),'testSettingsCodableRoundTripPreservesEveryField');
const credential=read('Shared/WidgetCredential.swift');
for(const m of ['AES.GCM.seal','AES.GCM.open','kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly','kSecAttrSynchronizable as String: false','ZeehoWidgetKeychainAccessGroup','active.ownerIdentifierString == value.ownerID'])has(credential,m);
const intents=read('Widgets/WidgetCommands.swift');
const commandModel=intents.split('enum ZeehoWidgetCommand: String, CaseIterable, Hashable, Sendable')[1].split('/// 小组件车控 intent')[0];
has(commandModel,'case horn, seat, loud');
for(const m of ['case unlock','case lock','WidgetStrings.controlUnlock','WidgetStrings.controlLock'])not(commandModel,m);
const command=intents.split('struct ZeehoWidgetCommandIntent: AppIntent')[1].split('struct ZeehoWidgetRefreshIntent: AppIntent')[0];
has(command,'openAppWhenRun: Bool = true');has(command,'ZeehoWidgetCommandMailbox.post');
for(const m of ['URLSession','WidgetVehicleClient','sendCommand','executeCommand'])not(command,m);
has(intents,'await WidgetDataSource.load(at: Date(), force: true)');
const mailbox=read('Shared/WidgetCommandMailbox.swift');
for(const m of ['flock','value.ownerID == ownerID','now - value.createdAt <= maxAgeMs','removeItem(at: url)','public static func clear'])has(mailbox,m);
has(mailbox,'[\"horn\", \"seat\", \"loud\"]');has(read('Widgets/WidgetPresentation.swift'),'controlLoud');
const bridge=read('ZeehoCouiApp/SystemSurfacesBridge.swift');
for(const m of ['IosSystemSurfacesDelegate','envelope.readOnly == true','credentialApproved == true','requiresConfirmation','expiresAt','snapshot_written_activity_unavailable','snapshot_written_activity_disabled','snapshot_written_activity_queued','case requiresForeground = "requires_foreground"','case sourceStale = "source_stale"','case requestFailed = "request_failed"','case started','case updated','case ended','CouiLiveActivityStatusStore.shared.record','SystemActivityOperationGate.shared'])has(bridge,m);
for(const m of ['catch { /* snapshot commit remains valid; ActivityKit acceptance is not claimed */ }','import WebKit','WebBridge','URLSession','executeCommand','sendCommand'])not(bridge,m);
has(bridge,'errorType: String(describing: type(of: error))');
// Background location ticks are unique one-shot events with anonymous owner/epoch and no coordinates.
for(const m of ['fileprivate struct IosKeepAliveTick','pendingRefreshTicks','"id": pending.id','"epoch": pending.epoch','UUID().uuidString','expiresAt: createdAt + 60_000','pendingRefreshTicks.removeAll','startUpdatingLocation','allowsBackgroundLocationUpdates = true','runtimeStatusValue = "system_error"'])has(bridge,m);
const controller=read('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt');
for(const m of ['json.text("ownerID") != ownerID(f)','epoch != expectedOwner.text("scopeID")','expires<=now','val result=refresh()','identity != f || !current(f)'])has(controller,m);
// Synthetic race model: two valid ticks refresh twice; foreign, expired and duplicate IDs never refresh.
const tick=(id,ownerID,epoch,createdAt,expiresAt)=>({id,ownerID,epoch,createdAt,expiresAt});
const active={ownerID:'anon-owner',epoch:'epoch-a'};
const accepted=new Set(); let refreshes=0;
function consume(t,now){
  if(t.ownerID!==active.ownerID||t.epoch!==active.epoch||t.createdAt>now+30_000||t.createdAt<now-120_000||t.expiresAt<=now||t.expiresAt>t.createdAt+120_000||accepted.has(t.id))return false;
  accepted.add(t.id);refreshes++;return true;
}
assert.equal(consume(tick('keepalive-1','anon-owner','epoch-a',1000,61_000),2_000),true);
assert.equal(consume(tick('keepalive-2','anon-owner','epoch-a',2_000,62_000),3_000),true);
assert.equal(consume(tick('keepalive-foreign','other-owner','epoch-a',3_000,63_000),4_000),false);
assert.equal(consume(tick('keepalive-expired','anon-owner','epoch-a',-200_000,-140_000),4_000),false);
assert.equal(consume(tick('keepalive-1','anon-owner','epoch-a',1000,61_000),4_000),false);
assert.equal(refreshes,2,'each valid tick must trigger exactly one refresh');
has(read('ZeehoCouiApp/ComposeView.swift'),'MainViewController(delegate: IosSystemSurfaces.shared, carPlay: NativeCarPlayDelegate.shared, screenCast: NativeScreenCastDelegate.shared, meterApps: NativeMeterApps.shared)');
// iOS rejects a second provider at packaging time ("Only 1 'AppIntents.AppShortcutsProvider'
// conformance is allowed per app"), after the whole 40-minute build; keep that check instant here.
const swiftUnder=dir=>readdirSync(resolve(root,dir),{recursive:true}).map(String).filter(x=>x.endsWith('.swift')).map(x=>dir+'/'+x);
const appSources=[...swiftUnder('ZeehoCouiApp'),...(existsSync(resolve(root,'CarPlay')) ? swiftUnder('CarPlay') : [])];
const providerSites=appSources.flatMap(f=>[...read(f).matchAll(/:\s*AppShortcutsProvider\b/g)].map(()=>f));
assert.deepEqual(providerSites.length,1,'exactly one AppShortcutsProvider per app bundle; found: '+providerSites.join(', '));assertions++;
const provider=read(providerSites[0]);
for(const m of ['RunDailyTasksIntent()','\\(.applicationName)'])has(provider,m);
for(const m of ['StartCarPlayIntent()','StopCarPlayIntent()'])not(provider,m);
// appShortcuts is an AppShortcutsBuilder body: one AppShortcut expression per line.
// An array literal there fails with "cannot convert '[AppShortcut]' to 'AppShortcut'".
assert.ok(!/static var appShortcuts: \[AppShortcut\]\s*\{\s*\[/.test(provider),'appShortcuts must not be an array literal');assertions++;
const layout=read('Widgets/ZeehoWidgets.swift');
for(const m of ['.systemSmall, .systemMedium, .systemLarge','statsHidden: settings?.statsHidden ?? false','ZeehoLiveActivityWidget()'])has(layout,m);
const live=read('Widgets/LiveActivityWidget.swift');
for(const m of ['ActivityConfiguration','DynamicIslandExpandedRegion(.leading)','DynamicIslandExpandedRegion(.trailing)','DynamicIslandExpandedRegion(.bottom)','compactLeading','compactTrailing','minimal:'])has(live,m);
has(read('Widgets/WidgetPresentation.swift'),'hasPrefix("zh")');
const client=read('Shared/WidgetVehicleClient.swift');
for(const m of ['measurement(value(\"current\"), range: -500...500)','measurement(value(\"power\"), range: -30_000...30_000)','chargeCode(home[\"chargeState\"])'])has(client,m);
for(const m of ['correctedCurrent','correctedPower','power / voltage','voltage * current'])not(client,m);
const source=read('Shared/WidgetDataSource.swift');
has(source,'currentOwner == activeOwner');has(source,'WidgetCredentialStore.read(at: completedAt) == credential');
for(const m of ['URLSession','WidgetCredentialStore.save','containerURL('])not(read('Tests/SystemSurfaceModelTests.swift'),m);
// Source-contract linkage for the real Swift lock boundary.
const commit=credential.split('public static func commitRefresh(')[1].split('public static func permitsDelivery(')[0];
for(const m of ['coordinated {','readUnlocked(at: Date()) == credential','owner == snapshot.owner','WidgetFetchCache.write(snapshot)','SystemSnapshotStore.currentOwner()) == owner','WidgetFetchCache.clear()'])has(commit,m);
const revoke=credential.split('public static func clear() -> Bool')[1];
has(revoke,'coordinated {');has(revoke,'WidgetFetchCache.clear()');has(revoke,'SecItemDelete');
not(source,'WidgetFetchCache.write(snapshot)');has(source,'WidgetCredentialStore.commitRefresh(snapshot, matching: credential)');
has(source,'WidgetCredentialStore.permitsDelivery(owner: snapshot.owner, matching: credential)');
has(source,'WidgetCredentialStore.permitsDelivery(owner: owner, matching: credential)');
const cache=read('Shared/WidgetFetchCache.swift');has(cache,'func write(_ snapshot: SystemSnapshot) -> Bool');
not(cache,'try? data.write');has(cache,'catch { return false }');
// Both provider completion gates must validate even captured grace/deadline candidates.
const snapshotGate=layout.split('WidgetCompletionGate<ZeehoVehicleEntry> { candidate in')[1].split('gate.scheduleFallback')[0];
has(snapshotGate,'ZeehoWidgetReader.validatedForDelivery(candidate)');
has(snapshotGate,'completion(entry)');
const timelineGate=layout.split('WidgetCompletionGate<Timeline<ZeehoVehicleEntry>> { candidate in')[1].split('gate.scheduleFallback')[0];
has(timelineGate,'candidate.entries.map { ZeehoWidgetReader.validatedForDelivery($0) }');
has(timelineGate,'stale_authorization');has(timelineGate,'Timeline(entries: checked');
const deliveryReader=layout.split('static func validatedForDelivery(')[1].split('static func read(')[0];
for(const m of ['SystemSnapshotStore.currentOwner()','owner == snapshot.owner','entry.origin == .live || entry.origin == .cache','WidgetCredentialStore.read()','credential?.ownerID == owner.ownerIdentifierString','SystemSnapshotStore.currentOwner()) == owner','snapshot: nil','stale_authorization'])has(deliveryReader,m);
// Credential-only restart transaction preserves presentation and snapshot sharing.
const credentialOnly=bridge.split('if envelope.revokeCredential == true {')[1].split('if envelope.readOnly == true')[0];
for(const m of ['guard WidgetCredentialStore.clear() else','credential_revocation_failed','var configuration = configurationObject','configuration["independentRefreshEnabled"] = false','JSONSerialization.data(withJSONObject: configuration)','enabled = configuration["enabled"] as? Bool ?? false','response(true, "credential_revoked")'])has(credentialOnly,m);
for(const m of ['SystemSnapshotStore.activate','SystemSnapshotStore.resetAll','SystemSnapshotStore.clearAccount','removeObject','queueActivity'])not(credentialOnly,m);
has(bridge,'object["owner"] = ownerObject');
// Synthetic state-machine only: enumerate serialized commit/revoke orderings.
// This does not exercise flock, filesystem, Keychain or Swift runtime.
const original={owner:'synthetic-owner',token:'synthetic-token',updatedAt:1};
const clone=x=>JSON.parse(JSON.stringify(x));
const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b);
function state(){return {owner:original.owner,credential:clone(original),cache:null};}
function commitModel(s,c,writeOK=true){
  if(s.owner!==c.owner||!same(s.credential,c)||!writeOK)return false;
  s.cache={owner:c.owner};return true;
}
function revokeModel(s){s.credential=null;s.cache=null;}
function deliverModel(s,c){return s.owner===c.owner&&same(s.credential,c);}
for(const ordering of [['commit','revoke'],['revoke','commit']]){
 const s=state();for(const op of ordering)op==='commit'?commitModel(s,original):revokeModel(s);
 assert.equal(s.cache,null);assert.equal(deliverModel(s,original),false);assertions+=2;
}
for(const changed of [{...original,token:'rotated'},{...original,updatedAt:2}]){
 const s=state();s.credential=changed;assert.equal(commitModel(s,original),false);assert.equal(s.cache,null);assertions+=2;
}
{
 const s=state();s.owner='synthetic-next-owner';assert.equal(commitModel(s,original),false);assertions++;
}
{
 const s=state();assert.equal(commitModel(s,original,false),false);assert.equal(s.cache,null);assertions+=2;
}
// The completion proof covers the exact grant without storing raw credentials in entries.
const proofSource=credential.split('public var deliveryProof: String?')[1].split('/// 是否还在可用期内。')[0];
for(const m of ['encoder.outputFormatting = [.sortedKeys]','encoder.encode(self)','SHA256.hash(data: bytes)'])has(proofSource,m);
const save=credential.split('public static func save(')[1].split('private static func saveUnlocked(')[0];
for(const m of ['readUnlocked(at: Date()) != value','guard WidgetFetchCache.clear() else { return false }','return try saveUnlocked(value)'])has(save,m);
assert.ok(save.indexOf('WidgetFetchCache.clear()')<save.indexOf('saveUnlocked(value)'));assertions++;
has(source,'public let authorizationProof: String?');
assert.equal((source.match(/authorizationProof: credential.deliveryProof/g)||[]).length,2);assertions++;
for(const m of ['value.authorizationProof = result.authorizationProof','authorizationProof: entry.authorizationProof','entry.authorizationProof != nil','credential?.deliveryProof == entry.authorizationProof'])has(layout,m);
const entryModel=layout.split('struct ZeehoVehicleEntry: TimelineEntry')[1].split('// MARK:')[0];
not(entryModel,'WidgetCredential');not(entryModel,'var token');not(entryModel,'var appSecret');
const proof=c=>createHash('sha256').update(JSON.stringify(Object.fromEntries(Object.keys(c).sort().map(k=>[k,c[k]])))).digest('hex');
const oldProof=proof(original);
for(const changed of [{...original,token:'synthetic-new-token'},{...original,updatedAt:2}]){
 const s=state();revokeModel(s);s.credential=changed;
 assert.equal(s.owner,original.owner);assert.notEqual(proof(s.credential),oldProof);assertions+=2;
}
assert.equal(proof({...original}),oldProof);assertions++;
const iosPlatform='../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/';
const logs=read(iosPlatform+'IosAppLog.kt');
const host=read(iosPlatform+'IosSystemHostPort.kt');
const replay=read('BroadcastUpload/SampleHandler.swift');
for(const m of ['"logs.export"','files.exportLog','IosAppLog.export(group)','IosAppLog.page(group'])has(host,m);
for(const [file,source] of [['IosCarPlayBridge.kt','carplay'],['IosDeviceHostPort.kt','meter-pack-push'],['IosMediaHostPort.kt','screen-cast']]){
    const code=read(iosPlatform+file);
    has(code,'IosAppLog.event("'+source+'"');
}
has(logs,'zeehocoui.screen-cast.log.v1');has(replay,'zeehocoui.screen-cast.log.v1');
for(const m of ['first-frame-sent','encoder-ready','protocol-failed']){has(logs,m);has(replay,m);}
has(logs,'.takeLast(200)');has(replay,'rows.suffix(100)');
not(logs,'BuildConfig.DEBUG');not(host,'BuildConfig.DEBUG');
console.log(JSON.stringify({ok:true,assertions,shared:shared.length,widgets:widgets.length,scope:'static source checks and synthetic race models only; Swift/Xcode/Keychain/WidgetKit execution NOT verified'}));
