import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFileSync(path.join(root, relative), 'utf8');
const main = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');
const bridge = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosCarPlayBridge.kt');
const workspace = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProjectionWorkspacePage.kt');
const host = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/MediaProjectionHostAdapter.kt');
const controller = read('ios-shell/ZeehoCouiApp/CarPlay/CarPlaySessionController.swift');
const info = read('ios-shell/ZeehoCouiApp/CarPlay/CarPlayInfo.swift');
const screenStream = read('ios-shell/ZeehoCouiApp/CarPlay/ScreenStream.swift');
const renderer = read('ios-shell/ZeehoCouiApp/CarPlay/H264Surface.swift');
const has = (source, token) => assert.ok(source.includes(token), `missing: ${token}`);
const absent = (source, token) => assert.ok(!source.includes(token), `forbidden: ${token}`);

has(main, 'MediaProjectionHostAdapter');
has(main, 'LocalProjectionHostPort provides projectionHost');
has(bridge, 'IosNativeCarPlayBridge');
has(workspace, 'ProjectionMode.CarLink');
// The mirror and car link workspaces share one host preview; the navigation workspace
// owns the real map surface through HistoryHostPort.ProjectionMap3D.
has(host, 'carPlay.start');
has(host, 'carPlay.stop');
absent(workspace, 'bridge.action("wifi")');
absent(workspace, 'bridge.action("systemWifi")');
has(controller, 'case "stop": return stop()');
has(controller, 'case "keyframe": requestKeyFrame(); return true');
has(controller, 'default: return false');
has(info, '"model": "ZeehoCarPlay1,1", "manufacturer": "Zeeho"');
absent(info, 'CarWithin 触控屏');
absent(info, '"model": "CarWithin1,1"');

// CarPlay must preserve its own generation and only report streaming after the surface is ready.
for (const token of ['private let generationLock = NSLock()', 'private func currentGeneration()', 'private func isCurrent(_ run: UUID)', 'private func advanceGeneration()', 'self.isCurrent(run), !self.previewReady', 'deadline: .now() + 45', 'self.isCurrent(generation), self.listener === listener']) has(controller, token);
absent(controller, 'self.generation ==');
for (const token of ['previewView.onKeyframeNeeded', 'self.previewView.enqueue(accessUnit: data, codec: codec)', 'requestKeyFrame()', 'onPreviewState?(ready)', 'self.setPhase(.streaming']) has(controller, token);
for (const token of ['data.starts(with: [0, 0, 0, 1]) || data.starts(with: [0, 0, 1])', 'awaitingKeyframe = !keyframe']) has(screenStream + renderer, token);
has(renderer, 'display.isReadyForDisplay');
has(renderer, 'override func didMoveToWindow()');
has(renderer, 'isReadyForPictureInPicture');
console.log('PASS iOS unified projection host, CarPlay generation and truthful preview contract (source checks only)');
