import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const capabilities = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/AppHostCapabilities.kt'), 'utf8');
const main = readFileSync(path.join(root, 'app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt'), 'utf8');
const capture = readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidSystemTaskCapturePages.kt'), 'utf8');

assert.match(capabilities, /val captureManual: Boolean = false/);
assert.match(capabilities, /"capture" -> androidSystem \|\| captureManual/);
assert.doesNotMatch(capabilities, /"capture" -> androidSystem\s*$/m);
assert.match(main, /captureManual = true/);
assert.match(capture, /session\.port\.repository\?\.addToken\(pasted\)/);
assert.match(capture, /val native = "capture" in session.port.capabilities/);
console.log('PASS iOS manual capture: independent route capability, existing token paste/import path, Android VPN capture remains separate');
