// Exercise production projections with synthetic, identity-scoped local data only.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = fileURLToPath(new URL('../', import.meta.url));
const common = 'app-shell/composeApp/src/commonMain/';
const app = common + 'kotlin/io/github/lswlc33/zeehocoui/';
const ui = app + 'ui/';
const read = path => readFileSync(root + path, 'utf8');
const ride = read(ui + 'AndroidRideData.kt');
const host = read(ui + 'HistoryHostPort.kt');
const runner = compileKotlinOffline({
  sources: [app + 'data/AppModels.kt', app + 'data/AppFeatureModels.kt', ui + 'BatteryChargeData.kt',
    ui + 'BatteryChargeUsage.kt', 'native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysis.kt',
    'test/CouiRideChargeUsageContract.kt'].map(file => root + file),
  generated: { 'ChargeUiHelpers.kt': [
    'package io.github.lswlc33.zeehocoui.ui', 'import io.github.lswlc33.zeehocoui.data.*',
    'import kotlinx.serialization.json.*', 'import kotlin.math.round',
    host.slice(host.indexOf('internal fun AppState.historyIdentity(')),
    ride.slice(ride.indexOf('internal fun androidRideSessionKey('), ride.indexOf('internal fun androidRideSessionPoints(')),
    ride.slice(ride.indexOf('internal fun androidRideMillis('), ride.indexOf('internal fun androidRideTime(')),
    ride.slice(ride.indexOf('internal fun androidRideNumber('), ride.indexOf('internal fun androidRideMinutes(')),
  ].join('\n') },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.ui.CouiRideChargeUsageContractKt', prefix: 'coui-ride-charge-usage-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }

const android = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidHistoryHostPort.kt');
const ios = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosHistoryHostPort.kt');
for (const adapter of [android, ios]) assert.ok(adapter.includes('range.withLatestChargeUsage('));
assert.ok(ios.includes('chargeHistory(it, ledger, now)') && ios.includes('sessions = batteryChargeSessions(charge)'));
assert.ok(!ios.includes('chargeHistory(it, records, now)'));
const rangeRead = ios.slice(ios.indexOf('override suspend fun batteryRange('), ios.indexOf('override suspend fun saveBatteryRange('));
const historyRead = ios.slice(ios.indexOf('override suspend fun read(request: HistoryReadRequest)'), ios.indexOf('private fun loadLegacyRecords('));
assert.match(rangeRead, /withContext\(Dispatchers\.Default\)[\s\S]*loadChargeLedger\(scope\)[\s\S]*loadLedger\(scope\)[\s\S]*\.takeIf \{ repository\.featureIdentityCurrent\(identity\)/);
assert.match(historyRead, /withContext\(Dispatchers\.Default\) \{ readHistory\(request\) \}\s*\.takeIf \{ repository\.featureIdentityCurrent\(request\.identity\)/);
const detail = read(ui + 'AndroidRideCharge.kt'), home = read(ui + 'BatteryChargeHomeRecent.kt');
for (const page of [detail, home]) assert.ok(page.includes('BatteryChargeUsageStats(') && page.includes('batteryChargeUsage('));
const refs = new Set((detail + home).match(/ride_charge_usage_\w+/g));
for (const locale of ['values', 'values-zh']) {
  const xml = read(common + 'composeResources/' + locale + '/strings_ride_charge_usage.xml');
  assert.deepEqual(new Set(xml.match(/ride_charge_usage_\w+/g)), refs);
}
console.log('PASS charge usage bindings and bilingual resources (source checks)');
