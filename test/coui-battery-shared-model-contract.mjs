// Synthetic fixtures and production Kotlin only. No Gradle, Android, network, or persisted identities.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const source = fileURLToPath(new URL('../native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysis.kt', import.meta.url));
const fixture = readFileSync(new URL('../native-shared/src/commonTest/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysisContractTest.kt', import.meta.url), 'utf8')
  .replace('import kotlin.test.Test\n', '').replaceAll('@Test ', '');
const android = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiBatteryPage.kt', import.meta.url), 'utf8');
const sharedPage = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/BatteryHistoryPage.kt', import.meta.url), 'utf8');
assert.match(android, /BatteryHistorySections\(/, 'Android current battery page renders shared sections');
assert.match(android, /CouiChargeSessionSheet\(/, 'Existing charge details stay available');
assert.match(android, /CouiBatterySettingsSheet\(/, 'Existing settings stay available');
const chargeCards = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiChargeCards.kt', import.meta.url), 'utf8');
const rideDetail = readFileSync(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRideDetailPage.kt', import.meta.url), 'utf8');
assert.doesNotMatch(android, /data\.nominal\.optString\("src"\) == "manual"/);
assert.ok(android.includes("BatteryStat(") || android.includes("MissingValueTooltip"));
assert.match(chargeCards, /tooltip = healthExplanation/);
assert.match(rideDetail, /MissingValueTooltip/);
assert.match(android, /MissingValueTooltip|BatteryStat\(/);
assert.match(chargeCards, /tooltip = healthExplanation/);
assert.match(sharedPage, /BatteryStat\(/);
assert.match(sharedPage, /BatteryHealthClassification\.REFERENCE/);
for (const locale of ['values', 'values-en']) {
  const resource = readFileSync(new URL('../app-shell/webnext/src/main/res/' + locale + '/strings_coui_battery.xml', import.meta.url), 'utf8');
  assert.match(resource, /name="cb_health_no_spec"/);
  assert.doesNotMatch(resource, /至少 3 次有效充电|at least 3 valid charging sessions/);
}
assert.ok(sharedPage.indexOf('BatteryHealthSection(state.analysis,') < sharedPage.indexOf('BatteryHistorySection(state.analysis'));
assert.ok(sharedPage.indexOf('BatteryHistorySection(state.analysis') < sharedPage.indexOf('BatteryOcvSection(state.analysis,'));
assert.ok(sharedPage.indexOf('BatteryOcvSection(state.analysis,') < sharedPage.indexOf('BatteryChargeRecordsSection(state'));
assert.match(sharedPage, /BatteryHealthSection\(state.analysis, localAnalysisAvailable = state.localAnalysisAvailable\)/);
assert.match(sharedPage, /BatteryOcvSection\(state.analysis, localAnalysisAvailable = state.localAnalysisAvailable\)/);
assert.match(sharedPage, /if \(!state.localAnalysisAvailable\) Res.string.bsh_records_unavailable/);
assert.match(sharedPage, /if \(!localAnalysisAvailable\) Text\(stringResource\(Res.string.ios_observation_hint\)/);
assert.match(sharedPage, /connectSamples = localAnalysisAvailable/);
assert.doesNotMatch(sharedPage, /SmallSecondaryButton|androidx\.compose\.material3/);
const sharedCharts = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/BatteryHistoryCharts.kt', import.meta.url), 'utf8');
assert.match(sharedCharts, /import io\.github\.suqi8\.coui\.kmp\.basic\.Text/);
assert.doesNotMatch(sharedCharts, /androidx\.compose\.material3/);
assert.match(sharedCharts, /if \(connectSamples\) runs.forEach/);
assert.match(sharedCharts, /if \(!connectSamples\) markerPositions.forEach/);
for (const locale of ['values', 'values-zh']) {
  const resources = readFileSync(new URL('../app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_battery_shared.xml', import.meta.url), 'utf8');
  for (const key of ['bsh_health_unavailable', 'bsh_ocv_unavailable', 'bsh_records_unavailable'])
    assert.ok(resources.includes('name="' + key + '"'), locale + ' defines ' + key);
}
assert.match(sharedCharts, /batteryHistoryReadout\(points, selected\)/);
assert.match(sharedCharts, /readout.timeMs\?\.let\(formatTime\)/);
assert.match(sharedCharts, /if \(connectSamples\) Res.string.bsh_chart_average else Res.string.bsh_observation_average/);
for (const locale of ['values', 'values-zh']) {
  const resources = readFileSync(new URL('../app-shell/composeApp/src/commonMain/composeResources/' + locale + '/strings_battery_shared.xml', import.meta.url), 'utf8');
  for (const key of ['bsh_chart_average', 'bsh_observation_average'])
    assert.ok(resources.includes('name="' + key + '"'), locale + ' defines ' + key);
}
const readout = fileURLToPath(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/BatteryHistoryReadout.kt', import.meta.url));
const readoutFixture = readFileSync(new URL('../app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/BatteryHistoryReadoutTest.kt', import.meta.url), 'utf8')
  .replace('import kotlin.test.Test\n', '').replaceAll('@Test\n', '');
const port = fileURLToPath(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/BatteryHistoryPort.kt', import.meta.url));
const runner = compileKotlinOffline({
  sources: [source, port, readout, ...['data/AppModels.kt', 'data/AppFeatureModels.kt', 'ui/HistoryHostPort.kt'].map(file =>
    fileURLToPath(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/' + file, import.meta.url)))],
  generated: {
    // Unrelated Compose registration and range-preference types are the platform boundary.
    // AppState, HistoryHostReadout, historyIdentity and the snapshot projection compile unchanged.
    'ComposeBoundary.kt': 'package androidx.compose.runtime\n@Target(AnnotationTarget.FUNCTION, AnnotationTarget.TYPE) annotation class Composable\nclass ProvidableCompositionLocal<T>(val factory: () -> T)\nfun <T> staticCompositionLocalOf(factory: () -> T) = ProvidableCompositionLocal(factory)',
    'ModifierBoundary.kt': 'package androidx.compose.ui\ninterface Modifier { companion object : Modifier }',
    'RangeBoundary.kt': 'package io.github.lswlc33.zeehocoui.ui\nclass BatteryRangeReadout\nclass BatteryRangePreferences',
    'BatteryAnalysisContractTest.kt': fixture,
    'BatteryHistoryReadoutTest.kt': readoutFixture,
    'BatteryAnalysisContractMain.kt': `package io.github.lswlc33.zeehoshared
fun main() {
    check(io.github.lswlc33.zeehocoui.battery.BatteryHistoryState().localAnalysisAvailable)
    val reportOnly = io.github.lswlc33.zeehocoui.battery.BatteryHistoryState(localAnalysisAvailable = false)
    check(!reportOnly.localAnalysisAvailable && reportOnly.analysis.capacityAh == null && reportOnly.analysis.healthPercent == null)
    BatteryAnalysisContractTest().apply {
        fixtureKeepsUnknownsGapsAndEvidenceSeparate()
        reportOnlyUnknownResultsDoNotBecomeSocOrServerHealthEstimates()
        healthPercentRequiresEstimateReason()
    }
    io.github.lswlc33.zeehocoui.battery.BatteryHistoryReadoutTest().apply {
        averageExcludesMissingAndNonfiniteSamples()
        gapsAndIrregularTimesDoNotInventOrWeightSamples()
        probeUsesTheRealFiniteSampleValueAndTimestamp()
        emptyOrMissingSeriesRemainUnknown()
        releasingOrInvalidatingTheProbeRestoresTheMean()
    }
    println("PASS shared battery Kotlin model contracts: nulls, gaps, health source, scale, OCV, sessions, average/probe readouts")
}
`,
  },
  extraClasspath: [cachedJar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
    cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
  mainClass: 'io.github.lswlc33.zeehoshared.BatteryAnalysisContractMainKt',
  prefix: 'coui-battery-shared-',
});
try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
