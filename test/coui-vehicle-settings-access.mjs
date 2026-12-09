// Offline regression compiles complete production settings sources; no function extraction.
// Synthetic identities and Android boundary stubs only. No real account, vehicle, network or Gradle.
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const packageDir = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const settingsFiles = ['CouiVehicleSettingModels.kt', 'CouiVehicleSettingCatalog.kt', 'CouiVehicleSettingActions.kt',
  'CouiVehicleSettingsService.kt', 'CouiVehicleSettingResolver.kt', 'CouiVehicleSettingPreview.kt',
  'CouiVehicleSettingsBridge.kt', 'CouiVehicleSettingsResources.kt'];
const supportingFiles = ['CouiVehicleSettingPolicy.kt', 'CouiTireSpeedPolicy.kt', 'CouiSettingDisplayPolicy.kt', 'CouiModels.kt', 'CouiRangePolicy.kt', 'CouiBatteryNative.kt', 'CouiPreviewPolicy.kt'];
const sharedSettingsDir = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const sharedSettingsFiles = ['Models', 'Catalog', 'Policy', 'Resolver', 'Preview', 'Actions', 'Service',
  'Json', 'TireSpeedPolicy', 'SettingDisplayPolicy', 'Text', 'Port', 'Labels'].map(name => 'VehicleSettings' + name + '.kt');

