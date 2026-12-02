// Offline display regression compiles complete production settings sources; UI formatters and eye feedback callbacks are extracted.
// No Gradle, downloads, real accounts, vehicles or network. --prepare emits a command using the same runner.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { vehicleSettingsProductionFixture } from './coui-vehicle-settings-access.mjs';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const sourceRoot = path.join(root, 'app-shell/webnext/src/main');
const kotlinRoot = path.join(sourceRoot, 'java/io/github/lswlc33/zeehowebnext');
const args = process.argv.slice(2);
let sourceDir = path.join(kotlinRoot, 'vehicle/settings');
let commandManifest;
for (let i = 0; i < args.length; i++) {
  if (args[i] === '--source-dir' || args[i] === '--production-dir') {
    sourceDir = path.resolve(args[++i] || '');
    assert.ok(args[i], 'Missing production source directory');
  } else if (args[i] === '--prepare') {
    commandManifest = args[++i];
    assert.ok(commandManifest, 'Provide a command manifest path');
  } else throw Error('Unknown argument: ' + args[i]);
}
const read = file => readFileSync(file, 'utf8').replace(/\r\n/g, '\n');
const page = read(path.join(sourceDir, 'ui/CouiVehicleSettingsPage.kt'));
const settings = read(path.join(kotlinRoot, 'CouiSettings.kt'));
const resolver = read(path.join(sourceDir, 'CouiVehicleSettingResolver.kt'));
const service = read(path.join(sourceDir, 'CouiVehicleSettingsService.kt'));
function between(start, end) {
  const from = page.indexOf(start);
  const to = page.indexOf(end, from);
  assert.ok(from >= 0 && to > from, 'Missing production UI formatter boundary: ' + start);
  return page.slice(from, to);
}
const formatting = between('private fun optionLabel(', '/** 胎压警戒区间');
const navigationFormatting = between('private fun vehicleEntryHint(', '/** 每个分组对应的图标');
const helper = (formatting + '\n' + navigationFormatting).replace(/^private /gm, 'internal ');
assert.match(page, /val pageModel = CouiVehicleSettingResolver\.resolvePage\(settingsContext, settingSnapshot\(\), settingText\)/);
assert.equal((page.match(/CouiVehicleSettingResolver\.resolvePage\(/g) || []).length, 1, 'Resolve one page model for counts and rendering');
assert.match(page, /val allByGroup = pageModel\.groups/);
assert.match(page, /var showUnavailable by rememberSaveable\(vehicleIdentity\) \{ mutableStateOf\(false\) \}/, 'Grey rows hidden by default');
assert.match(page, /showUnavailable = showUnavailable\)/, 'Toggle feeds the shared resolver context');
const eyeButton = between('            HomeSurfaceIconButton(onClick = {', '            CouiCommonTopBarActions');
const eyeClick = eyeButton.match(/HomeSurfaceIconButton\(onClick = \{([\s\S]*?)\n\s*\}, enabled = state\.vehicle != null\)/)?.[1];
assert.ok(eyeClick, 'Eye click stays disabled without a selected vehicle');
const toastLifetime = between('    var unavailableToast by remember(', '    fun isGroupExpanded(');
assert.match(toastLifetime, /remember\(vehicleIdentity\)/, 'Toast belongs to the current account and vehicle');
assert.match(toastLifetime, /DisposableEffect\(vehicleIdentity\)/, 'Identity change or page disposal cancels feedback');
const eyeCleanup = toastLifetime.match(/onDispose \{([\s\S]*?)\n        \}/)?.[1];
assert.ok(eyeCleanup, 'Toast has disposal cleanup');
assert.doesNotMatch(eyeButton, /material\s*=|backgroundColor\s*=|minWidth\s*=|minHeight\s*=|Modifier\.size/, 'Eye uses the shared top-bar button defaults');
assert.doesNotMatch(eyeClick, /status\s*=|reload\+\+|snackbar|repository\.|scope\.launch/, 'Visibility feedback does not change business status or send vehicle requests');
assert.doesNotMatch(eyeCleanup, /makeText|\.show\(/, 'Page disposal never replays feedback');
assert.equal((page.match(/Toast\.makeText\(/g) || []).length, 1, 'Only an explicit eye click creates native feedback');
assert.match(page, /if \(showUnavailable\) COUIIcons\.Hide else COUIIcons\.Show/);
assert.match(page, /R\.string\.csd_hide_unavailable else R\.string\.csd_show_unavailable/, 'Eye has localized accessible action labels');
assert.match(page, /val orderedGroups = allByGroup\.keys\.toList\(\)/);
assert.equal((page.match(/for \(group in orderedGroups\)/g) || []).length, 1, 'Rendering consumes the resolved group order');
assert.match(page, /val list = allByGroup\[group\]\.orEmpty\(\)/);
assert.match(page, /count = if \(loading \|\| values == null\) null else list\.size/, 'Counts use exactly the rendered rows');
assert.match(page, /list\.forEach \{ row -> item\(key = row\.definition\.id\)/);
assert.equal((settings.match(/CouiSettingDisplayPolicy\.featureEntries/g) || []).length, 2, 'Settings and search must share order');
assert.equal((settings.match(/summary = settingFeatureSummary\(feature\)/g) || []).length, 2, 'Settings and search must share copy');
assert.doesNotMatch(formatting, /R\.string\.cv_(?:command_id|readonly_channel)/, 'No command/implementation descriptors');
assert.doesNotMatch(resolver, /cvp_power_gear|cvp_button_unknown/, 'No protocol gear or button codes in option labels');
assert.match(service, /sideChanges\.joinToString\([^\n]+settingFieldTitle\(it\)/, 'Side changes must use human feature names');
assert.match(page, /CouiVehicleSettingActions\.confirmationFields\(it\.setting\)/, 'Confirmation uses production human feature names');
assert.match(page, /valueText = if \(power\)[\s\S]*?settingValueLabel\(spec, it, context\)[\s\S]*?else "\$\{draft\.roundToInt\(\)\}%"/, 'Power sliders show localized watts while percent sliders keep their unit');
assert.doesNotMatch(page, /summary = stringResource\(R\.string\.cvp_speed_outside, current\)/);

function stringsIn(file) {
  const result = new Map();
  for (const item of read(file).matchAll(/<string\b[^>]*name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
    assert.ok(!result.has(item[1]), 'Duplicate key: ' + item[1]);
    result.set(item[1], item[2].replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"')
      .replace(/&apos;/g, "'").replace(/&amp;/g, '&').replace(/\\n/g, '\n').replace(/\\'/g, "'").replace(/\\"/g, '"'));
  }
  return result;
}
const resources = new Map();
for (const file of readdirSync(path.join(sourceRoot, 'res/values')).filter(it => it.endsWith('.xml'))) {
  for (const [key, value] of stringsIn(path.join(sourceRoot, 'res/values', file))) {
    assert.ok(!resources.has(key), 'Duplicate default resource: ' + key);
    resources.set(key, value);
  }
}
const localized = ['values', 'values-en'].map(folder => stringsIn(path.join(sourceRoot, 'res', folder, 'strings_coui_setting_display.xml')));
const reviewedCopy = ['values', 'values-en'].map(folder => stringsIn(path.join(sourceRoot, 'res', folder, 'strings_coui_vehicle_settings_copy.xml')));
assert.deepEqual([...reviewedCopy[0].keys()].sort(), [...reviewedCopy[1].keys()].sort(), 'Scoped summary bilingual key sets match');
assert.match(page, /summary = vehicleEntryHint\(definition\.id\)\?\.let \{ stringResource\(it\) \}/, 'Removed navigation summaries must not leave empty text slots');
assert.match(navigationFormatting, /else -> null/, 'CarLife and unlisted entries must not reuse the widgets hint');
assert.match(page, /private val vehicleEntryBetaIds = setOf\("action-carlife", "action-cast", "action-wallpaper", "action-firmware"\)/, 'Beta tag covers the four verified entries');
assert.deepEqual([...localized[0].keys()].sort(), [...localized[1].keys()].sort(), 'Chinese and English keys must match');
for (const [key, value] of localized[0]) {
  const placeholders = text => (text.match(/%\d+\$[.\d]*[sdf]/g) || []).sort();
  assert.deepEqual(placeholders(value), placeholders(localized[1].get(key)), 'Localized formats: ' + key);
  for (const language of localized) assert.doesNotMatch(language.get(key), /\bcommond\b|\bset_property\b|\bv2\b/, 'No implementation copy: ' + key);
}
// Execute the production callback and disposal body. Android Toast is a recording boundary only.
const eyeFeedbackContract = `package io.github.lswlc33.zeehowebnext.feedback
import android.widget.Toast
import io.github.lswlc33.zeehowebnext.*
fun main(args: Array<String>) {
    DisplayResources.language = args.singleOrNull() ?: "values"
    val context = android.content.Context()
    var showUnavailable = false
    var unavailableToast: Toast? = null
    val click: () -> Unit = {
${eyeClick}
    }
    val dispose: () -> Unit = {
${eyeCleanup}
    }
    check(Toast.created.isEmpty()) { "Entering the page must not show a Toast" }
    click()
    val first = Toast.created.single()
    check(showUnavailable && first.text == context.getString(R.string.csd_unavailable_shown))
    check(first.duration == Toast.LENGTH_SHORT && first.shown && first.cancels == 0)
    click()
    val second = Toast.created.last()
    check(!showUnavailable && second.text == context.getString(R.string.csd_unavailable_hidden))
    check(second.duration == Toast.LENGTH_SHORT && second.shown && first.cancels == 1)
    check(Toast.events == listOf("show", "cancel", "show")) { "Cancel stale feedback before showing the new state" }
    repeat(8) {
        val previous = Toast.created.last()
        click()
        check(previous.cancels == 1)
        val expected = if (showUnavailable) R.string.csd_unavailable_shown else R.string.csd_unavailable_hidden
        check(Toast.created.last().text == context.getString(expected))
    }
    val latest = Toast.created.last()
    val count = Toast.created.size
    dispose()
    check(latest.cancels == 1 && unavailableToast == null)
    showUnavailable = true // Restoring display state alone must remain silent.
    dispose()
    check(showUnavailable && latest.cancels == 1 && Toast.created.size == count)
    println("PASS native eye feedback: rapid clicks, latest state, short duration, disposal and silent restore")
    io.github.lswlc33.zeehowebnext.main(args)
}
`;
const toastBoundary = `package android.widget
class Toast private constructor(val text: String, val duration: Int) {
    var shown = false
    var cancels = 0
    fun show() { shown = true; events += "show" }
    fun cancel() { cancels++; events += "cancel" }
    companion object {
        const val LENGTH_SHORT = 0
        val created = mutableListOf<Toast>()
        val events = mutableListOf<String>()
        fun makeText(context: android.content.Context, id: Int, duration: Int): Toast =
            Toast(context.getString(id), duration).also { created += it }
    }
}
`;
const contractPath = path.join(root, 'test/CouiSettingDisplayPolicyContract.kt');
const production = vehicleSettingsProductionFixture({ sourceDir, extraResourceTexts: [helper, read(contractPath), eyeFeedbackContract] });
const resourceIds = [...new Set([...production.sources.map(read), helper, read(contractPath), eyeFeedbackContract]
  .flatMap(text => [...text.matchAll(/R\.string\.(\w+)/g)].map(match => match[1])))].sort();
for (const key of resourceIds) assert.ok(resources.has(key), 'Missing resource: ' + key);
const kotlinString = value => JSON.stringify(value).replace(/\$/g, '\\$');
const english = new Map(resources);
for (const file of readdirSync(path.join(sourceRoot, 'res/values-en')).filter(it => it.endsWith('.xml'))) {
  for (const [key, value] of stringsIn(path.join(sourceRoot, 'res/values-en', file))) english.set(key, value);
}
const reviewedNames = {
  cv_sound: ['音效设置', 'Sound settings'],
  cv_shortcut: ['快捷按钮', 'Shortcut buttons'],
  cv_tool_firmware: ['固件更新', 'Firmware updates'],
  cvp_button_test: ['自定义单键测试', 'Custom button test'],
};
for (const [key, [zh, en]] of Object.entries(reviewedNames)) {
  assert.equal(resources.get(key), zh, 'Reviewed Chinese display name: ' + key);
  assert.equal(english.get(key), en, 'Reviewed English display name: ' + key);
}
const stringMap = values => resourceIds.map(key => 'R.string.' + key + ' to ' + kotlinString(values.get(key))).join(',\n');

if (commandManifest) {
  // Preserve the command-manifest interface without maintaining a second Kotlin compiler implementation.
  const temp = mkdtempSync(path.join(tmpdir(), 'coui-setting-display-manifest-'));
  const commands = [{ command: process.execPath, args: [fileURLToPath(import.meta.url), '--source-dir', sourceDir] }];
  writeFileSync(commandManifest, JSON.stringify({ temp, commands }, null, 2));
  console.log('PASS 页面接线、双语资源与实现细节清理契约');
  console.log('Prepared offline display contract command:', commandManifest);
} else {
  const compiled = compileKotlinOffline({ ...production,
    sources: [...production.sources, contractPath],
    generated: { ...production.generated,
      'EyeToggleFeedbackContract.kt': eyeFeedbackContract, 'Toast.kt': toastBoundary,
      'ProductionDisplayHelpers.kt': 'package io.github.lswlc33.zeehowebnext\n\n' + helper,
      'Context.kt': 'package android.content\nclass Context {\n' +
        '  fun getString(id: Int, vararg args: Any): String = java.lang.String.format(java.util.Locale.ROOT, io.github.lswlc33.zeehowebnext.DisplayResources.strings.getValue(id), *args)\n}\n',
      'DisplayResources.kt': 'package io.github.lswlc33.zeehowebnext\ninternal object DisplayResources {\n' +
        'var language = "values"\nprivate val defaults = mapOf(\n' + stringMap(resources) + '\n)\n' +
        'private val english = mapOf(\n' + stringMap(english) + '\n)\n' +
        'val strings: Map<Int, String> get() = when (language) { "values" -> defaults; "values-en" -> english; else -> error("Unknown display locale: " + language) }\n}\n',
    },
    mainClass: 'io.github.lswlc33.zeehowebnext.feedback.EyeToggleFeedbackContractKt', prefix: 'coui-setting-display-',
  });
  try {
    for (const language of ['values', 'values-en']) {
      console.log('Display formatter locale:', language);
      process.stdout.write(compiled.run([language]));
    }
    console.log('PASS 页面接线、双语资源与实现细节清理契约');
  } finally { compiled.dispose(); }
}
