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
const settingsReader=store.split('private static func settingsObject(at root:')[1].split('public static func write(')[0];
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
for(const m of ['flock','value.ownerID == ownerID','now - value.createdAt < maxAgeMs','removeItem(at: url)','public static func clear'])has(mailbox,m);
has(mailbox,'[\"horn\", \"seat\", \"loud\"]');has(read('Widgets/WidgetPresentation.swift'),'controlLoud');
const bridge=read('ZeehoCouiApp/SystemSurfacesBridge.swift');
for(const m of ['IosSystemSurfacesDelegate','envelope.readOnly == true','credentialApproved == true','requiresConfirmation','expiresAt','snapshot_written_activity_unavailable','snapshot_written_activity_disabled','snapshot_written_activity_queued','case requiresForeground = "requires_foreground"','case sourceStale = "source_stale"','case requestFailed = "request_failed"','case started','case updated','case ended','CouiLiveActivityStatusStore.shared.record','SystemActivityOperationGate.shared'])has(bridge,m);
for(const m of ['catch { /* snapshot commit remains valid; ActivityKit acceptance is not claimed */ }','import WebKit','WebBridge','URLSession','executeCommand','sendCommand'])not(bridge,m);
has(bridge,'errorType: String(describing: type(of: error))');
// Background location ticks are unique one-shot events with anonymous owner/epoch and no coordinates.
for(const m of ['fileprivate struct IosKeepAliveTick','pendingRefreshTicks','"id": pending.id','"epoch": pending.epoch','UUID().uuidString','expiresAt: createdAt + 60_000','pendingRefreshTicks.removeAll','startUpdatingLocation','allowsBackgroundLocationUpdates = true','runtimeStatusValue = "system_error"'])has(bridge,m);
const controller=read('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/SystemSurfacesController.kt');
for(const m of ['json.text("ownerID") != ownerID(f)','epoch != expectedOwner.text("scopeID")','expires<=now','repository.refreshBackground()','identity != f || !current(f)'])has(controller,m);
// Runtime reads must never requeue an activity, export a credential or request location access.
const appSourcesRoot='../app-shell/composeApp/src/';
const common=appSourcesRoot+'commonMain/kotlin/io/github/lswlc33/zeehocoui/';
const surfacePage=read(common+'ui/SystemSurfacesPage.kt');
has(read(appSourcesRoot+'iosMain/kotlin/io/github/lswlc33/zeehocoui/surfaces/IosSystemSurfaces.kt'),'withContext(Dispatchers.Main.immediate)');
function ordered(source,...steps){
  let cursor=0;
  for(const step of steps){
    const position=source.indexOf(step,cursor);
    assert.ok(position>=cursor,'missing or out of order: '+step);assertions++;
    cursor=position+step.length;
  }
}
ordered(bridge,'if envelope.readOnly == true {','SystemSnapshotStore.readCurrent()',
  'SystemActivityPolicy.widgetSourceAt($0)','return response(true, "configuration")','if let session = envelope.gaugeSession','if envelope.revokeCredential == true',
  'if mode == .off','owner.ownerIdentifierString == envelope.ownerID','setMode(mode, charging: vehicle?.visibleCharging()', 'requestPermission: mode != .off, observedAt: vehicle?.chargingUpdatedAt)',
  'guard envelope.clear != true','setMode(.off, charging: false, requestPermission: false)','defer { queueActivity(nil, kind: nil) }','try revoke()');
