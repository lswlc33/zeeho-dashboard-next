import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ui = name => readFileSync(path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui', name), 'utf8');
const track = ui('AndroidRideTrack.kt');
const history = ui('AndroidRideHistory.kt');
const charts = ui('AndroidRideCharts.kt');
const vehicle = ui('VehiclePages.kt');
const location = ui('AndroidRideLocation.kt');
const policy = ui('RideTrackPolicy.kt');
for (const snippet of ['val identity = state.historyIdentity()', 'remember(trajectory, identity)', 'LaunchedEffect(trajectory, identity)', 'RideTrackPolicy.frame', 'HistoryMapRequest(identity, visible = true', 'valueRange = 0f..1f', 'enabled = active && track.playable']) assert.ok(track.includes(snippet), snippet);
for (const snippet of ['AndroidRideHistoryPage(', 'rememberAndroidRideLoad(source, requests)', 'androidRideMonthKnown', 'androidRideYearComplete', 'item("ride_daily_records")', 'AndroidRideYearHeatmap']) assert.ok(history.includes(snippet), snippet)
for (const item of ['ride_month_summary', 'ride_daily_records']) {
  const start = history.indexOf(`item("${item}")`);
  const end = history.indexOf('item("ride_comparison")', start);
  const scoped = history.slice(start, end);
  assert.match(scoped, /key\(state\.historyIdentity\(\), month\)/, `${item} resets on period or identity change`);
  assert.match(scoped, /DashboardCardVisibility\(visible = showResult(?:, animateInitial = true)?\)/, `${item} enters only after its period result is ready`);
}
for (const snippet of ['AndroidRideDualChart(', 'androidRideChartRows', 'androidRideChartSegments', 'androidRideChartProbeAt', 'AndroidRideDistribution(']) assert.ok(charts.includes(snippet), snippet);
for (const snippet of ['HistoryPage(', 'val identity = state.historyIdentity()', 'HistoryReadRequest(identity', 'repository.featureIdentityCurrent(identity)']) assert.ok(vehicle.includes(snippet), snippet);
for (const snippet of ['HistoryMapMode.Both', 'HistoryMapMode.Vehicle', 'HistoryMapMode.Me', 'source.historyIdentity()', 'host.MapSurface', 'repository.parkingMapVisit(identity)', 'visit?.allows(identity) == true']) assert.ok(location.includes(snippet), snippet);
for (const snippet of ['fun advance(', 'fun frame(', 'fun seek(', 'fun fit(']) assert.ok(policy.includes(snippet), snippet);
assert.doesNotMatch(track + history, /CouiRideDetailPage|CouiHistoryPage|CouiBigMapPage/);
assert.doesNotMatch(location, /[.]mapVisible|setMapVisible/);
console.log('PASS shared ride detail: history identity, Android ride history, chart windows, track playback/map host wiring, and privacy gates');
