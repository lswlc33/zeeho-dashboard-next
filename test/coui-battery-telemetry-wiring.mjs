// 静态契约：功率滑块松手写入、电池读数合并入口、本机电压/温度历史接线。
// 不启动 Android、不访问车辆网络。
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = path => readFileSync(new URL(`../app-shell/webnext/src/main/${path}`, import.meta.url), 'utf8');
const settings = read('java/io/github/lswlc33/zeehowebnext/CouiVehicleSettingsPage.kt');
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
const slider = section(settings, 'valueRange = spec.range, steps = spec.steps, onValueChangeFinished', 'VehicleControl.Value ->');
assert.match(slider, /CouiVehicleSettingPolicy\.chargePowerWriteValue\(\s*draft\.roundToInt\(\),/);
assert.match(slider, /if \(value != null && value != raw\) offer\(spec, value\)/);
assert.doesNotMatch(slider, /spec\.options\.getOrNull\(chosen\.toInt\(\)\)/);
const offer = section(settings, 'fun offer(spec: VehicleSetting, value: String)', 'suspend fun execute(');
assert.match(offer, /spec\.bodyKind !in setOf\("button_test", "chargePower"\)/);
assert.match(settings, /chargePowerSlideWatts \+ powers\.map \{ it\.watts \}/);

// 三条只读行已合并进电池信息与设置一行。
assert.doesNotMatch(settings, /dedupeKey = "lithium(Voltage|Temp|Soh)"/);
assert.match(settings, /VehicleSetting\(VehicleGroup\.Battery, R\.string\.cv_battery_info[^\n]*dedupeKey = "batteryInfo"\)/);
assert.match(settings, /spec\.rowKey == "batteryInfo" -> context\.getString\(R\.string\.cbt_live_summary/);
assert.match(settings, /ArrowPreference\(\s*title = stringResource\(spec\.title\),\s*summary = descriptor,\s*enabled = usable && !loading,\s*onClick = \{ batteryInfoSheet = true \}/);

// 二级菜单进入本机历史页。
const sheet = section(settings, 'show = batteryInfoSheet', 'CouiCommonTopBarSheets(');
assert.match(sheet, /R\.string\.cbt_live_summary/);
assert.match(sheet, /onOpen\("battery_telemetry_history"\)/);

// 采样只取当前捕获车、真实 battery_info；按 VIN 隔离存在 PanelStore。
assert.match(dashboard, /state\.responses\["battery_info"\]\?\.receivedAt/);
assert.match(dashboard, /withContext\(Dispatchers\.IO\) \{ CouiBatteryTelemetryStore\.record\(context, state\) \}/);
assert.match(dashboard, /id == "battery_telemetry_history" -> CouiBatteryTelemetryPage/);
assert.match(store, /NativeStore\.vin\(context\) != vin/);
assert.match(store, /PanelStore\.(get|put)\(context, KEY\)/);
assert.match(store, /MIN_GAP_MS = 60_000L/);
assert.match(history, /CouiHistoryChart\([\s\S]+second = tempPoints/);

const keys = xml => new Set([...xml.matchAll(/<string name="([\w_]+)"/g)].map(match => match[1]));
const zh = keys(read('res/values/strings_coui_battery.xml'));
assert.deepEqual(zh, keys(read('res/values-en/strings_coui_battery.xml')));
for (const id of ['cbt_title', 'cbt_hint', 'cbt_empty', 'cbt_refresh', 'cbt_minmax', 'cbt_live_title', 'cbt_live_summary', 'cbt_live_hint']) {
  assert.ok(zh.has(id), `missing bilingual string: ${id}`);
}
console.log('PASS 功率滑块写入、电池读数合并入口与本地电压/温度历史接线（静态）');
