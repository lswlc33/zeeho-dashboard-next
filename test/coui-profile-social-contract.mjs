// Compile the production read-only projection; no Gradle, requests or account/vehicle data.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = relative => fileURLToPath(new URL('../' + relative, import.meta.url));
const root = 'app-shell/composeApp/src/commonMain/';
const sheet = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileSocialSheet.kt'), 'utf8');
const dialogs = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/ui/CouiDialogs.kt'), 'utf8');
const host = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/ui/ProfileHost.kt'), 'utf8');
const repository = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/data/AppRepository.kt'), 'utf8');
const endpoints = readFileSync(source(root + 'kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureEndpoints.kt'), 'utf8');
assert.match(host, /onStatClick: \(\(String\) -> Unit\)\? = null/);
assert.match(host, /onStatClick = onStatClick \?:/);
assert.match(host, /overlays = \{[\s\S]*SharedProfileSocialSheet/);
assert.match(sheet, /profileSocialSheetMaxHeight\(windowHeight: Dp\): Dp = windowHeight \* 0\.75f/);
assert.match(sheet, /LocalWindowInfo\.current\.containerSize\.height/);
assert.match(sheet, /heightIn\(max = with\(LocalDensity\.current/);
assert.doesNotMatch(sheet, /heightIn\(min = (?:560|240)\.dp\)|heightFraction = if \(feed\) 0\.85f/);
assert.match(dialogs, /scrollContent: Boolean = true/);
assert.match(dialogs, /if \(scrollContent\) Modifier\.verticalScroll\(scroll\)/);
assert.match(sheet, /rows\.forEachIndexed/);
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
assert.doesNotMatch(pure, /import (?:android|java)\b|AppRepository|AppTransport|LaunchedEffect|HomeVehicleImageCache|suspend /);
assert.match(host, /activeRepository\.refreshProfileSocial\(kind, request\.page, request\.cursor\)/);
assert.match(repository, /public suspend fun refreshProfileSocial\(kind: String, page: Int = 1, cursor: String = ""\)/);
assert.match(repository, /requireCurrent\(frame\)[\s\S]*sequence != profileSocialSequences\.value\[kind\]/);
assert.match(repository, /appFeatureRequestSpec\(endpoint, params, null/);
assert.match(repository, /profileSocialResponsesAfterReply\(/);
for (const route of ['mine_article', 'mine_article_more', 'mine_fans', 'mine_follows']) {
  assert.ok(endpoints.includes('e("' + route + '"'), 'Missing production GET endpoint alias: ' + route);
}
for (const marker of ['/v1.0/social/cfmotoserversocial/community/mineArticleInfo',
  '/v1.0/social/cfmotoserversocial/community/mineArticlePageSize',
  '/v1.0/social/cfmotoserversocial/fans/list', '/v1.0/social/cfmotoserversocial/follows/list']) {
  assert.ok(endpoints.includes(marker), 'Missing verified native social route: ' + marker);
}
const uiPath = root + 'kotlin/io/github/lswlc33/zeehocoui/ui/';
const dates = readFileSync(source(uiPath + 'AndroidRideData.kt'), 'utf8');
const history = readFileSync(source(uiPath + 'AndroidRideHistoryData.kt'), 'utf8');
const calendar = [dates.slice(dates.indexOf('internal fun androidRideDate('), dates.indexOf('internal fun androidRideShiftMonth(')),
  dates.slice(dates.indexOf('internal fun androidRideShiftDay(')),
  history.slice(history.indexOf('internal fun androidRideEpochDay('), history.indexOf('/** The cloud trajectory'))].join('\n');
const runner = compileKotlinOffline({
  sources: [source(root + 'kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt'), source('test/CouiProfileSocialContract.kt')],
  generated: {
    'ProfileSocialProjection.kt': 'package io.github.lswlc33.zeehocoui.profile\nimport io.github.lswlc33.zeehocoui.data.AppReply\nimport io.github.lswlc33.zeehocoui.data.AppState\nimport io.github.lswlc33.zeehocoui.data.text\nimport io.github.lswlc33.zeehocoui.data.profileSignDays\nimport kotlinx.serialization.json.*\ninternal data class Dp(val value: Float) { operator fun times(scale: Float) = Dp(value * scale) }\ninternal const val PROFILE_SOCIAL_PAGE_SIZE = 20\ninternal fun profileSocialResponseKey(state: AppState, kind: String, page: Int): String = "profile:social:" + state.accountEpoch + ":" + state.vehicleEpoch + ":" + kind + ":" + page\n' + pure + '\n' + calendar,
  },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.CouiProfileSocialContractKt',
  prefix: 'coui-profile-social-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS social sheet: native GET routes, identity epochs, paging, statuses and bilingual labels');
