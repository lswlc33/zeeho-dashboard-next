// Source contracts for shared Android system UI. This is not device or visual acceptance.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const read = relative => readFile(path.join(root, relative), 'utf8');
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const resources = 'app-shell/composeApp/src/commonMain/composeResources/';
const names = ['AndroidSystemPage.kt', 'AndroidSystemUtilityPages.kt', 'AndroidSystemTaskCapturePages.kt', 'AndroidSystemWidgetPage.kt'];
const [core, utility, taskCapture, widget, en, zh, originalSystem] = await Promise.all([
  ...names.map(name => read(ui + name)),
  read(resources + 'values/strings_system_parity.xml'),
  read(resources + 'values-zh/strings_system_parity.xml'),
  read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiSystemPage.kt'),
]);
const source = [core, utility, taskCapture, widget].join('\n');
const strings = xml => {
  const result = new Map();
  for (const [, key, text] of xml.matchAll(/<string name="([^"]+)">([\s\S]*?)<\/string>/g)) {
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
const used = [...new Set([...source.matchAll(/Res\.string\.(asp_\w+)/g)].map(match => match[1]))];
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
assert.match(core, /if \(it\) confirmation = "background.set"/);
assert.match(core, /onClick = \{ confirmation = "root.request" \}/);
assert.match(core, /val action = confirmation; confirmation = ""\s+session.run\(action,/);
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
ordered(core.slice(core.indexOf('private fun AndroidBackgroundPage')), ['asp_cs_background_enabled', 'asp_cs_service_state', 'asp_cbg_protection', 'asp_cbg_root', 'asp_cs_runtime_details', 'asp_cbg_system']);
ordered(utility.slice(utility.indexOf('item("cache_overview")')), ['asp_cu_cache_total', 'asp_cu_temporary', 'asp_cu_battery_history', 'asp_cu_charge_history', 'asp_cu_charge_estimate', 'asp_cu_log_storage', 'asp_cu_webcache', 'asp_cu_battery_archives', 'asp_cu_protected', 'asp_cu_cache_clear_selected']);
ordered(utility.slice(utility.indexOf('private fun AndroidAutomationForm')), ['asp_cu_auto_global', 'asp_cu_auto_scope_title', 'asp_cu_auto_background_section', 'asp_cu_auto_accounts', 'asp_cu_save', 'asp_cu_auto_last']);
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
console.log('PASS shared Android system source contracts: 10 routes, identity-scoped host reads, explicit confirmations and original control order, ' + used.length + ' referenced bilingual strings (' + english.size + ' total)');
