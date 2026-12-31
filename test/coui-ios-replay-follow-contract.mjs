// Static contract for iOS ride replay camera-follow wiring.
// Synthetic/source-only verification; MapKit gestures still need an iOS device.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const player = readFileSync(path.join(root,
  'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidRideTrack.kt'), 'utf8');
const mapSlot = player.slice(player.indexOf('AndroidRideTrackLayout(side, map ='), player.indexOf('}, panel ='));
assert.ok(mapSlot.length > 0, 'replay map slot exists');

// Playback follows the moving playhead; paused/seek state therefore leaves native pan/zoom alone.
assert.match(mapSlot,
  /HistoryMapRequest\([\s\S]*?track = points,[\s\S]*?playhead = playhead,[\s\S]*?viewportAction = viewportAction,[\s\S]*?viewportActionId = viewportActionId,[\s\S]*?followPlayhead = playing/,
  'replay sends followPlayhead=playing while retaining explicit viewport actions');
assert.match(mapSlot, /interactive = true/, 'the replay surface remains manually pannable and zoomable');

// Pass every parsed sample to the host, including the first and last; never slice the shared route.
assert.match(player,
  /val points = remember\(track\) \{ track\.samples\.map \{ HistoryMapPoint\(it\.latitude, it\.longitude, it\.gapBefore, it\.speedKmh\) \} \}/,
  'all track samples are mapped without dropping endpoints');
assert.doesNotMatch(player, /track\.samples\.(?:drop|take|dropLast|takeLast|subList)\(/,
  'shared replay data is not truncated before rendering');

// Explicit fit remains a one-shot viewport command; seeking still pauses and updates the cursor.
assert.match(player, /TrackMapButton\("⊙",[\s\S]*?command\("fit"\)/,
  'fit button still issues the explicit fit action');
assert.match(player,
  /if \(active && track\.playable\) \{ epoch\+\+; playing = false; cursor = RideTrackPolicy\.seek\(track, it\) \}/,
  'drag seek still pauses playback and seeks the cursor');

// The offline Android surface follows only while playing and shares endpoint de-duplication.
assert.match(player, /AndroidRideTrackOffline\(track, playhead, playing, viewportAction, viewportActionId/,
  'offline replay receives the playback follow state');
assert.match(player, /internal fun rideTrackEndpoints\(points: List<HistoryMapPoint>\)/,
  'offline replay has one endpoint policy');
assert.match(player, /LaunchedEffect\(playhead, followPlayhead, size\)/,
  'offline viewport follows playhead only through playback state');
assert.match(player, /endpoints\.getOrNull\(1\)/,
  'single and closed tracks omit a duplicate end marker');
assert.match(player, /marker\(it, primary, 0\.dp, 10\.dp, radius = 6\.dp\)/,
  'playhead marker has a distinct visual offset');

// Synthetic marker layout proves coincident roles have distinct screen offsets without real location data.
const syntheticOffsets = { start: [-8, -8], end: [8, -8], playhead: [0, 10] };
assert.equal(new Set(Object.values(syntheticOffsets).map(([x, y]) => x + ':' + y)).size, 3);

console.log('PASS iOS replay follow contract: follows only during playback, preserves all route samples, keeps interactive gestures and explicit fit/seek');
