// Source contract for the vehicle picker; no UI runtime or device validation.
// Run from the repository root: node --test test/coui-vehicle-picker-contract.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const res = 'app-shell/composeApp/src/commonMain/composeResources/';

test('the vehicle picker shows the full VIN with the official model and the vehicle code', async () => {
  const [picker, media, zh, en] = await Promise.all([
    read(ui + 'VehiclePicker.kt'),
    read(ui + 'AndroidMediaData.kt'),
    read(res + 'values-zh/strings_ios.xml'),
    read(res + 'values/strings_ios.xml'),
  ]);

  assert.ok(!picker.includes('takeLast(4)'),
    'The picker never shortens the VIN to its suffix');
  assert.equal(picker.split('stringResource(Res.string.ios_vehicle_id, vehicle.vin)').length - 1, 2,
    'Both the list rows and the current-vehicle block show the full VIN');
  assert.ok(!zh.includes('车辆尾号') && !en.includes('Vehicle ending'),
    'The VIN label no longer promises a suffix');

  assert.ok(picker.includes('stringResource(Res.string.parity_vehicle_model)'),
    'The current vehicle keeps one vehicle model row');
  assert.ok(!picker.includes('Res.string.parity_vehicle_code'),
    'Model and code share one row instead of two');
  assert.ok(picker.includes('listOf(model, code)') && picker.includes('.distinct().joinToString(" · ")'),
    'That row joins model and code with a separator and never repeats an identical value');
  assert.ok(media.includes('home.text("vehicleTypeName", "typeName", "vehicleType", "type", "vehicleName")'),
    'The code half reuses the 车型 reader of the vehicle-art page');
  assert.ok(picker.includes('androidMediaOfficialType('),
    'The code half resolves through that shared reader');
});
