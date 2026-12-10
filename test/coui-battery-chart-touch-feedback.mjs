// Default: source-only. --common-test also compiles pure production Kotlin and synthetic common tests.
// No Gradle, Android, network, account, device, vehicle, or persisted identities.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const ui = '../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const charts = readFileSync(new URL(ui + 'BatteryHistoryCharts.kt', import.meta.url), 'utf8');
const policy = readFileSync(new URL(ui + 'BatteryHistoryReadout.kt', import.meta.url), 'utf8');
const page = readFileSync(new URL(ui + 'BatteryHistoryPage.kt', import.meta.url), 'utf8');
const fixture = readFileSync(new URL('../app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/BatteryChartTouchFeedbackTest.kt', import.meta.url), 'utf8');
const has = (text, fragment) => assert.ok(text.includes(fragment), fragment);
const count = (text, fragment) => text.split(fragment).length - 1;
const names = [
  'enlargedRadiusAcceptsAnOffCenterFingerButStillHasABoundary',
  'closestDrawnSampleUsesBothScreenAxes',
  'overlappingTargetsUseNearestDistanceAndStableSourceOrderForTies',
  'missingOrGapSpaceNeverInventsAnIntermediateReading',
  'positionsOutsideCanvasAndUnmeasuredCanvasClearSelection',
  'invalidCoordinatesCannotMaskAnotherRealCandidateOrChangeItsIndex',
  'scalingCanvasCoordinatesAndDpRadiusKeepsTheSameFingerTarget',
  'historyCandidatesAndReadoutsKeepExactTimesAndValuesAroundMissingData',
  'ocvSelectionKeepsTheActualFractionalSocAndVoltage',
];

test('history and OCV use one local gesture recognizer and a 32dp radius at the drawing density', () => {
  has(policy, 'BATTERY_HISTORY_TOUCH_RADIUS_DP = 32f');
  assert.equal(count(charts, 'BATTERY_HISTORY_TOUCH_RADIUS_DP.dp.toPx()'), 2);
  assert.equal(count(charts, 'awaitEachGesture {'), 1);
  assert.equal(count(charts, '.pointerInput('), 0);
  assert.equal(count(charts, '= pointerInput('), 1);
  has(charts, '.batteryHistoryTouchInput(listOf(points, unit, fixedSoc, connectSamples), markerPositions, canvasSize, hitRadius)');
  has(charts, '.batteryHistoryTouchInput(curve to series, probePositions, size, hitRadius)');
  assert.doesNotMatch(charts, /detectTapGestures|detectDragGesturesAfterLongPress/);
});

test('short swipes remain scrollable while long presses track, consume, and clear on cancellation', () => {
  has(charts, 'val down = awaitFirstDown()');
  assert.ok(!charts.includes('down.consume()'));
  has(charts, 'withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis)');
  has(charts, 'waitForUpOrCancellation().also { cancelled = it == null }');
  has(charts, 'up != null -> { pick(up.position); up.consume() }');
  has(charts, 'val event = awaitPointerEvent()');
  has(charts, 'val change = event.changes.firstOrNull { it.id == held.id }');
  has(charts, 'if (change == null || change.isConsumed)');
  has(charts, 'pick(change.position)');
  has(charts, 'change.consume()');
  has(charts, 'if (!change.pressed) tracking = false');
  has(charts, 'if (!completed) onSelect(null)');
});

test('a miss is nullable and bounded to real two-dimensional sample positions', () => {
  has(charts, 'onSelect(batteryHistoryTouchIndex(candidates, position.x, position.y,');
  has(policy, 'x < 0f || y < 0f || x > width || y > height) return null');
  has(policy, '!px.isFinite() || !py.isFinite()');
  has(policy, 'val dx = px.toDouble() - x');
  has(policy, 'val dy = py.toDouble() - y');
  has(policy, 'val distance = dx * dx + dy * dy');
  has(policy, 'return nearest');
  assert.ok(!policy.includes('coerceIn'));
});

