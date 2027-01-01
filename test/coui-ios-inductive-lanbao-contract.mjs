// Source wiring plus Kotlin/JVM checks of the production matching rules using synthetic inputs.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const source = (set, file) => readFileSync(new URL(
  `../app-shell/composeApp/src/${set}Main/kotlin/io/github/lswlc33/zeehocoui/${file}.kt`, import.meta.url), 'utf8');
const host = source('ios', 'platform/IosDeviceHostPort');
const form = source('common', 'ui/AndroidDeviceExternalForms');
const page = source('common', 'ui/AndroidDeviceConnectionPages');
function section(text, start, end) {
  const from = text.indexOf(start);
  const to = text.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, `Missing ${start} … ${end}`);
  return text.slice(from, to);
}

assert.ok(host.includes('needsMatchingCode = remembered?.family == DeviceExternalFamily.LANBAO'));
assert.ok(host.includes('DeviceExternalFamily.LANBAO && externalActiveSecret == null'));
assert.doesNotMatch(form, /rememberSaveable/);
assert.ok(form.includes('snapshot.needsMatchingCode -> { secret = ""; retryId = remembered.id'));
const retry = section(form, 'CouiOverlayDialog(show = retryId', 'CouiOverlayDialog(show = forget');
ordered(retry, 'id == snapshot.remembered?.id', 'androidDeviceExternalSecretValid(secret)',
  '"id" to id, "secret" to secret', 'dismiss()', 'DeviceHostAction.ExternalRetry');
assert.ok(!retry.includes('snapshot.devices'));
ordered(section(host, 'fun handleExternalRetry(', 'fun handleExternalConnect('),
  'if (id != remembered.id) return', 'secret ?: externalActiveSecret', 'handleExternalConnect(params)');
assert.doesNotMatch(host, /defaults[.]setObject[(].*[Ss]ecret/);
ordered(host, 'failure = startExternalChannel(', 'if (failure.isEmpty())', 'externalActiveSecret = secret',
  'DeviceHostResult("EXTERNAL_CONNECTED", true)');
assert.ok(page.includes('session.perform(DeviceHostCommand(DeviceHostAction.InductiveRefresh))'));
assert.ok(page.includes('feedback.host(DeviceHostAction.InductiveRefresh, mapOf("explicit" to "true"))'));
assert.ok(host.includes('handleInductive(explicit = command.params["explicit"] == "true")'));
ordered(host, 'if (!explicit) return false', 'ble.requestAuthorizationIfNeeded(true)', 'return ble.awaitAuthorization()');
const pair = section(host, 'fun handleInductivePair(', 'private fun matchesInductiveTarget(');
assert.doesNotMatch(host, /pair_request_started|PAIR_REQUEST_STARTED/);
assert.ok(pair.includes('activeBleSession(sessionId) && inductiveOwnerCurrent()'));
assert.ok(pair.includes('KEY_GAUGE_PERIPHERAL_PREFIX + identity.vin'));
function ordered(text, ...steps) {
  let position = 0;
  for (const step of steps) {
    const found = text.indexOf(step, position);
    assert.ok(found >= position, `Missing or out of order: ${step}`);
    position = found + step.length;
  }
}
ordered(pair, 'matchesInductiveTarget(', 'hit.complete(dev.peripheral)', 'hit.await()', 'if (!current()) return',
  'if (target == null) return', 'ble.connect(target', 'if (!current()) return', 'if (chars.isNullOrEmpty()) return',
  'enableNotifyAndWait(ZeehoBleUuids.NOTIFY_CHAR, serviceUuid = ZeehoBleUuids.BLE1_SERVICE)',
  'if (!current()) return', 'if (!subscribed) return', 'DeviceHostResult("INDUCTIVE_SUBSCRIBED", true)');

const contract = compileKotlinOffline({ sources: [], mainClass: 'InductiveKt', generated: { 'Inductive.kt': [
  section(form, 'internal fun androidDeviceExternalSecretValid', '@Composable'),
  section(host, 'private fun containsSubarray(', 'private fun gaugeMatchScore('),
  section(host, 'private fun matchesInductiveTarget(', 'private fun appendMeterLog('),
  'fun main() {',
  '    check(!androidDeviceExternalSecretValid(""))',
  '    check(!androidDeviceExternalSecretValid("AAAAAA"))',
  '    check(androidDeviceExternalSecretValid("123456"))',
  '    check(androidDeviceExternalSecretValid("0123456789ab"))',
  '    val mac = byteArrayOf(1, 2, 3, 4, 5, 6)',
  '    check(!matchesInductiveTarget("", null, "", byteArrayOf()))',
  '    check(!matchesInductiveTarget("verified", mac, "neighbor", byteArrayOf(9, 8, 7, 4, 5, 6)))',
  '    check(matchesInductiveTarget("verified", null, "verified", byteArrayOf()))',
  '    check(matchesInductiveTarget("", mac, "target", byteArrayOf(0, 1) + mac))',
  '    check(matchesInductiveTarget("", mac, "target", mac.reversedArray()))',
  '}',
].join('\n') } });
try { contract.run(); } finally { contract.dispose(); }
console.log('PASS iOS Lanbao retry, explicit authorization, vehicle match and subscription feedback');
