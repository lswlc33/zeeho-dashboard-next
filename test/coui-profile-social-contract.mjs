// Compile the production read-only projection; no Gradle, requests or account/vehicle data.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const root = 'app-shell/composeApp/src/commonMain/';
const sheet = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSocialSheet.kt'), 'utf8');
const host = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt'), 'utf8');
assert.doesNotMatch(sheet, /import (?:android|java)\b|AppRepository|AppTransport|LaunchedEffect|HomeVehicleImageCache|suspend /);
assert.match(host, /onStatClick: \(\(String\) -> Unit\)\? = null/);
assert.match(host, /onStatClick = onStatClick \?:/);
assert.match(host, /overlays = \{[\s\S]*SharedProfileSocialSheet/);
assert.match(host, /remember\(state.currentAccountId, state.selectedVin, state.selectedVehicleAccountId,[\s\S]*state.accountEpoch, state.vehicleEpoch\)/);
assert.match(sheet, /heightIn\(min = 560.dp\)/);
assert.match(sheet, /heightIn\(min = 240.dp\)/);
assert.match(sheet, /heightFraction = if \(feed\) 0.85f else null/);
assert.match(sheet, /scrollContent = !feed/);
assert.match(sheet, /onDismissFinished = onDismiss/);
const localeStrings = locale => [...readFileSync(source(root + 'composeResources/' + locale + '/strings_profile_social.xml'), 'utf8')
  .matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)];
const english = localeStrings('values'), chinese = localeStrings('values-zh');
assert.deepEqual(english.map(x => x[1]), chinese.map(x => x[1]), 'same bilingual resources');
for (let i = 0; i < english.length; i++) {
  assert.deepEqual(english[i][2].match(/%\d+\$[ds]/g), chinese[i][2].match(/%\d+\$[ds]/g));
}
for (const match of sheet.matchAll(/Res.string.(profile_social_\w+)/g)) assert.ok(english.some(x => x[1] === match[1]), match[1]);
const pure = sheet.slice(sheet.indexOf('// Pure social projection.'), sheet.indexOf('// Shared UI:'));
const runner = compileKotlinOffline({
  sources: [source(root + 'kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt'), source('test/CouiProfileSocialContract.kt')],
  generated: {
    'ProfileSocialProjection.kt': 'package io.github.lswlc33.zeehocoui.profile\nimport io.github.lswlc33.zeehocoui.data.AppState\nimport io.github.lswlc33.zeehocoui.data.text\nimport kotlinx.serialization.json.*\n' + pure,
  },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileSocialContractKt',
  prefix: 'coui-profile-social-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS social sheet: local host routing, Android dimensions, bilingual labels and no requesting APIs');
