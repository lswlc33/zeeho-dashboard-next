// 跨平台版本号工具的离线契约：只验证清单过滤与规划，不触碰网络或产物仓库。
import assert from 'node:assert/strict';
import {fromAndroidManifest, fromIosSource, fromCheckpoint, COUI_ANDROID_PACKAGE, COUI_IOS_BUNDLE} from '../tools/version.mjs';
import {planVersion, nextVersion} from '../tools/android-version.mjs';

const android = {packageName: COUI_ANDROID_PACKAGE, versionCode: 64, versionName: '0.21.1'};
assert.deepEqual(fromAndroidManifest(android), {versionCode: 64, versionName: '0.21.1', source: 'version3.json'});
assert.equal(fromAndroidManifest({...android, packageName: 'io.github.lswlc33.dashboard'}), null);

// 旧面板 1.1.41(91) 的构建号绝不能抬高新版 iOS 的高水位。
const iosSource = {apps: [
  {bundleIdentifier: 'io.github.lswlc33.dashboard.ios', buildVersion: '91', version: '1.1.41', versions: [{buildVersion: '91', version: '1.1.41'}]},
  {bundleIdentifier: COUI_IOS_BUNDLE, buildVersion: '65', version: '0.22.0', versions: [{buildVersion: '65', version: '0.22.0'}]},
]};
assert.deepEqual(fromIosSource(iosSource), {versionCode: 65, versionName: '0.22.0', source: 'version2.json'});
assert.equal(fromIosSource({apps: [{bundleIdentifier: 'io.github.lswlc33.dashboard.ios', buildVersion: '91'}]}), null);
assert.equal(fromIosSource({apps: []}), null);

assert.deepEqual(fromCheckpoint({apkCode: 65, versionName: '0.22.0'}), {versionCode: 65, versionName: '0.22.0', source: 'checkpoint'});
assert.equal(fromCheckpoint({apkCode: 0}), null);

// 两个平台共用一套号：取所有输入的最大构建号 + 1，版本名按语义进位。
const planned = planVersion({versionCode: 65, versionName: '0.22.0'}, 'patch', [
  fromAndroidManifest(android),
  fromIosSource(iosSource),
]);
assert.deepEqual(planned, {versionName: '0.22.1', versionCode: 66});
assert.equal(nextVersion('0.22.99', 'patch'), '0.23.0');
assert.equal(nextVersion('0.22.0', 'minor'), '0.23.0');
assert.equal(nextVersion('0.22.0', 'major'), '1.0.0');
console.log('PASS version-tool');
