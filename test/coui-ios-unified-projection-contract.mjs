import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const root = new URL('../', import.meta.url);
const read = path => readFileSync(new URL(path, root), 'utf8');

const media = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaHostPort.kt');
const iosHost = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosMediaHostPort.kt');
const carPlay = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosCarPlayBridge.kt');
const controller = read('ios-shell/ZeehoCouiApp/CarPlay/CarPlaySessionController.swift');
const carPlayPage = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/CarPlayEntryPage.kt');
const controllerHost = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');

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
assert.match(iosHost, /UnifiedProjectionTarget\.CarLife[\s\S]*?bridge\.start\(args\.stringValues\(\)\)/,
  'iOS unified car link must route to the existing native CarPlay bridge');
assert.match(iosHost, /UnifiedProjectionTarget\.Navigation\s*->\s*false/,
  'iOS navigation remains unavailable until a native map producer is added');
assert.match(carPlayPage, /unifiedProjection\(identity, UnifiedProjectionTarget\.CarLife, "start"/,
  'CarPlay entry must use the shared projection API');
assert.match(controllerHost, /IosMediaHostPort\(repository, client, \{ controller \}, screenCast, carPlayBridge\)/,
  'the shared iOS media host receives the real CarPlay delegate adapter');
assert.match(carPlay, /interface IosCarPlayBridge/);
assert.match(controller, /final class CarPlaySessionController/);

console.log('PASS unified projection naming and truthful iOS CarLife boundary');
