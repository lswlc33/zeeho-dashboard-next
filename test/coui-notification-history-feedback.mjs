// Pure production-projection execution and source contract. No Gradle, Android, accounts, or vehicle I/O.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const repo = new URL('../', import.meta.url);
const read = path => readFileSync(new URL(path, repo), 'utf8').replace(/\r\n/g, '\n');
const page = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/NotificationHistoryPage.kt');
const system = read('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidSystemPage.kt');
const commonTest = read('app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/NotificationHistoryFeedbackTest.kt');
const english = read('app-shell/composeApp/src/commonMain/composeResources/values/strings_feedback_notification_history.xml');
const chinese = read('app-shell/composeApp/src/commonMain/composeResources/values-zh/strings_feedback_notification_history.xml');

function between(source, start, end) {
  const offset = source.indexOf(start);
  assert.ok(offset >= 0, 'Missing source start: ' + start);
  const finish = source.indexOf(end, offset + start.length);
  assert.ok(finish > offset, 'Missing source end: ' + end);
  return source.slice(offset, finish);
}

assert.match(page, /ChipTabRow\([\s\S]*?nh_history_filter_normal[\s\S]*?nh_history_filter_persistent[\s\S]*?selectedTabIndex/);
assert.match(page, /visible\.forEach \{ entry ->[\s\S]*?item\(key = "history_\$/);
assert.match(page, /rememberSaveable\(entry\.stableKey\)\s*\{\s*mutableStateOf\(false\)\s*\}/);
assert.match(page, /ExpandableGroupHeader\([\s\S]*?onExpandedChange = \{ expanded = it \}/);
assert.match(page, /ExpandableGroupContent\(expanded = expanded\)/);
assert.match(page, /SelectionContainer/);
assert.match(page, /Text\(field\.value,/);
assert.doesNotMatch(page, /maxLines\s*=|TextOverflow\.Ellipsis/);

const card = between(page, 'private fun NotificationHistoryCard(', '\n@Composable\nprivate fun notificationHistoryKindLabel');
const detailStart = card.indexOf('ExpandableGroupContent(');
assert.ok(detailStart > 0, 'Message card must have a separate expandable body');
const header = card.slice(0, detailStart);
const details = card.slice(detailStart);
assert.match(header, /ExpandableGroupHeader/);
assert.match(header, /entry\.title/);
assert.match(header, /nh_type/);
assert.match(header, /nh_time/);
assert.doesNotMatch(header, /updateCount|mergedCount|entry\.reason|notificationHistoryContentFields/);
assert.match(details, /nh_history_update_count/);
assert.match(details, /entry\.reason/);
assert.match(details, /notificationHistoryContentFields/);

for (const state of ['Loading', 'Error', 'Unknown', 'Empty', 'Content']) {
  assert.ok(page.includes('NotificationHistoryLoadState.' + state), 'Missing explicit state: ' + state);
}
assert.match(page, /projectNotificationHistory\(session\.loaded, session\.data\)/);
assert.match(page, /onRefresh = \{ session\.refresh\(\) \}/);
assert.doesNotMatch(page, /session\.run\s*\(|port\.(?:read|perform)\s*\(|markAsRead|markRead|clearHistory/);

const marker = 'internal enum class NotificationHistoryLoadState';
assert.equal(page.split(marker).length - 1, 1, 'Pure model extraction boundary must be unique');
const projection = page.slice(page.indexOf(marker));
assert.doesNotMatch(projection, /@Composable|stringResource|Dispatchers|LocalContext|session\.|port\./);
const cases = [
  'normalAndPersistentFiltersAreDisjointAndKeepUnknownKindsVisible',
  'loadingErrorUnknownEmptyAndContentRemainDistinct',
  'projectionRetainsStableIdentityLongBodyAndAdditionalFields',
  'missingIdentityAndDeliveryRemainExplicitlyUnknown',
  'legacyAndMissingContentStayDistinctAndDuplicateFieldsAreNotRepeated',
];
for (const contract of cases) assert.ok(commonTest.includes(contract), 'Missing commonTest case: ' + contract);

const names = xml => [...xml.matchAll(/<string name="([^"]+)"/g)].map(match => match[1]);
const enNames = names(english), zhNames = names(chinese);
assert.deepEqual(enNames, zhNames, 'English and Chinese resource keys must match in order');
assert.equal(new Set(enNames).size, enNames.length, 'Resource keys must be unique');
for (const name of [
  'nh_history_filter_normal', 'nh_history_filter_persistent', 'nh_history_error',
  'nh_history_unknown', 'nh_history_filtered_empty', 'nh_history_update_count',
  'nh_history_additional_note', 'nh_history_kind_ride', 'nh_history_kind_cast',
  'nh_history_kind_carlife', 'nh_history_kind_unknown',
]) assert.ok(enNames.includes(name), 'Missing bilingual resource: ' + name);

// Compile the actual pure production model, actual JSON helpers and the actual commonTest body.
// Only @Test annotations are removed for this offline entry point; test assertions stay unchanged.
const helpers = system.split('\n').filter(line => /^internal fun JsonObject\.system(?:Text|Flag|Long)\(/.test(line));
assert.equal(helpers.length, 3, 'Expected the three actual shared JSON projection helpers');
const standaloneTest = commonTest.replace(/^import kotlin\.test\.Test\n/m, '').replace(/^\s*@Test\n/gm, '\n');
const main = [
  'package io.github.lswlc33.zeehocoui.ui',
  'fun main() {',
  '    val tests = NotificationHistoryFeedbackTest()',
  ...cases.map(name => '    tests.' + name + '()'),
  '    println("PASS production notification projection: separate filters, loading/error/unknown/empty/content, stable event IDs, full long body, legacy and missing-content states")',
  '}',
].join('\n');
const runner = compileKotlinOffline({
  sources: [],
  generated: {
    'NotificationHistoryProjection.kt': ['package io.github.lswlc33.zeehocoui.ui', 'import kotlinx.serialization.json.*', ...helpers, projection].join('\n'),
    'NotificationHistoryFeedbackTest.kt': standaloneTest,
    'NotificationHistoryContractMain.kt': main,
  },
  extraClasspath: [
    cachedJar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm'),
  ],
  mainClass: 'io.github.lswlc33.zeehocoui.ui.NotificationHistoryContractMainKt',
  prefix: 'coui-notification-history-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS notification history source contract: accessible per-message disclosure, compact headers, untruncated details, read-only UI and matching bilingual keys');
