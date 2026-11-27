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
const firmware = kotlin('CouiInstrumentFirmwareInfo.kt');
const details = kotlin('CouiDetails.kt');
const dashboard = kotlin('CouiDashboard.kt');
const catalog = kotlin('CouiFeatureCatalog.kt');
const propertyCard = kotlin('CouiVehiclePropertiesCard.kt');
const trailingValue = kotlin('CouiTrailingValue.kt');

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
assert.doesNotMatch(firmware, /repository\.call|MeterOtaActivity|startActivity|Socket/);
assert.match(details, /if \(id != "ota"\) item\(key = "status"\)/);
const ota = details.slice(details.indexOf('            "ota" -> {'), details.indexOf('            "wallpapers" -> {'));
assert.match(ota, /item\(key = "ota_check"\)\s*\{\s*Button\([\s\S]+onClick = \{ confirmAction = "ota_check" \}[\s\S]+ButtonDefaults\.buttonColorsPrimary\(\)/);
assert.doesNotMatch(ota, /MeterOta|startNative|repository\.call|BasicComponent|ArrowPreference/);
assert.match(details, /"ota_check" -> R\.string\.cf_ota_check_confirm/);
assert.equal([...details.matchAll(/repository\.call\("ota_check_version"/g)].length, 1);
assert.match(details, /repository\.call\("ota_check_version",\s*isCurrent = \{ featureIdentity\(repository\.state\.value\) == identity \}\)[\s\S]+if \(featureIdentity\(repository\.state\.value\) != identity\) return@launch/);
assert.match(details, /when \(sent\.data\) \{\s*true -> R\.string\.cif_check_has_update\s*false -> R\.string\.cif_check_no_update\s*else -> R\.string\.cif_check_unknown/);
assert.match(firmware, /reply\?\.ok != true -> R\.string\.cf_read_failed\s*instrumentFirmwareRecordsEmpty\(reply\.data\) -> R\.string\.cif_empty_records\s*else -> R\.string\.cif_unknown_records/);
assert.match(details, /summary = text\.takeUnless \{ inTail \}/);
assert.match(details, /endActions = if \(inTail\) \{ \{ CouiTrailingValue\(text\) \} \} else null/);
assert.doesNotMatch(dashboard, /onOpen\("vehicle_props"\)/);
for (const source of [details, catalog, kotlin('CouiSettings.kt'), kotlin('CouiEndpoints.kt')]) {
  assert.doesNotMatch(source, /"vehicle_props"/, 'Vehicle properties must not open a full page');
}
assert.deepEqual([...propertyCard.matchAll(/icon = COUIIcons\.(\w+)/g)].map(match => match[1]),
  ['GridView', 'Scan', 'CloudFill', 'Months']);
assert.match(propertyCard, /title = stringResource\(R\.string\.coui_vin\),\s*value = vehicle\.vin,/);
assert.match(propertyCard, /endActions = \{ CouiTrailingValue\(text\) \}/);
assert.doesNotMatch(propertyCard, /onClick|summary =|showBelow/);
assert.match(trailingValue, /textAlign = TextAlign\.End/);
assert.doesNotMatch(trailingValue, /maxLines|Ellipsis|softWrap\s*=\s*false/);
const strings = locale => readFileSync(path.join(main, 'res', locale, 'strings_coui_instrument_firmware.xml'), 'utf8');
const keys = source => [...source.matchAll(/(?:name="|R\.string\.)(cif_\w+)/g)].map(match => match[1]).sort();
assert.deepEqual(keys(strings('values')), keys(strings('values-en')));
assert.deepEqual(keys(strings('values')), [...keys(firmware), ...keys(details), ...keys(catalog)].sort());

function extract(source, start, end) {
  const from = source.indexOf(start);
  const to = source.indexOf(end, from);
  assert.ok(from >= 0 && to > from, `Missing production code: ${start}`);
  return source.slice(from, to);
}
const telemetry = extract(ride, 'private fun rideDetailSpeedSamples(', 'private fun rideDetailTripKey(');
const number = extract(ride, 'private fun rideDetailNumber(', '/** 接口给的是本地墙钟');
const payload = extract(firmware, 'internal data class InstrumentFirmwareInfo', '/** 仅渲染');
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

    check(readInstrumentFirmwareInfo(null) == null)
    check(readInstrumentFirmwareInfo(JSONObject(mapOf("fileInfo" to "synthetic", "wifiAddress" to "synthetic"))) == null)
    check(readInstrumentFirmwareInfo(JSONObject(mapOf("softwareVersion" to " 1.2.3 ", "otaVersion" to "2.0.0",
        "upgradeStatus" to "SUCCEEDED"))) == InstrumentFirmwareInfo("1.2.3", "2.0.0", InstrumentFirmwareStatus.SUCCEEDED))
    check(readInstrumentFirmwareInfo(JSONObject(mapOf("softwareVersion" to JSONObject.NULL, "currentVersion" to 123,
        "targetVersion" to " 2 ", "status" to "future-status"))) == InstrumentFirmwareInfo("123", "2", InstrumentFirmwareStatus.UNKNOWN))
    check(readInstrumentFirmwareInfo(JSONObject(mapOf("status" to 4))) ==
        InstrumentFirmwareInfo("", "", InstrumentFirmwareStatus.UNKNOWN))
    check(readInstrumentFirmwareRecord(JSONObject(mapOf("targetVersion" to "2.0.0", "status" to "success",
        "createDate" to "2026-01-10", "finishTime" to "2026-01-11", "fileInfo" to "synthetic"))) ==
        InstrumentFirmwareRecord("2.0.0", InstrumentFirmwareStatus.SUCCEEDED, "2026-01-11"))
    check(readInstrumentFirmwareRecord(JSONObject(mapOf("status" to 4))) ==
        InstrumentFirmwareRecord("", InstrumentFirmwareStatus.UNKNOWN, ""))
    check(readInstrumentFirmwareRecord(JSONObject(mapOf("fileInfo" to "synthetic", "wifiAddress" to "synthetic"))) == null)
    check(instrumentFirmwareRecordsEmpty(JSONArray(0)))
    check(instrumentFirmwareRecordsEmpty(JSONObject(mapOf("records" to JSONArray(0)))))
    check(!instrumentFirmwareRecordsEmpty(JSONArray(1)))
    check(!instrumentFirmwareRecordsEmpty(JSONObject(emptyMap())))
    check(!instrumentFirmwareRecordsEmpty(null))
    println("Ride privacy, widget anchor, instrument update/history and vehicle property contracts passed")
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
  writeFileSync(source, [jsonStub, historyPoint, telemetry, number, payload, fixtures].join('\n'));
  run(['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-classpath', [stdlib, annotations].join(path.delimiter), '-d', classes, source]);
  run(['-cp', [classes, stdlib].join(path.delimiter), 'DetailContractKt']);
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
