// Production shared history behavior with synthetic request/storage inputs. No Gradle, network or device claims.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const data = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/';
const shared = 'native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/';
const mapLocation = await readFile(path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidHistoryMapLocation.kt'), 'utf8');
const mapPolicy = mapLocation.slice(mapLocation.indexOf('internal fun historyMapOutsideChina'));
const sources = [data + 'AppModels.kt', data + 'AppFeatureModels.kt', shared + 'BatteryAnalysis.kt',
  ui + 'AndroidRideData.kt', ui + 'AndroidRideRequests.kt', ui + 'HistoryHostPort.kt', ui + 'BatteryHistoryPort.kt',
  ui + 'BatteryHistoryReadout.kt', 'test/CouiHistorySharedWiringContract.kt'].map(file => path.join(root, file));
const runner = compileKotlinOffline({ sources, generated: {
  'MapCoordinatePolicy.kt': ['package io.github.lswlc33.zeehowebnext', 'import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint', 'import kotlin.math.*', mapPolicy].join('\n'),
  'ComposableBoundary.kt': [
    'package androidx.compose.runtime',
    '@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE)',
    'annotation class Composable',
    'class ProvidableCompositionLocal<T>(val defaultFactory: () -> T)',
    'fun <T> staticCompositionLocalOf(defaultFactory: () -> T): ProvidableCompositionLocal<T> = ProvidableCompositionLocal(defaultFactory)',
  ].join('\n'),
  'ModifierBoundary.kt': 'package androidx.compose.ui\ninterface Modifier { companion object : Modifier }',
}, extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
  cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
mainClass: 'io.github.lswlc33.zeehocoui.ui.CouiHistorySharedWiringContractKt', prefix: 'coui-history-shared-wiring-' });
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }

const read = file => readFile(path.join(root, file), 'utf8');
const [host, adapter, location, trip, track, page, vehicle, en, zh] = await Promise.all([
  read(ui + 'AndroidRideHost.kt'), read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidHistoryHostPort.kt'),
  read(ui + 'AndroidRideLocation.kt'), read(ui + 'AndroidRideTrip.kt'), read(ui + 'AndroidRideTrack.kt'), read(ui + 'AndroidRidePage.kt'), read(ui + 'VehiclePages.kt'),
  read('app-shell/composeApp/src/commonMain/composeResources/values/strings_history_shared.xml'),
  read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_history_shared.xml'),
]);
assert.match(host, /repository\.captureFeatureIdentity\(\)/);
assert.match(host, /repository\.callFeature\(capture, endpoint, params\)/);
assert.match(host, /repository\.featureIdentityCurrent\(identity\)/);
assert.match(host, /currentKey\.value == requestKey/);
assert.match(page, /rememberCouiPullRefresh\(feedback\.loading, feedback\.refresh\)/);
assert.match(vehicle, /repository\.callFeature\(capture, "battery_info"\)/);
assert.match(vehicle, /BatteryHistoryPage\(port, onBack, overlays =/);
assert.match(location, /if \(source\.mapVisible\) listOf\(AndroidRideRequest\("vehicle_home"/);
assert.match(location, /if \(!state\.mapVisible \|\| identity == null \|\| position == null/);
assert.match(location, /if \(state\.mapVisible && position != null && identity != null && historyHost != null\)/);
// The rider opens the track explicitly; the home map-visibility preference no longer gates it.
assert.doesNotMatch(trip, /mapVisible|ride_parity_location_hidden_hint/);
assert.match(trip, /if \(trackOpen && trackExpanded && record != null\) \{\s*AndroidRideTrackPage\(/);
assert.doesNotMatch(track, /mapVisible/);
assert.match(adapter, /if \(!current\(identity\) \|\| !repository\.state\.value\.mapVisible\) return null/);
assert.match(adapter, /NativeStore\.receiptState\(captured\) == 1/);
assert.match(adapter, /generation == BatteryHistory\.generation\(\) && panelRevision == PanelStore\.revision\(\)/);
for (const token of ['CouiBatteryStore.load(', 'ChargeLog.historySnapshot(', 'BatteryHistory.spanReport(', 'CouiRideTrackBasemap(']) assert.ok(adapter.includes(token), token);
assert.match(adapter, /request\.locate <= handledLocate \|\| !isCurrent\(\)/);
assert.match(adapter, /rememberLauncherForActivityResult\(ActivityResultContracts\.RequestMultiplePermissions\(\)\)/);
assert.match(adapter, /CouiBatteryStore\.saveNominal\(context, identity\.vin, spec\.voltage, spec\.ampHours, spec\.series, spec\.dual\)/);
assert.match(mapLocation, /continuation\.invokeOnCancellation \{ runCatching \{ manager\.removeUpdates\(listener\)/);
assert.doesNotMatch(adapter, /CouiRepository\(|CouiBigMapPage\(|CouiRideTrackPreview\(|CouiBatteryPage\(/);
const keys = xml => [...xml.matchAll(/<string name="([^"]+)"/g)].map(match => match[1]).sort();
assert.deepEqual(keys(en), keys(zh));
console.log('PASS shared history request/adapter source wiring and bilingual feedback; source + synthetic behavior only');
