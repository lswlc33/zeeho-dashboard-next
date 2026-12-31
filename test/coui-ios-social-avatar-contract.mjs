// Offline production focus/stream boundary tests; no accounts, sockets, platform builds or device writes.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const shared = readFileSync(source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSocialSheet.kt'), 'utf8');
const ios = readFileSync(source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosProfileHostPort.kt'), 'utf8');
const main = readFileSync(source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt'), 'utf8');
const http = readFileSync(source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosHttpClient.kt'), 'utf8');
assert.match(ios, /\) : ProfileHostPort, ProfileSocialAvatarHost/);
assert.match(ios, /override val repository: AppRepository get\(\) = appRepository/);
assert.match(ios, /override val updatesAvailable: Boolean get\(\) = metadata != null/);
assert.match(main, /createIosHttpClient\(\)[\s\S]*IosProfileHostPort\(repository, client\)/);
assert.match(http, /followRedirects = false/);
assert.match(http, /HTTPShouldSetCookies = false/);
assert.match(http, /URLCredentialStorage = null/);
const load = ios.slice(ios.indexOf('override suspend fun loadProfileSocialAvatar'), ios.indexOf('private val currentVersion'));
assert.match(load, /profileSocialAvatarUrlAllowed\(url\)/);
assert.match(load, /target.protocol != URLProtocol.HTTPS[\s\S]*target.port != 443/);
assert.doesNotMatch(load, /metadata|\.token\b|Authorization|println|Log\./);
assert.match(load, /captureFeatureIdentity\(\)[\s\S]*featureIdentityCurrent\(identity\)/);
assert.match(load, /response.status.value != 200/);
assert.match(load, /readIosProfileSocialAvatar/);
assert.match(load, /iosProfileSocialAvatarDimensionsAllowed\(codec.imageInfo.width, codec.imageInfo.height\)/);
assert.match(load, /Codec.makeFromData[\s\S]*Image.makeFromEncoded\(bytes\).toComposeImageBitmap\(\)/);
assert.match(load, /finally \{ bytes.fill\(0\) \}/);
assert.doesNotMatch(load, /(?:Data\.makeFromBytes\(bytes\)|Codec\.makeFromData\(data\))\.use/);
assert.ok(load.includes('finally { codec.close() }') && load.includes('finally { data.close() }'), 'Native Skia resources close explicitly');
assert.match(load, /catch \(cancelled: CancellationException\) \{\s*throw cancelled/);
const avatar = shared.slice(shared.indexOf('private fun ProfileSocialAvatar(state:'), shared.indexOf('private fun ProfileSocialAccountCard'));
// The sheet delegates to the shared bounded media loader; focus gates requests only, never the displayed frame.
const loader = readFileSync(source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileAvatar.kt'), 'utf8').slice(readFileSync(source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileAvatar.kt'), 'utf8').indexOf('internal fun profileRemoteImage('));
assert.match(avatar, /val policy = profileSocialAvatarPolicy\(active && state\.account != null, focused, identityCurrent\.value, url\)/);
assert.match(avatar, /profileRemoteImage\(identity, url, policy\.shouldDisplay, policy\.shouldRequest, 4 \* 1024 \* 1024\)/);
assert.match(loader, /var image by remember\(identity, url\)/);
assert.match(loader, /LaunchedEffect\(identity, url, shouldDisplay, shouldRequest, focused, client\)/);
assert.match(loader, /if \(!shouldDisplay\) \{\s*image = null/);
assert.match(loader, /if \(!requestActive.value \|\| client == null \|\| image != null\) return@LaunchedEffect/);
assert.match(loader, /return image.takeIf \{ shouldDisplay && identityCurrent.value \}/);
assert.doesNotMatch(loader, /takeIf \{[^}]*requestActive/);
const policyStart = shared.indexOf('internal fun profileSocialAvatar(row: JsonObject)');
const policyEnd = shared.indexOf('// Shared UI:', policyStart);
const purePolicy = shared.slice(policyStart, policyEnd);
const streamStart = ios.indexOf('// Avatar byte boundary.');
assert.ok(policyStart >= 0 && policyEnd > policyStart && streamStart >= 0);
const boundary = ios.slice(streamStart);
const contract = [
  'package io.github.lswlc33.zeehocoui.profile',
  'import io.github.lswlc33.zeehocoui.platform.*',
  'import kotlinx.coroutines.*',
  'suspend fun fails(block: suspend () -> Unit) { var failed = false; try { block() } catch (_: IllegalArgumentException) { failed = true }; check(failed) }',
  'suspend fun cancelled(block: suspend () -> Unit) { var failed = false; try { block() } catch (_: CancellationException) { failed = true }; check(failed) }',
  'fun main() = runBlocking {',
  '    val url = "https://cdn.example/avatar.jpg"',
  '    check(profileSocialAvatarPolicy(true, true, true, url) == ProfileSocialAvatarPolicy(true, true))',
  '    check(profileSocialAvatarPolicy(true, false, true, url) == ProfileSocialAvatarPolicy(true, false))',
  '    for (focus in listOf(true, false)) {',
  '        check(!profileSocialAvatarPolicy(false, focus, true, url).shouldDisplay)',
  '        check(!profileSocialAvatarPolicy(true, focus, false, url).shouldDisplay)',
  '        check(!profileSocialAvatarPolicy(true, focus, true, "javascript:alert(1)").shouldDisplay)',
  '    }',
  '    var frame: String? = "last-good"',
  '    val unfocused = profileSocialAvatarPolicy(true, false, true, url)',
  '    if (!unfocused.shouldDisplay) frame = null',
  '    check(frame == "last-good" && !unfocused.shouldRequest)',
  '    check(iosProfileSocialAvatarMimeAllowed("IMAGE/PNG; charset=binary"))',
  '    check(!iosProfileSocialAvatarMimeAllowed("text/html"))',
  '    check(iosProfileSocialAvatarDimensionsAllowed(2000, 2000))',
  '    check(!iosProfileSocialAvatarDimensionsAllowed(0, 400) && !iosProfileSocialAvatarDimensionsAllowed(4097, 1))',
  '    check(!iosProfileSocialAvatarDimensionsAllowed(2001, 2000))',
  '    var reads = 0; var seen: ByteArray? = null',
  '    val bytes = readIosProfileSocialAvatar(3, { true }) { buffer -> seen = buffer; if (reads++ == 0) { buffer[0] = 1; buffer[1] = 2; buffer[2] = 3; 3 } else -1 }',
  '    check(bytes.contentEquals(byteArrayOf(1, 2, 3)) && seen!!.all { it == 0.toByte() })',
  '    reads = 0',
  '    val unknown = readIosProfileSocialAvatar(null, { true }) { buffer -> if (reads++ == 0) { buffer[0] = 9; 1 } else -1 }',
  '    check(unknown.contentEquals(byteArrayOf(9)))',
  '    fails { readIosProfileSocialAvatar(0, { true }) { error("must not read") } }',
  '    fails { readIosProfileSocialAvatar(IOS_PROFILE_AVATAR_MAX_BYTES.toLong() + 1, { true }) { error("must not read") } }',
  '    fails { readIosProfileSocialAvatar(null, { true }) { buffer -> buffer.fill(1); buffer.size } }',
  '    fails { readIosProfileSocialAvatar(null, { true }) { -1 } }',
  '    fails { readIosProfileSocialAvatar(2, { true }) { -1 } }',
  '    cancelled { readIosProfileSocialAvatar(null, { false }) { error("must not read") } }',
  '    var current = true; seen = null',
  '    cancelled { readIosProfileSocialAvatar(null, { current }) { buffer -> seen = buffer; buffer.fill(5); current = false; 1 } }',
  '    check(seen!!.all { it == 0.toByte() })',
  '    seen = null',
  '    val job = launch(start = CoroutineStart.UNDISPATCHED) { readIosProfileSocialAvatar(null, { true }) { buffer -> seen = buffer; buffer.fill(7); awaitCancellation() } }',
  '    job.cancelAndJoin(); check(job.isCancelled && seen!!.all { it == 0.toByte() })',
  '    println("PASS iOS social avatar: focus retention, privacy reset, bounded bytes, MIME/pixel bounds, stale identity and cancellation")',
  '}'
].join('\n');
const runner = compileKotlinOffline({
  sources: [],
  generated: {
    'ProfileSocialPolicy.kt': 'package io.github.lswlc33.zeehocoui.profile\nimport kotlinx.serialization.json.*\n' + purePolicy,
    'IosAvatarBoundary.kt': 'package io.github.lswlc33.zeehocoui.platform\nimport kotlinx.coroutines.*\n' + boundary,
    'IosSocialAvatarContract.kt': contract,
  },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.IosSocialAvatarContractKt',
  prefix: 'coui-ios-social-avatar-'
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS iOS social avatar host wiring: non-CI repository, existing no-cookie/no-redirect client, bounded decode and identity guards');
