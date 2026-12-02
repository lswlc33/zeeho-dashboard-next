// Static wiring contract; run the external protocol contract for executable connection qualification.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const source = (name) => readFileSync(new URL(
  '../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/' + name, import.meta.url,
), 'utf8').replace(/\r\n/g, '\n');
const home = source('CouiHomePage.kt');
const controls = home.indexOf('item(key = "vehicle_controls")');
const recentCharge = home.indexOf('item(key = "last_charge")');
assert.ok(controls >= 0 && recentCharge > controls, 'find the vehicle controls and recent charge list items');
const keys = [...home.slice(home.lastIndexOf('\n', controls) + 1, recentCharge).matchAll(/^ {12}.*?\bitems?\s*(?:\(\s*(?:key\s*=\s*"([^"]+)")?|\{)/gm)]
  .map(([, key]) => key ?? '(unkeyed)');
assert.deepEqual(keys, ['vehicle_controls', 'external_device', 'charging', 'duo'],
  'the external card immediately follows the control row and precedes the existing charge and ride/location content');
assert.equal([...home.matchAll(/\bCouiExternalTelemetryCard\(/g)].length, 1, 'home has only one external card');
assert.match(home, /if \(vehicleTheme != VEHICLE_THEME_NINEBOT && \(account != null \|\| preview != null\) && vehicle != null\) \{\s*item\(key = "vehicle_controls"\)/,
  'non-Ninebot controls require a selected vehicle and either an account or the existing read-only preview');
assert.match(home, /if \(!readOnly && externalDevices\.telemetryDevice != null\) item\(key = "external_device"\) \{\s*CouiExternalTelemetryCard\(externalDevices, onClick = \{ onOpen\("external_devices"\) \}/,
  'only a qualified real connection outside read-only preview registers the external card and its navigation');
console.log('Home external card order, visibility gate, and navigation contract passed');