test('selection and rendering share finite samples and preserve all missing/GAP boundaries', () => {
  has(charts, 'val valid = remember(points) { batteryHistorySamples(points) }');
  has(policy, 'val valid = batteryHistorySamples(points)');
  has(charts, 'valid.map { point -> Offset(');
  has(charts, 'if (point.timeMs <= 0L || value == null) { flush(); return@forEach }');
  has(charts, 'if (point.gapBefore) flush()');
  has(charts, 'Double.NaN, Double.NaN');
  has(charts, 'if (connectSamples) runs.forEach');
  has(charts, 'if (!connectSamples) markerPositions.forEach');
  for (const forbidden of ['integerPoints', 'run.valueAt', 'ceil(', 'floor(', 'batteryChartHitIndex'])
    assert.ok(!charts.includes(forbidden), forbidden);
});

test('top readouts retain original timestamps, measured range and explicit SOC/OCV units', () => {
  has(charts, 'batteryHistoryReadout(points, selected)');
  has(charts, 'readout.timeMs?.let(formatTime)');
  has(policy, 'BatteryHistoryReadout(selected.value, selected.timeMs)');
  has(charts, 'batteryHistoryRange(points)');
  has(charts, 'val point = batteryOcvReadout(curve, selected)');
  has(charts, 'batteryNumberText(point.soc, 2) + "% · "');
  has(charts, 'batteryNumberText(point.voltage, 3) + " V"');
  has(charts, 'point.voltage / series, 3');
  has(charts, 'feedback_battery_measured_range');
  has(charts, 'feedback_battery_range_value');
});

test('dataset, metric and identity changes cannot retain another chart probe', () => {
  has(page, 'key(state.identity)');
  has(charts, 'remember(points, unit, fixedSoc, connectSamples) { mutableStateOf<Int?>(null) }');
  has(charts, 'remember(curve, series) { mutableStateOf<Int?>(null) }');
  has(charts, 'pointerInput(dataKey, positions, canvasSize, radius)');
  assert.doesNotMatch(charts + policy, /AppRepository|VehicleCommand|BatteryChargeChart|BatteryChargeCurve/);
});

test('common tests cover finger radius, density, nearest sample, invalid data and exact readouts', () => {
  for (const name of names) has(fixture, 'fun ' + name + '(');
  assert.equal(count(fixture, '@Test'), names.length);
});

if (process.argv.includes('--common-test')) {
  test('pure production Kotlin passes all nine common touch/readout tests without Gradle', async () => {
    const { cachedJar, compileKotlinOffline } = await import('./coui-offline-kotlin-runner.mjs');
    const runner = compileKotlinOffline({
      sources: [
        fileURLToPath(new URL(ui + 'BatteryHistoryReadout.kt', import.meta.url)),
        fileURLToPath(new URL('../native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysis.kt', import.meta.url)),
      ],
      generated: {
        'BatteryChartTouchFeedbackTest.kt': fixture.split(String.fromCharCode(10))
          .filter(line => line !== 'import kotlin.test.Test' && line.trim() !== '@Test').join(String.fromCharCode(10)),
        'BatteryChartTouchFeedbackMain.kt': [
          'package io.github.lswlc33.zeehocoui.battery',
          'fun main() {',
          ' val suite = BatteryChartTouchFeedbackTest()',
          ...names.map(name => ' suite.' + name + '()'),
          ' println("PASS battery chart pure Kotlin: 9 common tests")',
          '}',
        ].join(String.fromCharCode(10)),
      },
      extraClasspath: [cachedJar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20'),
        cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-core-jvm'),
        cachedJar('org.jetbrains.kotlinx', 'kotlinx-serialization-json-jvm')],
      mainClass: 'io.github.lswlc33.zeehocoui.battery.BatteryChartTouchFeedbackMainKt',
      prefix: 'coui-battery-touch-feedback-',
    });
    try { process.stdout.write(runner.run()); } finally { runner.dispose(); }
  });
}
