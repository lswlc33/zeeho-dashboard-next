import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const root = 'app-shell/composeApp/src/';
const page = readFileSync(root + 'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidDeviceOtaPages.kt', 'utf8');
const feed = readFileSync(root + 'commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/FirmwareSubscription.kt', 'utf8');
assert.match(page, /checkedModels\?\.add\(model\)/);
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
