import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const dir = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const page = readFileSync(new URL('AndroidDeviceOtaPages.kt', dir),'utf8');
const controls = readFileSync(new URL('AndroidDeviceMeterControls.kt', dir),'utf8');
const root = readFileSync(new URL('AndroidDevicePage.kt', dir),'utf8');
assert.match(root, /\"ota\"|\"ota_push\"/);
assert.match(page, /ota_info|ota_content|ota_check_version/);
assert.doesNotMatch(page, /ota_installed|device_wiring_software|meter\.text\("installedVersion"\)|summary = (?:installed|wifiVersion)/);
assert.match(page, /firmwareVersionStatus\(pkg\.version, installed\)/);
assert.match(page, /wifiVersion\.isNotBlank\(\) -> Res\.string\.device_wiring_wifi_verified/);
assert.match(page, /MeterPhoneOta|MeterPack|flash|verify/);
assert.match(page, /onOpen\(\"ota_push\"\)/);
const center = page.slice(page.indexOf('internal fun AndroidDeviceFirmwarePage('), page.indexOf('internal fun AndroidDeviceFirmwareSourcesPage('));
assert.equal(center.match(/FloatingEditToolbarItem\(/g)?.length, 2);
assert.doesNotMatch(center, /rememberDevicePageFeedback|\.notice\(|[sS]nackbar|\.showMessage\(/);
assert.match(center, /!checked -> Res\.string\.device_parity_firmware_unchecked/);
assert.match(center, /lastOfficial\?\.takeIf \{ it\.first == handle\?\.identity \}/);
assert.match(center, /floatingToolbarScrim = true/);
assert.match(center, /floatingToolbar = \{\s*FloatingEditToolbar\(visible = true, materialEffect = true, defaultWindowInsetsPadding = false\)/);
assert.match(center, /FloatingEditToolbarItem\(onClick = ::check[\s\S]*if \(owned\) FloatingEditToolbarItem\(onClick = \{ onOpen\("ota_push"\)/);
assert.match(center, /firmware_toolbar_inset/);
assert.doesNotMatch(page, /ota_refresh|item\("firmware_check"\)/);
assert.match(page, /ota_edit\), enabled = canEdit, onClick = \{ edit\(source\) \}/);
assert.match(page, /draftUrl = source\?\.url[\s\S]*draftName = source\?\.name[\s\S]*saveSource\(editingUrl, draftUrl, draftName\)/);
assert.match(page, /if \(saved.enabled && .*saved.url != editingUrl.*\) refresh\(saved.url\)/);
const android = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const host = readFileSync(new URL('AndroidDeviceHostPort.kt', android),'utf8');
const wire = readFileSync(new URL('MeterOtaWire.java', android),'utf8');
assert.doesNotMatch(host, /MeterOtaPolicy\.|offlineModelAllowed/);
assert.doesNotMatch(host.slice(host.indexOf('private suspend fun pushPackage(')), /DEVICE_MODEL_UNSUPPORTED/);
assert.match(host, /"packageReady" to JsonPrimitive\(verified && !localOnly\)/);
assert.match(host, /MeterPackVerify.verifyAny\(source\)/);
assert.match(host, /if \(phoneOta\)[\s\S]*meter\("phase" to JsonPrimitive\("data"\)[\s\S]*wire\.push\(/);
assert.match(page, /if \(transferring\) listState\.scrollToItem\(0\)/);
assert.match(page, /if \(!transferring\) item\("flash"\)/);
assert.match(controls, /MeterFlash, DeviceHostAction\.MeterPhoneOta -> Res\.string\.ota_flash_start/);
assert.match(page, /ota_stay[\s\S]+ota_leave/);
assert.match(page, /if \(phase == "data"\).*coerceIn\(0, 100\) else null\s+OtaProgress\(/);
assert.match(wire, /put\("vehicleType", vehicleType\)/);
assert.match(page, /val canPush = owned &&/);
assert.doesNotMatch(page, /if \(!ae3\)|if \(model == "AE5I"\) Button/);
for (const lang of ['values','values-zh']) {
  const res = new URL('../app-shell/composeApp/src/commonMain/composeResources/'+lang+'/strings_device_acceptance.xml', import.meta.url);
  const labels = readFileSync(res,'utf8');
  assert.match(labels, /name="ota_edit">[^<]+<\/string>/);
  assert.doesNotMatch(labels, /刷新订阅|Refresh subscription|name="ota_refresh"/);
  assert.doesNotMatch(labels, /device_acceptance_fwc_unknown|接口未返回明确结果/);
  assert.doesNotMatch(labels, /SW\.1\.01\.15|SW15/i);
  assert.match(labels, /name="device_acceptance_cmota_phase_data">[^%<]+<\/string>/);
}
console.log('PASS shared device OTA route, metadata/version gate and host flash/phone OTA wiring contract');

assert.match(root, /wsFirmware = observed != null && usesWsFirmware\(observed, repository\)/);
// Shared WS vehicles may manage apps with instrument authentication. OTA still requires ownership.
const apps = root.slice(root.indexOf('if (route == "app_center"'), root.indexOf('val port = LocalDeviceHostPort.current'));
assert.match(apps, /identity == null[\s\S]*!usesWsFirmware\(observed, repository\)/);
assert.doesNotMatch(apps, /androidDeviceOwnedMeter|\.shared/);
assert.match(host, /val appCenter = route == "app_center"/);
assert.match(host, /MeterScan, DeviceHostAction\.MeterConnect -> \{\s*if \(appCenter\) requireWsVehicle\(\) else requireCurrent\(owned = true\)/);
assert.match(host, /fun requireWsVehicle\(\) \{\s*requireCurrent\(owned = !appCenter\)/);
assert.match(host, /fun requireBluetoothOta\(\) \{\s*requireWsVehicle\(\)\s*if \(!otaPage/);
const ios = readFileSync(new URL('../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosDeviceHostPort.kt', import.meta.url), 'utf8');
const iosApps = ios.slice(ios.indexOf('private fun requireWsVehicle()'), ios.indexOf('private fun initialSnapshot()'));
assert.match(iosApps, /featureIdentityCurrent\(identity\)[\s\S]*!in modes[\s\S]*openMeterApps[\s\S]*requireWsVehicle\(\)/);
assert.doesNotMatch(iosApps, /\.shared/);
assert.match(ios, /fun handleMeterPushOta\([\s\S]*?vehicle\?\.shared != false/);
assert.match(page, /val showTransport = owned && wsFirmware/);
assert.match(page, /var bluetooth by remember\(identity, showTransport\) \{ mutableStateOf\(false\)/);
assert.match(page, /if \(showTransport && !transferring\) item\("transport"\)[\s\S]*?ota_wifi[\s\S]*?ota_bluetooth/);
const pushPage = page.slice(page.indexOf('internal fun AndroidDeviceOtaPushPage('));
assert.equal(pushPage.match(/session\?\.loadFirmware\(/g)?.length, 1);
assert.match(pushPage, /LaunchedEffect\(center, identity, session\) \{\s*val pending = center\?\.take\(identity\)/);
const transport = pushPage.slice(pushPage.indexOf('item("transport")'), pushPage.indexOf('item("package")'));
assert.match(transport, /enabled = !connecting && \(!busy \|\| phase == "verify"\)/);
assert.match(transport, /onSelectedIndexChange = \{ bluetooth = it == 1 \}/);
assert.match(page, /if \(bluetooth\) item\("paired_meters"\)[\s\S]*?else item\("connection"\)/);
assert.match(page, /if \(!bluetooth && !busy\)[\s\S]*?InputView\(value = port/);
assert.match(page, /val canSend = host.foreground && !busy && !connecting && ready/);
assert.match(page, /enabled = canPush && \(bluetooth \|\| validPort\)/);
assert.match(page, /if \(bluetooth\) sppAvailable && peer != null else linked && !wifiNeedsCheck/);
assert.match(page, /if \(!bluetooth\) Button\(onClick = \{ offer\(DeviceHostAction.MeterPhoneOta\)/);
assert.match(page, /MeterBluetoothPush[\s\S]*?"id" to selected[\s\S]*?ota_spp_confirm/);
assert.match(host, /wsKey !in modes.split/);
assert.match(host, /bluetooth\(false\)[\s\S]*?adapter.bondedDevices/);
const sppPush = host.slice(host.indexOf('private suspend fun pushBluetooth('), host.indexOf('private suspend fun pushPackage('));
assert.match(sppPush, /device\.createRfcommSocketToServiceRecord\(MeterBluetoothOtaWire\.SPP\)/);
assert.doesNotMatch(sppPush, /bondState|BOND_BONDED|bondedDevices/);
assert.match(sppPush, /beforeInstall\(\)[\s\S]*?!socket\.isConnected/);
assert.match(host, /MeterBluetoothOtaWire.push[\s\S]*?valid\(\)[\s\S]*?requireBluetoothOta\(\)[\s\S]*?"spp_installing"/);
assert.match(page, /MeterBluetoothPush[\s\S]*?"flash" to "true"[\s\S]*?ota_spp_confirm/);
assert.match(host, /confirmation\["flash"\] != "true"[\s\S]*?beforeInstall\(\)[\s\S]*?requireBluetoothOta\(\)[\s\S]*?confirmation\["packageId"\] != packageId[\s\S]*?valid\(\)[\s\S]*?"spp_unknown"/);
assert.match(host, /"spp_unknown"\) throw AppFailure\("DEVICE_SPP_UNKNOWN"\)/);
assert.match(page, /"spp_unknown" -> stringResource\(Res.string.ota_spp_unknown\)/);
assert.match(host, /MeterBluetoothPush\) return pushBluetooth[\s\S]*?val wifi = meterWifi/);
for (const lang of ['values', 'values-zh']) {
  const labels = readFileSync(new URL('../app-shell/composeApp/src/commonMain/composeResources/'+lang+'/strings_device_wiring.xml', import.meta.url),'utf8');
  assert.match(labels, /name="ota_spp_warn"[^>]*>[^<]*WS\.2\.89/);
  assert.match(labels, /name="ota_spp_confirm">[^<]*(?:自动|automatically)/);
  assert.doesNotMatch(labels, /name="ota_spp_\w+"[^>]*>[^<]*(?:SET|按 BACK|WS\.2\.88)/);
  for (const [, key] of (page + root + controls).matchAll(/Res\.string\.(ota_(?:spp_\w+|wifi|bluetooth))/g))
    assert.ok(labels.includes('name="' + key + '"'), key);
}
console.log('PASS per-vehicle WS selection, paired-device review and transport separation');

assert.doesNotMatch(readFileSync(new URL('HomeEditor.kt', dir), 'utf8'), /Res\.string\.home_ws\b/);
for (const file of ['DashboardPages.kt', 'SharedAndroidRoutes.kt']) {
  assert.match(readFileSync(new URL(file, dir), 'utf8'), /wsFirmware = usesWsFirmware\(state, repository\)/, file);
}

// Exercise the real iOS frame loop and short-write accounting. In-memory POSIX boundary only.
const tcp = readFileSync(new URL("IosMeterNetworkClient.kt", new URL("../app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/", import.meta.url)), "utf8");
const section = (source, start, end) => {
  const from = source.indexOf(start), to = source.indexOf(end, from);
  assert.ok(from >= 0 && to > from, start);
  return source.slice(from, to);
};
const push = section(ios, "private suspend fun handleMeterPushOta", "private suspend fun meterDisplayExchange");
assert.match(ios, /appObservers = if .*route != "ota_push".*UIApplicationWillResignActiveNotification.*it.copy\(foreground = foreground\).*route == "ota_push" && !foreground.*discoveredMeters = emptyList\(\).*phase"\) != "data"\) handleMeterStop\(\)/s);
assert.match(ios, /foreground = \(route != "gauge" && route != "ota_push"\) \|\|\s*UIApplication.sharedApplication.applicationState/);
assert.match(ios, /route == "ota_push" && !state.value.foreground\) return DeviceHostResult\("STALE_RESULT"/);
assert.match(ios, /fun handleMeterStop\(\).*meterRevision\+\+.*selectedMeterHost = null.*connected = false/s);
for (const [name, next] of [['Scan', 'Stop'], ['Connect', 'Detect'], ['Detect', 'PickPackage']]) {
  const method = section(ios, 'fun handleMeter' + name + '(', 'fun handleMeter' + next + '(');
  assert.match(method, /val revision = .*meterRevision.*IosMeterNetworkClient\..*revision != meterRevision.*return DeviceHostResult\("STALE_RESULT"/s);
}
assert.match(push, /UIApplicationWillResignActiveNotification.*interrupted = true\s*request.cancel\(\)/s);
assert.match(push, /withContext\(Dispatchers\.Main\.immediate\)[\s\S]*request\.ensureActive\(\)[\s\S]*withContext\(Dispatchers\.Main\.immediate\) \{\s*checkCurrent\(\)[\s\S]*updateMeterState\(progress = percent\)/);
assert.match(push, /UIApplicationWillResignActiveNotification[\s\S]*request\.cancel\(\)[\s\S]*withContext\(Dispatchers\.IO\)[\s\S]*sendPhoneOta[\s\S]*checkCurrent\(\)\s*ota.result = "transferred"/);
assert.match(push, /catch \(cancelled: CancellationException\) \{\s*throw cancelled[\s\S]*if \(ota.result.isEmpty\(\)\) error =[\s\S]*if \(!stale\(\)\) \{\s*if \(interrupted\) handleMeterStop\(\)\s*updateMeterState\(busy = false, phase = "", result = ota.result, error = error\)/);
assert.match(tcp, /ota.checkCurrent\(\)\s*val rc = poll\(pfd.ptr, 1u, minOf\(remaining, 200\)\)\s*ota.checkCurrent\(\)/);
assert.match(tcp, /if \(ota != null\) return@withContext IosMeterTcpReply\(false, error = "OUTCOME_UNKNOWN"\)/);
const { cachedJar, compileKotlinOffline } = await import("./coui-offline-kotlin-runner.mjs");
const frames = compileKotlinOffline({
  sources: [], mainClass: "FramesKt", extraClasspath: [cachedJar("com.squareup.okio", "okio-jvm"),
    ...["core", "json"].map(lib => cachedJar("org.jetbrains.kotlinx", "kotlinx-serialization-" + lib + "-jvm"))],
  generated: { "Frames.kt": `
import java.io.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okio.Buffer
private class AppFailure(code: String) : Exception(code)
private fun meterOtaMd5(data: ByteArray) = "0".repeat(32)
private fun meterModel() = "synthetic"
${section(ios, "private fun meterOtaVersion", "private fun meterOtaMd5")}
${section(ios, "private suspend fun sendPhoneOta", "private suspend fun handleMeterPushOta")}
${section(tcp, "internal class IosMeterOtaTransfer", "/**")}
private object IosMeterNetworkClient {
    val input = Buffer()
    val sent = mutableListOf<Int>()
    var closed = false
    var startBytes = Int.MAX_VALUE
    fun openConnectedSocketInternal(host: String, port: Int, timeout: Int, ota: IosMeterOtaTransfer): Int? = 1
    fun closeInternal(fd: Int) { closed = true }
    fun readExactInternal(fd: Int, size: Int, timeout: Int, ota: IosMeterOtaTransfer) =
        if (input.size < size) null else input.readByteArray(size.toLong())
    const val POLLOUT = 4
    fun ready(fd: Int, mask: Int, ms: Int, ota: IosMeterOtaTransfer?): Boolean { ota!!.checkCurrent(); return true }
    inline fun ByteArray.usePinned(body: (ByteArray) -> Unit) = body(this)
    fun ByteArray.addressOf(offset: Int) = copyOfRange(offset, size)
    fun Int.convert() = this
    fun send(fd: Int, bytes: ByteArray, length: Int, flags: Int): Int {
        if (startBytes == -1) return -1
        val frame = DataInputStream(bytes.inputStream())
        val control = frame.readUnsignedShort(); val command = frame.readInt()
        check(control == when (command) { 0x10000005 -> 0x0100; 0x80000004.toInt() -> 0x0102; else -> 0x0101 })
        check(frame.readInt() == length - 10)
        sent += command
        if (command == 0x10000001 && startBytes < length) return startBytes.also { startBytes = -1 }
        return length
    }
    ${section(tcp, "internal fun writeAllInternal", "internal fun closeInternal")}
    ${section(tcp, "private fun writeAll(", "private fun readAvailable(")}
}
fun main() = runBlocking {
    val wire = IosMeterNetworkClient
    val progress = mutableListOf<Int>()
    val counter = IosMeterOtaTransfer({}) { progress += it }
    val mb = 1024L * 1024
    for (i in 1..8192) {
        counter.progress(i * 4096L, 32 * mb)
        if (i == 21 * 256) check(progress.last() == 65)
    }
    check(progress == (1..100).toList())
    val payload = ByteArray(4097)
    "GEMINI".encodeToByteArray().copyInto(payload); payload[64] = 49
    fun reply(command: Long, body: String) {
        wire.input.writeShort(0x0102).writeInt(command.toInt()).writeInt(body.length).writeUtf8(body)
    }
    val yes = """{"code":"1"}"""
    suspend fun attempt(verify: String?, startBytes: Int = Int.MAX_VALUE, cancel: Boolean = false,
                        version: String = """{"code":"1","versionCode":"1.2"}"""): String {
        wire.sent.clear(); wire.input.clear(); wire.closed = false; wire.startBytes = startBytes
        reply(0x80000011, version); reply(0x80000001, yes); reply(0x80000002, yes); reply(0x80000003, yes)
        if (verify != null) reply(0x10000004, verify)
        val ota = IosMeterOtaTransfer({ if (cancel && wire.sent.size == 3) throw CancellationException() }) {}
        val failure = runCatching { sendPhoneOta("synthetic", 10950, payload, ota) }.exceptionOrNull()
        check(wire.closed && (failure is CancellationException) == cancel)
        if (failure != null) return ota.result.ifBlank { "error" }
        check(wire.sent == listOf(0x10000011, 0x10000001, 0x10000002, 0x10000005, 0x10000005, 0x10000003, 0x80000004.toInt()))
        return "confirmed"
    }
    check(attempt(yes, version = yes) == "error" && wire.sent.size == 1)
    check(attempt(yes, startBytes = 0) == "error")
    check(attempt(yes, startBytes = 1) == "outcome_unknown")
    check(attempt(yes, cancel = true) == "outcome_unknown" && wire.sent.size == 3)
    check(attempt(null) == "outcome_unknown")
    check(attempt("""{"code":1}""") == "outcome_unknown")
    check(attempt("""{"code":"2"}""") == "error" && wire.sent.size == 6)
    check(attempt(yes) == "confirmed")
}
` },
});
try { frames.run(); } finally { frames.dispose(); }
console.log("PASS offline iOS OTA progress, partial writes, cancellation, rejection and VERIFY exchange");
