import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const root = 'app-shell/composeApp/src/';
const page = readFileSync(root + 'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceOtaPages.kt', 'utf8');
const feed = readFileSync(root + 'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/FirmwareSubscription.kt', 'utf8');
assert.doesNotMatch(feed + page, /checkedModels/, 'a model alone cannot mark vehicle OTA metadata checked');
assert.match(page, /LaunchedEffect\(center, handle\?\.identity, model\) \{\s*startCheck\(automatic = true\)/);
assert.match(page, /lastOfficial\?\.takeIf \{ it\.first == handle\?\.identity \}\?\.second\?\.takeIf \{ it.model == model \}/);
assert.match(page, /val readOfficial = handle != null && \(!automatic \|\| cachedOfficial == null\)/);
assert.match(page, /!automatic \|\| center\?\.feeds\?\.get\(model to url\) == null/);
assert.match(page, /if \(handle != null && readOfficial\) launch[\s\S]*?firmwareCheck\.check\(\)[\s\S]*?if \(!handle\.active\(\) \|\| currentModel != model\) return@official/);
assert.match(page, /fun confirmedBy\(code: String\?\): Boolean = !infoFailed && !contentFailed &&\s*\(code == "DEVICE_FIRMWARE_AVAILABLE" \|\| code == "DEVICE_FIRMWARE_CURRENT"\)/);
assert.match(page, /if \(metadata != null && metadata\.confirmedBy\(code\)\) \{\s*center\?\.lastOfficial = handle\.identity to OfficialFirmware\(model, metadata, code\)/);
assert.match(page, /val officialFailed = source == null && !refreshing && result != null && metadata\?\.confirmedBy\(result\) != true/);
assert.match(page, /if \(officialFailed\) item\("firmware_official_retry"\)[\s\S]*?onClick = ::check/);
assert.match(page, /fun check\(\) = startCheck\(automatic = false\)/);
assert.match(page, /if \(busy \|\| !active\(\)\) return\s*busy = true/);
assert.match(page, /center\?\.lastOfficial = null/);
assert.match(feed, /CacheControl, "no-cache, no-store"/);
assert.ok(page.indexOf('files.cachedFirmware(pkg.name, pkg.sha256)') < page.indexOf('for ((index, url) in urls.withIndex())'));
assert.match(page, /if \(cached\) Res.string.ota_flash_title/);
for (const [platform, file] of [
    ['androidMain', 'AndroidKmpPlatform.kt'], ['iosMain', 'IosPlatformFileExchange.kt'],
]) {
    const code = readFileSync(root + platform + '/kotlin/io/github/lswlc33/zeehocoui/platform/' + file, 'utf8');
    assert.match(code, /override suspend fun cachedFirmware/);
    assert.match(code, /firmware-\$sha256\.bin/);
    assert.match(code, /!= sha256/);
    assert.match(code, /ensureActive\(\)/);
}
console.log('Firmware cache and refresh contracts passed');
