// Synthetic contract for shared profile social post images; no live URLs or credentials.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const common = 'app-shell/composeApp/src/commonMain/';
const sheetPath = source(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSocialSheet.kt');
const hostPath = source(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt');
const endpointPath = source(common + 'kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureEndpoints.kt');
const androidPath = source('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidProfileHostPort.kt');
const iosPath = source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosProfileHostPort.kt');
const sheet = readFileSync(sheetPath, 'utf8');
const avatarLoader = readFileSync(source(common + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileAvatar.kt'), 'utf8');
const host = readFileSync(hostPath, 'utf8');
const endpoints = readFileSync(endpointPath, 'utf8');
const android = readFileSync(androidPath, 'utf8');
const ios = readFileSync(iosPath, 'utf8');

assert.match(host, /interface ProfileSocialImageHost/);
// CDN pictures carry no file extension, so the sheet loads them through the bounded media decoder used by the profile avatar
// instead of the extension-checked vehicle asset cache.
assert.doesNotMatch(sheet, /ProfileSocialImageHost|loadProfileSocialImage/);
assert.match(avatarLoader, /internal fun profileRemoteImage\([\s\S]*AndroidMediaPublicCloud\(client, ::current\)[\s\S]*cloud\.authorize\(url\)/);
assert.match(sheet, /profileRemoteImage\(identity, url, displayActive\.value, displayActive\.value, 8 \* 1024 \* 1024\)/);
assert.match(sheet, /profileRemoteImage\(identity, url, policy\.shouldDisplay, policy\.shouldRequest, 4 \* 1024 \* 1024\)/);
assert.match(sheet, /itemsIndexed\(pictures/);
assert.match(sheet, /ProfileSocialImage/);
assert.match(sheet, /callFeature\(identity, "post_detail", mapOf\("postId" to postId\)\)/);
assert.match(endpoints, /e\(\"post_detail\", \"\/v1\.0\/social\/cfmotoserversocial\/article\/commonArticle_v2\/\{postId\}\"/);
assert.match(android, /ProfileSocialAvatarHost/);
assert.match(android, /loadProfileSocialImage/);
assert.match(android, /HomeVehicleImageCache\.load\(host, url/);
assert.match(ios, /ProfileSocialAvatarHost/);
assert.match(ios, /loadProfileSocialImage/);

const picturesStart = sheet.indexOf('internal fun profileSocialPictures');
const detailStart = sheet.indexOf('/** Merge a current-owner detail object');
const avatarStart = sheet.indexOf('/** Same profile image fields');
const payloadStart = sheet.indexOf('private fun profileSocialPayload');
const payloadEnd = sheet.indexOf('private fun profileSocialHasRows');
const helperStart = sheet.indexOf('internal fun profileSocialAvatarUrlAllowed');
const helperEnd = sheet.indexOf('internal data class ProfileSocialAvatarPolicy');
assert.ok(picturesStart >= 0 && detailStart > picturesStart && avatarStart > detailStart);
assert.ok(payloadStart >= 0 && payloadEnd > payloadStart && helperEnd > helperStart);
const pure = sheet.slice(picturesStart, detailStart) + sheet.slice(detailStart, avatarStart) +
  sheet.slice(payloadStart, payloadEnd) + sheet.slice(helperStart, helperEnd);
const runner = compileKotlinOffline({
  sources: [source(common + 'kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt'), source('test/CouiProfileSocialImagesContract.kt')],
  generated: {
    'ProfileSocialImageProjection.kt': 'package io.github.lswlc33.zeehocoui.profile\nimport io.github.lswlc33.zeehocoui.data.text\nimport kotlinx.serialization.json.*\n' + pure,
  },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileSocialImagesContractKt',
  prefix: 'coui-profile-social-images-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS shared profile social images: synthetic picture fields, visibility and cover fallback');
