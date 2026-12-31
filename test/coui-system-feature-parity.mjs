// Offline contracts only; no Gradle or device/visual acceptance.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const source = p => fileURLToPath(new URL('../' + p, import.meta.url));
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const page = readFileSync(source(ui + 'AndroidSystemFeaturePages.kt'), 'utf8');
const mapper = readFileSync(source(ui + 'AndroidSystemFeatureData.kt'), 'utf8');
assert.match(page, /public val androidSystemFeatureRoutes: Set<String> = setOf\("messages", "services"\)/);
assert.match(page, /public fun AndroidSystemFeaturePage\(\s*id: String,\s*state: AppState,\s*onBack: \(\) -> Unit,\s*modifier: Modifier = Modifier,/);
assert.doesNotMatch(page + mapper, /CapabilitiesPage|import android\.|AppTransport|rememberLauncher|openUrl|markAllRead\(|loadImage\(/);
assert.doesNotMatch(mapper, /AppRepository|LaunchedEffect|DisposableEffect|SideEffect|produceState/, 'Response mapping stays pure');
assert.match(page, /key\(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch\)/);
assert.match(page, /CouiBottomSheet\(show = show/);
const listStart = page.indexOf('LazyColumn(state = listState');
assert.ok(listStart >= 0);
const messageHeader = page.slice(page.indexOf('CouiBottomSheet(show = show'), listStart);
const listEnd = page.indexOf('val message = detail', listStart);
assert.ok(listEnd > listStart);
const messageList = page.slice(listStart, listEnd);
assert.match(messageHeader, /startAction = \{/);
assert.match(messageHeader, /endAction = \{/);
assert.doesNotMatch(messageHeader, /asp_message_unread_unknown|channel_unread_total|subtitle = when/);
assert.match(messageList, /itemsIndexed\(rows, key = \{ _, message ->/);
assert.match(messageList, /"message:id:" \+ message.id/);
assert.match(messageList, /"message:content:"/);
assert.match(messageList, /contentType = \{ _, _ -> "message" \}/);
assert.doesNotMatch(messageList, /rows.forEach|AndroidSystemCard|verticalScroll|CouiOverlayDialog|indexOf\(/);
for (const slot of ['header', 'empty', 'footer']) {
  assert.ok(messageList.includes('item(key = "messages_' + slot + '", contentType = "messages_' + slot + '")'));
}
assert.match(messageList, /LocalCardListPosition provides cardListPositionOf\(index, rows.size\)/);
assert.match(messageList, /if \(index == 0\) CardDefaults.CornerRadius else 0.dp/);
assert.match(messageList, /if \(index == rows.lastIndex\) CardDefaults.CornerRadius else 0.dp/);
assert.match(page, /layout.totalItemsCount == expectedItems/);
assert.match(page, /layout.visibleItemsInfo.lastOrNull\(\)\?\.key == "messages_footer" && !listState.canScrollForward/);
assert.match(page, /collect \{ bottom -> if \(bottom\) load\(false\) \}/);
assert.match(page, /"pageSize" to "20"/);
assert.match(page, /mutateSystemMessages\(repo, captured, kind, endpoint, messageId/);
assert.match(page, /msg_read_one/);
assert.doesNotMatch(page, /msg_del_one|msg_del_all|asp_cmi_delete|confirmClearAll|deleteTarget/);
assert.match(page, /msg_read_all/);
assert.doesNotMatch(page, /androidSystemAllUnread|msg_all_unread|systemMessageUnread/);
assert.match(page, /mutate\(\"msg_read_all\", dismissAfter = true\)/);
assert.match(page, /repository.confirmFeatureWrite/);
assert.ok(messageList.includes('detail = message'));
assert.ok(messageList.indexOf('detail = message') < messageList.indexOf('mutate("msg_read_one", message.id)'));
assert.ok(page.includes('close(sendReceipt = false)'));
assert.ok(page.includes('description = body') && page.includes('Text(body,'));
assert.ok(page.includes('image = bitmap?.let') && !page.includes('&& image != null'));
assert.ok(page.includes('VEHICLE(3), SYSTEM(1), INTERACT(2), DEAL(4)'));
assert.doesNotMatch(page, /messages_clear|asp_cmi_clear_all|ChatGapPanel|CHAT[(]/);
assert.match(page, /if \(!current\(\) \|\| generation != run\) return@launch/);
assert.match(page, /mark\(rows.mapNotNull \{ it.id.takeIf\(String::isNotBlank\) \}.toSet\(\)\)/);
assert.match(page, /onDispose \{ readJob\?\.cancel\(\) \}/);
assert.match(page, /AndroidSystemMessageGuideDialog|OverlayGuideDialog/);
assert.doesNotMatch(page, /message\.unread\s*=|unreadCount\s*=|isChat|confirmReadAll/);
const strings = locale => new Map([...readFileSync(source('app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_system_parity.xml'), 'utf8').matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)].map(m => [m[1],m[2]]));
const en = strings('values'), zh = strings('values-zh');
for (const [, name] of page.matchAll(/Res\.string\.(asp_\w+)/g)) { assert.ok(en.has(name), name); assert.ok(zh.has(name), name); }
const labels = ['asp_sv_vehicle','asp_sv_end_date','asp_sv_days_left','asp_sv_activate_date','asp_sv_raw_status','asp_sv_status_note'];
let offset = page.indexOf('private fun AndroidSystemServicesPage');
for (const label of labels) { const next = page.indexOf(label, offset + 1); assert.ok(next > offset, label); offset = next; }
const runner = compileKotlinOffline({sources: [source('app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppModels.kt'), source(ui + 'AndroidSystemFeatureData.kt'), source('test/CouiSystemFeatureDataContract.kt')], extraClasspath:[cachedJar('org.jetbrains.kotlinx','kotlinx-serialization-core-jvm'),cachedJar('org.jetbrains.kotlinx','kotlinx-serialization-json-jvm')], mainClass:'io.github.lswlc33.zeehocoui.ui.CouiSystemFeatureDataContractKt', prefix:'coui-system-features-'});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
console.log('PASS original Android messages/services UI contracts: identity-scoped reads, direct read-all and read-only details, disposal, HTTPS images independent of parking visibility, original service order and bilingual labels');
