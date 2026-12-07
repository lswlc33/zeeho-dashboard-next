// Static wiring contract; run the external protocol contract for executable connection qualification.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const source = (name) => readFileSync(new URL(
  '../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/' + name, import.meta.url,
), 'utf8').replace(/\r\n/g, '\n');
const home = source('CouiHomePage.kt');
const sections = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/HomeDashboardSections.kt', import.meta.url), 'utf8');
const positions = ['item(key = "vehicle_controls")', 'platform.afterControls(this)', 'item(key = "charging")', 'item(key = "duo")', 'platform.afterDuo(this)'].map(token => sections.indexOf(token));
assert.ok(positions.every((position, index) => position >= 0 && (index === 0 || position > positions[index - 1])),
  'the shared tree places native external telemetry immediately after controls, before charge and duo, with recent charge after duo');
const external = home.slice(home.indexOf('afterControls = {'), home.indexOf('afterDuo = {'));
assert.match(external, /if \(!readOnly && externalDevices\.telemetryDevice != null\) item\(key = "external_device"\) \{\s*CouiExternalTelemetryCard\(externalDevices, onClick = \{ onOpen\("external_devices"\) \}/,
  'only a qualified real connection outside read-only preview registers the external card and its navigation');
assert.equal([...home.matchAll(/\bCouiExternalTelemetryCard\(/g)].length, 1, 'home has only one external card');
const geometry = home.indexOf('HomeDashboardSections('), accountGate = home.indexOf('if (account == null && preview == null)'), vehicleGate = home.indexOf('else if (vehicle == null)'), ninebotGate = home.indexOf('else if (vehicleTheme == VEHICLE_THEME_NINEBOT)');
assert.ok(accountGate >= 0 && vehicleGate > accountGate && ninebotGate > vehicleGate && geometry > ninebotGate,
  'the shared Geometry section tree requires a selected vehicle and either an account or the existing read-only preview');
assert.match(home.slice(home.indexOf('afterDuo = {')), /if \(!readOnly && !charging && state\.vehicle != null\) item\(key = "last_charge"\)/,
  'native recent charge stays a real-only insertion after duo');
console.log('Home external card order, visibility gate, and navigation contract passed');
