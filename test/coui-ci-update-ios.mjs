import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const root = resolve(import.meta.dirname, '..');
const read = file => readFileSync(resolve(root, file), 'utf8');
const ios = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosProfileHostPort.kt');
const main = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/MainViewController.kt');
const build = read('tools/ci-build-ios.sh');
const policy = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/updates/CiReleasePolicy.kt');
const sharedPort = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/platform/ProfileHostPort.kt');
const updateModel = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSectionModels.kt');
const binding = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileUpdateBinding.kt');

assert.match(ios, /class IosProfileHostPort/);
assert.match(ios, /CiReleasePolicy\.API_URL/);
assert.match(ios, /CiReleasePolicy\.select\(body, CiUpdatePlatform\.IOS, installed\)/);
assert.match(ios, /CiReleasePolicy\.isNewer\(/);
for (const key of ['ZeehoUpdateChannel', 'ZeehoCiRunId', 'ZeehoCiRunAttempt', 'ZeehoCiCommit', 'ZeehoCiVersionCode', 'ZeehoCiVersionName']) {
  assert.ok(ios.includes(key), 'Missing iOS CI bundle key: ' + key);
}
assert.match(ios, /for \(page in 1\.\.MAX_PAGES\)/);
assert.match(ios, /const val MAX_PAGES = 10/);
assert.match(ios, /const val PAGE_SIZE = 100/);
assert.match(ios, /const val MAX_PAGE_BYTES = 2 \* 1024 \* 1024/);
assert.match(ios, /import io\.ktor\.client\.HttpClient/);
assert.doesNotMatch(ios, /io\.github\.ktor|client\.get\(/);
assert.match(ios, /client\.prepareGet\(CiReleasePolicy\.API_URL\)/);
assert.match(ios, /\.execute \{ response ->/);
assert.match(ios, /total \+ count > MAX_PAGE_BYTES/);
assert.match(ios, /channel\.readAvailable\(buffer, 0, buffer\.size\)/);
assert.match(ios, /withContext\(Dispatchers\.Main\)/);
assert.match(ios, /HttpHeaders\.Accept/);
assert.match(ios, /HttpHeaders\.UserAgent/);
assert.doesNotMatch(ios, /Authorization/);
assert.match(ios, /override suspend fun openUpdateRelease\(\): Boolean/);
assert.match(ios, /suspendCancellableCoroutine/);
assert.match(ios, /UIApplication\.sharedApplication\.openURL/);
assert.match(ios, /continuation\.resume\(opened\)/);
assert.match(ios, /repository: AppRepository get\(\) = appRepository/);
assert.match(ios, /updatesAvailable: Boolean get\(\) = metadata != null/);
assert.match(ios, /releaseUrl/);
assert.match(sharedPort, /suspend fun openUpdateRelease\(\): Boolean = false/);
assert.match(updateModel, /ciChannel: Boolean = false/);
assert.match(updateModel, /releasePage: String = \"\"/);
assert.match(binding, /selectSource = if \(model\.ciChannel\) null/);
assert.match(binding, /model\.ciChannel && model\.releasePage\.isNotBlank\(\) -> runner::openRelease/);
assert.match(read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileUpdateRunner.kt'), /port\.openUpdateRelease\(\)/);
assert.match(main, /CompositionLocalProvider/);
assert.match(main, /LocalProfileHostPort provides/);
assert.match(main, /IosProfileHostPort\(repository, client\)/);
assert.match(policy, /ANDROID\(\"android\", \"Android\", \"apk\"\)/);
assert.match(policy, /IOS\(\"ios\", \"iOS\", \"ipa\"\)/);
assert.match(policy, /\(android\|ios\)-\(prerelease\|release\)-v/);
assert.match(policy, /RELEASE\("release"\)/);
assert.match(policy, /PRERELEASE\("prerelease"\)/);
assert.match(policy, /public fun acceptedBy\(installed: CiUpdateChannel\)/);
assert.match(ios, /CiReleasePolicy\.select\(body, CiUpdatePlatform\.IOS, installed\)/);
assert.match(ios, /CiUpdateChannel::fromTag/);
assert.match(policy, /ZeehoDashboard-\$\{platform\.asset\}/);

assert.match(build, /GITHUB_ACTIONS:-false/);
assert.match(build, /RELEASE_CHANNEL:-/);
assert.match(build, /GITHUB_ACTIONS:-false\}" == "true"/);
assert.match(build, /prerelease\|release\) update_channel="\$RELEASE_CHANNEL"/);
assert.match(build, /plist_set ZeehoUpdateChannel "\$update_channel"/);
for (const key of ['ZeehoUpdateChannel', 'ZeehoCiRunId', 'ZeehoCiRunAttempt', 'ZeehoCiCommit', 'ZeehoCiVersionCode', 'ZeehoCiVersionName']) {
  assert.ok(build.includes(key), 'Missing plist injection key: ' + key);
}
assert.match(build, /app-shell\/gradle\.properties/);
assert.match(build, /PlistBuddy/);
assert.match(build, /version_name.*\^\[0-9\]\[A-Za-z0-9\._\+\-\]\{0,79\}/);
assert.match(build, /10#\$version_code <= 2100000000/);
const metadataEnd = build.indexOf('ditto "$app"');
const injection = build.indexOf('ZeehoUpdateChannel');
assert.ok(injection >= 0 && injection < metadataEnd, 'CI metadata must be injected before app copy and IPA packaging');
assert.match(build, /zip -qry "\$ipa" Payload/);
assert.doesNotMatch(build, /CFBundleVersion|CFBundleShortVersionString|MARKETING_VERSION/);

function shouldInject(env) {
  return env.GITHUB_ACTIONS === 'true' && (env.RELEASE_CHANNEL === 'prerelease' || env.RELEASE_CHANNEL === 'release');
}
assert.equal(shouldInject({ GITHUB_ACTIONS: 'true', RELEASE_CHANNEL: 'prerelease' }), true);
assert.equal(shouldInject({ GITHUB_ACTIONS: 'true', RELEASE_CHANNEL: 'release' }), true);
assert.equal(shouldInject({ GITHUB_ACTIONS: 'false', RELEASE_CHANNEL: 'prerelease' }), false);
assert.equal(shouldInject({ GITHUB_ACTIONS: 'true', RELEASE_CHANNEL: 'nightly' }), false);
assert.equal(shouldInject({}), false);

console.log('PASS ci-update-ios');
