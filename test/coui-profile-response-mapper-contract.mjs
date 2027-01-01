// Production pure mapper with real kotlinx.serialization JSON and synthetic account fixtures.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const mapper = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileResponseMapper.kt';
const text = readFileSync(source(mapper), 'utf8');
assert.doesNotMatch(text, /import (?:android|java)|AppRepository|AppTransport|suspend |\.token\b|\.accountEpoch\b|\.vehicleEpoch\b/);
assert.ok(text.includes('public fun profileModelFromResponses('));
assert.ok(text.includes('credentialPresent: Boolean = false'));
assert.ok(text.includes('credentialPresentLabel: String = ""'));
const runner = compileKotlinOffline({
  sources: [source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt'),
    source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileModels.kt'),
    source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSectionModels.kt'),
    source(mapper.replace('ProfileResponseMapper.kt', 'ProfileBadgeCatalog.kt')),
    source(mapper), source('test/CouiProfileResponseMapperContract.kt')],
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileResponseMapperContractKt',
  prefix: 'coui-profile-response-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS pure profile mapper: no Android/JVM APIs, requests, credentials or epochs');
