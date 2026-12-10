// Offline production mapper + shared common tests. No Gradle, Android, network or user data.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const read = name => readFileSync(path.join(root, name), 'utf8');
const binding = read(ui + 'ProfileBackgroundBinding.kt');
const page = read(ui + 'BackgroundProtectionPage.kt');
const host = read('app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/AndroidSystemHostPort.kt');
const profile = read(ui + 'ProfileSections.kt');
const caller = read(ui + 'ProfileHost.kt');
assert.match(caller, /model\.copy\(background = rememberProfileBackgroundModel\(state\)\)/);
assert.match(binding, /remember\(port, identity\)/);
assert.match(binding, /LaunchedEffect\(port, identity, focused\)/);
assert.match(binding, /if \(!focused\) return@LaunchedEffect/);
assert.match(binding, /identity\.matches\(latestState\.value\)/);
assert.match(binding, /port\.repository\?\.state\?\.value\?\.let\(identity::matches\)/);
assert.match(binding, /port\.read\(section, identity\)/);
assert.match(binding, /ensureActive\(\)\s*if \(current\(\)\) reads = reads\.accept/);
assert.match(binding, /catch \(cancelled: CancellationException\) \{ throw cancelled \}/);
assert.doesNotMatch(binding, /\.perform\(|root\.request|\.refresh\(/);
assert.match(host, /"notifications" -> notificationReadback\(\)/);
const readback = host.slice(host.indexOf('private fun notificationReadback()'), host.indexOf('override suspend fun read('));
assert.match(readback, /getNotificationChannel\(id\)/);
assert.match(readback, /getNotificationChannelGroup\(channel\.group\)\?\.isBlocked/);
assert.match(readback, /channel == null -> null/);
assert.match(readback, /NativeStore\.notifyOn\(app, group\)/);
assert.doesNotMatch(readback, /createNotificationChannel|Notify\.ensure|\.notify\(/);
assert.match(page, /TooltipBox\([\s\S]*Tooltip\(text = stringResource\(help\), mode = TooltipMode\.Info\)/);
assert.match(page, /summary = stringResource\(action\), endActions = \{ BackgroundInfoTooltip\(purpose\) \}/);
assert.match(page, /"root.request" -> Res\.string\.asp_crp_confirm_body/);
assert.match(page, /else -> Res\.string\.bg_feedback_restart_body/);
assert.doesNotMatch(profile, /if \(model\.rootEnhanced\) "ROOT"/);
assert.match(profile, /model\.rootEnhanced\) stringResource\(Res\.string\.bg_status_root_active\)/);
for (const locale of ['values', 'values-zh']) {
  const strings = read('app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_background_status_tooltip.xml');
  assert.match(strings, /name="bg_status_info"/);
  assert.match(strings, /name="bg_status_root_active"/);
}

const marker = '// Pure readback projection; also exercised by the offline contract.';
assert.ok(binding.includes(marker));
const pure = 'package io.github.lswlc33.zeehocoui.profile\nimport kotlinx.serialization.json.*\n' + binding.slice(binding.indexOf(marker));
const common = read('app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/ProfileBackgroundBindingTest.kt')
  .replace('import kotlin.test.Test\n', '').replaceAll('@Test ', '');
const names = [...common.matchAll(/    fun (\w+)\(\)/g)].map(match => match[1]);
assert.equal(names.length, 8);
const main = 'package io.github.lswlc33.zeehocoui.profile\nfun main() {\n val test = ProfileBackgroundBindingTest()\n' +
  names.map(name => ' test.' + name + '()').join('\n') + '\n println("PASS 8 production profile background readback cases")\n}\n';
const compiled = compileKotlinOffline({
  sources: [path.join(root, ui + 'ProfileSectionModels.kt')],
  generated: { 'ProfileBackgroundProjection.kt': pure, 'ProfileBackgroundBindingTest.kt': common, 'Main.kt': main },
  extraClasspath: [cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'), cachedJar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20')],
  mainClass: 'io.github.lswlc33.zeehocoui.profile.MainKt', prefix: 'coui-background-status-',
});
try { process.stdout.write(compiled.run()); } finally { compiled.dispose(); }
console.log('PASS profile identity/focus last-good binding, notification channel readback and COUI tooltip contracts');
