import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const file = name => fileURLToPath(new URL('../' + name, import.meta.url));
const source = path => readFileSync(file(path), 'utf8');
const platform = target => `app-shell/composeApp/src/${target}Main/kotlin/io/github/lswlc33/zeehocoui/platform/`;
const ios = platform('ios');
const transfer = source(ios + 'IosWallpaperTransfer.kt');
const host = source(ios + 'IosMediaHostPort.kt');
assert.doesNotMatch(host, /"WALLPAPER /);
assert.match(host, /override fun discardWallpaperPreparation\(\) = wallpaperTransfer.discard\(\)/);
assert.match(host, /override fun cancel\(\) \{\s*discardWallpaperPreparation\(\)/);
assert.match(transfer, /previous\?\.work\?\.cancel\(\)/);
assert.match(transfer, /openURL\(url, .*completionHandler = \{ opened ->[\s\S]*continuation.resume\(opened\)/);
assert.match(transfer, /ticket === this && matches\(owner, spec\)/);
assert.match(transfer, /vehicle.retained \|\| vehicle.stale[\s\S]*it.live/);
assert.match(transfer, /held\.local && !held\.confirmed/);
assert.match(transfer, /exchange\(action == "apply", guard\)[\s\S]*status = if \(action == "apply"\) "done"/);
assert.match(transfer, /if \(!transfer\?\.result.isNullOrEmpty\(\)\) failure = "result_unknown"/);
assert.match(transfer, /wifiAddress\(\) == phone && wallpaperSsid\(\) == profile.ssid[\s\S]*tcp.writeAllInternal/);
assert.match(source(ios + 'IosMeterNetworkClient.kt'), /openConnectedSocket\("192.168.0.1", 10950, 7_000, local = phone/);
const contract = compileKotlinOffline({
  sources: [ios + 'IosWallpaperArchive.kt', ios + 'IosWallpaperWire.kt', platform('common') + 'CastPairing.kt',
    'test/IosWallpaperTransferContract.kt'].map(file),
  javaSources: { 'WallpaperWire.java': source('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/WallpaperWire.java') },
  mainClass: 'io.github.lswlc33.zeehocoui.platform.IosWallpaperTransferContractKt',
  extraClasspath: [cachedJar('com.squareup.okio', 'okio-jvm'),
    ...['core', 'json'].map(type => cachedJar('org.jetbrains.kotlinx', `kotlinx-serialization-${type}-jvm`))],
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
