// Static source contracts only. No Compose, account, vehicle or device execution.
// Run: node --test test/coui-explanations-tooltip-feedback.mjs
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';
const ui = '../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const resource = '../app-shell/composeApp/src/commonMain/composeResources/';
const read = file => readFile(new URL(file, import.meta.url), 'utf8').then(text => text.replaceAll('\r\n', '\n'));
const [helper, vehicle, range, telemetry, batteryHistory, missingValue, background, widget, en, zh] = await Promise.all([
  ...['CouiInfoTooltip.kt', 'VehicleSettingsPage.kt', 'BatteryChargeRangeSettings.kt', 'AndroidRideTelemetry.kt'].map(file => read(ui + file)),
  read(ui + 'BatteryHistoryPage.kt'),
  read(ui + 'MissingValueTooltip.kt'),
  read(ui + 'BackgroundProtectionPage.kt'),
  read(ui + 'AndroidSystemWidgetPage.kt'),
  read(resource + 'values/strings_explanations_tooltip.xml'),
  read(resource + 'values-zh/strings_explanations_tooltip.xml'),
]);

test('information help supports tap, long press, scoped accessibility and both locales', () => {
  for (const source of ['TooltipBox(', 'TooltipMode.Info', 'enableUserInput = true', 'dismissOnTouchOutside = true',
    'scope.launch { state.show() }', 'contentDescription = description', 'stringResource(Res.string.explanations_tooltip_info, title)']) {
    assert.ok(helper.includes(source), source);
  }
  for (const [page, name] of [[batteryHistory, 'battery history'], [missingValue, 'missing-value'], [background, 'background'], [widget, 'widgets']]) {
    assert.ok(page.includes('dismissOnTouchOutside = true'), `${name} tooltip closes on a blank-page tap`);
  }
  const strings = xml => new Map([...xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)].map(match => [match[1], match[2]]));
  const english = strings(en), chinese = strings(zh);
  assert.equal(english.size, 4);
  assert.deepEqual([...english.keys()], [...chinese.keys()]);
  for (const [key, value] of english) {
    assert.ok(chinese.get(key).trim());
    assert.deepEqual(value.match(/%\d+\$s/g), chinese.get(key).match(/%\d+\$s/g));
  }
});

test('static entry hints move to help while dynamic setting descriptors stay visible', () => {
  assert.ok(vehicle.includes('CouiInfoTooltip(title, hint)'));
  assert.ok(vehicle.includes('VehicleBetaEntry(title, null, true, text, open)'));
  assert.ok(!vehicle.includes('summary = hint'));
  const dynamic = vehicle.slice(vehicle.indexOf('val spec = setting.spec'));
  assert.ok(dynamic.includes('settingDescriptor(spec, raw, setting.issue, setting.explanation, text)'));
  assert.ok(dynamic.split('summary = summary').length >= 6);
  assert.ok(dynamic.includes('if (!editing) draft = current ?: spec.range.start'));
  assert.ok(!dynamic.includes('remember(spec.rowKey, raw, spec.options)'));
  assert.ok(vehicle.includes('onOffer(spec,value)'));
});

test('focus reads cannot overwrite the current range draft or auto-save it', () => {
  assert.ok(range.includes('var draftInitialized by remember(identity, show)'));
  const readEffect = range.slice(range.indexOf('LaunchedEffect(show, identity, host, revision, focused)'), range.indexOf('    fun save('));
  assert.ok(readEffect.includes('if (!draftInitialized) {'));
  assert.ok(readEffect.indexOf('mode = value.preferences.mode') > readEffect.indexOf('if (!draftInitialized) {'));
  assert.ok(readEffect.includes('draftInitialized = true'));
  assert.ok(readEffect.includes('value?.identity == capture'));
  assert.ok(readEffect.includes('repository.featureIdentityCurrent(capture)'));
  assert.ok(!readEffect.includes('saveBatteryRange('));
  assert.ok(range.includes('if (failed) Text(stringResource(Res.string.battery_parity_range_failed)'));
  for (const dynamic of ['battery_parity_range_unavailable', 'battery_parity_range_no_history', 'battery_parity_range_previous',
    'battery_parity_range_current', 'battery_parity_range_dynamic', 'battery_parity_range_full_hint']) assert.ok(range.includes(dynamic), dynamic);
  assert.ok(range.includes('Res.string.explanations_range_source'));
});

test('telemetry keeps real metrics, unknowns and sample status outside static help', () => {
  assert.ok(telemetry.includes('Res.string.explanations_telemetry_values'));
  assert.ok(telemetry.includes('CouiInfoTooltip('));
  for (const source of ['rows.size.toString()', 'ride_parity_no_samples', 'ride_parity_recent_samples',
    'v.isFinite() && v > 0', 'takeIf(Double::isFinite)', 'rows.takeLast(100).asReversed()']) assert.ok(telemetry.includes(source), source);
  assert.ok(!telemetry.includes('requestFocus'));
});
