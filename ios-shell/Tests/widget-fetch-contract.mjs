// Source-only contract. URLSession cancellation and WidgetKit delivery still require iOS.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = name => readFileSync(new URL('../Shared/' + name + '.swift', import.meta.url), 'utf8');
const source = read('WidgetDataSource');
const client = read('WidgetVehicleClient');
const credential = read('WidgetCredential');
const schema = read('SystemSnapshot');

assert.match(source, /fetchCacheSeconds: TimeInterval = 5 \* 60/);
assert.match(source, /cacheMaxAgeSeconds: TimeInterval = 45 \* 60/);
const cache = read('WidgetFetchCache');
const provider = readFileSync(new URL('../Widgets/ZeehoWidgets.swift', import.meta.url), 'utf8');
assert.ok(provider.includes('WidgetDataSource.needsSupplement('));
assert.ok(provider.includes('WidgetDataSource.removingAccountStats('));
assert.match(source, /if coreOnly .*coreOnly: true, force: true[^]*if !force [^]*loadLocal[^]*maxAgeSeconds: fetchCacheSeconds[^]*!needsSupplement[^]*await refreshes.join/);
assert.match(source, /func needsSupplement[^]*WidgetCredentialStore.read[^]*widgetSettings[^]*WidgetVehicleClient.missingFields/);
assert.match(source, /let missing = WidgetVehicleClient.missingFields[^]*reusable && !missing.contains[^]*seed = safeCache/);
assert.match(source, /fallback[^]*batch.cached.*maxAgeSeconds: cacheMaxAgeSeconds[^]*preferredLocal/);
assert.match(source, /proof = credential.deliveryProof[^]*join\(owner: activeOwner, credential: credential, proof: proof/);
assert.match(source, /Key\(owner: owner, proof: proof\)[^]*waiters\[id\] = continuation[^]*WidgetDataSource.refresh\(/);
assert.match(source, /guard !Task.isCancelled, let flight = self.flights.removeValue/);
assert.match(source, /waiters.removeValue\(forKey: id\)[^]*waiters.isEmpty == true[^]*task.cancel\(\)/);
assert.equal(source.match(/WidgetCredentialStore.commitRefresh\(/g)?.length, 1);
assert.match(credential, /beginRefresh[^]*coordinated [^]*readUnlocked[^]*currentOwner[^]*if coreOnly[^]*WidgetFetchCache.begin/);
assert.match(credential, /commitRefresh[^]*readUnlocked[^]*WidgetVehicleClient.allowsAccount[^]*vehicle.grantAt == credential.updatedAt[^]*vehicle.coreOnly [|][|] WidgetFetchCache.write[^]*vehicle.seed == nil [^]*WidgetHistoryStore.append/);
assert.match(source, /widgetSettings[(]expectedOwner: activeOwner[)][^]*beginRefresh[^]*WidgetVehicleClient.fetch[^]*currentOwner == activeOwner[^]*WidgetCredentialStore.read[(]at: completedAt[)] == credential[^]*commitRefresh/);
assert.match(cache, /decode[(]Record.self[^]*record.owner == owner, record.grantAt == grantAt/);
assert.ok(!cache.includes('decode(SystemSnapshot.self'));
assert.match(cache, /func begin[^]*batch.generation = UUID[(][)][^]*persist[(]batch[)]/);
assert.match(cache, /func write[^]*batch.generation == vehicle.generation[^]*sampledAt >= [^]*batch.snapshot = snapshot[^]*persist[(]batch[)]/);
assert.match(cache, /func blocks[^]*date < until[^]*!force[^]*limited[^]*denied/);
assert.ok(cache.includes('if fullFetch && outcome == .partial { return false }'));
assert.match(client, /group\(\$0\) == \.core \|\| batch\.attempts.*fullFetch: true[^]*let missingCore = fields\.contains[^]*hasValue: !missingCore/);
assert.match(client, /out\.attempts\[groupID\] = statisticAttempt[^]*if error == nil, !complete, WidgetStatField\.allCases[^]*vehicle\.hasField[^]*vehicle\.seed\?\.hasField[^]*WidgetFetchAttempt\(partialAt: date\)/);
assert.match(source, /cached\.validated\(expectedOwner: owner, now: date\)[^]*prefersHost\(snapshot, over: cached[^]*permitsDelivery\(owner: owner, matching: credential\)/);
const selection = source.split('static func prefersHost(')[1].split('private static func currentSnapshot(')[0];
assert.match(selection, /widgetSourceAt\(host, at: date\)[^]*widgetSourceAt\(cached, at: date\)[^]*hostTime > cacheTime[^]*missingFields[^]*maxAgeSeconds: cacheMaxAgeSeconds[^]*hostMissing < cacheMissing/);
assert.doesNotMatch(selection, /capturedAt|\.updatedAt/);
assert.ok(client.includes('http.value(forHTTPHeaderField: "Retry-After")'));
assert.ok(client.includes('if probeError?.stopsRequests == true { break }'));
assert.ok(client.includes('min(prior ?? statsAt, statsAt)'));
assert.ok(source.includes('socUpdatedAt: prior?.socUpdatedAt'));
assert.ok(source.includes('chargingUpdatedAt: prior?.chargingUpdatedAt'));

// Parallel core IO, then one common deadline for all five optional GET call sites.
assert.match(client, /async let batteryTask = getJSON[^]*let homeResult = await getJSON[^]*await batteryTask/);
assert.match(client, /coreTimeout: TimeInterval = 5\n/);
assert.match(client, /timeoutIntervalForResource = coreTimeout/);
assert.match(client, /statisticsBudget: TimeInterval = 1\.5/);
assert.equal(client.match(/systemUptime \+ statisticsBudget/g)?.length, 1);
assert.equal(client.match(/credential: credential, deadline: deadline/g)?.length, 5);
assert.match(client, /deadline - ProcessInfo.processInfo.systemUptime[^]*Task.sleep[^]*group.cancelAll\(\)[^]*group.next\(\)/);
assert.ok(client.includes('coreOnly ? [] : requestedFields(current, owner: batch.owner, charging: out.charging == true)'));
assert.ok(client.includes('let deadline = until ?? (ProcessInfo.processInfo.systemUptime + statisticsBudget)'));
assert.ok(source.includes('deadline: manualCore ? nil : result.supplementDeadline'));
assert.ok(source.includes('if let deadline, seed == nil || ProcessInfo.processInfo.systemUptime >= deadline'));
const demand = client.split('static func requestedFields(')[1].split('static func missingFields(')[0];
assert.ok(demand.includes('var fields: Set<WidgetStatField> = [.soc, .range]'));
assert.ok(demand.includes('let hidden = settings.statsHidden'));
for (const family of ['small', 'medium', 'large']) {
    assert.ok(demand.includes(`design.statFields(for: "${family}", statsHidden: hidden, charging: charging`));
}
assert.ok(demand.includes('daily: settings.mediumStats, plugged: settings.mediumChargingStats'));
assert.ok(demand.includes('daily: settings.stats, plugged: settings.chargingStats'));
assert.doesNotMatch(demand, /smallStyle|mediumStyle|largeStyle|defaultMedium|defaultLarge/);
assert.ok(demand.includes('fields.subtract([.fullAt, .charged])'));
assert.match(demand, /!allowsAccount[^]*fields.subtract.*integral, .unread/);
assert.match(client, /settings.accountHash == hash && settings.design.accountStatsAllowed[^]*settings.design.projectedOwner == owner.ownerIdentifierString/);
assert.match(client, /func permitted[^]*allowsAccount[^]*permitsDelivery[^]*guard permitted[(][)][^]*guard let uid, permitted[(][)]/);
assert.match(client, /case .today, .last, .duration: return .ride[^]*case .tireFront, .tireRear, .tirePair, .tireTempFront, .tireTempRear: return .tires/);
assert.match(client, /rideNeeded = fields.contains.*== .ride[^]*rideNeeded [ ?]+getJSON/);
assert.match(client, /tiresNeeded = fields.contains.*== .tires[^]*tiresNeeded [ ?]+getJSON/);
assert.match(client, /guard fields.contains\(\.integral\) \|\| fields.contains\(\.unread\) else[^]*for path in probes/);
for (const field of ['integral', 'unread']) assert.ok(client.includes(`fields.contains(.${field}) ? getJSON`));

// An out-of-range optional measurement must not invalidate unrelated valid data.
for (const field of ['totalMileKm', 'rangeKm', 'voltage', 'current', 'power', 'todayMileKm', 'lastMileKm', 'lastRideMinutes']) {
    const assignment = client.split(`out.${field} = measurement(`)[1]?.split('\n')[0];
    const range = assignment?.split('range: ')[1]?.split(')')[0];
    assert.ok(range && schema.includes(`number(value.${field}, range: ${range})`), field);
}
console.log('PASS iOS widget fetch: coverage, projection, stale-write fencing, cancellation, budgets and bounds (static only)');
