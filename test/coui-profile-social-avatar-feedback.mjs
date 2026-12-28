// Read-only avatar host, URI boundary, row alignment and locale regression contract.
import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const sheet = readFileSync(source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSocialSheet.kt'), 'utf8');
const sharedHost = readFileSync(source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt'), 'utf8');
const androidHost = readFileSync(source('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidProfileHostPort.kt'), 'utf8');
const oldSheet = readFileSync(source('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSocialSheet.kt'), 'utf8');
assert.match(oldSheet, /listOf\("avatar", "headImg", "headImgUrl", "headUrl", "picUrl", "userImg", "userImgUrl", "portrait", "imgUrl"\)/);
assert.match(sheet, /listOf\("avatar", "headImg", "headImgUrl", "headUrl", "picUrl", "userImg", "userImgUrl", "portrait", "imgUrl"\)/);
assert.match(sharedHost, /interface ProfileSocialAvatarHost[\s\S]*suspend fun loadProfileSocialAvatar\(url: String\): ImageBitmap\?/);
assert.match(androidHost, /VehicleAssetUrls\.parse\(url\) == null[\s\S]*HomeVehicleImageCache\.loadAvatar\(host, url\)/);
assert.match(androidHost, /ProfileSocialAvatarHost/);
assert.doesNotMatch(sheet, /HttpClient|HomeVehicleImageCache|URLConnection|\bfetch\s*\(/);
assert.doesNotMatch(androidHost, /Log\.[^(]*\([^\n]*(?:avatar|social|url)/i);
const post = sheet.slice(sheet.indexOf('private fun ProfileSocialPostRow'), sheet.indexOf('@Composable\nprivate fun ProfileSocialAvatar'));
assert.match(post, /Row\([^\n]*verticalAlignment = Alignment\.Top/);
assert.match(post, /ProfileSocialAvatar\([^\n]*Modifier\.align\(Alignment\.Top\)/);
assert.match(post, /IconButton\([^\n]*enabled = false, modifier = Modifier\.align\(Alignment\.Top\)/);
assert.doesNotMatch(post, /startAction =|endActions =/);
assert.match(sheet, /profileSocialAvatarPolicy\(active && state\.account != null, focused, identityCurrent\.value, url\)/);
assert.match(sheet, /profileRemoteImage\(identity, url, policy\.shouldDisplay, policy\.shouldRequest, 4 \* 1024 \* 1024\)/);
assert.match(sheet, /catch \(cancelled: CancellationException\) \{\s*throw cancelled/);
assert.match(sheet, /repository\?\.featureIdentityCurrent\(identity\)/);
assert.match(sharedHost, /onDismissStarted = \{[\s\S]*socialSheetActive = false[\s\S]*socialRequestGeneration\+\+/);
const strings = locale => [...readFileSync(source('app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_profile_social.xml'), 'utf8').matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)];
const english = strings('values'), chinese = strings('values-zh');
assert.deepEqual(english.map(x => x[1]), chinese.map(x => x[1]), 'social resources stay bilingual');
for (let i = 0; i < english.length; i++) assert.deepEqual(english[i][2].match(/%\d+\$[ds]/g), chinese[i][2].match(/%\d+\$[ds]/g));
for (const match of sheet.matchAll(/Res\.string\.(profile_social_\w+)/g)) assert.ok(english.some(x => x[1] === match[1]), match[1]);
const policyStart = sheet.indexOf('internal fun profileSocialAvatar(row: JsonObject)');
const policyEnd = sheet.indexOf('// Shared UI:', policyStart);
assert.ok(policyStart >= 0 && policyEnd > policyStart, 'pure URI policy is present before shared UI');
const policy = sheet.slice(policyStart, policyEnd).trim();
const nativeValidation = readFileSync(source('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiVehicleAssetValidation.kt'), 'utf8');
const nativePolicy = nativeValidation.slice(nativeValidation.indexOf('internal object VehicleAssetUrls'), nativeValidation.indexOf('internal object VehicleAssetFormats'));
const sourceCode = [
  'fun main() {',
  '    val known = Json.parseToJsonElement("""{"avatar":"https://cdn.example/avatar.jpg"}""").jsonObject',
  '    check(profileSocialAvatar(known) == "https://cdn.example/avatar.jpg")',
  '    for (field in listOf("avatar", "headImg", "headImgUrl", "headUrl", "picUrl", "userImg", "userImgUrl", "portrait", "imgUrl")) {',
  '        check(profileSocialAvatar(Json.parseToJsonElement("""{"$field":"https://cdn.example/$field.jpg"}""").jsonObject) == "https://cdn.example/$field.jpg")',
  '    }',
  '    val invalidThenValid = Json.parseToJsonElement("""{"avatar":"javascript:alert(1)","headImg":"https://cdn.example/safe.png"}""").jsonObject',
  '    check(profileSocialAvatar(invalidThenValid) == "https://cdn.example/safe.png")',
  '    for (url in listOf("", "http://cdn.example/a.jpg", "data:image/png;base64,AA==", "javascript:alert(1)",',
  '        "https://user@cdn.example/a.jpg", "https://cdn.example:8443/a.jpg", "https://localhost/a.jpg",',
  '        "https://cdn.example.local/a.jpg", "https://127.0.0.1/a.jpg", "https://cdn.example./a.jpg",',
  '        "https://cdn.example/a.jpg#fragment", "https://cdn.example/a b.jpg")) {',
  '        check(!profileSocialAvatarUrlAllowed(url)) { "rejected unsafe avatar URI: $url" }',
  '    }',
  '    check(profileSocialAvatarUrlAllowed("HTTPS://cdn.example:443/avatar.jpg?sig=opaque"))',
  '    for (url in listOf("http://cdn.example/a.jpg", "https://user@cdn.example/a.jpg", "https://cdn.example/a.jpg#fragment", "https://cdn.example:8443/a.jpg", "https://127.0.0.1/a.jpg", "https://10.0.0.1/a.jpg", "https://169.254.169.254/a.jpg", "https://[::1]/a.jpg")) check(io.github.lswlc33.zeehowebnext.VehicleAssetUrls.parse(url) == null)',
  '    check(io.github.lswlc33.zeehowebnext.VehicleAssetUrls.parse("https://cdn.example/avatar.jpg") != null)',
  '    println("PASS profile social avatar URI selection and strict host-boundary cases")',
  '}'
].join('\n');
const runner = compileKotlinOffline({
  sources: [],
  generated: { 'VehicleAssetUrls.kt': 'package io.github.lswlc33.zeehowebnext\nimport java.net.URI\nimport java.net.InetAddress\nimport java.util.Locale\n' + nativePolicy, 'ProfileSocialAvatarPolicy.kt': 'package io.github.lswlc33.zeehocoui.profile\nimport kotlinx.serialization.json.*\n' + policy + '\n' + sourceCode },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.ProfileSocialAvatarPolicyKt',
  prefix: 'coui-profile-social-avatar-'
});
test('social avatar contract: URI policy, host loader, top-aligned rows, identity cancellation and bilingual strings', () => {
  try { assert.match(runner.run(), /PASS profile social avatar URI selection and strict host-boundary cases/); }
  finally { runner.dispose(); }
});
