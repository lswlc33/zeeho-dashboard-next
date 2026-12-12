// Offline source checks only; not Swift execution or Apple compilation.
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFileSync,readdirSync} from 'node:fs';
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
for(const m of ['mobileprovision','ALTAppGroups','group.io.github.lswlc33.dashboard'])not(group,m);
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
// 后台保活刷新 tick 的 id 必须逐次唯一：COUI 侧按 id 去重，常量 id 会让第一个 tick 之后全部被丢弃。
has(bridge,'"id": "keepalive-\\(nowMs)"');not(bridge,'"keepalive-(nowMs)"');
has(read('ZeehoCouiApp/ComposeView.swift'),'MainViewController(delegate: IosSystemSurfaces.shared)');
const connection=read('CarPlay/App/ZeehoConnection.swift');has(connection,'缺少可验证的 status=true');not(connection,'按已接受继续协商');
const shortcuts=read('CarPlay/App/CarPlayShortcuts.swift');
for(const m of ['AppAutoStartCoordinator.shared.requestStart(reason: "快捷指令自动化", bypassCooldown: true)','AppAutoStartCoordinator.shared.requestStop(reason: "快捷指令自动化")','AppShortcut(intent: StartCarPlayIntent()','AppShortcut(intent: StopCarPlayIntent()','请求启动已绑定车辆的 CarPlay 仪表会话。','请求停止当前 CarPlay 仪表会话。'])has(shortcuts,m);
for(const m of ['自动连接已绑定的极核热点','结束导航'])not(shortcuts,m);
const layout=read('Widgets/ZeehoWidgets.swift');
for(const m of ['.systemSmall, .systemMedium, .systemLarge','statsHidden: settings?.statsHidden ?? false','ZeehoLiveActivityWidget()'])has(layout,m);
const live=read('Widgets/LiveActivityWidget.swift');
for(const m of ['ActivityConfiguration','DynamicIslandExpandedRegion(.leading)','DynamicIslandExpandedRegion(.trailing)','DynamicIslandExpandedRegion(.bottom)','compactLeading','compactTrailing','minimal:'])has(live,m);
has(read('Widgets/WidgetPresentation.swift'),'hasPrefix("zh")');
const client=read('Shared/WidgetVehicleClient.swift');
for(const m of ['measurement(battery[\"current\"], range: -500...500)','measurement(battery[\"power\"], range: -30_000...30_000)','chargeState(home[\"chargeState\"])'])has(client,m);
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
console.log(JSON.stringify({ok:true,assertions,shared:shared.length,widgets:widgets.length,scope:'static source checks and synthetic race models only; Swift/Xcode/Keychain/WidgetKit execution NOT verified'}));
