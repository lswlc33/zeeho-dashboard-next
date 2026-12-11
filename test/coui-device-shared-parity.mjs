import assert from 'node:assert/strict';
import { readFile, readdir } from 'node:fs/promises';
import { test } from 'node:test';

const root = new URL('../', import.meta.url);
const shared = new URL('app-shell/composeApp/src/commonMain/', root);
const android = new URL('app-shell/webnext/src/main/', root);
const ui = new URL('kotlin/io/github/lswlc33/zeehocoui/ui/', shared);
const names = ['AndroidDevicePage.kt', 'AndroidDeviceConnectionPages.kt', 'AndroidDeviceGaugePages.kt',
  'AndroidDeviceGaugeFormula.kt', 'AndroidDeviceAccessPages.kt', 'AndroidDeviceOtaPages.kt', 'AndroidDeviceTirePage.kt',
  'AndroidDeviceReadModels.kt', 'AndroidDeviceExternalForms.kt', 'AndroidDeviceMeterControls.kt'];
const pages = Object.fromEntries(await Promise.all(names.map(async name => [name, await readFile(new URL(name, ui), 'utf8')])));
const strings = xml => new Map([...xml.matchAll(/<string\s+name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)].map(([, key, value]) => [key, value]));
const resource = async folder => {
  const xml = await readFile(new URL('composeResources/' + folder + '/strings_device_parity.xml', shared), 'utf8');
  const keys = [...xml.matchAll(/<string\s+name="([^"]+)"/g)].map(([, key]) => key);
  assert.equal(new Set(keys).size, keys.length, 'Duplicate device resource');
  return strings(xml);
};
const [en, zh] = await Promise.all(['values', 'values-zh'].map(resource));

test('all device controls have consistent English and Chinese resources', () => {
  assert.deepEqual([...en.keys()].sort(), [...zh.keys()].sort());
  const refs = new Set(Object.values(pages).flatMap(source => [...source.matchAll(/Res\.string\.(device_parity_\w+)/g)].map(([, key]) => key)));
  assert.ok(refs.size >= 100, 'Keep the source page controls and descriptive labels');
  for (const key of refs) for (const locale of [en, zh]) assert.ok(locale.has(key), 'Missing resource ' + key);
});

test('source control text stays verbatim in both languages', async () => {
  const added = new Set(['unavailable', 'list_unread', 'firmware_title', 'firmware_unchecked', 'tire_title', 'unknown']);
  for (const [folder, transplanted] of [['values', zh], ['values-en', en]]) {
    const directory = new URL('res/' + folder + '/', android);
    const originals = new Map((await Promise.all((await readdir(directory)).filter(name => name.endsWith('.xml')).map(async name =>
      [...strings(await readFile(new URL(name, directory), 'utf8'))]))).flat());
    for (const [key, text] of transplanted) {
      const sourceKey = key.slice('device_parity_'.length);
      if (added.has(sourceKey)) continue;
      assert.equal(text, originals.get(sourceKey), key + ' must retain Android text');
    }
  }
});

test('dispatcher covers all eleven device routes and resets drafts on both identities', () => {
  const dispatcher = pages['AndroidDevicePage.kt'];
  for (const route of ['controller', 'external_devices', 'inductive', 'gauge', 'gauge_settings', 'vehicle_share', 'vehicle_nfc', 'ota', 'ota_push', 'ota_settings', 'tire']) {
    assert.match(dispatcher, new RegExp('"' + route + '" -> AndroidDevice'));
  }
  for (const identity of ['accountEpoch', 'vehicleEpoch', 'currentAccountId', 'selectedVehicleAccountId', 'selectedVin']) {
    assert.match(dispatcher, new RegExp('observed\\?\\.' + identity));
  }
});

