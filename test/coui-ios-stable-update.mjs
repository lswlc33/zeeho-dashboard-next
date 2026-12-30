// 离线契约：正式通道读产物仓库的 AltStore 源文件（app/version2.json），
// 移交工具只做校验与原子写入。这里只检查源码结构与合成数据，不触网、不读写产物仓库。
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const root = resolve(import.meta.dirname, '..');
const read = file => readFileSync(resolve(root, file), 'utf8');

const policy = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/updates/StableReleasePolicy.kt');
assert.match(policy, /public const val PACKAGE_NAME: String = "io\.github\.lswlc33\.zeehocoui\.ios"/);
for (const mirror of [
  'raw\.githubusercontent\.com/lswlc33/zeeho-3d-models/main/app/version2\.json',
  'lswlc33\.github\.io/zeeho-3d-models/app/version2\.json',
  'cdn\.jsdelivr\.net/gh/lswlc33/zeeho-3d-models@main/app/version2\.json',
]) assert.match(policy, new RegExp(mirror));
assert.doesNotMatch(policy, /version-ios\.json/, '正式通道不能读自定义清单');
assert.doesNotMatch(policy, /api\.github\.com/, '正式通道不读 GitHub Releases');

// AltStore 源文件的字段：条目按 bundleIdentifier 定位，版本取 buildVersion，日志取 localizedDescription。
assert.match(policy, /bundleIdentifier/);
assert.match(policy, /it\.string\("buildVersion"\)/);
assert.match(policy, /localizedDescription/);
assert.match(policy, /app\.string\("version"\)/);
assert.match(policy, /\["apps"\] as\? JsonArray/);
assert.match(policy, /entries\.size != 1/, '同名条目重复必须整条作废');
assert.match(policy, /URLProtocol\.HTTPS/);
assert.match(policy, /encodedPath\.endsWith\("\.ipa"\)/);
assert.match(policy, /parameters\.names\(\) != setOf\("sha256"\)/, '下载地址只允许 sha256 查询参数');
assert.match(policy, /"zhb\.xn--fiqz59cpva341l\.top"/, '默认 CF 源必须在允许主机里');
assert.match(policy, /digestPattern/);
assert.match(policy, /isNewer\(record: StableReleaseRecord, currentVersionCode: Long\)/);

const ios = read('app-shell/composeApp/src/iosMain/kotlin/io/github/lswlc33/zeehocoui/platform/IosProfileHostPort.kt');
assert.match(ios, /CiUpdateChannel\.RELEASE/);
assert.match(ios, /StableReleasePolicy\.MANIFESTS/);
assert.match(ios, /private suspend fun findNewestStable/);
assert.match(ios, /stableChannel = stableChannel/);
assert.match(ios, /latestCandidate\?\.releaseUrl \?: latestStable\?\.url/);
assert.match(ios, /if \(current\.channel == CiUpdateChannel\.RELEASE\) return stableStatus/);

const model = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSectionModels.kt');
assert.match(model, /val stableChannel: Boolean = false/);
const card = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileUpdateCard.kt');
assert.match(card, /profile_update_stable_source/);
assert.match(card, /profile_update_stable_open/);

// 双语资源必须同步维护。
const zh = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_ci_update.xml');
const en = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_ci_update.xml');
const keys = text => [...text.matchAll(/<string name="([^"]+)"/g)].map(match => match[1]).sort();
assert.deepEqual(keys(en), keys(zh), 'ci update strings must stay in sync');
assert.ok(keys(en).includes('profile_update_stable_source'));
assert.ok(keys(en).includes('profile_update_stable_open'));

