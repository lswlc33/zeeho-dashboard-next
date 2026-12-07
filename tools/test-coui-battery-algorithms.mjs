// 只执行新 COUI 包实际嵌入的纯算法和 WebView 计算脚本；旧 dashboard 仅用于设计用例。
// 运行：node tools/test-coui-battery-algorithms.mjs（无需账号、Android、网络或 Gradle）。
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const sourceDir = new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url);
const algorithmUrl = new URL('../native-shared/src/commonMain/kotlin/io/github/lswlc33/zeehoshared/BatteryAnalysisAlgorithms.kt', import.meta.url);
const bridgeUrl = new URL('CouiBatteryStore.kt', sourceDir);
const kotlin = readFileSync(algorithmUrl, 'utf8');
const bridge = readFileSync(bridgeUrl, 'utf8');
const MIN = 60_000, DAY = 86_400_000;
const NOW = Date.UTC(2026, 10, 25, 12);
const BASE = NOW - 25 * DAY;
const OCV_BASE = NOW - 7 * DAY;
let passed = 0;
const failures = [];

function check(name, run) {
  try {
    run();
    passed++;
    console.log('PASS', name);
  } catch (error) {
    failures.push({ name, error });
    console.error('FAIL', name, '\n ', error.stack ?? error);
  }
}
function near(actual, expected, label = '', tolerance = 1e-8) {
  assert.ok(Number.isFinite(actual) && Math.abs(actual - expected) <= tolerance,
    `${label}: ${actual} != ${expected}`);
}
const plain = value => JSON.parse(JSON.stringify(value));

