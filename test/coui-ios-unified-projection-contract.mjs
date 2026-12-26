import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../', import.meta.url);
const read = path => readFileSync(new URL(path, root), 'utf8');

const media = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const iosHost = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosMediaHostPort.kt');
const carPlay = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosCarPlayBridge.kt');
const controller = read('ios-shell/ZeehoCouiApp/CarPlay/CarPlaySessionController.swift');
const controllerHost = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');

// One content contract on the shared host; iOS implements the same project entry.
assert.match(media, /suspend fun project\(/);
assert.match(media, /suspend fun connectProjection\(/);
assert.match(iosHost, /override suspend fun project\(/);
assert.match(iosHost, /override suspend fun connectProjection\(/);
assert.match(iosHost, /is ProjectionContent\.FullScreenMirror -> screenProject\(/);
assert.match(iosHost, /is ProjectionContent\.LocalCarLink -> carPlayProject\(/);
assert.match(iosHost, /is ProjectionContent\.NavigationMap -> false/,
  'iOS navigation stays unavailable until a native map producer exists');

// Truthful boundaries: iOS has no verified CarLife decoder and no navigation frame producer.
assert.match(iosHost, /IOS_PREVIEW_UNAVAILABLE/);
assert.doesNotMatch(iosHost, /MediaCapability\.CarLife/);
assert.match(iosHost, /bridge\.start\(args\.stringValues\(\)\)/,
  'iOS car link routes to the existing native CarPlay bridge');
assert.match(iosHost, /private fun validCarPlayOptions\(args: JsonObject\)/);
assert.match(carPlay, /interface IosCarPlayBridge/);
assert.match(controller, /final class CarPlaySessionController/);
assert.match(controllerHost, /MediaProjectionHostAdapter\(mediaPort, carPlayBridge \?: io\.github\.lswlc33\.zeehocoui\.platform\.NoIosCarPlayBridge\)/);

// No legacy page or page-only seam remains on iOS.
assert.doesNotMatch(iosHost, /override suspend fun unifiedProjection\(/);
assert.doesNotMatch(iosHost, /override suspend fun cast\(/);
assert.doesNotMatch(iosHost, /override suspend fun carLife\(/);

console.log('PASS unified projection naming and truthful iOS boundary');
