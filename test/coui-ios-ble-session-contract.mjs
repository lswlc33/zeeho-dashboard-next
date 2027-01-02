// Source checks and offline Kotlin name matching and synthetic BMS readings: no Bluetooth, account, vehicle or iOS runtime.
import { fileURLToPath } from 'node:url';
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
  'if (activeBleSession(sessionId)) resetExternal("CONNECT_FAILED")', guard, 'if (chars == null)', 'failure = "CONNECT_FAILED"',
  'externalChannels(family, chars)', 'failure = startExternalChannel(', guard, 'if (failure.isEmpty())',
  'externalPollJob = scope.launch', 'delay(1_000L)', 'if (!activeBleSession(sessionId)) break',
  'resetExternal("DATA_TIMEOUT")', 'sendExternalFrames(sessionId, protocol.nextPollFrames())',
  'ble.disconnect()', 'protocol.reset()', 'externalReadings = IosBmsReadings()', guard, 'resetExternal(failure)');
const channel = section(host, 'fun startExternalChannel(', 'fun handleExternalDisconnect(');
const active = 'if (!activeBleSession(sessionId)) return "STALE_RESULT"';
ordered(channel, 'ble.enableNotifyAndWait(', active, 'if (!notifyOk', 'delay(120L)', active,
  'connected = false, busy = true, connection = "WAITING_DATA"', 'protocol.initialFrames()',
  'sendExternalFrames(sessionId, frames)', active, 'return "WRITE_FAILED"', 'delay(1_000L)', active,
  'written && externalReadings.lastPrimaryAt > 0L', 'publishExternal(now)', 'return ""',
  'return "DATA_TIMEOUT"', 'externalWriteWithResponse = !externalWriteWithResponse', 'flipped = true');
assert.doesNotMatch(channel, /connected = true/);
ordered(host, 'fun sendExternalFrames(', 'for (frame in frames)', 'if (!activeBleSession(sessionId)) return false',
  'ble.write(', 'if (!ok || !activeBleSession(sessionId)) return false', 'fun handleExternalNotify(', 'if (!activeBleSession(sessionId)',
  'externalReadings.accept(it, now)', 'fun publishExternal(', 'externalReadings.fresh(now)', 'connected = true');
ordered(ble, 'writeMutex.withLock', 'if (useWithResponse && pendingWrite != null)', 'currentCoroutineContext().ensureActive()',
  'if (attempt != generation) return false', 'peripheral.canSendWriteWithoutResponse', 'delay(if (useWithResponse) 20L else 60L)',
  'if (!didUpdateValueForCharacteristic.matches(notifyTarget)) return',
  'if (!didUpdateNotificationStateForCharacteristic.matches(pendingNotifyCharacteristic)) return',
  'if (!didWriteValueForCharacteristic.matches(pendingWriteCharacteristic)) return');
ordered(host, 'peripheral = candidate,', 'serviceUuids = setOf(ZeehoBleUuids.BLE1_SERVICE)', 'handleGaugeNotify(bytes)');
ordered(external, 'ExternalBmsIdentity.gattProfiles(family).map { it.serviceUuid }.toSet()', 'ble.connect(', 'serviceUuids = services');
ordered(host, 'identity != externalIdentity', 'externalSession?.close()', 'val session = ensureExternalSession(identity)',
  'if (route == "gauge")', 'session.externalFeed', 'externalSource.collect', 'it.copy(external = reading)');
const gauge = section(host, 'fun handleGaugeConnect(', 'fun activeBleSession(');
ordered(gauge, 'ble.enableNotifyAndWait(', guard, 'sendGaugeCommand(BLE1_AUTH', guard,
  'sendGaugeCommand(BLE1_RESPONSE', guard, 'if (authStatus != 0L)', 'dashRequested = true',
  'sendGaugeCommand(BLE1_VIRTUAL', guard, 'periodRequested = true', 'sendGaugeCommand(BLE1_PERIOD', guard,
  'expireGaugeMetrics(', 'if (failedWrites || !hasGaugeReadings())', 'return DeviceHostResult("DEVICE_NOT_CONNECTED", false)',
  'gaugeConnected = true', 'gaugeWatch = scope.launch', 'resetGaugeSession("disconnected", "telemetry_timeout")');