const stage = read('tools/stage-ios-release.mjs');
assert.match(stage, /io\.github\.lswlc33\.zeehocoui\.ios/);
assert.match(stage, /channel !== 'release'/);
assert.match(stage, /createHash\('sha256'\)/);
assert.match(stage, /const SOURCE_NAME = 'version2\.json'/);
assert.match(stage, /IOS_DOWNLOAD_BASE/);
assert.match(stage, /zhb\.xn--fiqz59cpva341l\.top\/app\//);
assert.match(stage, /\?sha256=/);
assert.match(stage, /buildVersion/);
assert.match(stage, /同号或更高版本/);
assert.match(stage, /writeAtomic/);
assert.doesNotMatch(stage, /git push|execSync|spawnSync\(\s*'git'/);
assert.doesNotMatch(stage, /version-ios\.json/);

const notes = read('ios-shell/release-notes-ios.txt').trim().split('\n');
assert.ok(notes.length >= 1 && notes.length <= 8, 'iOS release notes need 1-8 lines');
for (const line of notes) {
  assert.equal(line, line.trim());
  assert.ok([...line].length <= 40, 'iOS release note line too long: ' + line);
  assert.ok(line.endsWith('。'), 'iOS release note line must end with a period: ' + line);
}

const doc = read('docs/构建配置与验证/05-发布流程.md');
assert.match(doc, /version2\.json/);
assert.match(doc, /stage-ios-release\.mjs/);
assert.match(doc, /产物仓库/);

// Mock only HTTP: use the iOS retry loop, bounded reader, shared model and AltStore policy.
const { cachedJar, compileKotlinOffline } = await import("./coui-offline-kotlin-runner.mjs");
const mirrors = compileKotlinOffline({
  sources: [resolve(root, "app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/updates/StableReleasePolicy.kt")],
  mainClass: "MirrorsKt",
  extraClasspath: [
    ...["client-mock", "client-core", "events", "http", "io", "utils", "websockets", "serialization", "sse", "websocket-serialization"]
      .map(lib => cachedJar("io.ktor", "ktor-" + lib + "-jvm")),
    ...["serialization-json", "serialization-core", "io-core", "io-bytestring"].map(lib => cachedJar("org.jetbrains.kotlinx", "kotlinx-" + lib + "-jvm")),
    cachedJar("org.slf4j", "slf4j-api"),
  ],
  generated: { "Mirrors.kt": `
import io.github.lswlc33.zeehocoui.updates.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.*
${model.slice(model.indexOf("public enum class ProfileUpdatePhase"), model.indexOf("public class ProfileUpdateActions"))}
private class CiMetadata(val versionCode: Long)
private var latestStable: StableReleaseRecord? = null
private lateinit var client: HttpClient
private ${ios.match(/const val MAX_PAGE_BYTES = .+/)[0]}
${ios.slice(ios.indexOf("private suspend fun stableStatus"), ios.indexOf("override suspend fun checkUpdate"))}
${ios.slice(ios.indexOf("private suspend fun readPage"), ios.indexOf("private fun readMetadata"))}
fun main() = runBlocking {
    val urls = mutableListOf<String>()
    val valid = """{"apps":[{"bundleIdentifier":"\${StableReleasePolicy.PACKAGE_NAME}","version":"1.0","buildVersion":"7",
        "size":10,"downloadURL":"https://lswlc33.github.io/app/a.ipa?sha256=\${"a".repeat(64)}","localizedDescription":"test"}]}"""
    suspend fun checkSource(vararg bodies: String, build: Long = 6): ProfileUpdatePhase {
        urls.clear()
        client = HttpClient(MockEngine { request ->
            urls += request.url.toString()
            when (val source = bodies[urls.lastIndex]) {
                "cancel" -> throw CancellationException("cancel")
                "offline" -> throw java.io.IOException("offline")
                "http" -> respond(valid, HttpStatusCode.NotFound)
                else -> respond(source)
            }
        })
        try { return stableStatus(ProfileUpdateModel(), CiMetadata(build)).phase } finally { client.close() }
    }
    check(checkSource("offline", "{}", valid) == ProfileUpdatePhase.AVAILABLE)
    check(urls == StableReleasePolicy.MANIFESTS && latestStable?.versionCode == 7L)
    check(checkSource("http", "bad json", "{}") == ProfileUpdatePhase.FAILED && latestStable == null)
    check(checkSource("x".repeat(131073), valid, build = 7) == ProfileUpdatePhase.LATEST && urls.size == 2)
    check(runCatching { checkSource("cancel", valid) }.exceptionOrNull() is CancellationException && urls.size == 1)
}
` },
});
try { mirrors.run(); } finally { mirrors.dispose(); }
console.log('PASS ios-stable-update');