const stopping=bridge.split('private func stopOnMain(')[1].split('func locationManagerDidChangeAuthorization')[0];
ordered(stopping,'stopUpdatingLocation()','activeFlag = false','pendingRefreshTicks.removeAll','persistPendingLocked()','refreshTimer?.cancel()','refreshTimer = nil');
has(bridge,'guard mode != .off, (try? SystemSnapshotStore.currentOwner()) != nil');
has(surfacePage,'mode == "off" || (state.enabled && app.account != null && app.vehicle != null)');
const readback=controller.split('public suspend fun readRuntime()')[1].split('private suspend fun transition(')[0];
ordered(readback,'captureFeatureIdentity()','mutex.withLock','identity != f','put("readOnly", true)','reply["owner"] != owner(f)','updated.liveActivityGeneration == generation');
for(const m of ['publish(', 'bootstrap(', 'transition(', 'credentialApproved'])not(readback,m);
has(surfacePage,'controller.readRuntime()');
const runtimeOutcome=bridge.split('func outcome(for ownerID:')[1].split('func isCurrent(')[0];
ordered(runtimeOutcome,'latest.generation == generation, latest.ownerID == ownerID','latest.outcome == .started || latest.outcome == .updated',
  'Activity<ZeehoActivityAttributes>.activities','$0.id == latest.activityID','$0.attributes.owner.ownerIdentifierString == ownerID',
  'SystemActivityPolicy.effectiveKind(initial: $0.attributes.kind, displayKind: $0.liveState.displayKind).rawValue == latest.kind','activity.activityState','state == .stale','sourceStale.rawValue','state == .active','ended.rawValue');
for(const m of ['Activity.request','queueActivity(','activity.update('])not(runtimeOutcome,m);
ordered(read('../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt'),
  'val activeObserver =','UIApplicationDidBecomeActiveNotification','surfaces.readRuntime()','val unlockObserver =');
const activityQueue=bridge.split('private func queueActivity(')[1].split('// MARK: - Background Location')[0];
ordered(activityQueue,'generation &+= 1','let ticket = generation','let queued =','CouiLiveActivityStatusStore.shared.record','outcome: queued ? .queued : .disabled','Task { await CouiLiveActivities.shared.synchronize');
for(const m of ['"liveActivityGeneration": generation','latest.generation == generation, latest.ownerID == ownerID','status.generation >= latest.generation',
  'latest.ownerID == status.ownerID, latest.kind == status.kind','status.outcome != .queued','latest.outcome == .queued'])has(bridge,m);
const liveActor=bridge.split('private actor CouiLiveActivities')[1];
ordered(liveActor,'await gate.acquire(activity.id)','guard status.isCurrent(ticket)','SystemActivityPolicy.canReuse(previousKind, for: kind)', 'content(next, kind: kind, previous: previous, previousKind: previousKind, allowReceipt: allowReceipt)', 'state.chargeReceipt?.expiresAt', 'await activity.update',
  'await MainActor.run','guard status.isCurrent(ticket)','content(snapshot, kind: kind, allowReceipt: allowReceipt)','try Activity.request');
