// Production UI-only preview projection with synthetic account fixtures; no Gradle or network.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const mapper = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfilePreviewMapper.kt';
const text = readFileSync(source(mapper), 'utf8');
assert.doesNotMatch(text, /import (?:android|java)\b|AppRepository|AppTransport|suspend |\.token\b|Clock|System\.|JsonObject/);
assert.match(text, /if \(!state\.accountsLoaded \|\| state\.accounts\.isNotEmpty\(\)\) return null/);
const android = readFileSync(source('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiFirstRunPreview.kt'), 'utf8');
for (const literal of ['put("score", 1280)', 'put("postsNum", 8)', 'put("followCount", 26)',
  'put("fansCount", 19)', 'put("green", 36.4)', 'put("rideMileage", 186.5)',
  'put("maxSpeed", 52)', 'put("ridingTimeUnitMinute", 426)', 'put("accelerationTimes", 24)',
  'put("brakesTimes", 32)', 'put("extremeSpeedNumber", 2)', 'put("typeName", "AE5i")',
  'put("value", "1.2.4")', 'put("activationDate", "2025-09-16")']) assert.ok(android.includes(literal), 'Android reference changed: ' + literal);
const runner = compileKotlinOffline({
  sources: [source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt'),
    source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileModels.kt'),
    source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSectionModels.kt'),
    source(mapper), source('test/CouiProfilePreviewContract.kt')],
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfilePreviewContractKt',
  prefix: 'coui-profile-preview-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS pure profile preview: original Android values, no accounts, VIN, requests or stores');
