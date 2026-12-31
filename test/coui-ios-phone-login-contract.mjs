// Offline source and pure-boundary checks for the iOS phone login host port.
// Not an Xcode / Kotlin Native build, and no real account, SMS or captcha request.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const port = readFileSync(source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosPhoneLoginHostPort.kt'), 'utf8');
const main = readFileSync(source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt'), 'utf8');
const http = readFileSync(source('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosHttpClient.kt'), 'utf8');
const shared = readFileSync(source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/PhoneLoginHostPort.kt'), 'utf8');

// The port must implement the existing contract and reuse its pure protocol helpers.
assert.match(port, /public class IosPhoneLoginHostPort\([\s\S]*?\) : PhoneLoginHostPort/);
assert.match(port, /override val supported: Boolean = true/);
assert.match(port, /override fun nowMillis\(\): Long/);
assert.match(port, /override fun uptimeMillis\(\): Long/);
assert.match(port, /PhoneLoginProtocol\.captchaBody\(phone\)/);
assert.match(port, /PhoneLoginProtocol\.smsBody\(phone, captcha, track\)/);
assert.match(port, /PhoneLoginProtocol\.loginBody\(phone, code\)/);
assert.match(port, /PhoneLoginProtocol\.accessToken\(/);
assert.match(shared, /public interface PhoneLoginHostPort/);

// Only the three catalogued auth endpoints, signed with the shared app protocol.
const request = port.slice(port.indexOf('private suspend fun request('), port.indexOf('private fun failureCode'));
assert.match(request, /AppFeatureEndpoints\.byId\[id\]/);
assert.match(request, /iosPhoneLoginEndpointAllowed\(id, endpoint\.method, endpoint\.h5, endpoint\.query, bodyText\.length\)/);
assert.ok(request.indexOf('iosPhoneLoginEndpointAllowed') < request.indexOf('signer.sign'), 'endpoint allow-list runs before signing');
assert.match(request, /signer\.sign\(emptyMap\(\), bodyText\)/);
assert.match(request, /PHONE_LOGIN_REQUEST_INVALID/);
assert.match(request, /PHONE_LOGIN_UNSUPPORTED/);
assert.match(request, /PHONE_LOGIN_RESPONSE_INVALID/);
assert.doesNotMatch(port, /Bearer|repository\.call\(|AppFeatureRequests|NativeStore|Log\.|println|NSLog/);

// Identity change must cancel instead of returning a stale captcha or token.
assert.match(port, /if \(!isCurrent\(\) \|\| !repository\.featureIdentityCurrent\(owner\)\)/);
assert.match(port, /throw CancellationException\("Phone login changed"\)/);
assert.match(port, /catch \(cancelled: CancellationException\) \{\s*throw cancelled/);
assert.match(port, /PHONE_LOGIN_CAPTCHA_FAILED/);
assert.match(port, /PHONE_LOGIN_SMS_FAILED/);
assert.match(port, /PHONE_LOGIN_LOGIN_FAILED/);

// Basic auth belongs to auth_login only; the Android-only x-app-info fingerprint is not fabricated.
const send = port.slice(port.indexOf('private suspend fun send('), port.indexOf('private suspend fun readReply'));
assert.match(send, /if \(id == "auth_login"\) \{\s*header\(HttpHeaders\.Authorization, BASIC_AUTH\)/);
assert.match(send, /header\("cfmoto-x-param", param\)/);
assert.match(send, /header\("cfmoto-x-sign", signature\)/);
assert.match(send, /setBody\(bodyText\)/);
assert.doesNotMatch(send, /header\("x-app-info"|okhttp\/4\.12\.0/);
assert.equal((port.match(/BASIC_AUTH/g) || []).length, 2, 'the fixed Basic credential is declared once and used once');

// Bounded streaming, host allow-list, image and body limits stay in the production path.
assert.match(port, /IOS_PHONE_LOGIN_MAX_RESPONSE_BYTES/);
assert.match(port, /IOS_PHONE_LOGIN_MAX_IMAGE_BYTES/);
assert.match(port, /IOS_PHONE_LOGIN_MAX_IMAGE_STRING/);
assert.match(port, /IOS_PHONE_LOGIN_MAX_BODY_CHARS/);
assert.match(port, /iosPhoneLoginImageUrlAllowed\(raw\)/);
assert.match(port, /iosPhoneLoginBase64\(encoded, IOS_PHONE_LOGIN_MAX_IMAGE_BYTES\)/);
assert.match(port, /iosPhoneLoginPieceTop\(width, height\)/);
assert.match(port, /readAvailable\(buffer, 0, buffer\.size\)/);
assert.match(port, /channel\.cancel\(/);
assert.match(port, /bytes\.fill\(0\)/);
assert.match(port, /backgroundBytes\.fill\(0\)/);
assert.match(port, /pieceBytes\.fill\(0\)/);
assert.match(port, /PhoneLoginCaptcha\(id, background\.image, piece\.image, sliderWidth, sliderHeight, piece\.top\)/);
assert.match(http, /followRedirects = false/);
assert.match(http, /HTTPShouldSetCookies = false/);
assert.match(http, /URLCredentialStorage = null/);

// Host wiring: one port instance per composition, provided beside the other iOS ports.
assert.match(main, /val phoneLoginPort = remember\(repository, client\) \{ IosPhoneLoginHostPort\(repository, client\) \}/);
assert.match(main, /LocalPhoneLoginHostPort provides phoneLoginPort/);
assert.match(main, /import io\.github\.lswlc33\.zeehocoui\.platform\.IosPhoneLoginHostPort/);
assert.match(main, /import io\.github\.lswlc33\.zeehocoui\.platform\.LocalPhoneLoginHostPort/);

const marker = '// Phone login pure boundary.';
const start = port.indexOf(marker);
assert.ok(start > 0, 'pure boundary marker is required');
const boundary = port.slice(start);
assert.doesNotMatch(boundary, /import |AppFailure|platform\.|androidx\./, 'pure boundary must stay iOS and repository free');

const contract = [
  'package io.github.lswlc33.zeehocoui.platform',
  '',
  'fun main() {',
  '    check(iosPhoneLoginEndpointAllowed("auth_captcha", "POST", false, emptyMap(), 32))',
  '    check(iosPhoneLoginEndpointAllowed("auth_sms", "POST", false, emptyMap(), 0))',
  '    check(iosPhoneLoginEndpointAllowed("auth_login", "POST", false, emptyMap(), IOS_PHONE_LOGIN_MAX_BODY_CHARS))',
  '    check(!iosPhoneLoginEndpointAllowed("auth_login", "POST", false, emptyMap(), IOS_PHONE_LOGIN_MAX_BODY_CHARS + 1))',
  '    check(!iosPhoneLoginEndpointAllowed("auth_login", "GET", false, emptyMap(), 8))',
  '    check(!iosPhoneLoginEndpointAllowed("auth_login", "POST", true, emptyMap(), 8))',
  '    check(!iosPhoneLoginEndpointAllowed("auth_login", "POST", false, mapOf("page" to "1"), 8))',
  '    check(!iosPhoneLoginEndpointAllowed("vehicle_list", "POST", false, emptyMap(), 8))',
  '    check(!iosPhoneLoginEndpointAllowed("auth_login_extra", "POST", false, emptyMap(), 8))',
  '',
  '    check(iosPhoneLoginReplyOk(200, "10000"))',
  '    check(iosPhoneLoginReplyOk(299, "10000"))',
  '    check(!iosPhoneLoginReplyOk(200, "0"))',
  '    check(!iosPhoneLoginReplyOk(200, ""))',
  '    check(!iosPhoneLoginReplyOk(302, "10000"))',
  '    check(!iosPhoneLoginReplyOk(500, "10000"))',
  '',
  '    check(iosPhoneLoginImageUrlAllowed("https://tapi.zeehoev.com/a.png"))',
  '    check(iosPhoneLoginImageUrlAllowed("https://zeehoev.com:443/a.png?x=1"))',
  '    check(iosPhoneLoginImageUrlAllowed("https://bucket.aliyuncs.com/a/b.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("http://tapi.zeehoev.com/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://zeehoev.com.evil.example/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://evil.example/zeehoev.com/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://user@zeehoev.com/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://zeehoev.com:8443/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://aliyuncs.com/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://[::1]/a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https:///a.png"))',
  '    check(!iosPhoneLoginImageUrlAllowed("https://"))',
  '',
  '    check(iosPhoneLoginBase64("aGVsbG8=", 64)!!.decodeToString() == "hello")',
  '    check(iosPhoneLoginBase64("aGVsbG8", 64)!!.decodeToString() == "hello")',
  '    check(iosPhoneLoginBase64("aGVs bG8=", 64)!!.decodeToString() == "hello")',
  '    check(iosPhoneLoginBase64("TWFu", 3)!!.contentEquals(byteArrayOf(77, 97, 110)))',
  '    check(iosPhoneLoginBase64("TWE=", 2)!!.contentEquals(byteArrayOf(77, 97)))',
  '    check(iosPhoneLoginBase64("TQ==", 1)!!.contentEquals(byteArrayOf(77)))',
  '    check(iosPhoneLoginBase64("TWFu", 2) == null)',
  '    check(iosPhoneLoginBase64("a", 64) == null)',
  '    check(iosPhoneLoginBase64("TQ=", 64) == null)',
  '    check(iosPhoneLoginBase64("TQ===", 64) == null)',
  '    check(iosPhoneLoginBase64("****", 64) == null)',
  '    check(iosPhoneLoginBase64("aGVsbG8=", 0) == null)',
  '    check(iosPhoneLoginBase64("", 16) == null)',
  '',
  '    check(iosPhoneLoginPieceTop(4, 3) { _, _ -> 0 } == -1)',
  '    check(iosPhoneLoginPieceTop(4, 3) { _, y -> if (y == 2) 255 else 0 } == 2)',
  '    check(iosPhoneLoginPieceTop(4, 3) { x, y -> if (x == 3 && y == 1) 17 else 16 } == 1)',
  '    check(iosPhoneLoginPieceTop(4, 3) { _, _ -> 16 } == -1)',
  '    check(iosPhoneLoginPieceTop(0, 3) { _, _ -> 255 } == -1)',
  '    check(iosPhoneLoginPieceTop(4, 0) { _, _ -> 255 } == -1)',
  '',
  '    println("PASS iOS phone login: three-endpoint allow-list, envelope/URL/base64/piece bounds")',
  '}',
].join('\n');

const runner = compileKotlinOffline({
  sources: [],
  generated: {
    'IosPhoneLoginBoundary.kt': 'package io.github.lswlc33.zeehocoui.platform\n' + boundary,
    'IosPhoneLoginContract.kt': contract,
  },
  mainClass: 'io.github.lswlc33.zeehocoui.platform.IosPhoneLoginContractKt',
  prefix: 'coui-ios-phone-login-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS iOS phone login host wiring: three signed auth endpoints, identity guard, bounded decode, no token path');