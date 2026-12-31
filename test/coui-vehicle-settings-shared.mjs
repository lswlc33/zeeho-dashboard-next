// Compile and execute real commonMain production settings without Gradle or network.
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const base = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const names = ['Models','Catalog','Policy','Resolver','Preview','Actions','Service','Json','TireSpeedPolicy','SettingDisplayPolicy','Text','Port','Labels','Formatting'];
const fixture = compileKotlinOffline({
  sources: [...names.map(name => path.join(base, 'VehicleSettings' + name + '.kt')),
    path.join(base, '../platform/VehicleSettingsPlatformPort.kt'), path.join(root, 'test/VehicleSettingsSharedContract.kt')],
  generated: { 'CompositionLocalBoundary.kt': 'package androidx.compose.runtime\nclass ProvidableCompositionLocal<T>(val factory: () -> T)\nfun <T> staticCompositionLocalOf(factory: () -> T) = ProvidableCompositionLocal(factory)' },
  extraClasspath: ['serialization-core-jvm','serialization-json-jvm'].map(name => cachedJar('org.jetbrains.kotlinx', 'kotlinx-' + name, '1.12.0')),
  mainClass: 'io.github.lswlc33.zeehocoui.vehicle.settings.VehicleSettingsSharedContractKt',
  prefix: 'coui-settings-shared-',
});
try { process.stdout.write(fixture.run()); } finally { fixture.dispose(); }
