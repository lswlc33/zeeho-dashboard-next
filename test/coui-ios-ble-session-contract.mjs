// Source checks and offline Kotlin name matching only: no Bluetooth, account, vehicle or iOS runtime.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const platform = new URL('../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/', import.meta.url);
const host = readFileSync(new URL('IosDeviceHostPort.kt', platform), 'utf8');
const ble = readFileSync(new URL('IosBleTransport.kt', platform), 'utf8');
function section(source, start, end) {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from + start.length);
  assert.ok(from >= 0 && to > from, `Missing section: ${start} … ${end}`);
  return source.slice(from, to);
}
function ordered(source, ...tokens) {
  let cursor = 0;
  for (const token of tokens) {
    const index = source.indexOf(token, cursor);
    assert.ok(index >= 0, `Missing or out of order: ${token}`);
    cursor = index + token.length;
  }
}

// A global v1 record must not be assigned to the next vehicle, even on retry or forget.
assert.doesNotMatch(host, /zeehocoui[.]external[.]remembered[.]v1/);
assert.match(host, /KEY_EXTERNAL_PREFIX = "zeehocoui[.]external[.]remembered[.]v2[.]"/);
ordered(host, 'externalKey = identity.vin.trim().takeIf', 'it.isNotEmpty()',
  'KEY_EXTERNAL_PREFIX + repository.featureSha256(it.encodeToByteArray())', 'MutableStateFlow(initialSnapshot())');
const external = section(host, 'fun handleExternalConnect(', 'fun openAppSettings(');
ordered(external, 'val key = externalKey ?: return', 'resetExternal()', 'val sessionId = bleSessionId',
  'connectExternal(sessionId, key, id, params)', 'if (activeBleSession(sessionId)) resetExternal()', 'throw cancelled',
  'ble.waitForPoweredOn()', 'if (!activeBleSession(sessionId)) return', 'defaults.setObject(', 'forKey = key)', 'ble.findPeripheral(id)');
ordered(external, 'fun handleExternalForget(', 'val key = externalKey ?: return', 'id != mutable.value.external.remembered?.id',
  'resetExternal()', 'defaults.removeObjectForKey(key)', 'fun loadRememberedExternal(', 'val key = externalKey ?: return null', 'defaults.stringForKey(key)');

// A late lookup, connect failure, notify completion or initial write may not touch a replacement session.
assert.match(host, /!closed && sessionId == bleSessionId && repository[.]featureIdentityCurrent[(]identity[)]/);
const guard = 'if (!activeBleSession(sessionId)) return DeviceHostResult("STALE_RESULT", false)';
ordered(external, 'hit.await()', guard, 'ble.stopScan()', 'ble.connect(', 'onDisconnect =',
  'if (activeBleSession(sessionId)) resetExternal()', guard, 'if (chars == null)', 'resetExternal("CONNECT_FAILED")',
  'ble.enableNotifyAndWait(', guard, 'if (!notifyOk', 'delay(120L)', guard, 'telemetryDevice = device',
  'sendExternalFrames(sessionId, protocol.initialFrames())', guard, 'externalWriteFlipped = true',
  'sendExternalFrames(sessionId, protocol.initialFrames())', guard, 'externalPollJob = scope.launch',
  'delay(1_000L)', 'if (!activeBleSession(sessionId)) break', 'sendExternalFrames(sessionId, pollFrames)');
ordered(host, 'fun sendExternalFrames(', 'for (frame in frames)', 'if (!activeBleSession(sessionId)) return false',
  'ble.write(', 'if (!ok || !activeBleSession(sessionId)) return false', 'delay(60L)', 'fun handleExternalNotify(', 'if (!activeBleSession(sessionId)');
const reset = section(host, 'fun resetExternal(', 'fun parseManufacturerIds(');
ordered(reset, 'bleSessionId++', 'externalScanId++', 'externalPollJob?.cancel()', 'externalProtocol?.reset()',
  'externalLastReading = ExternalBmsReading()', 'ble.stopScan()', 'ble.disconnect()', 'externalLookup?.complete(null)',
  'DeviceExternalSnapshot(', 'remembered = snap.external.remembered');
assert.doesNotMatch(reset, /telemetryDevice = snap|connected = true|snap[.]external[.]copy/);

