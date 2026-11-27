// Static checks only: never invokes Gradle, adb or Android APIs.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
const here = dirname(fileURLToPath(import.meta.url));
const repo = resolve(here, '../..');
const main = resolve(repo, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const read = path => readFileSync(path, 'utf8');
const fixture = read(resolve(here, 'debug/java/io/github/lswlc33/zeehowebnext/ExternalDeviceUiFixtures.kt'));
const activity = read(resolve(here, 'debug/java/io/github/lswlc33/zeehowebnext/ExternalDeviceUiProbeActivity.kt'));
const runner = read(resolve(here, 'androidTest/java/io/github/lswlc33/zeehowebnext/ExternalDeviceUiInstrumentation.kt'));
const init = read(resolve(repo, 'test/coui-external-ui.init.gradle'));
const manifest = read(resolve(here, 'debug/AndroidManifest.xml'));
const page = read(resolve(main, 'CouiExternalDevicesPage.kt')).replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/[^\n]*/g, '');
const checks = [];
const check = (name, block) => { block(); checks.push(name); };
check('opt_in_isolated_source_sets', () => {
  assert.ok(init.includes("applicationIdSuffix = '.externalprobe'"));
  assert.ok(init.includes("testApplicationId = 'io.github.lswlc33.zeehocoui.externalprobe.test'"));
  assert.ok(init.includes("testInstrumentationRunner = 'io.github.lswlc33.zeehowebnext.ExternalDeviceUiInstrumentation'"));
  assert.ok(init.includes("['debug', 'androidTest', 'androidTestDebug']"));
  assert.ok(init.includes('java.setSrcDirs')); assert.ok(init.includes('kotlin.setSrcDirs'));
  assert.doesNotMatch(read(resolve(repo, 'app-shell/webnext/build.gradle.kts')), /external-device-ui|ExternalDeviceUi|coui-external-ui/);
});
check('guarded_absent_vin_controller_and_coui_theme', () => {
  for (const text of ['BuildConfig.DEBUG && packageName.endsWith(".externalprobe")',
    'ExternalDeviceController(this@ExternalDeviceUiProbeActivity, null) { false }', 'rememberCouiThemeController(',
    'COUITheme(controller = theme)', 'LocalDensity provides Density(density.density, probeFont)']) assert.ok(activity.includes(text), text);
});
check('isolated_application_no_ble_or_location_capability', () => {
  assert.ok(manifest.includes('android:name="android.app.Application" tools:replace="android:name"'));
  for (const name of ['BLUETOOTH', 'BLUETOOTH_ADMIN', 'BLUETOOTH_SCAN', 'BLUETOOTH_CONNECT', 'ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION']) {
    assert.ok(manifest.includes('android.permission.' + name + '" tools:node="remove"'));
  }
  assert.ok(fixture.includes('missingPermissions(context).isNotEmpty()'));
  assert.ok(fixture.includes('all.isEmpty()'));
});
check('synthetic_fixture_never_foreground_or_connection', () => {
  const injection = fixture.slice(fixture.indexOf('fun injectList('), fixture.indexOf('fun assertNoRadio('));
  assert.ok(injection.includes('check(!field("foreground").getBoolean(controller))'));
  assert.ok(injection.includes('synthetic://external-ui/one'));
  assert.doesNotMatch(activity + fixture + runner, /\.connectGatt\s*\(|\.connect\s*\(|\.requestPermissions\s*\(|grantRuntimePermission|revokeRuntimePermission|executeShellCommand/);
  assert.ok(activity.includes('ExternalDeviceUiFixtures.injectList(controller, context)'));
});
check('matching_code_not_saved_state', () => {
  assert.match(page, /var secret by remember\(controller\)\s*\{\s*mutableStateOf\(""\)\s*\}/);
  assert.doesNotMatch(page, /rememberSaveable|SavedStateHandle|savedStateRegistry|onSaveInstanceState/);
  assert.match(page, /fun dismissConnect\(\)\s*\{[^}]*secret = ""/);
});
check('controller_expiry_disconnect_and_close_contracts', () => {
  for (const marker of ['selective_expiry_keeps_fresh_delta_temperature_and_marks_stale',
    'disconnect_clears_all_six_metrics_timestamps_and_stale', 'expiry_after_disconnect_does_not_restore_stale',
    'manual_disconnect_refresh_foreground_no_reconnect_without_permissions', 'close_is_idempotent']) assert.ok(fixture.includes(marker));
  assert.ok(fixture.includes('times[3] = now')); assert.ok(fixture.includes('times[4] = now'));
});
check('six_labels_two_theme_large_font_matrix_and_back', () => {
  assert.ok(runner.includes('light:1.0,dark:1.3'));
  for (const label of ['voltage', 'current', 'power', 'delta', 'temperature', 'charge_state']) assert.ok(runner.includes('R.string.cext_' + label));
  for (const text of ['sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)', 'pageBackCalls.get() == 0',
    'getExternalFilesDir(null)', '"external-ui/"', 'put("actualRoute", activity.actualRoute)',
    '"routes.jsonl"', '"result.json"']) assert.ok(runner.includes(text), text);
});
check('fixture_resource_keys_bilingual', () => {
  const keys = locale => [...read(resolve(here, 'debug/res/' + locale + '/strings.xml')).matchAll(/<string name="([^"]+)"/g)].map(x => x[1]).sort();
  assert.deepEqual(keys('values'), keys('values-zh'));
});
const files = [];
const walk = folder => { for (const ent of readdirSync(folder, { withFileTypes: true })) {
  const path = resolve(folder, ent.name); if (ent.isDirectory()) walk(path); else files.push(relative(repo, path).replaceAll('\\', '/'));
}};
walk(here);
check('new_files_have_no_trailing_whitespace', () => {
  for (const path of [...files, 'test/coui-external-ui.init.gradle']) {
    const lines = read(resolve(repo, path)).split(/\r?\n/);
    lines.forEach((line, index) => assert.ok(!/[ \t]+$/.test(line), path + ':' + (index + 1)));
  }
});
console.log(JSON.stringify({ passed: true, kind: 'static-only', checks, files }, null, 2));
