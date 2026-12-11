// Source contracts for shared Android system UI. This is not device or visual acceptance.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8');
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const resources = 'app-shell/composeApp/src/commonMain/composeResources/';
const names = ['AndroidSystemPage.kt', 'AndroidSystemUtilityPages.kt', 'AndroidSystemTaskCapturePages.kt', 'AndroidSystemWidgetPage.kt',
  'BackgroundProtectionPage.kt', 'AutomationSettingsPage.kt', 'AutomationSettingsModel.kt', 'NotificationHistoryPage.kt'];
const resourceFiles = ['strings_system_parity.xml', 'strings_background_feedback.xml', 'strings_automation_feedback.xml', 'strings_notification_feedback.xml', 'strings_feedback_notification_history.xml'];
const locale = async language => (await Promise.all(resourceFiles.map(name => read(resources + language + '/' + name)))).join('\n');
const [core, utility, taskCapture, widget, background, automation, automationModel, notificationHistory, en, zh, originalSystem] = await Promise.all([
  ...names.map(name => read(ui + name)),
  locale('values'),
  locale('values-zh'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSystemPage.kt'),
]);
const source = [core, utility, taskCapture, widget, background, automation, notificationHistory].join('\n');
const strings = xml => {
  const result = new Map();
  for (const [, key, text] of xml.matchAll(/<string name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
    assert.ok(!result.has(key), 'Duplicate resource: ' + key);
    assert.ok(text.trim(), 'Empty resource: ' + key);
    result.set(key, text);
  }
  return result;
};
const english = strings(en), chinese = strings(zh);
assert.deepEqual([...english.keys()].sort(), [...chinese.keys()].sort(), 'Bilingual keys differ');
const format = text => [...text.matchAll(/%\d+\$[sdif]/g)].map(match => match[0]).sort();
for (const [key, text] of english) assert.deepEqual(format(text), format(chinese.get(key)), 'Format placeholders differ: ' + key);
const used = [...new Set([...source.matchAll(/Res\.string\.((?:asp_|bg_feedback_|automation_|nh_)\w+)/g)].map(match => match[1]))];
for (const key of used) assert.ok(english.has(key), 'Missing bilingual resource: ' + key);
assert.ok(english.size >= 280, 'Expected the full system control text catalogue');
const routes = ['background', 'notifications', 'notification_history', 'widgets', 'logs', 'cache', 'automation', 'recovery', 'tasks', 'capture'];
const declaration = core.match(/public val androidSystemRoutes: Set<String> = setOf\(([\s\S]*?)\n\)/)?.[1];
assert.ok(declaration, 'Public system route registration is missing');
assert.deepEqual([...declaration.matchAll(/"([^"]+)"/g)].map(match => match[1]), routes);
assert.match(core, /public fun AndroidSystemPage\(\s*route: String,\s*state: AppState,\s*onBack: \(\) -> Unit,\s*onOpen: \(String\) -> Unit,\s*modifier: Modifier = Modifier[,)]/);
assert.match(core, /require\(route in androidSystemRoutes\)/);
assert.doesNotMatch(source, /CapabilitiesPage|SystemSurfacesPage|import android\.|LocalContext|rememberLauncherForActivityResult|NativeStore\.|Poller\.|MonitorService\.|RootSupervisor\.|AlarmScheduler\./);
assert.match(core, /LocalSystemHostPort.current/);
assert.match(core, /key\(state.currentAccountId, state.accountEpoch, state.selectedVin, state.vehicleEpoch\)/);
assert.match(core, /if \(current\(\) && generation == readGeneration\)/);
assert.match(core, /currentCoroutineContext\(\).ensureActive\(\)/);
assert.match(core, /if \(busy \|\| !current\(\)\) return/);
assert.match(core, /port.perform\(action, identity, args\)/);
// Cached host reads are allowed on entry; enabling background/root and destructive actions remain explicit.
assert.match(core, /route == "background" -> BackgroundProtectionPage\(state, onBack, onOpen, modifier\)/);
assert.match(core, /route == "notification_history" -> AndroidNotificationHistoryPage\(state, onBack, modifier\)/);
assert.match(utility, /if \(route == "automation"\) \{\s*AutomationSettingsPage\(state, onBack, onOpen, modifier\)\s*return/);
assert.match(background, /if \(it\) confirmation = "background.set"/);
assert.match(background, /if \(it\) confirmation = "overlay.set"/);
assert.match(background, /\{ confirmation = "root.request" \}/);
assert.match(background, /show = confirmation.isNotEmpty\(\)/);
assert.match(background, /val action = confirmation\s+confirmation = ""\s+if \(action.isNotEmpty\(\) && ready\) session.run\(action,/);
assert.match(background, /SystemHostIdentity.capture\(state\)/);
assert.match(background, /LaunchedEffect\(session, focused\)/);
const backgroundLoop = background.slice(background.indexOf("LaunchedEffect(session, focused)"), background.indexOf("    val data = session.data"));
assert.match(backgroundLoop, /if \(!focused\) return@LaunchedEffect/);
assert.match(backgroundLoop, /session.load\(\)/);
assert.doesNotMatch(backgroundLoop, /session.run\(|port.perform\(/, "Focus polling reads facts without requesting permissions or starting services");
assert.match(core, /port.perform\(action, identity, args\)[\s\S]*?currentCoroutineContext\(\).ensureActive\(\)[\s\S]*?if \(current\(\)\)[\s\S]*?load\(\)/, "Actions still perform identity-guarded readback");
assert.match(utility, /show = confirmation.isNotEmpty\(\)/);
assert.match(utility, /confirmation = "cache.clear"/);
assert.match(utility, /confirmation = "logs.clear"/);
const originalChannels = originalSystem.match(/private val couiNotifyGroups = linkedMapOf\(([\s\S]*?)\n\)/)?.[1];
assert.ok(originalChannels);
assert.deepEqual([...core.matchAll(/AndroidNotificationGroup\("([^"]+)"/g)].map(match => match[1]),
  [...originalChannels.matchAll(/"([^"]+)" to R\.string/g)].map(match => match[1]), 'Notification group order differs from Android');
const ordered = (text, labels) => {
  let offset = -1;
  for (const label of labels) {
    const next = text.indexOf(label, offset + 1);
    assert.ok(next > offset, 'Missing or reordered control: ' + label);
    offset = next;
  }
};
ordered(background, ['item("background_current")', 'item("background_daily")', 'item("background_system")', 'item("background_advanced")']);
for (const fact of ['facts.rootGranted', 'facts.supervisorConnected', 'facts.rootWatching', 'facts.heartbeat', 'facts.scheduled']) assert.ok(background.includes(fact), 'Keep distinct protection evidence: ' + fact);
ordered(utility.slice(utility.indexOf('item("cache_overview")')), ['asp_cu_cache_total', 'asp_cu_temporary', 'asp_cu_battery_history', 'asp_cu_charge_history', 'asp_cu_charge_estimate', 'asp_cu_log_storage', 'asp_cu_webcache', 'asp_cu_battery_archives', 'asp_cu_protected', 'asp_cu_cache_clear_selected']);
ordered(automation, ['item("automation_state")', 'item("automation_background")', 'item("automation_account_picker")', 'item("automation_schedule")', 'item("automation_account_tasks")', 'item("automation_account_parameters")', 'item("automation_save")', 'item("automation_history")']);
assert.match(automation, /identity.matches\(latestState\) && \(port.repository\?\.state\?\.value\?\.let\(identity::matches\) != false\)/);
assert.match(automation, /onClick = \{ confirmation = "save" \}/);
assert.match(automation, /"save" -> scope.launch \{ model.save\(\); reportOutcome\(\) \}/);
assert.match(automation, /DisposableEffect\(model\) \{ onDispose \{ model.dispose\(\) \} \}/);
assert.match(automation, /if \(model.dirty \|\| model.pendingReadback != null\)/);
assert.match(automationModel, /active && isCurrent\(\) && !busy && dirty && issue == null && pendingReadback == null/);
assert.match(automationModel, /if \(!canSave\) return/);
assert.match(automationModel, /pendingReadback = submitted[\s\S]*?port.perform\("automation.save", identity, submitted\)[\s\S]*?verify\(submitted\)/);
assert.match(automationModel, /automationSettingsIssue\(actual, accountIds\) == null && automationEditableSettings\(actual\) == automationEditableSettings\(submitted\)/);
assert.match(automationModel, /outcome = AutomationSettingsOutcome.ReadbackMismatch/);
assert.equal((automationModel.match(/port.perform\(/g) || []).length, 1, 'Only explicit save may write');
assert.doesNotMatch(automationModel.slice(0, automationModel.indexOf('suspend fun save()')), /port.perform\(/, 'Entry, edits, selection and disposal never persist a draft');
assert.doesNotMatch(automationModel.slice(automationModel.indexOf('suspend fun retryReadback()')), /port.perform\(/, 'Readback retry never repeats an unconfirmed write');
assert.match(notificationHistory, /rememberAndroidSystemSession\("notification_history", state, feedback.snackbar\)/);
assert.match(notificationHistory, /onRefresh = \{ session.refresh\(\) \}/);
assert.match(notificationHistory, /item\(key = "history_\$\{entry.stableKey\}"\)/);
assert.match(notificationHistory, /notificationHistoryStableKey\(row.systemText\("eventId"\), index\)/);
assert.match(notificationHistory, /SelectionContainer \{/);
for (const field of ['title', 'text', 'bigTitle', 'bigText', 'summary', 'subText']) assert.ok(notificationHistory.includes('row.systemText("' + field + '")'), 'Full notification field: ' + field);
assert.match(notificationHistory, /when \(\(row\["ok"\] as\? JsonPrimitive\)\?\.booleanOrNull\)/);
assert.match(notificationHistory, /null -> NotificationHistoryDeliveryState.Unknown/);
assert.match(notificationHistory, /row.systemFlag\("legacyContentMissing"\)/);
assert.doesNotMatch(notificationHistory, /maxLines\s*=|TextOverflow.Ellipsis|session.run\(|port.perform\(/, 'History preserves wrapping content and is read-only');
ordered(taskCapture.slice(taskCapture.indexOf('internal fun AndroidSystemTasksPage')), ['asp_cat_task_sign_status', 'asp_cat_task_blind_title', 'asp_cat_task_list', 'asp_cat_task_log_title']);
ordered(taskCapture.slice(taskCapture.indexOf('internal fun AndroidSystemCapturePage')), ['asp_ccap_intro', 'asp_ccap_step1_title', 'asp_ccap_step2_title', 'asp_ccap_step3_title', 'asp_ccap_step4_title', 'asp_ccap_how_title', 'asp_ccap_diag_view']);
ordered(widget.slice(widget.indexOf('item("widget_target")')), ['asp_cws_target', 'asp_cws_preview_size', 'asp_cws_preview', 'asp_cws_appearance', 'asp_cs_widget_vehicle', 'asp_cws_stats', 'asp_cws_wallpaper', 'asp_cws_reset_global', 'asp_cws_add']);
assert.match(widget, /asp_widget_preview_unavailable/);
assert.match(taskCapture, /asp_capture_local_input/);
assert.match(utility, /CouiBottomSheet\(show = open != null/);
assert.match(widget, /session.port.read\("widget_preview", session.identity/);
assert.match(widget, /if \(image != null\) Image\(bitmap = image/);
assert.match(widget, /show = reset/);
assert.match(widget, /session.run\("widget.reset", systemArgs\("id" to JsonPrimitive\(id\)\)\)/);
console.log('PASS shared Android system source contracts: 10 routes, identity-scoped host reads, explicit confirmations, split background/automation/history pages, draft/readback invariants and control order, ' + used.length + ' referenced bilingual strings (' + english.size + ' total)');