// Disconnect must clear the selection and revoke the UI confirmation before a suspended write resumes.
const controller = section(host, 'fun resetController(', 'fun resetExternal(');
ordered(controller, 'bleSessionId++', 'selectedControllerChar = null', 'controllerChars = emptyList()', 'ble.disconnect()',
  '++revisionCounter', 'controllerRevision = revision', 'put("reason", "disconnected")', 'resetController(reconnecting = true)',
  'val sessionId = bleSessionId', 'ble.waitForPoweredOn()', guard, 'delay(3_000L)', guard, 'ble.stopScan()',
  'ble.connect(target.peripheral, onDisconnect =', 'if (activeBleSession(sessionId)) resetController()', guard, 'controllerChars = chars.filter');
ordered(controller, 'fun handleControllerWrite(', 'if (expectedRev != mutable.value.controllerRevision)',
  'ble.write(selected.uuid', 'serviceUuid = selected.serviceUuid', 'if (!activeBleSession(sessionId) || expectedRev != mutable.value.controllerRevision)',
  'updateController("done"');

ordered(controller, 'automatic && controllerPeripheralId != null && dev.id != controllerPeripheralId',
  'controllerCandidate(dev.name, dev.peripheral.name)', 'val target = found ?: run', 'controllerPeripheralId = target.id', 'ble.connect(target.peripheral');
assert.doesNotMatch(controller, /scannedDevices[(][)]|dev.serviceUuids/);
const { compileKotlinOffline } = await import('./coui-offline-kotlin-runner.mjs');
const candidate = compileKotlinOffline({ sources: [], mainClass: 'CandidateKt', generated: { 'Candidate.kt': [
  section(host, 'private fun controllerCandidate(', 'private suspend fun connectController('),
  'fun main() {',
  '    check(controllerCandidate("ZeEho K1-01", null))',
  '    check(controllerCandidate("", "k1_test"))',
  '    check(controllerCandidate("CFMOTO-1", null))',
  '    check(!controllerCandidate("ZEEHO K2", "K1"))',
  '    check(!controllerCandidate("CFMOTO", "K2_1"))',
  '    check(!controllerCandidate("K10", "CTRL"))',
  '    check(!controllerCandidate("ZEEHO", null))',
  '}',
].join('\n') } });
try { candidate.run(); } finally { candidate.dispose(); }

// The central may report an old cancellation after an immediate retry for the same UUID.
ordered(ble, 'suspend fun connect(', 'val attempt = generation', 'disconnecting[peripheral.identifier.UUIDString]',
  'draining.await()', 'if (attempt != generation', 'mgr.connectPeripheral(', 'if (attempt != generation || connected != true)',
  'PeripheralDelegate(attempt)', 'peripheral.discoverServices(null)', 'if (attempt != generation || found.isNullOrEmpty())',
  'finally {', 'if (!ready && attempt == generation) disconnect()');
const finish = section(ble, 'fun finishConnection(', 'fun close()');
ordered(finish, 'generation++', 'connectedPeripheral ?: pendingConnectPeripheral', 'peripheral?.delegate = null',
  'characteristics.clear()', 'onDisconnected = null', 'pendingConnect = null', 'pendingDiscover = null', 'pendingServicesCount = 0',
  'pendingWrite = null', 'pendingNotify = null', 'disconnecting[peripheral.identifier.UUIDString]', 'cancelPeripheralConnection(peripheral)',
  'disconnected?.invoke(reason)', 'connect.resume(false)', 'discover.resume(emptyList())', 'write.resume(false)', 'notify.resume(false)');
ordered(ble, 'centralManagerDidUpdateState(', 'finishConnection(cancelPeripheral = false)', 'interrupted?.invoke()',
  'disconnecting.remove(didFailToConnectPeripheral.identifier.UUIDString)', 'disconnecting.remove(didDisconnectPeripheral.identifier.UUIDString)',
  'finishConnection(cancelPeripheral = false, reason =', 'class PeripheralDelegate(private val attempt: Long)');
const callbacks = ble.slice(ble.indexOf('class PeripheralDelegate('));
assert.equal((callbacks.match(/if [(]attempt != generation [|][|]/g) ?? []).length, 5, 'guard every peripheral delegate callback');
console.log('PASS iOS BLE source contract: vehicle slots, wait boundaries, disconnect, confirmation and same-UUID retry');
