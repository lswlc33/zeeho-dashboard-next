import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve(import.meta.dirname, '..');
const read = (file) => fs.readFileSync(path.join(root, file), 'utf8');
const models = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionModels.kt');
const log = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionLog.kt');
const orchestrator = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/projection/ProjectionOrchestrator.kt');

for (const mode of ['Mirror', 'CarLink', 'Navigation']) assert.match(models, new RegExp(`\\b${mode}\\b`));
for (const phase of ['AwaitingPermission', 'SourceStarting', 'WaitingFirstFrame', 'Streaming', 'Failed']) {
  assert.match(models + orchestrator, new RegExp(`\\b${phase}\\b`));
}
assert.match(orchestrator, /requestScreenCapturePermission/);
assert.match(orchestrator, /startLocalSource/);
assert.match(orchestrator, /startVehicleOutput/);
assert.match(orchestrator, /identityCurrent/);
assert.match(orchestrator, /operationSerial/);
assert.match(log, /yyyy-MM-dd HH:mm:ss\.SSS/);
assert.match(log, /password|passwd|psk|token|vin|ssid/i);
assert.match(log, /<redacted>/);
console.log('projection domain contract: PASS');