has(bridge,'compactLeading: compactLeading ?? .soc, compactTrailing: compactTrailing ?? .range');
has(settingsModel, 'design.isValid'); has(settingsReader, 'settingsObject(at: root, active: active)');
const livePolicy=read('Shared/SystemActivityPolicy.swift');
ordered(livePolicy, 'func staleDate(', 'case .vehicle, .charging:', 'latestSourceAt(snapshot, kind: kind, at: captured)', 'SystemSnapshotFreshness.vehicleMaxAgeSeconds');
const attributes=read('Shared/ZeehoActivityAttributes.swift');
ordered(livePolicy, 'func continuesCharge(', 'previous.owner == next.owner', 'previous.vehicle?.charging == true', 'after >= before', 'after - before <');
ordered(attributes,'SystemActivityPolicy.continuesCharge(', 'SystemChargeObservation(stopped, charging: false', 'end.observedAt > prior', 'end.soc >= first.soc');
ordered(livePolicy, 'func chargeReceipt(', 'previous.owner == next.owner', 'previousKind == .charging', 'SystemChargeReceipt(first:');
ordered(liveActor, 'func finish(', 'await activity.end(nil, dismissalPolicy: .immediate)', 'await activity.end(dismissalPolicy: .immediate)');
not(liveActor, 'dismissalPolicy: .after(');
const reproject=liveActor.split('func reprojectSettings(owner:')[1].split('func synchronize(')[0];
ordered(reproject,'gate.acquire(activity.id)','previous.snapshot.owner == owner','activitySettings(for: owner)','snapshot: previous.snapshot','staleDate: current.staleDate','activity.update(using: state)');
not(reproject,'Activity.request');
for (const m of ['gaugeEnabled, sample.visibleSpeedKph() != nil', 'activeGauge?.session == session','!current.isStale()', 'owner.ownerIdentifierString == envelope.ownerID', 'sample.updatedAt + 10_000', 'boundSettings?.design.lockPrivacy == false']) has(bridge,m);
const iosDevice=read(appSourcesRoot+'iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosDeviceHostPort.kt');
has(iosDevice,'if (gpsSpeed != null) "gps" else "ble"');
has(read('Shared/SystemSnapshot.swift'),'case ble, gps');
has(iosDevice,'loc.timestamp.timeIntervalSince1970');
has(iosDevice,'if ("speedKph" in telemetry) gaugeBleUpdatedAtMs = nowMs');
has(iosDevice,'surfaces?.stopGauge(identity, gaugeSurfaceSession)');
has(bridge,'url.path == "/" + owner.scopeID');
has(bridge,'permitsPrivateDisplay(owner: pending.owner)');
ordered(controller,'chargeHistory.compareAndSet(request, null)','identity == f && request.ownerID == ownerID(f)','request.createdAt in 0L..<120_000L');
ordered(read(common+'ui/ZeehoCouiApp.kt'),'surfaces.takeChargeHistory(request)','open(AppRoute.Charge)');
const gauge=controller.split('private suspend fun gaugeEvent(')[1].split('/** Mailbox')[0];
ordered(gauge,'mutex.withLock','currentFrame != identity','repository.featureIdentityCurrent(expected)','state.value.design.liveGauge','put("ownerID", ownerID(currentFrame))','put("gaugeSession", session)');
for(const m of ['publish(', 'credentialApproved', 'coordinates', 'latitude','longitude']) not(gauge,m);
ordered(liveActor,'SystemSnapshotStore.widgetSettings(expectedOwner: owner)','permitsPrivateDisplay(owner: owner)', 'compactLeading: settings?.compactLeading, compactTrailing: settings?.compactTrailing');
not(liveActor,'settings?.chargingStats');not(liveActor,'settings?.stats');
for(const [outcome,key] of Object.entries({queued:'queued',request_failed:'failed',source_stale:'stale',requires_foreground:'foreground',unavailable:'unavailable',ended:'ended'})){
  has(surfacePage,'"'+outcome+'"');has(surfacePage,'Res.string.widget_status_live_'+key);
  for(const locale of ['values','values-zh']){
    const strings=read(appSourcesRoot+'commonMain/composeResources/'+locale+'/strings_widgets.xml');
    has(strings,'name="widget_status_live_'+key+'"');
  }
}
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
for(const m of ['.systemSmall, .systemMedium, .systemLarge','ZeehoLiveActivityWidget()'])has(layout,m);
for(const m of ['statsHidden','showName','showTime'])not(layout,m);
for(const m of ['getCurrentConfigurations', 'widget.kind == "ZeehoVehicleWidget"', 'callback.complete(families: families)'])has(bridge,m);
for(const m of ['controller.installedWidgetFamilies()', 'WidgetTargetPicker(target, installed'])has(surfacePage,m);
// Shared intents must compile in the host without any extension-only styling.
const hostIntents=intents.replace(/#if WIDGET_EXTENSION[\s\S]*?#endif/g,'');
for(const m of ['WidgetStrings','WidgetPalette','WidgetMetrics','ControlWidgetButton','WidgetCredentialStore'])not(hostIntents,m);
for(const m of ['struct ZeehoOpenControlIntent: OpenIntent','target.requestConfirmation(ownerID: ownerID)','ZeehoWidgetCommandMailbox.post(rawValue, ownerID: ownerID)'])has(hostIntents,m);
for(const config of ['WidgetsDebug','WidgetsRelease'])has(read(`Configuration/${config}.xcconfig`),'WIDGET_EXTENSION');
const controlBundle=layout.split('struct ZeehoWidgets: WidgetBundle')[1].split('if #available(iOS 18.0, *)')[1];
for(const name of ['ZeehoRefreshControl','ZeehoHornControl','ZeehoSeatControl']){
    has(intents,`struct ${name}: ControlWidget`);has(controlBundle,`${name}()`);
}
for(const m of ['case "ALREADY+PRIZE"','case "SIGNED+PRIZE"','SystemSnapshotStore.readCurrent(now: now)','!snapshot.isStale(at: now)',
    'widgetSettings(expectedOwner: snapshot.owner)','!settings.design.lockPrivacy','throw VehicleQueryError.unavailable'])has(provider,m);
for(const [intent,field,type] of [['VehicleBatteryIntent','visibleSOCPercent','Double'],['VehicleRangeIntent','visibleRange','Double'],['VehicleChargingIntent','visibleCharging','Bool']]){
    const query=provider.split(`struct ${intent}: AppIntent`)[1].split('\n}')[0];
    for(const m of ['.requiresLocalDeviceAuthentication',`ReturnsValue<${type}>`,`currentVehicleValue { $0.${field}(at: $1) }`])has(query,m);
    has(provider,`intent: ${intent}()`);
}
for(const [intent,action] of [['ConfirmHornIntent','horn'],['ConfirmSeatIntent','seat']]){
    const route=provider.split(`struct ${intent}: AppIntent`)[1].split('\n}')[0];
    for(const m of ['openAppWhenRun = true','.requiresLocalDeviceAuthentication',`requestCurrentVehicleAction(.${action})`])has(route,m);
    has(provider,`intent: ${intent}()`);
}
for(const m of ['WidgetCredentialStore','sendCommand','executeCommand','URLSession'])not(provider,m);
const live=read('Widgets/LiveActivityWidget.swift');
for(const m of ['ActivityConfiguration','DynamicIslandExpandedRegion(.leading)','DynamicIslandExpandedRegion(.trailing)','DynamicIslandExpandedRegion(.bottom)','compactLeading','compactTrailing','minimal:'])has(live,m);
has(read('Widgets/WidgetPresentation.swift'),'hasPrefix("zh")');
const client=read('Shared/WidgetVehicleClient.swift');
for(const m of ['measurement(value(\"current\"), range: -500...500)','measurement(value(\"power\"), range: -30_000...30_000)','chargeCode(home[$0])','"fully charged"','"未充电"','coreOnly ? nil : fetchAccountStats'])has(client,m);
for(const m of ['correctedCurrent','correctedPower','power / voltage','voltage * current'])not(client,m);
const source=read('Shared/WidgetDataSource.swift');
has(source,'currentOwner == activeOwner');has(source,'WidgetCredentialStore.read(at: completedAt) == credential');
for(const m of ['URLSession','WidgetCredentialStore.save','containerURL('])not(read('Tests/SystemSurfaceModelTests.swift'),m);
// Source-contract linkage for the real Swift lock boundary.
const commit=credential.split('public static func commitRefresh(')[1].split('public static func permitsDelivery(')[0];
for(const m of ['coordinated {','readUnlocked(at: Date()) == credential','owner == snapshot.owner','WidgetFetchCache.write(snapshot, vehicle: vehicle)','SystemSnapshotStore.currentOwner()) == owner','WidgetFetchCache.clear()'])has(commit,m);
const revoke=credential.split('public static func clear() -> Bool')[1];
has(revoke,'coordinated {');has(revoke,'WidgetFetchCache.clear()');has(revoke,'SecItemDelete');
not(source,'WidgetFetchCache.write(');has(source,'WidgetCredentialStore.commitRefresh(snapshot, matching: credential, vehicle: vehicle)');
has(source,'WidgetCredentialStore.permitsDelivery(owner: snapshot.owner, matching: credential)');
has(source,'WidgetCredentialStore.permitsDelivery(owner: owner, matching: credential)');
const cache=read('Shared/WidgetFetchCache.swift');has(cache,'func write(_ snapshot: SystemSnapshot, vehicle: WidgetFetchedVehicle) -> Bool');
not(cache,'try? data.write');has(cache,'catch { return false }');
// Hard deadlines must not depend on a container read. Validate before claiming the one-shot gate.
const snapshotGate=layout.split('func getSnapshot(in context:')[1].split('func getTimeline(in context:')[0];
ordered(snapshotGate,'completion(entry)','gate.scheduleFallback(seconds: 1) { [empty] in empty }','ZeehoWidgetReader.read','gate.finish(ZeehoWidgetReader.validatedForDelivery(entry))');
const timelineGate=layout.split('func getTimeline(in context:')[1].split('private static let reloadGate')[0];
ordered(timelineGate,'completion(timeline)','gate.scheduleFallback(seconds: 12) { [empty] in','Timeline(entries: [empty]','ZeehoWidgetReader.read','ZeehoWidgetReader.refreshConfiguration()', 'gate.scheduleFallback(seconds: WidgetRefreshPolicy.staleSnapshotGraceSeconds)', 'Self.timeline(entry: local', 'await WidgetDataSource.load', 'gate.finish(Self.timeline(entry: entry');
const buildTimeline=layout.split('private static func timeline(entry candidate:')[1].split('enum ZeehoWidgetReader')[0];
ordered(buildTimeline,'ZeehoWidgetReader.validatedForDelivery(candidate)','stale_authorization','Timeline(entries: [entry]','var entries = [entry]','snapshot: snapshot','authorizationProof: entry.authorizationProof');
not(buildTimeline,'ZeehoWidgetReader.refreshConfiguration()');
ordered(layout,'timers.append(item)','asyncAfter(deadline:');
ordered(layout,'completion = nil','timers.removeAll()', 'pending.forEach { $0.cancel() }','callback?(value)');
ordered(credential,'lock.lock(before:', 'LOCK_EX | LOCK_NB', 'attempt < 20', 'usleep(5_000)');
ordered(credential,'let group = AppGroup.current()', 'return [named, group]', 'kSecAttrAccessGroup as String: group','for group in groups','SecItemCopyMatching','SecItemAdd');
not(credential,'useSharedGroup: false');
ordered(bridge,'try SystemSnapshotStore.write(snapshot', 'widgetCredentialUnavailable = !WidgetCredentialStore.save(credential)','widgetCredentialUnavailable && !WidgetCredentialStore.clear()', 'enabled = true', 'reloadWidget(snapshot, force: envelope.forceWidgetReload == true');
ordered(bridge,'lastWidgetVehicle.map { snapshot.vehicle?.hasSameWidgetContent(as: $0, at: now)', 'guard force || changed ||', 'lastWidgetVehicle = snapshot.vehicle', 'WidgetCenter.shared.reloadTimelines');
const sameContent=settingsModel.split('func hasSameWidgetContent(')[1].split('public struct SystemWidgetLayout')[0];
for(const key of ['visibleSOCPercent','visibleCharging','rangeKm','tireFrontBar','tireRearBar','lastMileKm','visibleTodayMile','integral','unread','lockState','online']) has(sameContent,'previous.'+key);
for(const marker of ['WidgetDiagnostics.read(.timelineReady)','receipt.ownerID == id','receipt.build == build']) has(bridge,marker);
for(const key of ['widgetTimelineAt','widgetTimelineOrigin','widgetTimelineReason','widgetCredentialUnavailable']){
  has(bridge,'"'+key+'"');has(controller,'"'+key+'"');has(surfacePage,'state.'+key);
}
const deliveryReader=layout.split('static func validatedForDelivery(')[1].split('static func read(')[0];
for(const m of ['SystemSnapshotStore.currentOwner()','owner == snapshot.owner','entry.origin == .live || entry.origin == .cache','WidgetCredentialStore.read()','credential?.ownerID == owner.ownerIdentifierString','SystemSnapshotStore.currentOwner()) == owner','snapshot: nil','stale_authorization'])has(deliveryReader,m);
// Real presentation path: changing a label never activates a scope, starts location, or renews credentials.
const presentation=bridge.split('func presentation(payload: String)')[1].split('private struct Envelope:')[0];
ordered(presentation, 'let key = owner.accountVINHash', 'existing.settings.design.editRevision == edit.baseRevision', 'try persist(records)', 'guard active else', 'SystemSnapshotStore.writeWidgetSettings(projection', 'WidgetCenter.shared.reloadTimelines', 'CouiLiveActivities.shared.reprojectSettings');
for(const m of ['SystemSnapshotStore.activate(', 'WidgetCredentialStore.save(', 'setMode(', 'queueActivity(snapshot', 'SystemSnapshotStore.write(snapshot'])not(presentation,m);
for(const m of ['snapshot_owner_unreadable','preferencesURL()', 'Data(contentsOf: url) == data', 'generatedFamilies(owner:', 'recordTiming("local"', 'recordTiming("requested"'])has(bridge,m);
const receipts=read('Shared/WidgetDiagnostics.swift');
for(const m of ['receipt.operationID == design.operationID','receipt.editRevision == design.editRevision','receipt.family == family','receipt.build == build','receipt.ownerID == owner.ownerIdentifierString','receipt.hasVehicle == true'])has(receipts,m);
for (const m of ['draft = batch.fold(committed)', 'studio(f, "recover"', 'val expected = operation','!studioVisible || !current(f)', 'listOf(1_000L, 4_000L, 5_000L)', 'f.account.id == f.owner.id','fromWidget = true','now - created >= 60_000'])has(controller,m);
ordered(store, 'let old = try decodeSettings(existing)', 'old.design.editRevision < value.design.editRevision', 'data.count <= 2048', 'try protectedWrite(data, to: target)', 'guard try settings(at: root, active: active) == value');
has(settingsModel, 'public var lockPrivacy: Bool = true');
ordered(deliveryReader, 'WidgetDataSource.loadLocal(at: now)', 'credential?.deliveryProof == entry.authorizationProof', 'SystemSnapshotStore.widgetSettings(expectedOwner: owner)', 'WidgetDataSource.removingAccountStats(snapshot)');
// Credential-only restart transaction preserves presentation and snapshot sharing.
const credentialOnly=bridge.split('if envelope.revokeCredential == true {')[1].split('if envelope.clear != true')[0];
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
for(const m of ['current.matchesMaterial(value)', 'current.isUsable(at: now.addingTimeInterval(24 * 3600))', 'guard !renewingOnly else { return false }','guard WidgetFetchCache.clear() else { return false }','return try saveUnlocked(value)'])has(save,m);
assert.ok(save.indexOf('WidgetFetchCache.clear()')<save.lastIndexOf('saveUnlocked(value)'));assertions++;
ordered(save, 'current.matchesMaterial(value)', 'current.isUsable(at: now.addingTimeInterval(24 * 3600))', 'return true', 'return try saveUnlocked(value)', 'guard !renewingOnly', 'WidgetFetchCache.clear()');
ordered(commit, '!Task.isCancelled', 'WidgetFetchCache.write(snapshot, vehicle: vehicle)', 'if vehicle.seed == nil', 'WidgetHistoryStore.append(vehicle');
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
const replay=read('BroadcastUpload/SampleHandler.swift')+read('ZeehoCouiApp/Cast/InstrumentCastServer.swift');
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