test('shared device UI delegates to identity-scoped host sessions without direct platform effects', () => {
  for (const [name, source] of Object.entries(pages)) {
    assert.doesNotMatch(source, /import (android\.|java\.|platform\.)/, name);
    assert.doesNotMatch(source, /rememberLauncherForActivityResult|requestPermissions|HttpClient|Settings\.put|store\.edit/, name);
    assert.doesNotMatch(source, /CapabilitiesPage|FeatureList|DemoDevice|sampleData/, name);
  }
  const dispatcher = pages['AndroidDevicePage.kt'];
  assert.match(dispatcher, /androidDeviceIdentityAvailable\(observed, it\)/);
  assert.match(dispatcher, /DisposableEffect\(cloud, host\) \{ onDispose \{ cloud\?\.close\(\); host\?\.close\(\) \} \}/);
  assert.match(dispatcher, /devicePageHostCommand\(host, DeviceHostCommand\(action, params\),/);
  assert.match(dispatcher, /host\?\.perform\(command\)/);
  assert.match(dispatcher, /identity.accountId == account.id && identity.ownerAccountId == owner.id && identity.vin == vehicle.vin/);
  assert.match(dispatcher, /identity.accountEpoch == state.accountEpoch && identity.vehicleEpoch == state.vehicleEpoch/);
});

test('controller, gauge, sharing and OTA retain original control structures', () => {
  const controller = pages['AndroidDeviceConnectionPages.kt'];
  assert.match(controller, /CouiVehicleSettingPolicy\.ae4VoltageOptions/);
  assert.match(controller, /CouiVehicleSettingPolicy\.ae4CurrentOptions/);
  assert.equal((controller.match(/SliderPreference\(/g) ?? []).length, 2);
  const gauge = pages['AndroidDeviceGaugePages.kt'];
  for (const token of ['TopTips(', 'Canvas(', 'drawArc(', 'labels.zip(values).chunked(3)', 'InputPreference(', 'validFormula', 'SwitchPreference(']) assert.ok(gauge.includes(token), token);
  const access = pages['AndroidDeviceAccessPages.kt'];
  for (const token of ['KeyboardType.Phone', 'take(11)', '[0-9]{11}', 'device_parity_cap_positioning', 'device_parity_cap_ride_history', 'device_parity_cap_learn_confirm']) assert.ok(access.includes(token), token);
  const ota = pages['AndroidDeviceOtaPages.kt'];
  // Preserve latest main: transfer always proceeds to the explicitly confirmed flash.
  for (const token of ['device_parity_cmota_pick', 'device_parity_cmota_scan', 'device_parity_cmota_stop_connect', 'CircularProgressIndicator(size = 24.dp)', 'device_parity_cmota_confirm_flash', 'DeviceHostAction.MeterPickPackage']) assert.ok(ota.includes(token), token);
  assert.ok(!ota.includes('device_parity_cmota_push_only'), 'push-only switch must be gone');
  assert.ok(!ota.includes('AndroidDeviceOtaSettingsPage'), 'push-only settings page must be gone');
  assert.ok(pages['AndroidDevicePage.kt'].includes('"ota_settings" -> AndroidDeviceOtaPushPage(onBack, onOpen, modifier, observed)'), 'legacy route falls back to push page');
  const tire = pages['AndroidDeviceTirePage.kt'];
  assert.match(tire, /SegmentButton\(/);
  assert.match(tire, /device_parity_ch_range_day/);
  assert.match(tire, /device_parity_ch_range_week/);
  assert.match(tire, /onRefresh = \{ if \(!busy\) refresh\+\+ \}/);
});

test('real list rows and hardware capability forms retain conditional controls', () => {
  const access = pages['AndroidDeviceAccessPages.kt'];
  for (const token of ['page.shares.load()', 'page.nfc.load()', 'device_parity_cap_share_cancel_confirm', 'device_parity_cap_nfc_rename', 'device_parity_cap_nfc_delete_confirm', 'take(20)']) assert.ok(access.includes(token), token);
  const external = pages['AndroidDeviceExternalForms.kt'];
  for (const token of ['snapshot.devices.any', 'PasswordVisualTransformation()', 'showPasswordToggle = true', 'take(12)', 'device_parity_cext_forget_body', 'family.supportsConnection']) assert.ok(external.includes(token), token);
  const meter = pages['AndroidDeviceMeterControls.kt'];
  for (const token of ['snapshot.actualSpeed?.let', 'if (ws || snapshot.audioVersion != null)', 'if (ws && key == null)', 'enabled = cardReady', 'index < 4 || advanced', 'key?.let', 'valueRange = 150f..700f', 'valueRange = 400f..4000f', 'meterVersionAtLeast(snapshot.version, 2, 4)']) assert.ok(meter.includes(token), token);
  // 2026-12-10：固件能力门控按版本号大小比较，共享页不得再用等值匹配。
  assert.match(meter, /internal fun meterVersionAtLeast\(version: String\?, major: Int, minor: Int\): Boolean/);
  assert.doesNotMatch(meter, /== "WS\.2\./, '仪表版本能力门控必须按数字比较');
  assert.match(pages['AndroidDeviceConnectionPages.kt'], /deviceHostSnapshot\(\)/);
  assert.match(pages['AndroidDeviceOtaPages.kt'], /owned && \(ae3 \|\| model == "AE5I"\)/);
});

test('literal OTA battery percentages are not resource format arguments', async () => {
  for (const folder of ['values', 'values-zh']) {
    const xml = await readFile(new URL('composeResources/' + folder + '/strings_device_parity.xml', shared), 'utf8');
    assert.match(xml, /<string name="device_parity_cmota_warn_lines" formatted="false">/);
    assert.ok(strings(xml).get('device_parity_cmota_warn_lines').includes('25%'));
  }
});

test('shared gauge formula parser remains the exact bounded Android parser', async () => {
  const source = await readFile(new URL('java/io/github/lswlc33/zeehowebnext/CouiGaugePowerPolicy.kt', android), 'utf8');
  const original = source.slice(source.indexOf('/** Pure, bounded arithmetic;'))
    .replace('object CouiGaugePowerPolicy', 'internal object AndroidDeviceGaugeFormula').trim();
  const sharedFormula = pages['AndroidDeviceGaugeFormula.kt'];
  assert.equal(sharedFormula.slice(sharedFormula.indexOf('/** Pure, bounded arithmetic;')).trim(), original);
});