// Shared complete-production fixture for related offline contracts and catalog tooling.
export function vehicleSettingsProductionFixture({ sourceDir, extraResourceTexts = [] } = {}) {
  const directory = sourceDir ? path.resolve(sourceDir) : (existsSync(path.join(packageDir, 'vehicle/settings/CouiVehicleSettingCatalog.kt'))
    ? path.join(packageDir, 'vehicle/settings') : packageDir);
  const source = name => {
    const candidates = (settingsFiles.includes(name) || name === 'CouiVehicleSettingPolicy.kt')
      ? [path.join(directory, name)] : [path.join(packageDir, name)];
    const file = candidates.find(existsSync);
    assert.ok(file, 'Missing production source ' + name + ' under ' + directory);
    return file;
  };
  // Settings units, including the pure preview model, share one directory; other support stays package-wide.
  const sources = [...settingsFiles, ...supportingFiles].map(source).concat(sharedSettingsFiles.map(name => {
    const file = path.join(sharedSettingsDir, name);
    assert.ok(existsSync(file), 'Missing shared production settings source ' + file);
    return file;
  }), path.join(sharedSettingsDir, '../platform/VehicleSettingsPlatformPort.kt'));
  const extraClasspath = ['kotlinx-serialization-core-jvm', 'kotlinx-serialization-json-jvm']
    .map(artifact => cachedJar('org.jetbrains.kotlinx', artifact, '1.12.0'));
  extraClasspath.push(cachedJar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm'));
  const resourceTexts = [...sources.map(file => readFileSync(file, 'utf8')), ...extraResourceTexts];
  const names = [...new Set(resourceTexts.flatMap(text => [...text.matchAll(/R\.string\.(\w+)/g)].map(match => match[1])))].sort();
  const quote = value => JSON.stringify(value);
  const resources = 'package io.github.lswlc33.zeehowebnext\n' +
    '// Resource integers below are stable offline symbols, never Android APK IDs.\n' +
    'internal object R { object string {\n' + names.map((name, i) => 'const val ' + name + ' = ' + (i + 1)).join('\n') + '\n} }\n' +
    'internal object OfflineResources { fun name(id: Int): String = when(id) {\n' + names.map((name, i) => (i + 1) + ' -> ' + quote(name)).join('\n') + '\nelse -> ""\n} }\n';
  const nativeBoundary = 'package io.github.lswlc33.zeehowebnext\n' +
    '// Only immutable NativeStore.Session shape is stubbed; guard and state logic are production.\n' +
    'internal object NativeStore { data class Session(val accountId: String, val token: String, val uid: String, val vin: String, val name: String, ' +
    'val vehicleAccountId: String, val vehicleToken: String, val vehicleUid: String, val epoch: Long, val vehicleEpoch: Long) }\n';
  // Compose composition-local construction is the only UI boundary; platform models and session API stay production.
  const composeBoundary = 'package androidx.compose.runtime\n' +
    'class ProvidableCompositionLocal<T>(val defaultFactory: () -> T)\n' +
    'fun <T> staticCompositionLocalOf(defaultFactory: () -> T) = ProvidableCompositionLocal(defaultFactory)\n';
  return { sources, extraClasspath, generated: { 'OfflineResources.kt': resources, 'OfflineNativeBoundary.kt': nativeBoundary,
    'OfflineCompositionLocal.kt': composeBoundary }, javaSources: jsonStubs };
}

export function compileVehicleSettingsContract({ sourceDir } = {}) {
  const fixture = vehicleSettingsProductionFixture({ sourceDir });
  return compileKotlinOffline({ ...fixture,
    sources: [...fixture.sources, path.join(root, 'test/CouiVehicleSettingsArchitectureContract.kt')],
    mainClass: 'io.github.lswlc33.zeehowebnext.CouiVehicleSettingsArchitectureContractKt', prefix: 'coui-settings-architecture-' });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const args = process.argv.slice(2); let sourceDir; let catalog = false;
  for (let i = 0; i < args.length; i++) {
    if (args[i] === '--source-dir' || args[i] === '--production-dir') { sourceDir = args[++i]; assert.ok(sourceDir, 'Missing source directory'); }
    else if (args[i] === '--catalog-json') catalog = true;
    else throw Error('Unknown argument: ' + args[i]);
  }
  const compiled = compileVehicleSettingsContract({ sourceDir });
  try {
    if (catalog) process.stdout.write(compiled.run(['--catalog-json']));
    else {
      const result = compiled.run();
      const rows = compiled.run(['--catalog-json']).trim().split(/\r?\n/).map(line => JSON.parse(line));
      assert.equal(rows.length, 71, 'catalog JSON row count');
      assert.equal(new Set(rows.map(row => row.id)).size, 71, 'catalog JSON unique IDs');
      assert.equal(rows.filter(row => row.setting !== null).length, 60, 'catalog JSON setting count');
      const visible = rows.filter(row => row.visibleInLayout);
      const hidden = rows.filter(row => !row.visibleInLayout);
      assert.equal(visible.length, 69, 'catalog JSON visible row count');
      assert.equal(visible.filter(row => row.setting !== null).length, 58, 'catalog JSON visible setting count');
      assert.equal(visible.filter(row => row.group !== null).length, 68, 'catalog JSON visible grouped row count');
      assert.equal(new Set(visible.map(row => row.group).filter(Boolean)).size, 10, 'catalog JSON active display group count');
      assert.equal(hidden.length, 2, 'catalog JSON hidden retained row count');
      assert.deepEqual(hidden.map(row => row.id), ['buttonTest', 'drivingRecorderSetting.privacyMode'], 'catalog JSON hidden definitions retained in protocol order');
      for (const [id, group] of [['buttonTest', 'Shortcut'], ['drivingRecorderSetting.privacyMode', 'Recorder']]) {
        const row = hidden.find(row => row.id === id);
        assert.equal(row.group, group, 'hidden display metadata retained: ' + id);
        assert.equal(row.businessGroup, group, 'hidden business metadata retained: ' + id);
      }
      assert.ok(visible.every(row => row.id !== 'buttonTest'), 'button test never enters visible catalog');
      assert.equal(visible.at(-1).id, 'widget_entry', 'visible catalog ends with independent widget');
      assert.deepEqual(rows.slice(visible.length).map(row => row.id), hidden.map(row => row.id), 'hidden definitions follow all visible entries');
      for (const row of rows) {
        assert.equal(row.resourceIdScope, 'offline-symbols');
        assert.equal(typeof row.visibleInLayout, 'boolean', 'catalog JSON Boolean layout flag: ' + row.id);
        assert.ok(Object.hasOwn(row, 'businessGroup'), 'catalog JSON explicit business group field: ' + row.id);
        assert.equal(row.businessGroup, row.setting?.group ?? null, 'catalog JSON original business group: ' + row.id);
        assert.ok(row.titleResource, 'catalog JSON title resource symbol: ' + row.id);
        for (const key of ['naming', 'visibilityRule', 'eligibilityRule', 'optionsRule', 'actionRef'])
          assert.ok(row[key], 'catalog JSON metadata ' + key + ': ' + row.id);
      }
      process.stdout.write(result);
      process.stdout.write('PASS catalog JSON export: 71 unique rows / 60 settings / 69 in layout / 10 active groups / 2 hidden; Boolean flags and original business groups; same compiled production classes; offline resource symbols\n');
    }
  }
  finally { compiled.dispose(); }
}
