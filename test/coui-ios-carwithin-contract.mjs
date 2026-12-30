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

// Local source readiness depends on a sample, not a visible UIView or a successful socket write.
for (const token of ['private let generationLock = NSLock()', 'private func currentGeneration()', 'private func isCurrent(_ run: UUID)', 'private func advanceGeneration()', 'self.isCurrent(run), !self.sourceReady', 'deadline: .now() + 45', 'self.isCurrent(generation), self.listener === listener']) has(controller, token);
absent(controller, 'self.generation ==');
const delegate = read('ios-shell/ZeehoCouiApp/CarPlayBridge.swift');
const session = read('ios-shell/ZeehoCouiApp/CarPlay/CarPlayMediaSession.swift');
has(session, 'pendingKeyFrame = !sendCommand(');
has(session, 'if pendingKeyFrame { _ = requestKeyFrame() }');
const sender = read('ios-shell/ZeehoCouiApp/Cast/InstrumentCastServer.swift');
const decode = sender.slice(sender.indexOf('func appendCompressed('), sender.indexOf('private func resetDecoder('));
has(decode, 'guard !self.listeners.isEmpty');
absent(decode, 'guard self.started');
has(sender, 'guard started, !paused, !sending, pendingDataPulls > 0');
for (const token of ['controller.onInstrumentVideo', 'appendCompressed(sample, keyframe: keyframe)', 'action == "start-output"', 'guard wantsOutput, sourceReady, output == nil', 'self.output === sender', 'output?.stop()', 'self.onOutputState?(String(flags))']) has(delegate, token);
for (const token of ['delegate.onOutputState', 'outputConnected = flags and 2 != 0', 'outputStarted = flags and 4 != 0', 'firstFrame = flags and 8 != 0']) has(bridge, token);
const enqueue = renderer.slice(renderer.indexOf('func enqueue('));
assert.ok(enqueue.indexOf('onSample(sample, keyframe)') > 0 && enqueue.indexOf('onSample(sample, keyframe)') < enqueue.indexOf('if rendererNeedsRecovery'));
for (const token of ['previewView.onKeyframeNeeded', 'self.previewView.enqueue(accessUnit: data, codec: codec)', 'requestKeyFrame()', 'onPreviewState?(ready)', 'self.onState?(.streaming', 'self.videoSourceID == sourceID', 'media.onVideoSourceState', 'self.onInstrumentVideo?(sample, keyframe)']) has(controller, token);
for (const token of ['data.starts(with: [0, 0, 0, 1]) || data.starts(with: [0, 0, 1])', 'awaitingKeyframe = !keyframe']) has(screenStream + renderer, token);
has(renderer, 'display.isReadyForDisplay');
has(renderer, 'override func didMoveToWindow()');
has(renderer, 'isReadyForPictureInPicture');
console.log('PASS iOS unified projection host, CarPlay generation and truthful preview contract (source checks only)');