const reset = section(host, 'fun resetExternal(', 'fun parseManufacturerIds(');
ordered(reset, 'bleSessionId++', 'externalScanId++', 'externalPollJob?.cancel()', 'externalProtocol?.reset()',
  'externalReadings = IosBmsReadings()', 'ble.stopScan()', 'ble.disconnect()', 'externalLookup?.complete(null)',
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

const common = new URL(platform.href.replace('/iosMain/', '/commonMain/'));
const types = readFileSync(new URL('DeviceHostPort.kt', common), 'utf8');
const samples = readFileSync(new URL('./coui-external-protocol-contract.kt', import.meta.url), 'utf8');
const bms = compileKotlinOffline({
  sources: [fileURLToPath(new URL('ExternalBmsProtocol.kt', common)), fileURLToPath(new URL('IosBmsReadings.kt', platform))],
  mainClass: 'io.github.lswlc33.zeehocoui.platform.ReadingsKt',
  generated: { 'Samples.kt': samples.replace('package io.github.lswlc33.zeehowebnext', 'package io.github.lswlc33.zeehocoui.platform')
    .replace('fun main() {', 'fun runProtocolSamples() {')
    .replaceAll('ExternalFamily', 'DeviceExternalFamily').replaceAll('ExternalDeviceIdentity', 'ExternalBmsIdentity')
    .replaceAll('ExternalDeviceProtocol', 'ExternalBmsProtocol').replaceAll('ExternalReading', 'ExternalBmsReading')
    .replaceAll('ExternalChargeState', 'ExternalBmsChargeState'),
    'Readings.kt': [
    'package io.github.lswlc33.zeehocoui.platform',
    section(types, 'public enum class DeviceExternalFamily(', 'public data class DeviceExternalDevice('),
    'private class Id(val UUIDString: String)',
    'private class CBPeripheral(val identifier: Id)',
    'private class CBService(val UUID: Id)',
    'private class CBCharacteristic(val service: CBService?, val UUID: Id)',
    section(ble, 'private fun matchUuid(', 'private fun findCharacteristic('),
    section(samples, 'private fun ByteArray.put16', 'private fun ByteArray.put32'),
    section(samples, 'private fun jbd(', 'private fun jk('),
    'fun main() {',
    'runProtocolSamples()',
    'check(CBPeripheral(Id("A")).matches(CBPeripheral(Id("A"))))',
    'check(!CBPeripheral(Id("B")).matches(CBPeripheral(Id("A"))))',
    'check(!CBPeripheral(Id("A")).matches(null))',
    'val jbd = ExternalBmsIdentity.gattProfiles(DeviceExternalFamily.JBD).first()',
    'val target = CBCharacteristic(CBService(Id(jbd.serviceUuid)), Id(jbd.notifyUuid))',
    'check(CBCharacteristic(CBService(Id("ff00")), Id("FF01")).matches(target))',
    'check(!CBCharacteristic(CBService(Id("FFE0")), Id("FF01")).matches(target))',
    'check(!CBCharacteristic(target.service, Id("FF02")).matches(target))',
    'check(!CBCharacteristic(null, target.UUID).matches(target))',
    'check(!target.matches(null))',
    section(samples, 'val basic = ByteArray(25)', 'val jr ='),
    section(samples, 'val cellData = ByteArray(4)', 'val cellsOnly ='),
    'val supported = DeviceExternalFamily.entries.filter { it.supportsConnection }',
    'check(supported.size == 9)',
    'for (family in supported) {',
    '  check(ExternalBmsIdentity.gattProfiles(family).isNotEmpty())',
    '  check(ExternalBmsProtocol.forFamily(family, "123456") != null)',
    '}',
    'val j = checkNotNull(ExternalBmsProtocol.forFamily(DeviceExternalFamily.JBD))',
    'val r = IosBmsReadings()',
    'val cells = j.onNotification(jbd(4, cellData)).single()',
    'r.accept(cells, 1000L); check(r.lastPrimaryAt == 0L)',
    'val frame = jbd(3, basic)',
    'check(j.onNotification(frame.copyOfRange(0, 7)).isEmpty())',
    'r.accept(j.onNotification(frame.copyOfRange(7, frame.size)).single(), 2000L)',
    'check(r.fresh(2000L).let { it.current == -1.0 && it.voltage == 64.0 && it.power == -64.0 })',
    'r.accept(cells, 16000L); check(r.lastPrimaryAt == 2000L)',
    'r.accept(ExternalBmsReading(voltage = 65.0, current = Double.NaN), 16500L)',
    'check(r.fresh(16999L).current == -1.0)',
    'check(r.fresh(17000L).let { it.voltage == 65.0 && it.current == null && it.power == null && it.deltaVoltage != null })',
    'check(r.fresh(31500L) == ExternalBmsReading())',
    '}',
  ].join('\n') },
});
try { process.stdout.write(bms.run()); } finally { bms.dispose(); }

// The central may report an old cancellation after an immediate retry for the same UUID.
ordered(ble, 'suspend fun connect(', 'val attempt = generation', 'disconnecting[peripheral.identifier.UUIDString]',
  'draining.await()', 'if (attempt != generation', 'mgr.connectPeripheral(', 'if (attempt != generation || connected != true)',
  'val active = connectedPeripheral', 'PeripheralDelegate(attempt, serviceUuids)',
  'active.discoverServices(serviceUuids?.map { CBUUID.UUIDWithString(it) })', 'if (attempt != generation || found.isNullOrEmpty())',
  'finally {', 'if (!ready && attempt == generation) disconnect()');
const finish = section(ble, 'fun finishConnection(', 'fun close()');
ordered(finish, 'generation++', 'connectedPeripheral ?: pendingConnectPeripheral', 'peripheral?.delegate = null',
  'characteristics.clear()', 'onDisconnected = null', 'pendingConnect = null', 'pendingDiscover = null', 'pendingServicesCount = 0',
  'pendingWrite = null', 'pendingNotify = null', 'disconnecting[peripheral.identifier.UUIDString]', 'cancelPeripheralConnection(peripheral)',
  'disconnected?.invoke(reason)', 'connect.resume(false)', 'discover.resume(emptyList())', 'write.resume(false)', 'notify.resume(false)');
ordered(ble, 'centralManagerDidUpdateState(', 'finishConnection(cancelPeripheral = false)', 'interrupted?.invoke()',
  'didConnectPeripheral.matches(pendingConnectPeripheral)', 'disconnecting.remove(didFailToConnectPeripheral.identifier.UUIDString)',
  'didFailToConnectPeripheral.matches(pendingConnectPeripheral)', 'disconnecting.remove(didDisconnectPeripheral.identifier.UUIDString)',
  'didDisconnectPeripheral.matches(connectedPeripheral ?: pendingConnectPeripheral)',
  'finishConnection(cancelPeripheral = false, reason =', 'class PeripheralDelegate(', 'private val attempt: Long');
const callbacks = ble.slice(ble.indexOf('class PeripheralDelegate('));
ordered(callbacks, 'serviceUuids == null || serviceUuids.any { matchUuid(service.UUID.UUIDString, it) }',
  'pendingServicesCount = services.size', 'peripheral.discoverCharacteristics(null, forService = service)',
  'if (error != null && serviceUuids == null)', 'didDiscoverCharacteristicsForService.takeIf { error == null }',
  'pendingServicesCount - 1', 'if (pendingServicesCount == 0)', 'cont.resume(characteristics.values.toList())');
assert.equal((callbacks.match(/if [(]attempt != generation [|][|]/g) ?? []).length, 5, 'guard every peripheral delegate callback');
console.log('PASS iOS BLE source contract: vehicle slots, wait boundaries, disconnect, confirmation and same-UUID retry');
