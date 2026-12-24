import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../', import.meta.url);
const read = path => readFileSync(new URL(path, root), 'utf8');

const media = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const iosHost = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosMediaHostPort.kt');
const carPlay = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosCarPlayBridge.kt');
const controller = read('ios-shell/ZeehoCouiApp/CarPlay/CarPlaySessionController.swift');

assert.match(media, /enum class UnifiedProjectionTarget\s*\{[\s\S]*Screen[\s\S]*CarLife[\s\S]*Navigation/,
  'shared media host must name the three projection targets');
assert.match(media, /suspend fun unifiedProjection\(/,
  'shared media host must expose one projection entry point');
assert.match(media, /UnifiedProjectionTarget\.Navigation[\s\S]*navigation-connect/,
  'navigation target must retain the existing navigation connect action');
assert.match(iosHost, /IOS_PREVIEW_UNAVAILABLE/,
  'iOS CarLife preview must remain truthful until a verified encoder exists');
assert.doesNotMatch(iosHost, /MediaCapability\.CarLife/,
  'iOS media host must not advertise unimplemented CarLife output');
assert.match(carPlay, /interface IosCarPlayBridge/);
assert.match(controller, /final class CarPlaySessionController/);

console.log('PASS unified projection naming and truthful iOS CarLife boundary');
