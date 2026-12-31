// Synthetic-only regression of the actual COUI algorithm and WebView bridge.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
const root = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const algorithm = readFileSync(new URL('../native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysisAlgorithms.kt', import.meta.url), 'utf8');
const store = readFileSync(new URL('CouiBatteryStore.kt', root), 'utf8');
const page = readFileSync(new URL('CouiBatteryPage.kt', root), 'utf8');
const pieces = [...algorithm.matchAll(/append\(\s*"""([\s\S]*?)"""\s*\)/g)].map(m => m[1]);
assert.ok(pieces.length);
const sandbox = {}; sandbox.window = sandbox;
vm.createContext(sandbox);
vm.runInContext(pieces.join('').replaceAll("${'$'}", '$'), sandbox);
const C = sandbox.CHG;
const plain = value => JSON.parse(JSON.stringify(value));
const near = (actual, expected) => assert.ok(Math.abs(actual - expected) < 1e-8, actual + ' != ' + expected);
let passed = 0;
const check = (name, run) => { run(); passed++; console.log('PASS', name); };
const now = Date.now() - 10 * 86400000;
function points(day = 0, missing = true) {
  return Array.from({ length: 61 }, (_, i) => {
    const a = 6;
    return { t: now + day * 86400000 + i * 60000, a, rawA: a, v: 72, w: missing && i === 25 ? null : 432,
      soc: 20 + day % 3 * 10 + i / 3, cf: i, temp: 25, sampleVersion: 2, state: 1, socSource: 'battery' };
  });
}
function summary(day = 0, missing = true) {
  const pts = points(day, missing);
  return { ...C.summarize(pts, pts.at(-1).t), pts, ended: true, id: 'synthetic-' + day };
}
function bridgeScript(name, values) {
  const marker = new RegExp('\\bval\\s+' + name + '\\s*=');
  const start = marker.exec(store); assert.ok(start);
  const source = store.slice(start.index + start[0].length);
  const strings = /^(?:\s*"(?:[^"\\]|\\.)*"\s*\+)*\s*"(?:[^"\\]|\\.)*"/.exec(source);
  assert.ok(strings);
  return [...strings[0].matchAll(/"(?:[^"\\]|\\.)*"/g)].map(m => JSON.parse(m[0])).join('')
    .replace(/\$\{([A-Za-z_]\w*)\}|\$([A-Za-z_]\w*)/g, (_, a, b) => {
      assert.ok(Object.hasOwn(values, a ?? b)); return values[a ?? b];
    });
}
function calculate(scale) {
  sandbox.__batterySummaries = {};
  for (let day = 0; day < 3; day++) {
    const raw = { id: 'synthetic-' + day, ended: true, truncated: false, pts: points(day) };
    vm.runInContext(bridgeScript('task', { literal: JSON.stringify(raw) }), sandbox);
  }
  return JSON.parse(vm.runInContext(bridgeScript('source', {
    scale, nominal: JSON.stringify({ v: 72, ah: 60, kwh: 4.32, src: 'manual', series: 20 }), samples: '[]', opts: '{}',
  }), sandbox));
}
check('summary kWh/average/peak power and nested energy project once; raw evidence survives', () => {
  const raw = summary(), before = JSON.stringify(raw), out = C.projectDisplay(raw, 2);
  for (const key of ['kwh', 'avgW', 'peakW', 'estimatedKwh', 'totalKwh']) near(out[key], raw[key] * 2);
  for (const key of ['observedKwh', 'estimatedKwh', 'totalKwh', 'avgW']) near(out.energyRepair[key], raw.energyRepair[key] * 2);
  assert.ok(out.energyRepair.repairs.length);
  const a = raw.energyRepair.repairs[0], b = out.energyRepair.repairs[0];
  near(b.estimatedKwh, a.estimatedKwh * 2); near(b.start.a, a.start.a * 2); near(b.start.w, a.start.w * 2);
  assert.equal(b.start.v, a.start.v); assert.equal(b.start.soc, a.start.soc); assert.equal(b.minutes, a.minutes);
  assert.equal(JSON.stringify(raw), before); assert.equal(out.pts, raw.pts);
  assert.deepEqual(plain(C.projectDisplay(out, 2)), plain(out));
  assert.deepEqual(plain(C.projectDisplay(out, 1)), plain(raw));
  near(C.energyOf(out).totalKwh, C.energyOf(raw).totalKwh * 2);
});
check('Ah aggregate and every repair envelope use the same display units', () => {
  const raw = C.aggregateHealth([summary(0), summary(1), summary(2)]);
  assert.ok(raw?.repairs?.length); const before = JSON.stringify(raw), out = C.projectDisplay(raw, 2);
  for (const key of ['ah', 'observedAh', 'estimatedAh', 'chargedAh', 'lowerAh', 'upperAh', 'ahLower', 'ahUpper']) near(out[key], raw[key] * 2);
  for (let i = 0; i < raw.repairs.length; i++) {
    const a = raw.repairs[i], b = out.repairs[i];
    for (const key of ['estimatedAh', 'lowerAh', 'upperAh', 'residual']) near(b[key], a[key] * 2);
    assert.deepEqual(plain(b.currentRange), plain(a.currentRange.map(x => x * 2)));
    for (const key of ['from', 'to', 'minutes', 'support', 'temperatureKnown']) assert.deepEqual(plain(b[key]), plain(a[key]));
  }
  for (const key of ['n', 'sessions', 'dSocSum', 'socCoverage', 'spread', 'estimatedFraction', 'estimatedAhFraction', 'observedMin', 'estimatedMin']) assert.equal(out[key], raw[key]);
  assert.equal(JSON.stringify(raw), before);
});
check('curve repair endpoints, health blocks, nulls, negative current and raw metadata are explicit', () => {
  const raw = { a: -3, w: -216, rawA: -3, rawPower: -216, v: 72, soc: 65, temp: 0, cf: 20,
    kwh: null, count: 9, nominal: { ah: 60, kwh: 4.32 }, blocks: [{ ah: 30 }],
    curveRepair: { repairs: [{ start: { a: 6, w: 432, rawA: 6, v: 72, soc: 30 }, end: { a: null, w: null }, estimatedAh: 1 }] } };
  const out = C.projectDisplay(raw, 2);
  assert.equal(out.a, -6); assert.equal(out.w, -432); assert.equal(out.blocks[0].ah, 60);
  assert.equal(out.curveRepair.repairs[0].start.a, 12); assert.equal(out.curveRepair.repairs[0].start.rawA, 6);
  for (const key of ['rawA', 'rawPower', 'v', 'soc', 'temp', 'cf', 'kwh', 'count', 'nominal']) assert.deepEqual(plain(out[key]), plain(raw[key]));
  assert.equal(out.curveRepair.repairs[0].end.a, null);
  for (const scale of [undefined, null, true, '2', 0, 3]) assert.deepEqual(plain(C.projectDisplay(raw, scale)), plain(raw));
});
check('actual WebView bridge keeps raw summaries and compares projected Ah to unchanged whole-pack 60Ah', () => {
  const one = calculate(1), two = calculate(2), again = calculate(1);
  assert.deepEqual(again, one); assert.deepEqual(two.summaries, one.summaries); assert.deepEqual(two.ocv, one.ocv);
  near(two.capacity.ah, 60); near(two.health.percent, 100); near(one.health.percent, 50);
  for (const id of Object.keys(one.summaries)) {
    near(two.summaries[id].health.ah, 30); near(two.displaySummaries[id].health.ah, 60);
    near(two.displaySummaries[id].energy.totalKwh, one.displaySummaries[id].energy.totalKwh * 2);
    near(two.displaySummaries[id].avgW, one.displaySummaries[id].avgW * 2);
    near(two.displaySummaries[id].peakW, one.displaySummaries[id].peakW * 2);
    assert.equal(two.displaySummaries[id].durMin, one.displaySummaries[id].durMin);
  }
});
check('a clipped sample window never becomes the full-session total', () => {
  const pts = Array.from({ length: 600 }, (_, i) => ({ t: now + i * 60000, w: 432, v: 72, a: 6, soc: 40, state: 1 }));
  for (const truncated of [false, true]) {
    sandbox.__batterySummaries = {};
    const raw = { id: 'window', ended: true, truncated, pts };
    vm.runInContext(bridgeScript('task', { literal: JSON.stringify(raw) }), sandbox);
    const row = sandbox.__batterySummaries.window;
    assert.equal(row.truncated, truncated);
    if (truncated) {
      for (const key of ['energy', 'kwh', 'energyRepair', 'totalKwh', 'health']) assert.equal(row[key], null, key);
      assert.equal(C.projectDisplay(row, 2).energy, null);
    } else {
      near(row.energy.totalKwh, 432 * 599 / 60000);
    }
  }
});
check('actual WebView bridge leaves empty and SOC-only capacity unknown in single and dual modes', () => {
  for (const scale of [1, 2]) for (const onlySoc of [false, true]) {
    sandbox.__batterySummaries = {};
    if (onlySoc) {
      const raw = { id: 'soc-only', ended: true, truncated: false,
        pts: points().map(({ t, soc }) => ({ t, soc, state: 1 })) };
      vm.runInContext(bridgeScript('task', { literal: JSON.stringify(raw) }), sandbox);
    }
    const result = JSON.parse(vm.runInContext(bridgeScript('source', {
      scale, nominal: JSON.stringify({ v: 72, ah: 60, kwh: 4.32, src: 'manual', series: 20 }), samples: '[]', opts: '{}',
    }), sandbox));
    assert.equal(result.capacity, null); assert.equal(result.health.percent, null);
    assert.equal(result.health.reason, 'no-data');
  }
});
check('UI consumes display copies once; raw chart projection and VIN/cache guards remain connected', () => {
  assert.ok(page.includes('data.displaySummaries[session.id]'));
  assert.ok(!page.includes('it * data.scale'));
  assert.ok(page.includes('batteryDisplayValue(it, key, scale)'));
  assert.ok(page.includes('couiHistoryNumber(it * scale, 2)'));
  assert.ok(store.includes('PanelStore.warmBatteryDisplay(context)'));
  assert.ok(store.includes('PanelStore.batteryDisplayScale(context, captured.vin)'));
  assert.ok(!store.includes('optBoolean(captured.vin)'));
  assert.ok(store.includes("val configRevision = rememberCouiBatteryConfigRevision(state)"));
  assert.match(store, /remember\(identity, range, displayScale, configRevision\)/);
  assert.match(store, /LaunchedEffect\(identity, range, refresh, state\.updatedAt, displayScale, configRevision\)/);
  assert.match(store, /key\.panelRevision != PanelStore\.revision\(\)/);
  assert.match(store, /NativeStore\.receiptState\(captured\) != 1/);
  assert.ok(store.includes('if (saved) ShellBridge.refreshNativeBatteryDisplay(context)'));
});
console.log('COUI dual battery projection: ' + passed + ' focused checks passed; synthetic inputs only.');
