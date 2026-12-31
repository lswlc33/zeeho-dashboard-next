// Offline source contracts only: no Gradle, device, network, or credentials.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const android = 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/';
const common = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/';
const read = name => readFileSync(path.join(root, name), 'utf8');
const native = read(android + 'AndroidKmpNativeBridge.kt');
const intents = read(android + 'AndroidKmpIntentBridge.kt');
const model = read(common + 'platform/AppHostRequest.kt');
const store = read(android + 'NativeStore.java');
const routing = read(android + 'CouiMonitorNotificationRouting.kt');
const shortcuts = read(android + 'CouiShortcutRequest.kt');
const contains = (source, texts, boundary) => {
  for (const text of texts) assert.ok(source.includes(text), boundary + ': ' + text);
};
for (const forbidden of ['CouiRepository(', '.prepareControl(', '.confirmControl(', '.confirmFeatureWrite(']) {
  assert.ok(!intents.includes(forbidden), 'Intent must not dispatch a cloud write: ' + forbidden);
}
assert.ok(!native.includes('CouiRepository('), 'There must be one shared business-state owner');
for (const forbidden of ['getStringExtra(', 'getSerializableExtra(', 'getParcelableExtra(', 'intent.extras']) {
  assert.ok(!intents.includes(forbidden), 'Intent extras cannot supply identity or authority');
}
contains(intents, ['CouiMonitorNotificationRoute.take(intent)', 'route.resolve(app)',
  'route.isAllowed(app, resolved)', 'request.identity?.matches(state)', 'entry.identity != current',
  'shortcut.confirm(action, current)', 'dismiss(request.id)', 'fun clear()', 'parseCouiMessagePage(',
  'Notify.digest(it.vehicleMessageId()) == route.item', 'withTimeoutOrNull(15_000)',
  'for (page in 1..30)', 'repository.callFeature(repository.captureFeatureIdentity()'], 'Intent boundary');
contains(routing, ['Notify.monitorRouteValid(', 'CouiAccountRetention.vehicleAllowed(',
  'MonitorIdentity.authorized(context, it, "notification_click")'], 'Existing notification proof');
contains(shortcuts, ['if (!allowed || consumed || !matches(current)) return false'], 'One-use confirmation');
for (const forbidden of ['val token:', 'val proof:', '@Serializable', 'Parcelable']) {
  assert.ok(!model.includes(forbidden), 'Shared host display model contains authority');
}
for (const field of ['accountId','ownerAccountId','vin','accountEpoch','vehicleEpoch']) {
  assert.ok(model.includes(field + ' == state.'), 'Missing independent identity guard: ' + field);
}
contains(native, [': AndroidVerifiedStorageBridge', 'AndroidRetainedStorageBridge', 'verifiedAccountIds: Set<String>',
  'for (id in verifiedAccountIds)', 'CouiAccountRetention.verified(account, vins)',
  'proof.id !in verifiedAccountIds', 'proof.id !in revokedAccountIds', 'CouiAccountRetention.matches(proof, it)',
  'AndroidKmpNativeAuth.prepare(app, accounts, verifiedAccountIds, revokedAccountIds)', 'NativeStore.retentionLocked(app)',
  'AndroidLegacySnapshotCodec.enrichPreparedSnapshot(nextSnapshot, retiredJson, proofsJson)',
  'CouiAccountRetention.freeze(app, account,', 'val checked = AndroidLegacySnapshotCodec.inspect(final)',
  'check(checked.state == nextState)', 'snapshot(checked)', 'checked.metadataRows("proofs")',
  'storage.load().hasSameContentAs(next)', 'read.available && read.value == value',
  'NativeStore.updateSessionV2Durable(app, doc)', 'nativeSnapshotJsonEquals(saved.getString("final"), nextSnapshot)',
  'saved.optString("phase") !in setOf("prepared", "committed")', 'if (!sameIdentity(state, durable)) return@synchronized',
  '.put("native", nativeProjection())', 'saved.getJSONObject("native")', 'override fun retainedAccountId(',
  'override fun prepareRevoked('], 'Native transaction boundary');
assert.ok(native.indexOf('writeAtomic(journal, baseline.toString()') < native.indexOf('CouiAccountRetention.beginRemoval'),
  'Rollback journal must precede admission closure and history freeze');
for (const forbidden of ['.apply()', 'println(']) assert.ok(!native.includes(forbidden));
assert.match(native, /AndroidLegacySnapshotCodec\.snapshot\(left\) == AndroidLegacySnapshotCodec\.snapshot\(right\)/,
  'Transaction equality compares complete strict JSON documents');
const diagnostics = native.split('\n').filter(line => /Log\./.test(line));
assert.equal(diagnostics.length, 2, 'Native diagnostics use exactly two reviewed fixed-code call sites');
for (const line of diagnostics) {
  assert.match(line, /if \(BuildConfig.DEBUG\) Log\.w\(STORAGE_DIAGNOSTICS_TAG, "BRIDGE_" \+ stage.name/);
  assert.doesNotMatch(line, /message|stackTrace|printStackTrace|toString|snapshot|token|vin|uid/i);
}
contains(store, ['static Session updateSessionV2Durable(Context c, JSONObject j)', 'return updateSessionV2(c, j, true)',
  'if (!e.commit()) throw new IllegalStateException("NATIVE_SESSION_COMMIT")', '!sameRoutes(listed, routes(p))',
  'epoch != p.getLong(K_EPOCH, -1L)', 'vehicleEpoch != p.getLong(K_VEHICLE_EPOCH, -1L)'], 'Durable identity readback');
console.log('Android KMP native/Intent source contracts passed');
