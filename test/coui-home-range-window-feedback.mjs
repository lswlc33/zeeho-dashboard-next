// Production Home projections + source wiring. Offline Kotlin only; no Gradle, network or device.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { cachedJar, compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const common = 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/';
const testFile = 'app-shell/composeApp/src/commonTest/kotlin/io/github/lswlc33/zeehocoui/ui/HomeRangeWindowHeaderTest.kt';
const [host, components, model, dashboardModel, sections, cards, batteryData, pureTest] = await Promise.all([
  ...['HomePageHost.kt', 'HomePageComponents.kt', 'HomePageModel.kt', 'HomeDashboardModel.kt',
    'HomeDashboardSections.kt', 'HomeCards.kt', 'BatteryChargeData.kt'].map(name => readFile(path.join(root, common + name), 'utf8')),
  readFile(path.join(root, testFile), 'utf8'),
]);
let checks = 0;
function match(text, pattern, message) { checks++; assert.ok(pattern.test(text), message); }
function noMatch(text, pattern, message) { checks++; assert.ok(!pattern.test(text), message); }
function between(text, start, end) {
  const first = text.indexOf(start), last = text.indexOf(end, first + start.length);
  assert.ok(first >= 0 && last > first, 'Missing exact source region: ' + start);
  return text.slice(first, last);
}
match(host, /onSizeChanged \{ size ->[\s\S]*topBarActionsWidthPx = size\.width/, 'Top-bar actions are measured');
match(host, /homeVehicleHeaderTitleWidthPx\([\s\S]*LocalWindowInfo\.current\.containerSize\.width[\s\S]*actionWidthPx = actionReservedWidthPx/, 'Title width uses actual container/window and action bounds');
match(host, /IntOffset\(0, \(topBarActionsTopPx - topBarTopPx\)\.coerceAtLeast\(0\)\)/, 'Title vertical origin follows the actual action row');
match(host, /Box\(Modifier\.matchParentSize\(\)\)/, 'Title overlay cannot increase the top-bar measured height');
noMatch(host, /end\s*=\s*160\.dp|statusBarsPadding\(\)\.height\(56\.dp\)/, 'Header injects no fixed action width or title bar height');
match(host, /softWrap = false, overflow = TextOverflow\.Ellipsis/, 'Preview title is one line with ellipsis');
match(cards, /Text\(name, Modifier\.weight\(1f, fill = false\),[\s\S]*maxLines = 1, overflow = TextOverflow\.Ellipsis/, 'Selector title is one line with ellipsis');
match(model, /fun homeVehicleHeaderTitleWidthPx\(/, 'Header width is covered by a pure policy');
match(host, /historyHost\.batteryRange\(capture\)/, 'Home reads the selected local battery range source');
match(host, /current\.historyIdentity\(\) == capture[\s\S]*current\.updatedAt == updatedAt[\s\S]*read\?\.takeIf \{ it\.identity == capture \}/, 'Range keeps current account/owner/VIN/epoch and update guards');
match(host, /readout\.identity != identity \|\| !readout\.preferences\.valid/, 'Range requires matching identity and valid preferences');
match(host, /readout\.remainingKm\?\.takeIf \{ it\.isFinite\(\) && it >= 0\.0 \}/, 'Unknown/negative/non-finite range remains unknown');
match(host, /homeRangeKmForHero\(heroRangeReadout, parkingIdentity\)/, 'Hero range uses the local readout');
noMatch(host, /home\?\.number\("remainingMileage"/, 'Hero never substitutes vehicle_home remainingMileage');
match(host, /primaryMetricUnit = if \(primaryMetric == "range"\) "km"/, 'Unknown range retains km units');
noMatch(host, /primaryMetricValue = if \(readOnlyPreview\) "76"|if \(readOnlyPreview\) 76\.0 else homeRangeKmForHero/, 'Unknown first-run range is not fabricated');
match(host, /var heroRangeReadout by remember\(parkingIdentity\)/, 'Range display is scoped to the current account, owner, VIN and epochs');
assert.ok(!host.includes('heroRangeReadout = null'), 'Losing window focus must not erase the current range');
match(host, /val titleHeight = with\(density\) \{ topBarActionsHeightPx\.toDp\(\) \}[\s\S]*height\(titleHeight\)/, 'Title height follows the measured action row');
match(dashboardModel, /tireReserve = 0f/, 'Tire data reserves no extra Hero height');
match(sections, /BoxWithConstraints\(Modifier\.fillMaxWidth\(\)\.height\(stageHeight\)\.clipToBounds\(\)\)/, 'Artwork/tire stage is fixed');
match(sections, /tireStrip = \{[\s\S]*?Alignment\.CenterStart[\s\S]*?Alignment\.CenterEnd/, 'Tire readings sit left and right in the readout band');
match(sections, /tireBubbleChip\(\): Modifier[\s\S]*?primary\.copy\(alpha = 0\.16f\)/, 'Tire bubbles are translucent chips over the artwork');
match(components, /if \(tireStrip != null\) Box\(Modifier\.fillMaxWidth\(\)[^\n]*\) \{ tireStrip\(\) \}/, 'The strip sits between the readouts and the charge bar');
match(components, /HomeVehicleReadouts\(model, Modifier\.align\(Alignment\.Center\)[\s\S]*?\.heightIn\(max = readoutHeight\)\.fillMaxHeight\(\)/, 'Both readouts center in the band above the tire strip');
match(components, /Column\(Modifier\.fillMaxSize\(\)\)[\s\S]*?weight\(1f\)[\s\S]*?tireStrip\(\)/, 'The tire strip takes its own band so the readout margins stay equal with or without tire data');
match(components, /Column\(Modifier\.align\(Alignment\.CenterStart\)\.fillMaxHeight\(\)\.widthIn\(max = width\)/, 'The battery block fills the readout band so its centre matches the metric block');
match(components, /Column\(Modifier\.align\(Alignment\.CenterEnd\)\.fillMaxHeight\(\)\.widthIn\(max = width\)/, 'The metric block fills the readout band so its centre matches the battery block');
match(components, /Column\(Modifier\.align\(Alignment\.CenterStart\)/, 'Battery column is vertically centered');
match(components, /Column\(Modifier\.align\(Alignment\.CenterEnd\)[\s\S]*verticalArrangement = Arrangement\.Center/, 'Voltage/range column is vertically centered');
match(components, /verticalArrangement = Arrangement\.spacedBy\(contentGap\)/, 'Header/stage/battery-bar use equal gaps');
match(sections, /contentGap = layout\.contentGap\.dp/, 'Hero caller forwards the same gap regardless of tire data');
match(sections, /Arrangement\.spacedBy\(HomeDashboardLayout\.locationTextGap\.dp\)/, 'Address/time use compact independent spacing');
match(components, /HomeVehicleMeta\(model\)[\s\S]*maxLines = 1, softWrap = false, overflow = TextOverflow\.Ellipsis/, 'Variable metadata does not wrap and change Hero height');
match(components, /detectTapGestures\(onDoubleTap = \{ latest\.value\?\.invoke\(\) \}\)/, 'Artwork listens only for double tap');
noMatch(components, /detectTapGestures\([^)]*onTap\s*=/, 'Single tap is a no-op');
match(host, /homeArtGestureIdentity = listOf\(parkingIdentity, state\.accountEpoch, state\.vehicleEpoch\)/, 'Gesture key includes account and vehicle epochs');
match(host, /VehicleArtwork\(\s*parkingIdentity, Modifier\.fillMaxSize\(\), onDoubleTap = openGaugeFromArt/, 'Guarded callback reaches the native art viewer');
match(host, /fallback\.homeArtworkDoubleTap\(homeArtGestureIdentity, openGaugeFromArt\)/, 'Fallback artwork retains the same double-tap gesture');
match(host, /homeGaugeArtDoubleTapAllowed\([\s\S]*currentIdentity = current\.historyIdentity\(\)/, 'Gauge navigation rechecks live identity and busy state');
match(host, /haptic\(CouiHapticEffect\.Switch\)[\s\S]*onOpen\(AppRoute\.Gauge\)/, 'Valid double tap haptics then routes to Gauge');
const gauge = between(host, 'val openGaugeFromArt', 'var topBarActionsWidthPx');
noMatch(gauge, /repository\.(?:control|confirmControl|saveSetting)\(/, 'Artwork gesture sends no vehicle write');
for (const name of ['compactHeaderUsesAvailableWindowAndMeasuredActions', 'tirePressureAndArtworkLoadingNeverChangeHeroGeometry',
  'heroRangeUsesValidSelectedSourceAndSameIdentityReadout', 'artworkOpensGaugeOnlyOnDoubleTapForCurrentActiveIdentity']) {
  match(pureTest, new RegExp(name), 'Pure test exists: ' + name);
}
console.log('PASS Home range/window/artwork contract: ' + checks + ' source assertions');

// Extract the actual tiny range DTOs/projection so the source-owned pure test runs without Compose.
const rangeTypes = between(batteryData, 'data class BatteryRangePreferences', 'internal data class BatteryChargeEnergy');
const rangeProjection = between(host, '/** Use the selected local range readout', '/** Shared host wiring');
const compiled = compileKotlinOffline({
  sources: ['HomePageModel.kt', 'HomeDashboardModel.kt'].map(name => path.join(root, common, name)).concat([
    path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/data/AppFeatureModels.kt'),
    path.join(root, testFile),
  ]),
  generated: {
    'RangeProjection.kt': 'package io.github.lswlc33.zeehocoui.ui\nimport io.github.lswlc33.zeehocoui.data.AppFeatureIdentity\n' + rangeTypes + '\n' + rangeProjection,
    'RunHomeFeedback.kt': [
      'package io.github.lswlc33.zeehocoui.ui.home',
      'fun main() {',
      '  val tests = HomeRangeWindowHeaderTest()',
      '  tests.compactHeaderUsesAvailableWindowAndMeasuredActions()',
      '  tests.tirePressureAndArtworkLoadingNeverChangeHeroGeometry()',
      '  tests.heroRangeUsesValidSelectedSourceAndSameIdentityReadout()',
      '  tests.artworkOpensGaugeOnlyOnDoubleTapForCurrentActiveIdentity()',
      '  println("PASS Home pure Kotlin: compact/window header, fixed Hero tire geometry, default/custom/estimated/unknown range, and guarded art single/double taps")',
      '}',
    ].join('\n'),
  },
  extraClasspath: [cachedJar('org.jetbrains.kotlin', 'kotlin-test', '2.4.20'),
    cachedJar('org.jetbrains.kotlin', 'kotlin-test-junit', '2.4.20'), cachedJar('junit', 'junit', '4.13.2')],
  mainClass: 'io.github.lswlc33.zeehocoui.ui.home.RunHomeFeedbackKt',
  prefix: 'coui-home-feedback-',
});
try { process.stdout.write(compiled.run()); } finally { compiled.dispose(); }
