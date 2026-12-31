// Local performance probe, opt-in. Run :composeApp:jvmJar before using it.
// Real repository, snapshot codecs and Android store. Temporary files and fsync are real.
// No Android UI, platform services, real user data or internet. Timing is never a pass criterion.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import assert from 'node:assert/strict';
const local = path => fileURLToPath(new URL('../' + path, import.meta.url));
const shared = 'app-shell/composeApp/src/';
const pkg = '/kotlin/io/github/lswlc33/zeehocoui/';
const data = shared + 'commonMain' + pkg + 'data/';
const source = path => readFileSync(local(path), 'utf8');
const platform = source(shared + 'androidMain' + pkg + 'platform/AndroidKmpPlatform.kt');
function section(begin, end) {
  const i = platform.indexOf(begin), j = platform.indexOf(end, i + 1);
  assert.ok(i >= 0 && j > i, 'Missing Android store boundary ' + begin);
  return platform.slice(i, j);
}
const store = section('private const val STORAGE_DIAGNOSTICS_TAG', '/** Android implementations') +
  section('public class AndroidSecureAppStore(', '/** Explicit SAF exchange');
const parser = source(data + 'AppAccountCodec.kt');
const parseEntry = '        validateUnicode(text)';
assert.ok(parser.includes(parseEntry));
const repositoryJar = local('app-shell/composeApp/build/libs/composeApp-jvm.jar');
const makeProbe = jar => compileKotlinOffline({
  moduleName: 'ZeehoCoui_composeApp',
  sources: ['AppModels', 'AppCredentials', 'AppFeatureModels', 'AppFeatureUploadJournal', 'AppSnapshotCodec', 'StorageFailure', 'AndroidLegacySnapshotCodec'].map(n => local(data+n+'.kt')).concat([
    local(shared + 'commonTest' + pkg + 'data/AppTestFixtures.kt'), local('test/CouiStartupBenchmark.kt')]),
  generated: {
    'AppAccountCodec.kt': parser.replace(parseEntry, '        if (text.contains("\\\"history\\\"")) Measurements.parses++\n' + parseEntry),
    'AndroidStore.kt': ['package io.github.lswlc33.zeehocoui.data', 'import java.io.*', 'import java.nio.*',
      'import java.nio.charset.*', 'import java.security.MessageDigest', 'import java.util.UUID',
      'import java.util.concurrent.ConcurrentHashMap', 'import kotlinx.coroutines.*', store.replace('stream.fd.sync()', 'Measurements.sync(stream)')].join('\n'),
  },
  extraClasspath: [jar, local('native-shared/build/libs/zeeho-native-shared-jvm-1.0.0.jar'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehocoui.data.CouiStartupBenchmarkKt', prefix: 'coui-offline-startup-',
});
const current = makeProbe(repositoryJar);
let reference;
try {
  if (process.env.COUI_STARTUP_REFERENCE_JAR) reference = makeProbe(process.env.COUI_STARTUP_REFERENCE_JAR);
  const samples = process.argv.slice(2);
  const models = samples.length ? samples : ['0', '300', '1200', '2400'];
  for (const model of models) {
    // 300:5000 uses two accounts and delays only the other account's list by 5 seconds.
    assert.match(model, /^[0-9]+(?::[0-9]+)?$/);
    const args = model.split(':');
    if (!reference) { console.log(current.run(args).trim()); continue; }
    for (let round = 0; round < 3; round++) {
      const pair = [['before', reference], ['after', current]];
      if (round % 2) pair.reverse();
      for (const [label, probe] of pair) console.log(label + ' run=' + (round+1) + '\n' + probe.run(args).trim());
    }
  }
} finally { reference?.dispose(); current.dispose(); }
