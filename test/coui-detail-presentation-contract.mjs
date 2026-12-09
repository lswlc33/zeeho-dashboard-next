// Offline UI wiring and production data projection; no Android build or vehicle connection.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync, writeFileSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const main = fileURLToPath(new URL('../app-shell/webnext/src/main/', import.meta.url));
const kotlin = name => readFileSync(path.join(main, 'java/io/github/lswlc33/zeehowebnext', name), 'utf8');
const ride = kotlin('CouiRideDetailPage.kt');
const system = kotlin('CouiSystemPage.kt');
const details = kotlin('CouiDetails.kt');
const dashboard = kotlin('CouiDashboard.kt');
const catalog = kotlin('CouiFeatureCatalog.kt');
const propertyCard = kotlin('CouiVehiclePropertiesCard.kt');
const trailingValue = kotlin('CouiTrailingValue.kt');
const settingsPage = kotlin('vehicle/settings/ui/CouiVehicleSettingsPage.kt');
const vehicleSettingsCatalog = kotlin('vehicle/settings/CouiVehicleSettingCatalog.kt');
const sharedVehicleSettingsCatalog = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleSettingsCatalog.kt', import.meta.url), 'utf8');

assert.doesNotMatch(ride, /CouiMapPrivacyButton|rememberCouiMapVisibility|mapVisibility/);
assert.match(ride, /if \(trackOpen && trackExpanded && record != null\) \{\s*BackHandler\(onBack = collapseTrack\)\s*val trajectory = record\.optString\("trajectory"\)\s*CouiRideTrackPreview\(/);
assert.match(ride, /val collapseTrack = \{ trackOpen = false; trackExpanded = false \}/);
assert.match(ride, /onBack = collapseTrack/);
assert.equal([...ride.matchAll(/\bCouiRideTrackPreview\(/g)].length, 1, 'Only the visible map may create a track session');
assert.match(ride, /if \(trackExpanded\) \{\s*val fromAddress = rideDetailAddress\(record\.optString\("startAddr"\)\s*\)\s*val toAddress = rideDetailAddress\(record\.optString\("endAddr"\)\)/);
assert.doesNotMatch(ride, /ride_addresses_hidden|cp_track_hidden|cp_address_hidden/);
assert.match(ride, /item\(key = "ride_speed"\)[\s\S]+CouiRideHistoryChart\(speed = speedPoints, soc = socPoints\)/);
assert.doesNotMatch(ride, /item\(key = "ride_soc"\)/);
const widgetPage = kotlin('CouiWidgetSettingsPage.kt');
assert.match(system, /if \(id == "widgets"\) \{\s*CouiWidgetSettingsPage\(repository, onBack, modifier\)\s*return/s);
assert.match(widgetPage, /\(listOf\(0\) \+ NativeStore\.widgetIds/);
assert.match(widgetPage, /item\("widget_target"\)[\s\S]+item\("widget_pin"\)/);
assert.doesNotMatch(widgetPage, /(?:animate)?[sS]crollToItem\(/, 'Loading must not override the user scroll');
// 默认入口只检查更新，OTA 推送保留在右上角设置后的独立路由。
const meterOta = kotlin('CouiMeterOtaPage.kt');
const meterControls = kotlin('CouiAe5iMeterControls.kt');
const verify = kotlin('MeterPackVerify.java');
const pusher = kotlin('MeterPackPusher.java');
const phoneOtaWire = kotlin('MeterOtaWire.java');
const carP2p = kotlin('MeterCarP2p.java');
const meterRoute = kotlin('MeterRoute.kt');
assert.match(dashboard, /id == "ota" -> CouiFirmwareCheckPage\(repository, onBack = \{ popRoute\(\) \}, modifier = modifier,\s*onOpen = \{ openRoute\(it\) \}\)/);
assert.match(dashboard, /id == "ota_push" -> CouiMeterOtaPage\(repository, onBack = \{ popRoute\(\) \}, modifier = modifier\)/);
const firmwareCheck = kotlin('CouiFirmwareCheckPage.kt');
assert.match(firmwareCheck, /onOpen\("ota_push"\)/);
assert.match(firmwareCheck, /repository\.call\("ota_info"|readFirmwareEndpoint\(repository, "ota_info"/);
assert.match(firmwareCheck, /readFirmwareEndpoint\(repository, "ota_content"/);
assert.match(firmwareCheck, /repository\.call\("ota_check_version",\s*mapOf\("targetVersion" to info\.softwareVersion\)/);
assert.match(firmwareCheck, /showAdvanced = !ae3MeterModel\(state\) \|\| ae3MeterVehicle\(state\)/);
assert.match(firmwareCheck, /"AE3", "AE3PRO", "AE3I", "AE3IPRO" -> "ae3"/);
assert.match(firmwareCheck, /"AE5", "AE5I", "AE5IPRO" -> "ae5"/);
assert.match(firmwareCheck, /Icon\(COUIIcons\.Link, stringResource\(R\.string\.fwc_catalog\)\)/);
assert.match(firmwareCheck, /Intent\(Intent\.ACTION_VIEW, Uri\.parse\("https:\/\/wintsa123\.github\.io\/zeeho-3d-models\/firmware\/\?model=\$model"\)\)/);
assert.match(firmwareCheck, /if \(!isCurrent\(\)\)/);
assert.doesNotMatch(firmwareCheck, /ota_records|ota_upstatus|MeterPackPusher|MeterCarP2p|fileUrl|downloadUrl/);
// 2026-12-09：「仅推包」设置已移除（固定传完触发刷写），设置页、路由与顶栏齿轮入口一并下线。
assert.doesNotMatch(dashboard, /ota_settings|CouiMeterOtaSettingsPage/);
assert.doesNotMatch(meterOta, /CouiMeterOtaSettingsPage|MeterPushSettings|cmota_settings|cmota_push_only/);
assert.match(meterOta, /val flash = true/);
assert.match(meterOta, /onClick = \{ flashAsk = true \},/);
assert.match(meterOta, /Text\(stringResource\(R\.string\.cmota_flash\)\)/);
assert.match(meterOta, /val phoneOtaAvailable = meterOtaVehicle\(state\)/);
assert.match(meterControls, /internal fun meterOtaVehicle\(state: CouiState\): Boolean = MeterOtaPolicy\.available\(state\)/);
assert.match(sharedVehicleSettingsCatalog, /VehicleEntryDefinition\("action-firmware", VehicleGroup\.Meter, VehicleSettingsText\.cv_tool_firmware,\s*kind = VehicleEntryKind\.Navigation, slot = VehicleEntrySlot\.Append, destination = "ota"\)/);
assert.match(vehicleSettingsCatalog, /val entries = SharedCatalog\.entries\.map \{ it\.android\(\) \}/);
assert.match(settingsPage, /onClick = \{ definition\.destination\?\.let\(onOpen\) \}/);
assert.doesNotMatch(dashboard + details, /MeterOtaActivity|InstrumentFirmware|ota_check_version|ota_info|ota_records/);
assert.match(meterOta, /MeterPackVerify\.verifyAny/);
assert.match(meterOta, /MeterPackPusher\.push\(route\.address, route::socket, pack, flash,/);
assert.match(meterOta, /MeterCarP2p/);
assert.match(meterOta, /cmota_warn_lines/);
// 选包走 ACTION_GET_CONTENT（Android 9 设备 DocumentsUI 打不开；SpeedHunter 同款）
assert.match(meterOta, /ActivityResultContracts\.GetContent/);
assert.doesNotMatch(meterOta, /OpenDocument/);
// SpeedHunter 形态：顶栏设置入口 + 琥珀警告横条 + 五分区卡片
assert.match(meterOta, /cmota_warn_title/);
assert.match(meterOta, /cmota_carinfo/);
assert.match(meterOta, /cmota_link_ok/);
assert.doesNotMatch(meterOta, /免按键|manualIp|192\.168\.49|MeterOtaActivity/);
assert.match(meterOta, /route\.connect\(MeterOtaWire\.PORT\)/);
assert.match(meterOta, /enabled = ae5iPack && packReady && !busy && !meterBusy/);
assert.match(verify, /verifyAny\(File f, Progress progress\)/);
// 离线整包和 AE5I 手机 OTA 使用各自的连接与协议。
assert.match(pusher, /PORT = 10086/);
assert.match(phoneOtaWire, /PORT = 10950/);
assert.match(pusher, /attempt = bound\.create\(\);/);
assert.match(meterRoute, /network\?\.socketFactory\?\.createSocket\(\)/);
assert.match(meterRoute, /dhcp == defaultAddress && gateway == null/);
assert.doesNotMatch(pusher, /10950|recvVerifyAckFlag|0x10000011|0x100000FF/);
assert.match(carP2p, /groupOwnerIntent = 0/);
assert.match(details, /summary = text\.takeUnless \{ inTail \}/);
assert.match(details, /endActions = if \(inTail\) \{ \{ CouiTrailingValue\(text\) \} \} else null/);
assert.doesNotMatch(dashboard, /onOpen\("vehicle_props"\)/);
for (const source of [details, catalog, kotlin('CouiSettings.kt'), kotlin('CouiEndpoints.kt')]) {
  assert.doesNotMatch(source, /"vehicle_props"/, 'Vehicle properties must not open a full page');
}
assert.deepEqual([...propertyCard.matchAll(/icon = COUIIcons\.(\w+)/g)].map(match => match[1]),
  ['GridView', 'Scan', 'CloudFill', 'Months']);
assert.match(propertyCard, /title = stringResource\(R\.string\.coui_vin\),\s*value = vehicle\.vin\.ifBlank \{ "—" \},/);
assert.match(propertyCard, /endActions = \{ CouiTrailingValue\(text\) \}/);
assert.doesNotMatch(propertyCard, /onClick|summary =|showBelow/);
assert.match(trailingValue, /textAlign = TextAlign\.End/);
assert.doesNotMatch(trailingValue, /maxLines|Ellipsis|softWrap\s*=\s*false/);
const strings = locale => readFileSync(path.join(main, 'res', locale, 'strings_coui_meter_ota.xml'), 'utf8');
const keys = source => [...source.matchAll(/(?:name="|R\.string\.)(cmota_\w+)/g)].map(match => match[1]).sort();
assert.deepEqual(keys(strings('values')), keys(strings('values-en')));
assert.ok(keys(strings('values')).includes('cmota_ae3_audio_detect'));
assert.deepEqual(keys(strings('values')), [...new Set(keys(meterOta + meterControls + meterRoute))].sort());

function extract(source, start, end) {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from);
  assert.ok(from >= 0 && to > from, `Missing production code: ${start}`);
  return source.slice(from, to);
}
const telemetry = extract(ride, 'private fun rideDetailSpeedSamples(', 'private fun rideDetailTripKey(');
const number = extract(ride, 'private fun rideDetailNumber(', '/** 接口给的是本地墙钟');
const historyPoint = extract(kotlin('CouiCharts.kt'), 'internal data class CouiHistoryPoint(', 'internal data class CouiTrackPoint(');
const fixtures = `
fun main() {
    check(rideDetailSpeedSamples(null).isEmpty())
    check(rideDetailSpeedSamples("not-a-row").isEmpty())
    val base = 1_700_000_000_000L
    val series = rideDetailSpeedSamples("x,y,12,$base&invalid&,,0," + (base + 1000) + "&x,y,-3," + (base + 2000))
    check(series.map { it.value } == listOf(12.0, 0.0, null))
    check(series.map { it.timeMs } == listOf(base, base + 1000, base + 2000))
    check(series.map { it.gapBefore } == listOf(false, true, false))
    check(rideDetailSpeedSamples(List(20_001) { "x,y,0,$base" }.joinToString("&")).size == 20_000)

    println("Ride privacy, widget anchor, OTA push page wiring and vehicle property contracts passed")
}
`;

const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
const kotlinVersion = '2.4.20';
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(dir).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(dir, candidate))) {
      const file = path.join(dir, candidate, hash, `${artifact}-${candidate}.jar`);
      if (existsSync(file)) return file;
    }
  }
  throw Error(`Missing cached jar: ${artifact}`);
}
const javaName = process.platform === 'win32' ? 'java.exe' : 'java';
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin', javaName) : javaName;
const stdlib = jar('org.jetbrains.kotlin', 'kotlin-stdlib', kotlinVersion);
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', kotlinVersion), stdlib, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', kotlinVersion), jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-detail-contract-'));
function run(args) {
  const result = spawnSync(java, ['-Dfile.encoding=UTF-8', ...args], { encoding: 'utf8', timeout: 60_000 });
  if (result.error) throw result.error;
  assert.equal(result.status, 0, result.stderr);
  if (result.stdout) process.stdout.write(result.stdout);
}
try {
  const source = path.join(temp, 'DetailContract.kt');
  const classes = path.join(temp, 'classes');
  const jsonStub = `class JSONObject(private val values: Map<String, Any?>) {
    fun opt(key: String): Any? = values[key]
    companion object { val NULL = Any() }
  }
  class JSONArray(private val size: Int) { fun length(): Int = size }`;
  writeFileSync(source, [jsonStub, historyPoint, telemetry, number, fixtures].join('\n'));
  run(['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-classpath', [stdlib, annotations].join(path.delimiter), '-d', classes, source]);
  run(['-cp', [classes, stdlib].join(path.delimiter), 'DetailContractKt']);
  const src = name => path.join(main, 'java/io/github/lswlc33/zeehowebnext', name);
  const fixture = fileURLToPath(new URL('MeterPackPusherRouteContract.java', import.meta.url));
  const javac = process.env.JAVA_HOME ? path.join(path.dirname(java), process.platform === 'win32' ? 'javac.exe' : 'javac') : 'javac';
  const compile = spawnSync(javac, ['-encoding', 'UTF-8', '-d', classes,
    src('MeterPackPusher.java'), src('MeterPackVerify.java'), fixture], { encoding: 'utf8', timeout: 60_000 });
  if (compile.error) throw compile.error;
  assert.equal(compile.status, 0, compile.stderr);
  run(['-cp', classes, 'io.github.lswlc33.zeehowebnext.MeterPackPusherRouteContract', temp]);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