// Kotlin raw string 不处理反斜杠；只还原源文件明确使用的字面量美元转义。
assert.match(kotlin, /\bval\s+batteryAnalysisAlgorithmSource\s*:\s*String\b/);
assert.match(readFileSync(new URL('CouiBatteryAlgorithms.kt', sourceDir), 'utf8'), /get\(\)\s*=\s*batteryAnalysisAlgorithmSource/);
const pieces = [...kotlin.matchAll(/\bappend\(\s*"""([\s\S]*?)"""\s*\)/g)].map(match => match[1]);
assert.ok(pieces.length, '新包没有可提取的 append 三引号算法片段；不得回退执行旧目录算法');
const dollarEscape = "${'$'}";
for (const piece of pieces) {
  assert.doesNotMatch(piece.replaceAll(dollarEscape, ''), /\$(?:\{|[A-Za-z_])/,
    '嵌入的 JavaScript 尚有未转义 Kotlin 字符串插值');
}
const algorithm = pieces.map(piece => piece.replaceAll(dollarEscape, '$')).join('');

// 提取实际 Kotlin 普通字符串拼接，避免在测试中另写一份倍率/场次过滤公式。
function kotlinScript(name, values) {
  const marker = new RegExp(`\\bval\\s+${name}\\s*=`).exec(bridge);
  assert.ok(marker, `实际计算桥缺少 val ${name}；请跟随业务入口更新测试提取器`);
  let cursor = marker.index + marker[0].length;
  const chunks = [];
  const skip = () => { while (/\s/.test(bridge[cursor] ?? '') && cursor < bridge.length) cursor++; };
  for (;;) {
    skip();
    assert.equal(bridge[cursor++], '"', `${name} 必须是可核实的 Kotlin 字符串拼接`);
    let chunk = '', closed = false;
    while (cursor < bridge.length) {
      const character = bridge[cursor++];
      if (character === '"') { closed = true; break; }
      if (character !== '\\') { chunk += character; continue; }
      const escaped = bridge[cursor++];
      const escapes = { n: '\n', r: '\r', t: '\t', b: '\b', '"': '"', "'": "'", '\\': '\\', '$': '\u0001' };
      assert.ok(Object.hasOwn(escapes, escaped), `未支持的 Kotlin 转义：${escaped}`);
      chunk += escapes[escaped];
    }
    assert.ok(closed, `${name} 字符串未闭合`);
    chunks.push(chunk);
    skip();
    if (bridge[cursor] !== '+') break;
    cursor++;
  }
  return chunks.join('').replace(/\$(?:\{([A-Za-z_]\w*)\}|([A-Za-z_]\w*))/g, (_, braced, simple) => {
    const key = braced ?? simple;
    assert.ok(Object.hasOwn(values, key), `未提供实际桥脚本插值：${key}`);
    return values[key];
  }).replaceAll('\u0001', '$');
}
class FixedDate extends Date {
  constructor(...args) { super(...(args.length ? args : [NOW])); }
  static now() { return NOW; }
}
const sandbox = { Date: FixedDate };
sandbox.window = sandbox;
const context = vm.createContext(sandbox, { codeGeneration: { strings: false, wasm: false } });
new vm.Script(algorithm, { filename: fileURLToPath(algorithmUrl) }).runInContext(context, { timeout: 5000 });
const { CHG: C, CAPBOOK: B, OCV } = sandbox;

function curve({ from = 20, to = 50, q = 30, day = 0, temp = 25, voltage = 72, modern = true } = {}) {
  // 真值由独立的恒流积分定义：6A × 3min = 0.3Ah；电压不参与合成 SOC。
  const delta = 6 * 3 / 60 / q * 100;
  const count = Math.round((to - from) / delta);
  return Array.from({ length: count + 1 }, (_, i) => {
    const soc = from + i * delta, v = voltage + soc * 0.1;
    return { t: BASE + day * DAY + i * 3 * MIN, soc, v, a: 6, w: v * 6, temp, cf: i * 3,
      ...(modern ? { sampleVersion: 2, rawA: 6, state: 1, socSource: 'battery' } : {}) };
  });
}
function summarize(points) { return C.summarize(points, points.at(-1)?.t); }
function health(points) {
  const result = summarize(points);
  assert.ok(result?.health, '有效长度的采样应返回可审查的 health 结果');
  return result.health;
}
function rejected(points, label = '', reason = null) {
  const result = summarize(points);
  assert.ok(result, '拒绝容量时仍保留充电采样摘要');
  assert.equal(result.health, null, label);
  if (reason !== null) assert.equal(result.capWhy, reason, label);
  const independent = [0, 1, 2].map(day => {
    const pts = points.map(point => ({ ...point, t: point.t + day * DAY }));
    return { ...summarize(pts), pts, id: 'rejected-' + day, ended: true };
  });
  assert.equal(C.aggregateHealth(independent), null, '多场同类无效采样也不能产出聚合容量：' + label);
}
function session(options = {}) {
  const pts = curve(options);
  return { ...summarize(pts), pts, id: `synthetic-session-${options.day ?? 0}`, ended: true };
}
const sessions = count => Array.from({ length: count }, (_, day) =>
  session({ day, from: 20 + day % 3 * 10, to: 50 + day % 3 * 10 }));
const ledgerSession = (options = {}, ended = true) => ({
  id: `synthetic-session-${options.day ?? 0}`, ended, pts: curve(options),
});
function calculate({ ledger = [], scale = 1, nominal = { ah: 30, series: 20 }, samples = [], opts = {} } = {}) {
  vm.runInContext('window.__batterySummaries={}', context, { timeout: 1000 });
  for (const entry of ledger) {
    const source = kotlinScript('task', { literal: JSON.stringify(entry) });
    vm.runInContext(source, context, { timeout: 5000 });
  }
  const source = kotlinScript('source', {
    scale: String(scale), nominal: JSON.stringify(nominal),
    samples: JSON.stringify(samples), opts: JSON.stringify(opts),
  });
  return JSON.parse(vm.runInContext(source, context, { timeout: 5000 }));
}
const ledger = count => Array.from({ length: count }, (_, day) =>
  ledgerSession({ day, from: 20 + day % 3 * 10, to: 50 + day % 3 * 10 }));
const idle = (minutes, patch = {}) => ({
  t: OCV_BASE + minutes * MIN, soc: 50, v: 78, a: 0, state: 0, pwr: 0, ...patch,
});
// 每天先骑行再停车，静置段 SOC 不变；不能靠锁车期间虚构 SOC 持续上涨凑覆盖面。
const restSessions = [80, 65, 50, 35, 20].flatMap((soc, day) => {
  const at = OCV_BASE + day * DAY, voltage = 72 + soc * 0.1;
  return [{ t: at - 2 * MIN, soc, v: voltage - 1, a: -3, state: 0, pwr: 1 },
    ...[0.2, 0.1, 0.03, 0, -0.01].map((offset, i) => ({
      t: at + i * 5 * MIN, soc, v: voltage + offset, a: 0, state: 0, pwr: 0,
    }))];
});
const dynamic = Array.from({ length: 6 }, (_, i) => ({
  t: OCV_BASE + 5 * DAY + i * 2 * MIN, soc: 40 + i * 5, v: 85 + i, a: 8, state: 1, pwr: 1,
}));
const ocvSamples = [...restSessions, ...dynamic];
const packedOcv = points => points.map(p => [p.t, p.soc, p.v, p.a, p.state, p.pwr]);

console.log('算法来源:', fileURLToPath(algorithmUrl));
console.log('算法 SHA-256:', createHash('sha256').update(algorithm).digest('hex'));
console.log('桥接来源:', fileURLToPath(bridgeUrl));
console.log('桥接 SHA-256:', createHash('sha256').update(bridge).digest('hex'));

check('实际包源码加载：导出纯计算入口，WebView 使用同一嵌入字符串', () => {
  for (const name of ['summarize', 'aggregateHealth', 'energyOf', 'usageOf']) assert.equal(typeof C?.[name], 'function', name);
  assert.equal(typeof B?.healthEstimate, 'function');
  for (const name of ['estimate', 'prepare', 'classify']) assert.equal(typeof OCV?.[name], 'function', name);
  assert.match(bridge, /batteryEvaluate\(couiBatteryAlgorithmSource\s*\+/);
  assert.match(bridge, /batteryEvaluate\(preparedTask\)/);
  assert.match(bridge, /batteryEvaluate\(preparedSource\)/);
  assert.equal(typeof sandbox.fetch, 'undefined');
  assert.equal(typeof sandbox.Store, 'undefined');
});
check('30Ah 恒流积分与充电电压解耦，Wh 不冒充 Ah 或健康度', () => {
  const low = summarize(curve()), high = summarize(curve({ voltage: 90 }));
  near(low.health.ah, 30); near(high.health.ah, 30);
  near(low.health.observedAh, 9); near(low.health.chargedAh, 9);
  assert.notEqual(low.kwh, high.kwh);
  assert.equal(low.cap, null); assert.equal(low.health.kwh, null); assert.equal(low.health.soh, null);
});
check('缺少整个窗口的电流或功率拒绝输出容量', () => {
  for (const patch of [{ rawA: null, a: null }, { w: null }, { w: 0 }, { socSource: 'unknown' }]) {
    rejected(curve().map(p => ({ ...p, ...patch })), JSON.stringify(patch));
  }
});
check('逆流和未知充电状态拒绝进入健康积分', () => {
  for (const patch of [{ rawA: -6, a: -6, w: -400 }, { state: -1 }, { state: 0 }]) {
    rejected(curve().map(p => ({ ...p, ...patch })), JSON.stringify(patch));
  }
});
check('局部缺测分割窗口，不拿全窗 SOC 作分母或无证据补电荷', () => {
  const result = health(curve({ to: 60 }).map((p, i) => i >= 15 && i <= 20 ? { ...p, w: null } : p));
  assert.equal(result.usable, true); near(result.ah, 30);
  assert.ok(result.dSoc < 40); assert.ok(result.blocks.length >= 2);
  assert.equal(result.spanCov, 1); assert.equal(result.estimatedAh, 0);
});
check('显式断点、逆流点和未知状态不跨越，剩余有效段仍保留', () => {
  for (const patch of [{ gap: true }, { healthGap: true }, { state: -1 }, { rawA: -6, a: -6, w: -400 }]) {
    const result = health(curve({ to: 60 }).map((p, i) => i === 20 ? { ...p, ...patch } : p));
    assert.equal(result.usable, true); near(result.ah, 30);
    assert.ok(result.dSoc < 40); assert.equal(result.estimatedAh, 0);
  }
});
check('电流冲突、SOC 跳变和乱序时间不伪装连续完整采样', () => {
  rejected(curve().map(p => ({ ...p, currentConflict: true })), 'current conflict', 'current-conflict');
  const jump = health(curve().map((p, i) => i >= 10 ? { ...p, soc: p.soc + 10 } : p));
  assert.ok(jump.caveats.includes('soc-jump')); assert.ok(jump.blocks.length >= 2);
  rejected([...curve()].reverse(), 'out of order', 'time-invalid');
});
check('只取20–80%中段，满电平台和等待时间不增加估算容量', () => {
  rejected(curve({ from: 85, to: 100 }), 'high SOC tail');
  const whole = health(curve({ from: 20, to: 100 })); near(whole.ah, 30); assert.equal(whole.s1, 80);
  const pts = curve(), last = pts.at(-1);
  const tail = [...pts, ...Array.from({ length: 5 }, (_, i) => ({ ...last, t: last.t + (i + 1) * 3 * MIN }))];
  near(health(tail).ah, 30);
});
check('单场先给低置信度容量参考，三场提升证据等级，五场满足稳定门槛', () => {
  const one = C.aggregateHealth(sessions(1));
  near(one.ah, 30); assert.equal(one.n, 1); assert.equal(one.classification, 'reference');
  const oneHealth = B.healthEstimate(one, { ah: 30 });
  near(oneHealth.percent, 100); assert.equal(oneHealth.reason, 'reference'); assert.equal(oneHealth.classification, 'reference');
  const missingSpec = B.healthEstimate(one, {});
  assert.equal(missingSpec.percent, null); assert.equal(missingSpec.reason, 'no-spec');
  const shallow = C.aggregateHealth([session({ from: 40, to: 50 })]);
  near(shallow.ah, 30); assert.equal(shallow.n, 1); assert.equal(shallow.classification, 'reference');
  const three = C.aggregateHealth(sessions(3)); near(three.ah, 30); assert.equal(three.n, 3); assert.equal(three.classification, 'estimate');
  const five = C.aggregateHealth(sessions(5)); near(five.ah, 30); assert.equal(five.n, 5); assert.equal(five.solid, true);
});
check('重复会话及重叠窗口不能刷出三场独立证据', () => {
  const first = session();
  const repeated = C.aggregateHealth([first, first, first]);
  assert.ok(repeated); assert.equal(repeated.classification, 'reference'); assert.ok(repeated.n < 3);
  const copies = [0, 1, 2].map(i => ({ ...first, id: `copy-${i}`, s: first.s + i * MIN, e: first.e + i * MIN }));
  const overlapping = C.aggregateHealth(copies);
  assert.ok(overlapping); assert.equal(overlapping.classification, 'reference'); assert.ok(overlapping.n < 3);
});
check('浅充需要总涨幅与 SOC 覆盖，重复同一窄区间不足', () => {
  assert.equal(C.aggregateHealth(Array.from({ length: 8 }, (_, day) => session({ day, from: 40, to: 50 }))), null);
  const varied = C.aggregateHealth(Array.from({ length: 6 }, (_, day) => session({ day, from: 20 + day * 10, to: 30 + day * 10 })));
  near(varied.ah, 30); assert.equal(varied.dSocSum, 60); assert.equal(varied.socCoverage, 60);
});
check('异常容量剔除后重查证据数量，不能让离群场凑门槛', () => {
  const good = sessions(5), bad = session({ day: 10, q: 90 });
  const aggregate = C.aggregateHealth([...good, bad]); near(aggregate.ah, 30);
  assert.equal(aggregate.n, 5); assert.equal(aggregate.rejected, 1);
  const insufficient = C.aggregateHealth([...good.slice(0, 2), bad]);
  assert.ok(insufficient); assert.equal(insufficient.classification, 'reference'); assert.ok(insufficient.n < 3);
});
check('0℃有效，未知温度降低稳定性，不混不同温区或电流来源', () => {
  assert.equal(health(curve({ temp: 0 })).tempMin, 0);
  assert.equal(C.aggregateHealth(Array.from({ length: 5 }, (_, day) => session({ day, temp: null }))).solid, false);
  const mixedTemperature = C.aggregateHealth([20, 30, 39].map((temp, day) => session({ temp, day })));
  assert.ok(mixedTemperature); assert.equal(mixedTemperature.classification, 'reference'); assert.ok(mixedTemperature.n < 3);
  const mixedSource = C.aggregateHealth([session({ day: 1 }), session({ day: 2 }), session({ day: 3, modern: false })]);
  assert.ok(mixedSource); assert.equal(mixedSource.classification, 'reference'); assert.ok(mixedSource.n < 3);
});
check('健康百分比需要有效聚合与额定Ah，口径未核实则降级展示', () => {
  const cap = C.aggregateHealth(sessions(5));
  const result = B.healthEstimate(cap, { ah: 30 }); near(result.percent, 100);
  assert.equal(result.reason, 'estimate'); assert.equal(result.confidence, 'estimated');
  assert.equal(result.stable, false); assert.ok(result.caveats.length > 0);
  const reference = B.healthEstimate({ ...cap, n: 1 }, { ah: 30 });
  near(reference.percent, 100); assert.equal(reference.classification, 'reference');
  const missingSpec = B.healthEstimate(cap, { kwh: 2.22 });
  assert.equal(missingSpec.percent, null); assert.equal(missingSpec.reason, 'no-spec');
});
check('健康百分比不钳100，缺补算证据不能伪装已验证', () => {
  const cap = C.aggregateHealth(sessions(5));
  const over = B.healthEstimate({ ...cap, ah: 33, source: 'raw-current', measurementSide: 'battery' }, { ah: 30 });
  near(over.percent, 100); assert.equal(over.reason, 'range');
  assert.equal(B.healthEstimate({ ...cap, estimatedMin: 5, estimatedFraction: 0.1, repairs: [] }, { ah: 30 }).reason, 'unverified');
});
check('真实 WebView 桥：单组30Ah、双电60Ah，整包额定容量不再乘二', () => {
  const raw = ledger(5), nominal = { ah: 60, series: 20 };
  const before = JSON.stringify({ raw, nominal });
  const single = calculate({ ledger: raw, nominal: { ah: 30, series: 20 }, scale: 1 });
  const dual = calculate({ ledger: raw, nominal, scale: 2 });
  near(single.capacity.ah, 30); near(single.health.percent, 100);
  near(dual.capacity.ah, 60); near(dual.health.percent, 100);
  for (const key of ['observedAh', 'estimatedAh', 'chargedAh', 'lowerAh', 'upperAh', 'ahLower', 'ahUpper']) {
    near(dual.capacity[key], single.capacity[key] * 2, key);
  }
  near(dual.capacity.observedMin, single.capacity.observedMin);
  near(dual.capacity.socCoverage, single.capacity.socCoverage);
  for (const row of Object.values(dual.summaries)) near(row.health.ah, 30, '原始场次不回写倍率');
  assert.equal(JSON.stringify({ raw, nominal }), before);
});
check('真实 WebView 桥：倍率开关幂等，整包规格错误会显示越界而非钳值', () => {
  const raw = ledger(5);
  near(calculate({ ledger: raw, scale: 1 }).capacity.ah, 30);
  const wrongNominal = calculate({ ledger: raw, scale: 2 });
  near(wrongNominal.health.percent, 100); assert.equal(wrongNominal.health.reason, 'range');
  near(calculate({ ledger: raw, scale: 1 }).capacity.ah, 30);
});
check('真实 WebView 桥：进行中场次不计入健康聚合', () => {
  const unfinished = calculate({ ledger: ledger(3).map(s => ({ ...s, ended: false })) });
  assert.equal(unfinished.capacity, null);
  assert.ok(Object.values(unfinished.summaries).every(s => s.health === null));
  const mixed = calculate({ ledger: [...ledger(5), ledgerSession({ day: 10 }, false)] });
  assert.equal(mixed.capacity.n, 5); near(mixed.capacity.ah, 30);
});
check('真实 WebView 桥：截断会话保留展示摘要但不能增加健康证据', () => {
  const truncated = calculate({ ledger: ledger(3).map(s => ({ ...s, truncated: true })) });
  assert.equal(truncated.capacity, null);
  assert.ok(Object.values(truncated.summaries).every(s => s.health === null));
});
check('OCV 静置曲线：五个真实停车段覆盖60%SOC，动态点保留但低权重', () => {
  const result = OCV.estimate(ocvSamples, 20);
  assert.equal(result.confidence, 'high'); assert.equal(result.points, 36);
  assert.equal(result.staticPoints, 15); assert.equal(result.dynamicPoints, 21); assert.equal(result.staticSocSpan, 60);
  const mixed = result.curve.find(p => p.soc === 50);
  assert.equal(mixed.source, 'mixed'); assert.equal(mixed.staticN, 3); assert.equal(mixed.dynamicN, 4);
  near(mixed.rawV, 77); assert.ok(mixed.fitV < 80);
  assert.ok(result.curve.every(p => p.cellV !== null));
});
check('OCV 静置计时不继承之前的充电或骑行时间', () => {
  for (const patch of [{ state: 1, pwr: 1, a: 8 }, { state: 0, pwr: 1, a: -3 }]) {
    const prepared = OCV.prepare([idle(0, patch), idle(10), idle(15), idle(20)]);
    assert.equal(prepared[0].source, 'dynamic'); assert.equal(prepared[1].idleMs, 0);
    assert.equal(prepared[1].source, 'low-load'); assert.equal(prepared[2].idleMs, 5 * MIN);
    assert.equal(prepared[3].idleMs, 10 * MIN); assert.equal(prepared[3].source, 'static');
  }
});
check('OCV 长缺口及 SOC 跳变重新静置计时，锁车涨电不冒充静置', () => {
  const short = OCV.prepare([idle(0), idle(5), idle(20)]);
  assert.equal(short.at(-1).source, 'static'); assert.equal(short.at(-1).idleMs, 20 * MIN);
  const long = OCV.prepare([idle(0), idle(5), idle(21), idle(26), idle(31)]);
  assert.equal(long[2].idleMs, 0); assert.equal(long[2].source, 'low-load'); assert.equal(long.at(-1).source, 'static');
  const socJump = OCV.prepare([idle(0), idle(5), idle(10, { soc: 55 }), idle(15, { soc: 55 })]);
  assert.equal(socJump[2].idleMs, 0); assert.equal(socJump.at(-1).source, 'low-load');
  const rising = Array.from({ length: 13 }, (_, i) => idle(i * 12, { soc: 20 + i * 5, v: 71 + i * 0.75, a: 0.1 }));
  assert.equal(OCV.estimate(rising).staticPoints, 0); assert.equal(OCV.estimate(rising).confidence, 'low');
});
check('OCV 未知状态、缺电流或高电流不成为静置，保留电压动态参考', () => {
  for (const patch of [{ state: -1 }, { state: null }, { state: true }, { pwr: -1 }, { pwr: null },
    { a: null }, { a: NaN }, { a: '' }, { a: true }, { a: -3 }, { state: 2 }]) {
    const result = OCV.estimate([0, 5, 10].map(t => idle(t, patch)));
    assert.equal(result.staticPoints, 0, JSON.stringify(patch)); assert.equal(result.points, 3);
    assert.equal(result.curve[0].source, 'dynamic');
    assert.equal(OCV.classify(idle(0, patch), 20 * MIN).source, 'dynamic');
  }
});
check('OCV 非法时间和坏电压是断点，过滤不能拼回连续静置', () => {
  for (const t of [null, 0, -1, NaN, Infinity, true, ' ', OCV_BASE + 0.5, Number.MAX_SAFE_INTEGER + 1, NOW + DAY]) {
    const prepared = OCV.prepare([idle(0), idle(5, { t }), idle(10), idle(15)]);
    assert.equal(prepared.length, 3, String(t));
    assert.equal(prepared.find(p => p.t === OCV_BASE + 10 * MIN).idleMs, 0);
    assert.equal(prepared.at(-1).source, 'low-load');
  }
  const voltage = OCV.prepare([idle(0), idle(5, { v: null }), idle(10), idle(15)]);
  assert.equal(voltage.find(p => p.t === OCV_BASE + 10 * MIN).idleMs, 0);
});
check('OCV 重复冲突时间戳或乱序不能用排序抹掉断点', () => {
  const duplicate = OCV.prepare([idle(0), idle(5), idle(10), idle(10, { state: 1, pwr: 1, a: 8 }), idle(15), idle(20)]);
  assert.equal(duplicate.some(p => p.t === OCV_BASE + 10 * MIN), false);
  assert.equal(duplicate.find(p => p.t === OCV_BASE + 15 * MIN).idleMs, 0);
  assert.equal(duplicate.at(-1).source, 'low-load');
  const reversed = OCV.prepare([idle(0), idle(10), idle(5), idle(15), idle(20)]);
  assert.equal(reversed.find(p => p.t === OCV_BASE + 15 * MIN).idleMs, 0);
  assert.equal(reversed.at(-1).source, 'low-load');
});
check('OCV 截断或降级历史禁用静置推断，保留动态曲线且置信度封顶 low', () => {
  for (const opts of [{ truncated: true }, { degraded: true }, { degraded: 'unreadable' }, { truncated: true, degraded: true }]) {
    const result = OCV.estimate(ocvSamples, 20, opts);
    assert.equal(result.staticPoints, 0); assert.equal(result.dynamicPoints, ocvSamples.length);
    assert.equal(result.points, ocvSamples.length); assert.equal(result.confidence, 'low');
    assert.ok(result.curve.length >= 5); assert.ok(result.curve.every(p => p.staticN === 0 && p.dynamicN === p.n));
    assert.equal(OCV.classify(idle(0), 20 * MIN, opts).source, 'low-load');
    assert.equal(result.truncated, opts.truncated === true); assert.equal(result.degraded, !!opts.degraded);
  }
});
check('真实 WebView 桥：OCV 六列原始采样映射及 degraded/truncated 传参生效', () => {
  const expected = plain(OCV.estimate(ocvSamples, 20));
  const actual = calculate({ samples: packedOcv(ocvSamples), nominal: { series: 20 } });
  assert.deepEqual(actual.ocv, expected);
  const limited = calculate({ samples: packedOcv(ocvSamples), nominal: { series: 20 }, opts: { truncated: true, degraded: true } });
  assert.equal(limited.ocv.staticPoints, 0); assert.equal(limited.ocv.confidence, 'low');
  assert.equal(limited.ocv.points, ocvSamples.length); assert.equal(limited.ocv.truncated, true);
});
check('OCV 动态样本低置信度，未知串数不输出伪单体电压', () => {
  const result = OCV.estimate(dynamic);
  assert.equal(result.confidence, 'low'); assert.equal(result.staticPoints, 0);
  assert.ok(result.curve.every(p => p.cellV === null));
  assert.ok(OCV.estimate(restSessions).curve.every(p => p.cellV === null));
  const known = OCV.estimate(restSessions, 20);
  assert.ok(known.curve.every(p => Math.abs(p.cellV - p.fitV / 20) <= 0.001));
});
check('OCV 单调拟合与样本不足边界', () => {
  const noisy = OCV.estimate([idle(0, { soc: 20, v: 80 }), idle(60, { soc: 25, v: 79.5 }), idle(120, { soc: 30, v: 81 })], 20);
  assert.ok(noisy.curve.every((p, i, rows) => i === 0 || p.fitV >= rows[i - 1].fitV));
  assert.equal(noisy.staticPoints, 0);
  for (const points of [[], [idle(0)], [idle(0), idle(5)]]) assert.equal(OCV.estimate(points).confidence, 'insufficient');
});

console.log(`\nCOUI 电池算法：${passed} 项通过，${failures.length} 项失败。数据均为纯内存合成采样。`);
if (failures.length) process.exitCode = 1;
