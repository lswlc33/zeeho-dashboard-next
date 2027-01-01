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
assert.equal(source.match(/maxAgeSeconds: cacheMaxAgeSeconds/g)?.length, 2);
assert.match(source, /if coreOnly \{ return await refresh\(.*coreOnly: true\) \}[^]*if !force, let cached = WidgetFetchCache.read[^]*await refreshes.join/);
assert.match(source, /proof = credential.deliveryProof[^]*join\(owner: activeOwner, credential: credential, proof: proof/);
assert.match(source, /Key\(owner: owner, proof: proof\)[^]*waiters\[id\] = continuation[^]*WidgetDataSource.refresh\(/);
assert.match(source, /guard !Task.isCancelled, let flight = self.flights.removeValue/);
assert.match(source, /waiters.removeValue\(forKey: id\)[^]*waiters.isEmpty == true[^]*task.cancel\(\)/);
assert.equal(source.match(/WidgetCredentialStore.commitRefresh\(/g)?.length, 1);
assert.match(credential, /vehicle.coreOnly \|\| WidgetFetchCache.write\(snapshot\)/);
assert.match(source, /widgetSettings\(expectedOwner: activeOwner\)[^]*permitsDelivery[^]*WidgetVehicleClient.fetch[^]*currentOwner == activeOwner[^]*WidgetCredentialStore.read\(at: completedAt\) == credential[^]*commitRefresh/);

// Parallel core IO, then one common deadline for all five optional GET call sites.
assert.match(client, /async let batteryTask = getJSON[^]*let homeResult = await getJSON[^]*await batteryTask/);
assert.match(client, /coreTimeout: TimeInterval = 5\n/);
assert.match(client, /timeoutIntervalForResource = coreTimeout/);
assert.match(client, /statisticsBudget: TimeInterval = 1\.5/);
assert.equal(client.match(/systemUptime \+ statisticsBudget/g)?.length, 1);
assert.equal(client.match(/credential: credential, deadline: deadline/g)?.length, 5);
assert.match(client, /deadline - ProcessInfo.processInfo.systemUptime[^]*Task.sleep[^]*group.cancelAll\(\)[^]*group.next\(\)/);
assert.match(client, /coreOnly \? \[\] : requestedFields\(settings, charging: out.charging == true\)/);
assert.ok(client.includes('!settings.statsHidden'));
for (const size of ['medium', 'large']) {
    assert.ok(client.includes(`settings.design.${size}Style == "garage"`));
    assert.ok(client.includes('defaults: WidgetStatField.default' + size[0].toUpperCase() + size.slice(1)));
}
assert.match(client, /charging && !plugged.isEmpty \? plugged : daily[^]*selected.count < defaults.count/);
assert.match(client, /rideNeeded = !fields.isDisjoint.*\.today, \.last, \.duration[^]*rideNeeded \? getJSON/);
assert.match(client, /tiresNeeded = !fields.isDisjoint.*\.tirePair.*\.tireTempRear[^]*tiresNeeded \? getJSON/);
assert.match(client, /guard fields.contains\(\.integral\) \|\| fields.contains\(\.unread\) else[^]*for path in probes/);
for (const field of ['integral', 'unread']) assert.ok(client.includes(`fields.contains(.${field}) ? getJSON`));

// An out-of-range optional measurement must not invalidate unrelated valid data.
for (const field of ['totalMileKm', 'rangeKm', 'voltage', 'current', 'power', 'todayMileKm', 'lastMileKm', 'lastRideMinutes']) {
    const assignment = client.split(`out.${field} = measurement(`)[1]?.split('\n')[0];
    const range = assignment?.split('range: ')[1]?.split(')')[0];
    assert.ok(range && schema.includes(`number(value.${field}, range: ${range})`), field);
}
console.log('PASS iOS widget fetch: grant isolation, cancellation, budgets, selected statistics and field bounds (static only)');
