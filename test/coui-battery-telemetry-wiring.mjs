// 静态契约：功率滑块松手写入、电池读数合并入口、本机电压/温度历史接线。
// 不启动 Android、不访问车辆网络。
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(`../app-shell/webnext/src/main/${path}`, import.meta.url), 'utf8');
const settingsRoot = 'java/io/github/lswlc33/zeehowebnext/vehicle/settings/';
const settings = read(settingsRoot + 'ui/CouiVehicleSettingsPage.kt');
const shared = name => readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/' + name, import.meta.url), 'utf8');
const sharedSettings = shared('VehicleSettingsPage.kt');
const resolver = shared('VehicleSettingsResolver.kt');
const catalog = shared('VehicleSettingsCatalog.kt');
const service = shared('VehicleSettingsService.kt');
const androidResolver = read(settingsRoot + 'CouiVehicleSettingResolver.kt');
const dashboard = read('java/io/github/lswlc33/zeehowebnext/CouiDashboard.kt');
const store = read('java/io/github/lswlc33/zeehowebnext/CouiBatteryTelemetry.kt');
const history = read('java/io/github/lswlc33/zeehowebnext/CouiBatteryTelemetryPage.kt');

function section(source, first, next) {
  const start = source.indexOf(first);
  const end = source.indexOf(next, start + first.length);
  assert.ok(start >= 0 && end > start, `${first} precedes ${next}`);
  return source.slice(start, end);
}

// 滑块：draft 是档位下标，取出的就是瓦数，直接交给 offer；不能再拿瓦数当下标查一次。
const slider = section(sharedSettings, 'valueRange = spec.range, steps = spec.steps, onValueChangeFinished', 'draft = current');
assert.match(slider, /CouiVehicleSettingPolicy\.chargePowerWriteValue\(\s*draft\.roundToInt\(\),/);
assert.match(slider, /if \(value != null && value != raw\) onOffer\(spec,\s*value\)/);
assert.match(settings, /io\.github\.lswlc33\.zeehocoui\.vehicle\.settings\.VehicleSettingsPage\(/, 'Android uses the shared control renderer');
assert.match(androidResolver, /SharedResolver\./, 'Android resolver delegates production shared policy');
assert.doesNotMatch(slider, /spec\.options\.getOrNull\(chosen\.toInt\(\)\)/);
assert.match(service, /spec\.bodyKind == "chargePower" && spec\.options\.none \{ it\.first == value \}/);
assert.match(resolver, /chargePowerSlideWatts \+ options\.map \{ it\.watts \}/);

// 三条只读行已合并进电池信息与设置一行。
assert.doesNotMatch(settings, /dedupeKey = "lithium(Voltage|Temp|Soh)"/);
assert.match(catalog, /VehicleSetting\(VehicleGroup\.Battery, VehicleSettingsText\.cv_battery_info[^\n]*dedupeKey = "batteryInfo"\)/);
assert.match(settings, /val batterySummary = stringResource\(R\.string\.cbt_live_summary/);
assert.match(settings, /spec\.rowKey == "batteryInfo" && lithiumReadings[\s\S]*?summary = batterySummary,\s*enabled = resolved\.canOpen, onClick = \{ batteryInfoSheet = true \}/);

// 二级菜单进入本机历史页。
const sheet = section(settings, 'show = batteryInfoSheet', 'CouiCommonTopBarSheets(');
assert.match(sheet, /summary = batterySummary/);
assert.match(sheet, /onOpen\("battery_telemetry_history"\)/);

// 采样只取当前捕获车、真实 battery_info；按账号、属主和 VIN 隔离存在 PanelStore。
assert.match(dashboard, /state\.responses\["battery_info"\]\?\.receivedAt/);
assert.match(dashboard, /withContext\(Dispatchers\.IO\) \{ CouiBatteryTelemetryStore\.record\(context, frame\) \{ repository\.state\.value \} \}/);
assert.match(dashboard, /id == "battery_telemetry_history" -> CouiBatteryTelemetryPage/);
assert.match(store, /nowState\.accountEpoch != state\.accountEpoch \|\| nowState\.vehicleEpoch != state\.vehicleEpoch/);
assert.match(store, /synchronized\(NativeStore\.LOCK\)/);
assert.match(store, /put\(account\.id\)\.put\(vehicle\.ownerAccountId\)\.put\(vehicle\.vin\)/);
assert.match(store, /captured\.vehicleToken != owner\.token \|\| captured\.vehicleUid != owner\.userid/);
assert.match(store, /PanelStore\.(get|put)\(context, KEY\)/);
assert.match(store, /MIN_GAP_MS = 60_000L/);
assert.match(history, /CouiHistoryChart\([\s\S]+second = tempPoints/);
assert.match(history, /if \(temps\.isNotEmpty\(\)\) BatteryStat/);

const keys = xml => new Set([...xml.matchAll(/<string name="([\w_]+)"/g)].map(match => match[1]));
const zh = keys(read('res/values/strings_coui_battery.xml'));
assert.deepEqual(zh, keys(read('res/values-en/strings_coui_battery.xml')));
for (const id of ['cbt_title', 'cbt_hint', 'cbt_empty', 'cbt_refresh', 'cbt_minmax', 'cbt_live_title', 'cbt_live_summary', 'cbt_live_hint']) {
  assert.ok(zh.has(id), `missing bilingual string: ${id}`);
}
console.log('PASS 功率滑块写入、电池读数合并入口与本地电压/温度历史接线（静态）');
