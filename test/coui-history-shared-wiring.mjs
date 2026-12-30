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
const read = file => readFile(path.join(root, file), 'utf8');
const parking = await read(ui + 'ParkingLocation.kt');
const hud = await read(ui + 'ProjectionNavigationHud.kt');
const localDate = await read('app-shell/composeApp/src/jvmMain/kotlin/io/github/lswlc33/zeehocoui/theme/JvmHomeLocalDateTime.kt');
const mapLocation = await read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidHistoryMapLocation.kt');
const mapPolicy = mapLocation.slice(mapLocation.indexOf('internal fun historyMapOutsideChina'));
const sources = [data + 'AppModels.kt', data + 'AppFeatureModels.kt', shared + 'BatteryAnalysis.kt',
  ui + 'AndroidRideData.kt', ui + 'AndroidRideRequests.kt', ui + 'HistoryHostPort.kt', ui + 'BatteryHistoryPort.kt',
  ui + 'BatteryChargeData.kt', ui + 'RideTrackChartPolicy.kt', ui + 'BatteryHistoryReadout.kt', 'test/CouiHistorySharedWiringContract.kt'].map(file => path.join(root, file));
const runner = compileKotlinOffline({ sources, generated: {
  'JvmHomeLocalDateTime.kt': localDate.replace('internal actual fun', 'internal fun'),
  'ProjectionMapLabels.kt': [
    'package io.github.lswlc33.zeehocoui.ui',
    hud.slice(hud.indexOf('data class ProjectionMapLabels('), hud.indexOf('data class ProjectionHudState(')),
  ].join('\n'),
  'ParkingPosition.kt': [
    'package io.github.lswlc33.zeehocoui.ui', 'import io.github.lswlc33.zeehocoui.data.*', 'import kotlinx.serialization.json.JsonObject',
    parking.slice(parking.indexOf('internal data class ParkingPosition('), parking.indexOf('internal fun parkingCoordinate(')),
  ].join('\n'),
  'MapCoordinatePolicy.kt': ['package io.github.lswlc33.zeehowebnext', 'import io.github.lswlc33.zeehocoui.ui.HistoryMapPoint', 'import kotlin.math.*', mapPolicy].join('\n'),
  'ComposableBoundary.kt': [
    'package androidx.compose.runtime',
    '@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE)',
    'annotation class Composable',
    'class State<T>(val value: T)',
    'fun <T> mutableStateOf(value: T) = State(value)',
    'fun <T> remember(calculation: () -> T) = calculation()',
    'class ProvidableCompositionLocal<T>(val defaultFactory: () -> T)',
    'fun <T> staticCompositionLocalOf(defaultFactory: () -> T): ProvidableCompositionLocal<T> = ProvidableCompositionLocal(defaultFactory)',
  ].join('\n'),
  'ModifierBoundary.kt': 'package androidx.compose.ui\ninterface Modifier { companion object : Modifier }',
}, extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
  cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
mainClass: 'io.github.lswlc33.zeehocoui.ui.CouiHistorySharedWiringContractKt', prefix: 'coui-history-shared-wiring-' });
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }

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
assert.doesNotMatch(location + adapter, /[.]mapVisible|setMapVisible/);
assert.ok(location.includes('val displaySession = visit?.allows(identity) == true'));
assert.ok(location.includes('if (displaySession && identity != null && host != null)'));
assert.ok(location.includes('repository.refreshParkingPosition(identity, visit)'));
// The rider opens the track explicitly; the home map-visibility preference no longer gates it.
assert.doesNotMatch(trip, /mapVisible|ride_parity_location_hidden_hint/);
assert.match(trip, /if \(trackOpen && trackExpanded && record != null\) \{\s*AndroidRideTrackPage\(/);
assert.doesNotMatch(track, /mapVisible/);
assert.ok(adapter.includes('current(identity) && visit.allows(identity)'));
assert.ok(adapter.includes('latestRequest.value.canDisplay() && current(request.identity)'));
assert.match(adapter, /NativeStore\.receiptState\(captured\) == 1/);
assert.match(adapter, /generation == BatteryHistory\.generation\(\) && panelRevision == PanelStore\.revision\(\)/);
for (const token of ['CouiBatteryStore.load(', 'ChargeLog.historySnapshot(', 'BatteryHistory.spanReport(', 'CouiRideTrackBasemap(']) assert.ok(adapter.includes(token), token);
assert.match(adapter, /if \(!request\.locationActive \|\| !focusedSession\) \{\s+stopLocationUpdates\(\)/);
assert.ok(adapter.includes('if (!isCurrent() || !latestRequest.value.locationActive || locationUpdates != null) return'));
assert.ok(adapter.includes('if (identityCurrent()) permissionResult = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true'));
assert.match(adapter, /rememberLauncherForActivityResult\(ActivityResultContracts\.RequestMultiplePermissions\(\)\)/);
assert.match(adapter, /CouiBatteryStore\.saveNominal\(context, identity\.vin, spec\.voltage, spec\.ampHours, spec\.series, spec\.dual\)/);
assert.match(mapLocation, /continuation\.invokeOnCancellation \{ runCatching \{ manager\.removeUpdates\(listener\)/);
assert.doesNotMatch(adapter, /CouiRepository\(|CouiBigMapPage\(|CouiRideTrackPreview\(|CouiBatteryPage\(/);
const keys = xml => [...xml.matchAll(/<string name="([^"]+)"/g)].map(match => match[1]).sort();
assert.deepEqual(keys(en), keys(zh));
console.log('PASS shared history request/adapter source wiring and bilingual feedback; source + synthetic behavior only');
