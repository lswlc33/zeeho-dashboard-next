package io.github.lswlc33.zeehoshared

/** 复用旧面板 chargelog.js/capbook.js/ocv.js 的纯计算函数；不带存储、网络与账号操作。 */
val batteryAnalysisAlgorithmSource: String by lazy { buildString {
append("""window.CHG=(()=>{const MAX_PTS=600,MAX_RECORD_GAP_MS=300000;const num=v=>v===null||v===undefined||v===''||!Number.isFinite(Number(v))?null:Number(v);
  const HEALTH_VERSION = 2;
  const REPAIR_VERSION = 1;
  const HEALTH_POLICY = Object.freeze({ minSoc: 20, maxSoc: 80, minDelta: 5, minMinutes: 10,
    minSessions: 3, minTotalDelta: 60, minSocCoverage: 30, stableSessions: 5,
    repairMaxMinutes: 15, repairMaxFraction: 0.2, recentDays: 90, recentSessions: 20 });
  const ENERGY_REPAIR_VERSION = 1;
  // 展示能量单独核验：允许稀疏轮询与5分钟边界抖动，但绝不扩大Ah健康参考的15分钟/20%规则。
  const ENERGY_REPAIR_POLICY = Object.freeze({ maxMinutes: 60, supportMaxMinutes: 6,
    clockToleranceMinutes: 2, powerSpread: 0.15 });
  const ENERGY_POINT_META = ['sampleVersion', 'rawA', 'rawPower', 'currentConflict', 'currentSource',
    'socSource', 'powerSource', 'source', 'timeBasis', 'measurementSide', 'sessionId', 'segmentId',
    'ownerId', 'ownerUid', 'vin', 'clearAt', 'generation'];
  function integrate(list) {
    let wh = 0;
    let coveredMin = 0;
    let peakW = null;
    let absWh = 0;
    // 持久统计只积分原始采样，绝不读当前页面的 VIN 或双电开关。
    const rate = 1;
    for (let i = 1; i < list.length; i++) {
      const a = list[i - 1];
      const b = list[i];
      const wa = num(a.w);
      const wb = num(b.w);
      if (wa === null || wb === null) continue;
      const dtH = (b.t - a.t) / 3600000;
      if (dtH <= 0 || dtH > MAX_RECORD_GAP_MS / 3600000 || b.gap) continue;
      // 放电时段功率为负（接口电流带符号），充入电量只认正向部分；
      // 取平均值再判号会把"一段充电里混入的放电"算成充电，这里按梯形均值截断到 0。
      const w = Math.max(0, (wa + wb) / 2) * rate;
      wh += w * dtH;
      absWh += w * dtH;
      coveredMin += dtH * 60;
      const pick = Math.max(Math.abs(wa), Math.abs(wb)) * rate;
      if (peakW === null || pick > peakW) peakW = pick;
    }
    return {
      wh,
      coveredMin,
      avgW: coveredMin > 0 ? absWh / (coveredMin / 60) : null,
      peakW,
    };
  }

  /**
   * 同一连续 SOC 窗口的电流积分参考（Ah），不是可放出能量或 SOH。
   * SOC 是否电荷分数、传感器测量端、车云同步都未获证实；旧 a 还可能由 P/V 派生。
   * Ah/SOC 还可能只反映 BMS 内部容量标定，不能独立确证 SOH；20–80 是保守窗口而非 CV 阈值。
   * 中段/跳变阈值仅用于保守筛选，不能换算成「误差只有百分之几」。
   */
  const healthBase = () => ({ version: HEALTH_VERSION, repairVersion: REPAIR_VERSION,
    kind: 'charge-capacity-reference', classification: 'no-data', cap: null, kwh: null, soh: null, fullEnergyWh: null, usable: false, why: 'nodata' });
  const temperatureBand = t => t === null ? 'unknown' : t < 10 ? 'cold' : t > 40 ? 'hot' : 'moderate';
  function healthPoint(p, index) {
    const modern = p?.sampleVersion === HEALTH_VERSION, raw = num(p?.rawA);
    // 健康摘要保持原始口径，双电仅在按 VIN 读取结果时投影。
    const rate = 1;
    const aBase = modern && raw !== null ? raw : num(p?.a);
    const wBase = num(p?.w);
    return { index, t: num(p?.t), soc: num(p?.soc),
      a: aBase === null ? null : aBase * rate,
      v: num(p?.v), w: wBase === null ? null : wBase * rate, cf: num(p?.cf), state: p?.state,
      source: modern ? raw !== null ? 'raw-current' : 'derived-current' : 'legacy-unknown',
      socSource: modern ? p.socSource : 'unknown', temp: num(p?.temp),
      valid: !!p && (!modern || p.socSource === 'battery' || p.socSource === 'home-aligned')
        && (p.state === undefined && !modern || p.state === 1) };
  }
  const completeHealthPoint = (p, wholeRange = false) => !!p && p.valid && p.t > 0 && p.soc !== null
    && p.soc >= (wholeRange ? 0 : HEALTH_POLICY.minSoc) && p.soc <= (wholeRange ? 100 : HEALTH_POLICY.maxSoc)
    && p.a > 0 && p.w > 0;
  const softHealthGap = p => ['time', 'missing-readings'].includes(p?.gapReason);
  function healthBoundary(a, b, raw) {
    if (raw[b.index]?.healthGap || raw[b.index]?.gapReason && !softHealthGap(raw[b.index])) return 'explicit-gap';
    if (raw[b.index]?.gap && !softHealthGap(raw[b.index])) return 'legacy-gap-unclassified';
    if (a.t >= b.t) return 'time-invalid';
    if (a.source !== b.source || a.socSource !== b.socSource) return 'source-change';
    if (a.cf !== null && b.cf !== null && b.cf < a.cf) return 'session-reset';
    for (const key of ['sessionId', 'segmentId', 'ownerId', 'ownerUid', 'vin', 'clearAt', 'generation']) {
      if (raw[a.index]?.[key] !== raw[b.index]?.[key]) return 'identity-or-session-change';
    }
    const rise = b.soc - a.soc, dt = (b.t - a.t) / 60000;
    if (rise < 0 || rise > Math.max(3, 1.5 * dt)) return 'soc-jump';
    return '';
  }

  /** 只补派生区间：每侧按真实时长搜索支持，不用容量或 SOC 反推电流来证明自己。 */
  function repairInterval(points, raw, left, right, wholeRange = false) {
    const a = points[left], b = points[right];
    const collect = (index, direction) => {
      const out = [points[index]];
      for (let n = 1; n < 32; n++) {
        const p = points[index + direction * n], last = out.at(-1);
        if (!completeHealthPoint(p, wholeRange)) return null;
        const x = direction < 0 ? p : last, y = direction < 0 ? last : p;
        if (y.t <= x.t || y.t - x.t > MAX_RECORD_GAP_MS || healthBoundary(x, y, raw)) return null;
        out.push(p);
        if (out.length >= 3 && Math.abs(p.t - out[0].t) >= 2 * 60000) return direction < 0 ? out.reverse() : out;
      }
      return null;
    };
    const lhs = collect(left, -1), rhs = collect(right, 1);
    if (!lhs || !rhs) return null;
    const support = [...lhs, ...rhs], before = lhs.at(-2), after = rhs[1];
    const minutes = (b.t - a.t) / 60000;
    const dl = (a.t - lhs[0].t) / 60000, dr = (rhs.at(-1).t - b.t) / 60000;
    if (minutes <= 0 || minutes > HEALTH_POLICY.repairMaxMinutes) return null;
    if (support.some(p => p.state !== 1 || p.source !== a.source || p.socSource !== a.socSource
      || p.v === null || p.v <= 0 || raw[p.index]?.currentConflict === true)) return null;
    if (healthBoundary(before, a, raw) || healthBoundary(a, b, raw) || healthBoundary(b, after, raw)) return null;
    // 同一已充时钟连续，才认为没有重插；缺这个证据的旧段仍保留两侧，不猜跨口。
    if (support.some(p => p.cf === null) || Math.abs(b.cf - a.cf - minutes) > 2
      || Math.abs(a.cf - lhs[0]""")
append(""".cf - dl) > 2 || Math.abs(rhs.at(-1).cf - b.cf - dr) > 2) return null;
    const knownTemp = support.every(p => p.temp !== null), unknownTemp = support.every(p => p.temp === null);
    if (!knownTemp && !unknownTemp || knownTemp && Math.max(...support.map(p => p.temp)) - Math.min(...support.map(p => p.temp)) > 5) return null;
    // 中间只允许缺 I/P；未知状态、缺 SOC、明确断点、身份/时钟变化都是不可修补边界。
    for (let i = left + 1; i < right; i++) {
      const p = points[i], previous = points[i - 1];
      if (!p.valid || p.state !== 1 || p.soc === null || p.soc < a.soc || p.soc > b.soc
        || p.t <= previous.t || p.cf === null || p.cf < previous.cf || p.soc < previous.soc
        || Math.abs(p.cf - a.cf - (p.t - a.t) / 60000) > 2
        || p.a !== null && (p.a <= 0 || Math.abs(p.a - (a.a + (b.a - a.a) * (p.t - a.t) / (b.t - a.t))) > Math.max(a.a, b.a) * 0.15)
        || p.v !== null && (p.v <= 0 || Math.abs(p.v - (a.v + (b.v - a.v) * (p.t - a.t) / (b.t - a.t))) > Math.max(a.v, b.v) * 0.03)
        || p.w !== null && (p.w <= 0 || Math.abs(p.w - (a.w + (b.w - a.w) * (p.t - a.t) / (b.t - a.t))) > Math.max(a.w, b.w) * 0.15)
        || raw[i]?.currentConflict
        || raw[i]?.healthGap || raw[i]?.gap && !softHealthGap(raw[i])
        || raw[i]?.gapReason && !softHealthGap(raw[i]) || p.socSource !== a.socSource
        || knownTemp && (p.temp === null || Math.max(p.temp, ...support.map(x => x.temp)) - Math.min(p.temp, ...support.map(x => x.temp)) > 5)
        || unknownTemp && p.temp !== null) return null;
      for (const key of ['sessionId', 'segmentId', 'ownerId', 'ownerUid', 'vin', 'clearAt', 'generation']) {
        if (raw[i]?.[key] !== raw[left]?.[key]) return null;
      }
    }
    if (right > left + 1 && (points[right - 1].soc > b.soc || points[right - 1].cf > b.cf)) return null;
    const currents = support.map(p => p.a), center = median(currents), volts = support.map(p => p.v);
    const powers = support.map(p => p.w);
    if ((Math.max(...currents) - Math.min(...currents)) / center > 0.15
      || (Math.max(...powers) - Math.min(...powers)) / median(powers) > 0.15
      || (Math.max(...volts) - Math.min(...volts)) / median(volts) > 0.03) return null;
    const xs = support.map(p => (p.t - a.t) / 60000), xm = xs.reduce((s, x) => s + x, 0) / xs.length;
    const ym = currents.reduce((s, x) => s + x, 0) / currents.length;
    const slope = xs.reduce((s, x, i) => s + (x - xm) * (currents[i] - ym), 0)
      / xs.reduce((s, x) => s + (x - xm) ** 2, 0);
    const residual = Math.max(...xs.map((x, i) => Math.abs(currents[i] - (ym + slope * (x - xm)))));
    if (residual / center > 0.05) return null;
    const rate = median([(a.soc - lhs[0].soc) / dl, (rhs.at(-1).soc - b.soc) / dr]);
    if (Math.abs((b.soc - a.soc) - rate * minutes) > 2 + Math.abs(rate * minutes) * 0.35) return null;
    // 缺P但I仍存在时仍按实际I积分，不能用两端直线覆盖中间已有读数。
    let estimatedAh = 0;
    const currentAt = p => p.a !== null ? p.a : a.a + (b.a - a.a) * (p.t - a.t) / (b.t - a.t);
    for (let i = left + 1; i <= right; i++) {
      estimatedAh += (currentAt(points[i - 1]) + currentAt(points[i])) / 2
        * (points[i].t - points[i - 1].t) / 3600000;
    }
    // observedAh只计完整有效样本区间；estimatedAh为缺字段/缺时段经条件核验后的补算区间。
    // 这是局部趋势情景包络，不是置信区间；未观测的跳变仍可能超出包络。
    const margin = Math.max(center * 0.05, residual, Math.abs(slope) * minutes / 2);
    const inside = points.slice(left, right + 1).map(currentAt);
    return { from: a.t, to: b.t, minutes, estimatedAh,
      lowerAh: Math.max(0, Math.min(...currents, ...inside) - margin) * minutes / 60,
      upperAh: (Math.max(...currents, ...inside) + margin) * minutes / 60,
      method: 'local-linear', support: support.map(p => p.t), temperatureKnown: knownTemp,
      currentRange: [Math.min(...currents), Math.max(...currents)], residual,
      boundKind: 'local-trend-envelope-not-confidence' };
  }

  /** 能量补算只消费同场次的原始证据，不回写采样点、不进入capacityOf或长期实测能源账。 */
  function energyBoundary(a, b, raw) {
    const boundary = healthBoundary(a, b, raw);
    if (boundary) return boundary;
    if (a.state !== 1 || b.state !== 1) return 'unknown-or-stopped';
    if (a.cf === null || b.cf === null || a.cf < 0 || b.cf < 0
      || Math.abs(b.cf - a.cf - (b.t - a.t) / 60000) > ENERGY_REPAIR_POLICY.clockToleranceMinutes) return 'charge-clock';
    for (const key of ['sampleVersion', 'currentSource', 'powerSource', 'source', 'timeBasis', 'measurementSide']) {
      if (raw[a.index]?.[key] !== raw[b.index]?.[key]) return 'source-change';
    }
    return '';
  }
  function completeEnergyPoint(p, raw) {
    if (!completeHealthPoint(p, true) || p.state !== 1 || p.cf === null || p.cf < 0 || !(p.v > 0)) return false;
    const value = raw[p.index];
    if (value?.currentConflict || value?.sampleVersion === HEALTH_VERSION
      && value.currentSource !== undefined && value.currentSource !== p.source) return false;
    // 即使旧桥没有currentConflict标记，已有电流/功率反证也不能被补算抹掉。
    return Math.abs(p.v * p.a - p.w) <= p.w * 0.2;
  }
  function energyRepairInterval(points, raw, left, right) {
    const a = points[left], b = points[right], minutes = (b.t - a.t) / 60000;
    if (!(minutes > 0 && minutes <= ENERGY_REPAIR_POLICY.maxMinutes)
      || !completeEnergyPoint(a, raw) || !completeEnergyPoint(b, raw) || energyBoundary(a, b, raw)) return null;
    const collect = (index, direction) => {
      const out = [points[index]];
      for (let n = 1; n < 32; n++) {
        const p = points[index + direction * n], last = out.at(-1);
        if (!completeEnergyPoint(p, raw)) return null;
        const x = direction < 0 ? p : last, y = direction < 0 ? last : p;
        if (y.t - x.t > ENERGY_REPAIR_POLICY.supportMaxMinutes * 60000 || energyBoundary(x, y, raw)) return null;
        out.push(p);
        if (out.length >= 3 && Math.abs(p.t - out[0].t) >= 2 * 60000) return direction < 0 ? out.reverse() : out;
      }
      return null;
    };
    const lhs = collect(left, -1""")
append("""), rhs = collect(right, 1);
    if (!lhs || !rhs) return null;
    const support = [...lhs, ...rhs];
    // 每点均核已充时钟相对起点，避免每条2分钟容差长期累加掩盖停充。
    if (support.some(p => !completeEnergyPoint(p, raw)
      || Math.abs(p.cf - a.cf - (p.t - a.t) / 60000) > ENERGY_REPAIR_POLICY.clockToleranceMinutes)) return null;
    const powers = support.map(p => p.w), currents = support.map(p => p.a), volts = support.map(p => p.v);
    if ((Math.max(...powers) - Math.min(...powers)) / median(powers) > ENERGY_REPAIR_POLICY.powerSpread
      || (Math.max(...currents) - Math.min(...currents)) / median(currents) > 0.15
      || (Math.max(...volts) - Math.min(...volts)) / median(volts) > 0.03) return null;
    const dl = (a.t - lhs[0].t) / 60000, dr = (rhs.at(-1).t - b.t) / 60000;
    const rate = median([(a.soc - lhs[0].soc) / dl, (rhs.at(-1).soc - b.soc) / dr]);
    if (Math.abs(b.soc - a.soc - rate * minutes) > 2 + Math.abs(rate * minutes) * 0.35) return null;
    const powerAt = p => p.w !== null ? p.w : a.w + (b.w - a.w) * (p.t - a.t) / (b.t - a.t);
    for (let i = left + 1; i < right; i++) {
      const p = points[i], value = raw[i];
      // 中间可以缺功率，但不能缺身份/状态/SOC/已充时钟，不能跨未知读数重插或逆流。
      if (!p.valid || p.state !== 1 || p.t <= 0 || p.soc === null || p.soc < a.soc || p.soc > b.soc
        || energyBoundary(points[i - 1], p, raw) || energyBoundary(p, b, raw)
        || Math.abs(p.cf - a.cf - (p.t - a.t) / 60000) > ENERGY_REPAIR_POLICY.clockToleranceMinutes
        || value?.currentConflict || p.a !== null && (p.a <= 0 || Math.abs(p.a - a.a) > median(currents) * 0.15)
        || p.v !== null && (p.v <= 0 || Math.abs(p.v - a.v) > median(volts) * 0.03)
        || p.w !== null && (p.w <= 0 || Math.abs(p.w - (a.w + (b.w - a.w) * (p.t - a.t) / (b.t - a.t))) > median(powers) * 0.15)) return null;
    }
    // 已存在的实测区间不重复补；只对未积分的相邻小区间用边界直线，绝不外推首尾。
    let estimatedWh = 0, estimatedMin = 0;
    for (let i = left + 1; i <= right; i++) {
      const x = points[i - 1], y = points[i], dt = (y.t - x.t) / 60000;
      if (x.w !== null && y.w !== null && dt <= MAX_RECORD_GAP_MS / 60000 && !raw[i]?.gap) continue;
      const watt = Math.max(0, (powerAt(x) + powerAt(y)) / 2);
      if (!Number.isFinite(watt)) return null;
      estimatedWh += watt * dt / 60; estimatedMin += dt;
    }
    if (!(estimatedMin > 0 && Number.isFinite(estimatedWh) && estimatedWh >= 0)) return null;
    const endpoint = p => Object.fromEntries(['t', 'cf', 'soc', 'v', 'a', 'w'].map(k => [k, num(p[k])]));
    const timedGap = raw.slice(left + 1, right + 1).some((p, j) => p.t - raw[left + j].t > MAX_RECORD_GAP_MS || p.gap);
    return { method: 'local-linear', from: a.t, to: b.t, minutes: estimatedMin,
      metrics: timedGap ? ['soc', 'w'] : ['w'], start: endpoint(raw[left]), end: endpoint(raw[right]),
      estimatedKwh: estimatedWh / 1000, support: support.map(p => p.t) };
  }
  function energyRepairPlans(list) {
    const empty = { version: ENERGY_REPAIR_VERSION, kind: 'session-energy-estimate', repairs: [],
      estimatedKwh: 0, estimatedMin: 0, caveats: ['estimate-not-for-capacity', 'unobserved-changes-possible'] };
    if (!Array.isArray(list) || list.length < 6) return empty;
    if (list.some(p => p?.curveOnly)) return { ...empty, caveats: [...empty.caveats, 'downsampled-no-repair-inference'] };
    const points = list.map(healthPoint), repairs = [];
    if (points.some((p, i) => p.t === null || p.t <= 0 || i > 0 && p.t <= points[i - 1].t)) {
      return { ...empty, caveats: [...empty.caveats, 'time-invalid'] };
    }
    let left = -1;
    for (let i = 0; i < points.length; i++) {
      if (!completeEnergyPoint(points[i], list)) continue;
      if (left >= 0 && (i > left + 1 || points[i].t - points[left].t > MAX_RECORD_GAP_MS || list[i]?.gap)) {
        const repair = energyRepairInterval(points, list, left, i);
        if (repair) repairs.push(repair);
      }
      left = i;
    }
    return { ...empty, repairs, estimatedKwh: repairs.reduce((sum, r) => sum + r.estimatedKwh, 0),
      estimatedMin: repairs.reduce((sum, r) => sum + r.minutes, 0),
      caveats: [...empty.caveats, ...(repairs.length ? ['contains-estimated-gap'] : [])] };
  }
  function energyDuration(list) {
    const cfs = list.map(p => num(p.cf)).filter(x => x !== null);
    const cf = cfs.length ? cfs.at(-1) : null;
    return cf !== null && cf > 0 ? Math.round(cf) : Math.round((list.at(-1).t - list[0].t) / 60000);
  }
  function describeEnergy(observed, plan, spanMin, durMin = spanMin) {
    const coveredMin = observed.coveredMin + plan.estimatedMin;
    const missingMin = Math.max(0, Math.max(spanMin, durMin) - coveredMin);
    const observedKwh = observed.coveredMin > 0 ? Math.round(observed.wh) / 1000 : null;
    const totalKwh = coveredMin > 0 ? observed.wh / 1000 + plan.estimatedKwh : null;
    return { ...plan, observedKwh, totalKwh, observedMin: observed.coveredMin, coveredMin, missingMin,
      // 前缀时长缺测只能记missing，不能靠cf时钟外推；完整覆盖也不证明未观测变化不存在。
      complete: spanMin > 0 && missingMin <= 1e-6,
      avgW: coveredMin > 0 ? (observed.wh + plan.estimatedKwh * 1000) / (coveredMin / 60) : null };
  }
  function storedEnergyRepair(value) {
    if (!value || value.version !== ENERGY_REPAIR_VERSION || value.kind !== 'session-energy-estimate'
      || !Array.isArray(value.repairs) || value.repairs.length > 8192) return null;
    const out = { ...value }, keys = ['observedKwh', 'estimatedKwh', 'totalKwh', 'observedMin', 'estimatedMin',
      'coveredMin', 'missingMin', 'avgW'];
    for (const k of keys) out[k] = num(value[k]);
    if (['estimatedKwh', 'observedMin', 'estimatedMin', 'coveredMin', 'missingMin'].some(k => out[k] === null || out[k] < 0)
      || out.observedKwh !== null && out.observedKwh < 0 || out.totalKwh !== null && out.totalKwh < 0
      || out.avgW !== null && out.avgW < 0 || !nearHealth(out.coveredMin, out.observedMin + out.estimatedMin)
      || out.coveredMin > 0 && (""")
append("""out.totalKwh === null || out.avgW === null
        || Math.abs(out.totalKwh - ((out.observedKwh || 0) + out.estimatedKwh)) > 0.00050001
        || !nearHealth(out.totalKwh, out.avgW * out.coveredMin / 60 / 1000))
      || typeof out.complete !== 'boolean' || out.complete && out.missingMin > 1e-6) return null;
    const repairs = [];
    for (const value of out.repairs) {
      const r = { ...value, ...Object.fromEntries(['from', 'to', 'minutes', 'estimatedKwh'].map(k => [k, num(value?.[k])])) };
      if (!(r.from > 0 && r.to > r.from && r.to <= Date.now() && r.minutes > 0
        && (r.to - r.from) / 60000 <= ENERGY_REPAIR_POLICY.maxMinutes
        && r.minutes <= (r.to - r.from) / 60000 + 1e-6 && r.estimatedKwh !== null && r.estimatedKwh >= 0)
        || r.method !== 'local-linear' || repairs.length && r.from < repairs.at(-1).to
        || !Array.isArray(r.metrics) || !r.metrics.length || r.metrics.some(k => !['soc', 'w'].includes(k))
        || !Array.isArray(r.support) || r.support.length < 6 || r.support.length > 64
        || r.support.some((t, i) => num(t) === null || t <= 0 || t > Date.now() || i > 0 && t <= r.support[i - 1])
        || r.support.filter(t => t <= r.from).length < 3 || r.support.filter(t => t >= r.to).length < 3
        || !r.support.includes(r.from) || !r.support.includes(r.to)
        || !r.start || !r.end || num(r.start.t) !== r.from || num(r.end.t) !== r.to
        || ['t', 'cf', 'soc', 'v', 'a', 'w'].some(k => num(r.start[k]) === null || num(r.end[k]) === null)
        || !(r.start.w > 0 && r.end.w > 0)) return null;
      repairs.push(r);
    }
    if (!nearHealth(repairs.reduce((sum, r) => sum + r.estimatedKwh, 0), out.estimatedKwh)
      || !nearHealth(repairs.reduce((sum, r) => sum + r.minutes, 0), out.estimatedMin)) return null;
    return { ...out, repairs, caveats: [...new Set([...(Array.isArray(out.caveats) ? out.caveats : []),
      'estimate-not-for-capacity', 'unobserved-changes-possible'])] };
  }
  /** 旧历史按仍在的完整原始点惰性重算；降样曲线只能保留当时生成的计划。 */
  const projectedSessions = new WeakMap();
  function projectEnergy(value, scale) {
    return value ? projectDisplay(value, scale) : null;
  }
  function energyOf(session) {
    if (!session || typeof session !== 'object') return null;
    // 读侧副本再次查询时沿用同一 VIN 的投影；WeakMap 标记不会被写回账本。
    const projection = projectedSessions.get(session);
    if (projection) {
      const raw = projection.raw;
      const base = energyOf(raw);
      return projection.scale === 2 ? projectEnergy(base, 2) : base;
    }
    const pts = session.pts;
    const full = Array.isArray(pts) && pts.length >= 2 && session.curveOnly !== true
      && !pts.some(p => p?.curveOnly) && (num(session.n) !== null ? num(session.n) === pts.length : pts.length < CURVE_MAX)
      && (num(session.rawCount) === null || num(session.rawCount) === pts.length) && session.truncated !== true;
    if (full && pts.every((p, i) => p && num(p.t) > 0 && (i === 0 || num(p.t) > num(pts[i - 1].t)))) {
      return describeEnergy(integrate(pts), energyRepairPlans(pts), (num(pts.at(-1).t) - num(pts[0].t)) / 60000, energyDuration(pts));
    }
    return storedEnergyRepair(session.energyRepair);
  }

  /** 曲线只消费批准计划，不能从降采样曲线猜原始缺口；指标缺失逐项判断。 */
  function repairPlans(list) {
    const empty = { version: REPAIR_VERSION, repairs: [], estimatedMin: 0, caveats: [] };
    if (!Array.isArray(list) || list.length < 6) return empty;
    if (list.some(p => p?.curveOnly)) return { ...empty, caveats: ['downsampled-no-repair-inference'] };
    const points = list.map(healthPoint), repairs = [];
    let left = -1;
    const endpoint = p => Object.fromEntries(['t', 'cf', 'soc', 'v', 'a', 'w'].map(k => [k, num(p[k])]));
    for (let i = 0; i < points.length; i++) {
      if (!completeHealthPoint(points[i], true)) continue;
      if (left >= 0 && (i > left + 1 || points[i].t - points[left].t > MAX_RECORD_GAP_MS || softHealthGap(list[i]))) {
        const repair = repairInterval(points, list, left, i, true);
        if (repair) {
          const timedGap = points[i].t - points[left].t > MAX_RECORD_GAP_MS && i === left + 1
            || list.slice(left + 1, i + 1).some((p, j) => num(p.t) - num(list[left + j].t) > MAX_RECORD_GAP_MS);
          const metrics = ['soc', 'v', 'a', 'w'].filter(key => (timedGap || list.slice(left + 1, i).some(p => num(p[key]) === null))
            && num(list[left][key]) !== null && num(list[i][key]) !== null
            && (key !== 'a' || nearHealth(num(list[left].a), points[left].a) && nearHealth(num(list[i].a), points[i].a)));
          if (metrics.length) repairs.push({ ...repair, metrics, start: endpoint(list[left]), end: endpoint(list[i]) });
        }
      }
      left = i;
    }
    const estimatedMin = repairs.reduce((s, r) => s + r.minutes, 0);
    const span = (num(list.at(-1)?.t) - num(list[0]?.t)) / 60000;
    if (!(span > 0) || estimatedMin / span > HEALTH_POLICY.repairMaxFraction) return { ...empty, caveats: ['repair-budget-exceeded'] };
    return { version: REPAIR_VERSION, repairs, estimatedMin,
      caveats: repairs.length ? ['contains-estimated-gap', 'repair-envelope-not-confidence'] : [] };
  }

  function describeHealthBlock(block, edges) {
    if (block.length < 2) return null;
    let lastRise = 0;
    for (let i = 1; i < block.length; i++) if (block[i].soc > block[lastRise].soc) lastRise = i;
    if (!lastRise) return null;
    const win = block.slice(0, lastRise + 1), intervals = edges.slice(0, lastRise);
   """)
append(""" const first = win[0], last = win.at(-1), dSoc = last.soc - first.soc;
    const repairs = intervals.filter(e => e.repair).map(e => e.repair);
    const sum = key => intervals.reduce((s, e) => s + (e[key] || 0), 0);
    const observedAh = sum('observedAh'), estimatedAh = repairs.reduce((s, r) => s + r.estimatedAh, 0);
    const observedMin = sum('observedMin'), estimatedMin = repairs.reduce((s, r) => s + r.minutes, 0);
    const chargedAh = observedAh + estimatedAh, spanMin = observedMin + estimatedMin;
    const lowerAh = observedAh + repairs.reduce((s, r) => s + r.lowerAh, 0);
    const upperAh = observedAh + repairs.reduce((s, r) => s + r.upperAh, 0);
    const temps = win.map(p => p.temp).filter(t => t !== null);
    const usable = dSoc >= HEALTH_POLICY.minDelta && spanMin >= HEALTH_POLICY.minMinutes && chargedAh > 0;
    return { ...healthBase(), classification: usable ? 'reference' : 'no-data', usable, why: usable ? 'ok' : 'soc-small', ah: chargedAh / (dSoc / 100),
      observedAh, estimatedAh, chargedAh, observedMin, estimatedMin, spanMin, spanCov: observedMin / spanMin,
      estimatedFraction: estimatedMin / spanMin, estimatedAhFraction: estimatedAh / chargedAh,
      lowerAh, upperAh, ahLower: lowerAh / (dSoc / 100), ahUpper: upperAh / (dSoc / 100), repairs,
      boundKind: 'local-trend-envelope-not-confidence',
      dSoc, s0: first.soc, s1: last.soc, ranges: [[first.soc, last.soc]], from: first.t, to: last.t,
      source: first.source, socSource: first.socSource,
      temperature: temperatureBand(temps.length === win.length ? median(temps) : null),
      tempMin: temps.length ? Math.min(...temps) : null, tempMax: temps.length ? Math.max(...temps) : null,
      measurementSide: 'unknown', timeBasis: 'received-or-unknown',
      caveats: ['measurement-side-unknown', 'soc-model-unknown', 'field-time-unverified',
        ...(first.source === 'raw-current' ? [] : ['current-may-be-derived']),
        ...(temps.length === win.length ? [] : ['temperature-unknown']),
        ...(first.socSource === 'battery' ? [] : ['soc-source-unverified']),
        ...(repairs.length ? ['contains-estimated-gap', 'repair-envelope-not-confidence'] : [])] };
  }

  function capacityOf(list, options = {}) {
    const base = healthBase();
    if (!Array.isArray(list) || list.length < 3) return { ...base, blocks: [] };
    if (list.some(p => p?.curveOnly)) return { ...base, why: 'downsampled', blocks: [] };
    const points = list.map(healthPoint), blocks = [], anomalies = new Set();
    let block = [], edges = [], pending = false, blockTempMin = Infinity, blockTempMax = -Infinity;
    const finish = () => {
      const summary = describeHealthBlock(block, edges);
      if (summary) blocks.push(summary);
      block = []; edges = []; pending = false; blockTempMin = Infinity; blockTempMax = -Infinity;
    };
    for (let i = 0; i < points.length; i++) {
      const p = points[i], prev = points[i - 1];
      if (prev && p.t !== null && prev.t !== null && p.t <= prev.t) return { ...base, why: 'time-invalid', blocks };
      if (!completeHealthPoint(p) || list[i]?.currentConflict) {
        // 只缺 I/P 可等待下一点试补；未知、逆流、超窗等硬边界立即切块。
        const soft = p.valid && p.state === 1 && p.t > 0 && p.soc >= HEALTH_POLICY.minSoc && p.soc <= HEALTH_POLICY.maxSoc
          && (p.a === null || p.a > 0) && (p.w === null || p.w > 0) && !list[i]?.currentConflict
          && (!list[i]?.gap || softHealthGap(list[i])) && !list[i]?.healthGap
          && (!list[i]?.gapReason || softHealthGap(list[i]));
        if (soft && block.length) { pending = true; continue; }
        finish();
        anomalies.add(list[i]?.currentConflict ? 'current-conflict' : !p.valid ? 'unknown-source'
          : p.a !== null && p.a <= 0 || p.w !== null && p.w <= 0 ? 'reverse-or-zero'
            : p.soc !== null && (p.soc < 20 || p.soc > 80) ? 'soc-window' : 'gap');
        continue;
      }
      const previous = block.at(-1);
      if (previous) {
        const boundary = healthBoundary(previous, p, list);
        const tempBreak = temperatureBand(p.temp) !== temperatureBand(previous.temp)
          || p.temp !== null && Math.max(p.temp, blockTempMax) - Math.min(p.temp, blockTempMin) > 5;
        if (boundary || tempBreak) { anomalies.add(boundary || 'temperature-change'); finish(); }
        else {
          const minutes = (p.t - previous.t) / 60000;
          const missing = pending || minutes > MAX_RECORD_GAP_MS / 60000 || softHealthGap(list[i]);
          const repair = missing && options.repair !== false ? repairInterval(points, list, previous.index, i) : null;
          if (missing && !repair) { anomalies.add('unrepaired-gap'); finish(); }
          else edges.push(repair ? { repair } : { observedAh: (previous.a + p.a) / 2 * minutes / 60, observedMin: minutes });
        }
      }
      block.push(p); pending = false;
      if (p.temp !== null) { blockTempMin = Math.min(blockTempMin, p.temp); blockTempMax = Math.max(blockTempMax, p.temp); }
    }
    finish();
    // 过多补算不能升级参考：退回同一原始点的完整块，不丢两侧能救的数据。
    if (options.repair !== false && blocks.some(b => b.estimatedFraction > HEALTH_POLICY.repairMaxFraction)) {
      const observed = capacityOf(list, { repair: false });
      return { ...observed, caveats: [...new Set([...(observed.caveats || []), 'repair-budget-exceeded'])] };
    }
    const candidates = blocks.filter(b => b.usable), groups = [];
    for (const b of candidates) {
      let group = groups.find(g => g.every(a => a.source === b.source && a.socSource === b.socSource
        && a.temperature === b.temperature && (b.temperature === 'unknown'
          || Math.max(a.tempMax, b.tempMax) - Math.min(a.tempMin, b.tempMin) <= 5)));
      if (!group) { group = []; groups.push(group); }
      group.push(b);
    }
    groups.sort((a, b) => b.reduce((s, x) => s + x.dSoc, 0) - a.reduce((s, x) => s + x.dSoc, 0));
    const selected = groups[0];
    if (!selected) return { ...base, why: [...anomalies][0] |""")
append("""| 'soc-small', blocks, caveats: [...anomalies] };
    const total = key => selected.reduce((s, b) => s + b[key], 0);
    const dSoc = total('dSoc'), chargedAh = total('chargedAh'), spanMin = total('spanMin');
    return { ...selected[0], blocks, selectedBlocks: selected.map(b => b.from),
      dSoc, s0: Math.min(...selected.map(b => b.s0)), s1: Math.max(...selected.map(b => b.s1)),
      ranges: selected.flatMap(b => b.ranges), from: selected[0].from, to: selected.at(-1).to,
      ah: chargedAh / (dSoc / 100), chargedAh, observedAh: total('observedAh'), estimatedAh: total('estimatedAh'),
      observedMin: total('observedMin'), estimatedMin: total('estimatedMin'), spanMin,
      spanCov: total('observedMin') / spanMin, estimatedFraction: total('estimatedMin') / spanMin,
      estimatedAhFraction: total('estimatedAh') / chargedAh, lowerAh: total('lowerAh'), upperAh: total('upperAh'),
      ahLower: total('lowerAh') / (dSoc / 100), ahUpper: total('upperAh') / (dSoc / 100),
      repairs: selected.flatMap(b => b.repairs),
      tempMin: selected[0].temperature === 'unknown' ? null : Math.min(...selected.map(b => b.tempMin)),
      tempMax: selected[0].temperature === 'unknown' ? null : Math.max(...selected.map(b => b.tempMax)),
      caveats: [...new Set([...selected.flatMap(b => b.caveats), ...anomalies])] };
  }

  function median(values) {
    const sorted = [...values].sort((a, b) => a - b), mid = Math.floor(sorted.length / 2);
    return sorted.length % 2 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) / 2;
  }

  const nearHealth = (a, b) => Number.isFinite(a) && Number.isFinite(b) && Math.abs(a - b) <= 1e-6 * Math.max(1, Math.abs(a), Math.abs(b));
  /** 存储元数据也必须归一化并自洽，字符串/伪枚举不能绕过数量门槛。 */
  function normalizeHealth(h) {
    if (!h || h.version !== HEALTH_VERSION || h.kind !== 'charge-capacity-reference' || h.usable !== true) return null;
    const classification = h.classification === undefined ? 'reference' : h.classification;
    if (!['reference', 'estimate'].includes(classification)) return null;
    const out = { ...h, classification };
    const keys = ['ah', 'dSoc', 'spanMin', 'spanCov', 's0', 's1', 'from', 'to', 'chargedAh', 'tempMin', 'tempMax'];
    for (const k of keys) out[k] = num(h[k]);
    if (!(out.ah > 0 && out.dSoc >= HEALTH_POLICY.minDelta && out.spanMin >= HEALTH_POLICY.minMinutes
      && out.s0 >= 20 && out.s1 <= 80 && out.s1 > out.s0 && out.from > 0 && out.to > out.from
      && out.to <= Date.now() && out.spanMin <= (out.to - out.from) / 60000 + 1e-6
      && nearHealth(out.ah * out.dSoc / 100, out.chargedAh))) return null;
    if (!['raw-current', 'derived-current', 'legacy-unknown'].includes(out.source)
      || !['unknown', 'cold', 'moderate', 'hot'].includes(out.temperature)) return null;
    if (out.temperature === 'unknown') {
      if (out.tempMin !== null || out.tempMax !== null) return null;
    } else if (out.tempMin === null || out.tempMax === null || out.tempMin > out.tempMax
      || out.tempMax - out.tempMin > 5 || temperatureBand(out.tempMin) !== out.temperature
      || temperatureBand(out.tempMax) !== out.temperature) return null;
    const repaired = h.repairVersion === REPAIR_VERSION;
    out.ranges = repaired && Array.isArray(h.ranges) ? h.ranges.map(r => Array.isArray(r) ? r.map(num) : []) : [[out.s0, out.s1]];
    if (!out.ranges.length || out.ranges.length > MAX_PTS || out.ranges.some(r => r.length !== 2 || r[0] === null
      || r[1] === null || r[0] < 20 || r[1] > 80 || r[1] <= r[0])
      || !nearHealth(out.ranges.reduce((s, r) => s + r[1] - r[0], 0), out.dSoc)
      || !nearHealth(Math.min(...out.ranges.map(r => r[0])), out.s0)
      || !nearHealth(Math.max(...out.ranges.map(r => r[1])), out.s1)) return null;
    if (repaired) {
      for (const k of ['observedAh', 'estimatedAh', 'observedMin', 'estimatedMin', 'estimatedFraction',
        'estimatedAhFraction', 'lowerAh', 'upperAh', 'ahLower', 'ahUpper']) out[k] = num(h[k]);
      if ([out.observedAh, out.estimatedAh, out.observedMin, out.estimatedMin].some(x => x === null || x < 0)
        || !nearHealth(out.observedAh + out.estimatedAh, out.chargedAh)
        || !nearHealth(out.observedMin + out.estimatedMin, out.spanMin)
        || !nearHealth(out.estimatedFraction, out.estimatedMin / out.spanMin)
        || !nearHealth(out.estimatedAhFraction, out.estimatedAh / out.chargedAh)
        || !nearHealth(out.spanCov, out.observedMin / out.spanMin)
        || out.estimatedFraction > HEALTH_POLICY.repairMaxFraction || out.lowerAh < out.observedAh
        || out.lowerAh > out.chargedAh || out.upperAh < out.chargedAh
        || !nearHealth(out.ahLower, out.lowerAh / (out.dSoc / 100))
        || !nearHealth(out.ahUpper, out.upperAh / (out.dSoc / 100))) return null;
      if (!Array.isArray(h.repairs) || h.repairs.length > MAX_PTS) return null;
      out.repairs = h.repairs.map(r => ({ ...r,
        ...Object.fromEntries(['from', 'to', 'minutes', 'estimatedAh', 'lowerAh', 'upperAh'].map(k => [k, num(r?.[k])])),
        support: Array.isArray(r?.support) ? r.support.map(num) : [] }));
      if (out.repairs.some(r => ['from', 'to', 'minutes', 'estimatedAh', 'lowerAh', 'upperAh'].some(k => r[k] === null)
        || !(r.from >= out.from && r.to <= out.to && r.to > r.from && r.estimatedAh > 0
        && r.lowerAh >= 0 && r.lowerAh <= r.estimatedAh && r.upperAh >= r.estimatedAh
        && r.minutes <= HEALTH_POLICY.repairMaxMinutes && nearHealth(r.minutes, (r.to - r.from) / 60000))
        || r.method !== 'local-linear' || r.support.length < 6 || r.support.length > 64
        || r.support.some((t, i) => t === null || t <= 0 || t > Date.now() || i > 0 && t <= r.support[i - 1])
        || r.support.filter(t => t <= r.from).length < 3 || r.support.filter(t => t >= r.to).length < 3
        || !r.support.includes(r.from) || !r.support.includes(r.to)
        || r.from - r.support[0] < 2 * 60000 || r.support.at(-1) - r.to < 2 * 60000)
        || !nearHealth(out.repairs.reduce((s, r) => s + r.estimatedAh, 0), out.estimatedAh)
        || !nearHealth(out.repairs.reduce((s, r) => s + r.minutes, 0), out.estimatedMin""")
append(""")
        || !nearHealth(out.observedAh + out.repairs.reduce((s, r) => s + r.lowerAh, 0), out.lowerAh)
        || !nearHealth(out.observedAh + out.repairs.reduce((s, r) => s + r.upperAh, 0), out.upperAh)) return null;
    } else {
      if (out.spanCov !== 1 || !nearHealth(out.spanMin, (out.to - out.from) / 60000)) return null;
      Object.assign(out, { observedAh: out.chargedAh, estimatedAh: 0, observedMin: out.spanMin, estimatedMin: 0,
        estimatedFraction: 0, estimatedAhFraction: 0, lowerAh: out.chargedAh, upperAh: out.chargedAh,
        ahLower: out.ah, ahUpper: out.ah, repairs: [] });
    }
    out.measurementSide = 'unknown';
    out.caveats = [...new Set([...(Array.isArray(h.caveats) ? h.caveats.filter(x => typeof x === 'string') : []),
      'measurement-side-unknown', 'soc-model-unknown', 'field-time-unverified'])];
    return out;
  }
  function healthOf(session) {
    if (!session || typeof session !== 'object') return null;
    const pts = session.pts;
    const full = Array.isArray(pts) && pts.length >= 3 && session.curveOnly !== true
      && (num(session.n) !== null ? num(session.n) === pts.length : pts.length < CURVE_MAX);
    // repair版本变更优先重算仍在的原始点；没点的旧v2只保留原观测值，不编造补算。
    if (full && (session.rawStatistics !== true || session.health?.repairVersion !== REPAIR_VERSION)) return normalizeHealth(capacityOf(pts));
    if (session.estimatorVersion === HEALTH_VERSION && session.rawStatistics === true) return normalizeHealth(session.health);
    return full ? normalizeHealth(capacityOf(pts)) : null;
  }

  /** 同源、同温区的独立场次稳健合并；返回稳定性，不承诺计量准确度。 */
  function aggregateHealth(sessions) {
    const groups = new Map(), seen = new Set();
    for (const session of [...sessions].sort((a, b) => (num(b.e) || 0) - (num(a.e) || 0))) {
      const h = healthOf(session);
      if (!h) continue;
      const id = session.id || `${'$'}{session.s}/${'$'}{session.e}`;
      if (seen.has(id)) continue;
      const groupPrefix = `${'$'}{h.source}|${'$'}{h.temperature}|`;
      let groupKey = [...groups.keys()].find(key => key.startsWith(groupPrefix) && groups.get(key).every(row =>
        h.temperature === 'unknown' || Math.max(row.h.tempMax, h.tempMax) - Math.min(row.h.tempMin, h.tempMin) <= 5));
      if (!groupKey) groupKey = groupPrefix + groups.size;
      const group = groups.get(groupKey) || [];
      // 重放或同场被拆为多个窗口不能冒充独立证据；优先保留较新的完整摘要。
      if (group.some(row => Math.max(num(row.session.s) || row.h.from, num(session.s) || h.from)
          < Math.min(num(row.session.e) || row.h.to, num(session.e) || h.to) + 30 * 60000
        || Math.abs((num(row.session.s) || row.h.from) - (num(session.s) || h.from)) < 90000
          && Math.abs((num(row.session.e) || row.h.to) - (num(session.e) || h.to)) < 90000)) continue;
      seen.add(id); group.push({ session, h }); groups.set(groupKey, group);
    }
    const results = [];
    for (const rows of groups.values()) {
      // 独立场次数量只决定 reference / estimate 等级，不阻止低置信度容量参考生成。
      const center = median(rows.map(r => r.h.ah));
      const mad = median(rows.map(r => Math.abs(r.h.ah - center)));
      // 相对底线避免 MAD=0 时一点量化抖动就被剔除；不是传感器误差模型。
      const limit = Math.max(center * 0.15, 3 * 1.4826 * mad);
      const kept = rows.filter(r => Math.abs(r.h.ah - center) <= limit);
      const dSocSum = kept.reduce((sum, r) => sum + r.h.dSoc, 0);
      const ranges = kept.flatMap(r => r.h.ranges).sort((a, b) => a[0] - b[0]);
      let coverage = 0, end = -Infinity;
      for (const [start, stop] of ranges) { coverage += Math.max(0, stop - Math.max(start, end)); end = Math.max(end, stop); }
      // 保留达到独立场次数的低覆盖结果作为 reference；严格覆盖门槛只决定能否给出 estimate。
      // 多场若仍只重复同一窄 SOC 窗口，不能把重复次数当成覆盖证据。
      const unionSpan = ranges.length ? end - ranges[0][0] : 0;
      if (rows.length > 1 && coverage < HEALTH_POLICY.minSocCoverage && unionSpan < HEALTH_POLICY.minSocCoverage) continue;
      const estimateEligible = kept.length >= HEALTH_POLICY.minSessions
        && dSocSum >= HEALTH_POLICY.minTotalDelta && coverage >= HEALTH_POLICY.minSocCoverage;
      const ah = median(kept.map(r => r.h.ah));
      const spread = Math.sqrt(kept.reduce((sum, r) => sum + (r.h.ah - ah) ** 2, 0) / kept.length) / ah;
      const source = kept[0].h.source, temperature = kept[0].h.temperature;
      const sum = key => kept.reduce((s, r) => s + r.h[key], 0);
      const estimatedAh = sum('estimatedAh'), estimatedMin = sum('estimatedMin');
      results.push({ version: HEALTH_VERSION, repairVersion: REPAIR_VERSION,
        kind: 'charge-capacity-reference', classification: estimateEligible ? 'estimate' : 'reference',
        ah: Math.round(ah * 100) / 100,
        observedAh: sum('observedAh'), estimatedAh, chargedAh: sum('chargedAh'),
        observedMin: sum('observedMin'), estimatedMin,
        estimatedFraction: estimatedMin / sum('spanMin'), estimatedAhFraction: estimatedAh / sum('chargedAh'),
        lowerAh: sum('lowerAh'), upperAh: sum('upperAh'),
        ahLower: median(kept.map(r => r.h.ahLower)), ahUpper: median(kept.map(r => r.h.ahUpper)),
        repairs: kept.flatMap(r => r.h.repairs), boundKind: 'local-trend-envelope-not-confidence',
        kwh: null, cap: null, soh: null, fullEnergyWh: null, n: kept.length, sessions: kept.length, dSocSum,
        socCoverage: coverage, spread, theoRel: null, source, temperature,
        rejected: rows.length - kept.length, measurementSide: 'unknown',
        solid: kept.length >= HEALTH_POLICY.stableSessions && spread <= 0.08 && temperature === 'moderate'
          && estimatedMin === 0 && !kept.some(r => r.h.caveats.some(c => ['soc-jump', 'current-conflict', 'identity-or-session-change'].includes(c))),
        caveats: [...new Set(kept.flatMap(r => r.h.caveats || []))] });
    }
    results.sort((a, b) => b.n - a.n || b.socCoverage - a.socCoverage || a.spread - b.spread);
    return results[0] || null;
  }

  /**
   * 把一段采样压成"一次充电"的摘要。
   * 充入电量 = 功率对时间的梯形积分（见 integrate：逐点积分，不是单点相乘）。
   * 时长优先用车机的「已充时长」：页面可能中途才打开，墙上时钟的跨度会偏短。
   * 容量反解另算（见 capacityOf：只取 SOC 在涨的窗口，剔除涓流）。
   */
  function summarize(pts, endAt) {
    const list = (pts || []).filter((p) => p && p.t);
    if (list.length < 2) return null;
    const first = list[0];
    const last = list[list.length - 1];
    const socs = list.map((p) => num(p.soc)).filter((x) => x !== null);
    const e =""")
append(""" integrate(list);
    const energyRepair = describeEnergy(e, energyRepairPlans(list), (last.t - first.t) / 60000, energyDuration(list));
    const cap = capacityOf(list);
    const cfs = list.map((p) => num(p.cf)).filter((x) => x !== null);
    const cf = cfs.length ? cfs[cfs.length - 1] : null;
    const durMin = cf !== null && cf > 0 ? Math.round(cf) : Math.round((last.t - first.t) / 60000);
    const start = durMin > 0 ? last.t - durMin * 60000 : first.t;
    const firstOdo = num(first.odo) !== null && num(first.odo) >= 0 ? first : null;
    return {
      s: start,                                     // 这段的起点（有已充时长时按它反推，比首条采样准）
      e: last.t,                                    // 最后一条采样的时刻（拔枪是之后才发现的，不用它当结束点）
      soc0: socs.length ? socs[0] : null,
      soc1: socs.length ? socs[socs.length - 1] : null,
      // 首尾里程都只认真实充电采样；末点缺失不拿早期值冒充结束里程。
      odo0: firstOdo ? num(firstOdo.odo) : null,
      odo0At: firstOdo ? num(firstOdo.t) : null,
      odo0Soc: firstOdo ? num(firstOdo.soc) : null,
      odo1: num(last.odo) !== null && num(last.odo) >= 0 ? num(last.odo) : null,
      odo1At: num(last.odo) !== null && num(last.odo) >= 0 ? num(last.t) : null,
      odo1Soc: num(last.odo) !== null && num(last.odo) >= 0 ? num(last.soc) : null,
      // 3 位小数：0.01 kWh 的分辨率在 ΔSOC 20% 的场次里就有 ±1% 的相对误差，够不上 SOC 量化精度
      kwh: e.coveredMin > 0 ? Math.round(e.wh) / 1000 : null,
      avgW: e.avgW === null ? null : Math.round(e.avgW),
      peakW: e.peakW === null ? null : Math.round(e.peakW),
      coveredMin: Math.round(e.coveredMin * 10) / 10,
      sampledMin: Math.round((last.t - first.t) / 6000) / 10,
      coverage: durMin > 0 ? Math.min(1, e.coveredMin / durMin) : null,
      // 能源 kwh 与 Ah 参考分账：旧 cap 槽明确为空，防止旧 UI 当真实容量继续求 SOH。
      curveRepair: repairPlans(list),
      energyRepair, estimatedKwh: energyRepair.estimatedKwh, totalKwh: energyRepair.totalKwh,
      estimatorVersion: HEALTH_VERSION,
      rawStatistics: true,
      health: cap && cap.usable ? cap : null,
      cap: null,
      capD: cap && cap.dSoc !== undefined ? cap.dSoc : null,   // 参与标定的电量差（%）
      capCov: cap && cap.spanCov !== undefined ? Math.round(cap.spanCov * 100) / 100 : null,
      capWhy: cap ? cap.why : 'x',                             // ok/soc-small/gap/no-soc/no-rise
      durMin,
      cf,
      n: list.length,
      at: endAt || last.t,
    };
  }

  /** 显示投影只复制明确的电流/功率/容量/能量槽，绝不改原始证据或手填整包规格。 */
  function projectDisplay(value, scale = 1) {
    if (!value || typeof value !== 'object') return value;
    const raw = projectedSessions.get(value)?.raw || value;
    const rate = scale === 2 ? 2 : 1, out = { ...raw };
    for (const key of ['a', 'w', 'ah', 'kwh', 'avgW', 'peakW', 'observedKwh', 'estimatedKwh', 'totalKwh',
      'observedAh', 'estimatedAh', 'chargedAh', 'lowerAh', 'upperAh', 'ahLower', 'ahUpper', 'residual']) {
      if (Number.isFinite(raw[key])) out[key] = raw[key] * rate;
    }
    if (Array.isArray(raw.currentRange)) out.currentRange = raw.currentRange.map(a => Number.isFinite(a) ? a * rate : a);
    for (const key of ['health', 'energy', 'energyRepair', 'curveRepair', 'start', 'end']) {
      if (raw[key] && typeof raw[key] === 'object') out[key] = projectDisplay(raw[key], rate);
    }
    for (const key of ['repairs', 'blocks']) {
      if (Array.isArray(raw[key])) out[key] = raw[key].map(row => projectDisplay(row, rate));
    }
    projectedSessions.set(out, { raw, scale: rate });
    return out;
  }

  function usageOf(session, home, battery, now = Date.now()) {
    const e = num(session?.e), soc1 = num(session?.soc1), odo1 = num(session?.odo1);
    const valid = e !== null && e > 0 && e <= now;
    const stopped = home?.charge?.charging === false && home?.charge?.known !== false;
    const homeAt = num(home?.sampleAt), batteryAt = num(battery?.sampleAt);
    const homeCurrent = valid && stopped && (homeAt === null || homeAt >= e);
    const fromBattery = num(battery?.soc) !== null;
    const socAt = fromBattery ? batteryAt : homeAt;
    const socCurrent = valid && stopped && (socAt === null || socAt >= e);
    const soc = num(fromBattery ? battery.soc : home?.soc), odo = num(home?.totalMile);
    const used = socCurrent && soc1 !== null && soc1 >= 0 && soc1 <= 100
      && soc !== null && soc >= 0 && soc <= soc1 ? soc1 - soc : null;
    const km = homeCurrent && odo1 !== null && odo1 >= 0 && odo !== null && odo >= 0
      && odo * 1000 >= odo1 ? (odo * 1000 - odo1) / 1000 : null;
    // 比值必须来自同一批近同时读数；单项仍可展示各自最新的有效值。
    const aligned = homeAt === null && socAt === null || homeAt !== null && socAt !== null && Math.abs(homeAt - socAt) <= 90000;
    return { days: valid && stopped ? Math.floor((now - e) / 86400000) : null,
      km, used, per10: aligned && km !== null && km > 0 && used >= 5 ? km / used * 10 : null,
      soc1: valid && soc1 !== null && soc1 >= 0 && soc1 <= 100 ? soc1 : null,
      minutes: valid && num(session?.durMin) > 0 ? num(session.durMin) : null };
  }

return {summarize,aggregateHealth,energyOf,projectDisplay,usageOf,HEALTH_VERSION,HEALTH_POLICY};})();
// 电池 OCV 经验估算：只消费真实电量采样，不把动态电压当成实测开路电压。
// OCV = open-circuit voltage。这里的「静置」来自采样状态推断，不能替代实验室静置测量。
window.OCV = (() => {
  const num = value => value === null || value === undefined || typeof value === 'boolean'
    || typeof value === 'string' && value.trim() === '' || !Number.isFinite(Number(value))
    ? null : Number(value);
  const clamp = (value, lo, hi) => Math.max(lo, Math.min(hi, value));
  const round = (value, digits = 2) => {
    const p = 10 ** digits;
    return Math.round(value * p) / p;
  };
  const median = values => {
    const a = values.filter(Number.isFinite).sort((x, y) => x - y);
    if (!a.length) return null;
    const mid = Math.floor(a.length / 2);
    return a.length % 2 ? a[mid] : (a[mid - 1] + a[mid]) / 2;
  };
  const weightedMedian = values => {
    const sorted = values.filter(v => Number.isFinite(v.value) && v.weight > 0)
      .sort((a, b) => a.value - b.value);
    if (!sorted.length) return null;
    const total = sorted.reduce((sum, item) => sum + item.weight, 0);
    let passed = 0;
    for (const item of sorted) {
      passed += item.weight;
      if (passed >= total / 2) return item.value;
    }
    return sorted.at(-1).value;
  };

  const REST_MS = 10 * 60 * 1000;
  const MAX_IDLE_GAP_MS = 15 * 60 * 1000;
  const incomplete = options => options?.truncated === true || !!options?.degraded;
  const resting = point => point.state === 0 && point.pwr === 0
    && point.a !== null && Math.abs(point.a) <= 0.5;

  /**
   * 状态证据分层：两端均明确锁车、未充电且低电流，才累计连续静置时间。
   * 截断或降级历史可能已丢掉中间的动态反证，只保留低负载/动态参考。
   */
  function classify(point, idleMs = 0, options = {}) {
    const state = num(point?.state ?? point?.st);
    const powered = num(point?.pwr ?? point?.powered);
    const current = num(point?.a ?? point?.current);
    if (resting({ state, pwr: powered, a: current })) {
      if (!incomplete(options) && Number.isFinite(idleMs) && idleMs >= REST_MS)
        return { s""")
append("""ource: 'static', label: '静置推断', weight: 1 };
      return { source: 'low-load', label: '低负载参考', weight: 0.6 };
    }
    return { source: 'dynamic', label: state === 1 || state === 2 ? '充电动态' : '放电/动态', weight: 0.25 };
  }

  function prepare(points, options = {}) {
    const input = (Array.isArray(points) ? points : []).map((point, index) => ({
      ...point,
      _index: index,
      t: num(point?.t),
      soc: num(point?.soc),
      v: num(point?.v ?? point?.voltage),
      a: num(point?.a ?? point?.current),
      state: num(point?.state ?? point?.st),
      pwr: num(point?.pwr ?? point?.powered),
    }));
    const now = Date.now(), timestamps = new Map();
    const validTime = point => Number.isSafeInteger(point.t) && point.t > 0 && point.t <= now;
    for (const point of input) if (validTime(point))
      timestamps.set(point.t, (timestamps.get(point.t) || 0) + 1);
    let idleMs = 0, latestAt = 0, previous = null;
    const prepared = [];
    // 先按原始相邻记录判连续性，再排序展示；先过滤/排序会把坏点与逆序反证悄悄抹掉。
    for (const point of input) {
      const timeValid = validTime(point), increasing = timeValid && point.t > latestAt;
      if (timeValid) latestAt = Math.max(latestAt, point.t);
      if (!timeValid || timestamps.get(point.t) !== 1 || point.soc === null || point.soc < 0
        || point.soc > 100 || point.v === null || point.v <= 0 || point.v > 160) {
        idleMs = 0; previous = null; continue;
      }
      const dt = previous ? point.t - previous.t : 0;
      // 锁车时明显跳变的 SOC 不能充当静置；允许 1% 的整数读数量化/重估差异。
      const continuous = increasing && previous && resting(previous) && resting(point)
        && dt > 0 && dt <= MAX_IDLE_GAP_MS && Math.abs(point.soc - previous.soc) <= 1;
      idleMs = continuous ? idleMs + dt : 0;
      prepared.push({ ...point, ...classify(point, idleMs, options), idleMs });
      previous = increasing ? point : null;
    }
    return prepared.sort((a, b) => a.t - b.t || a._index - b._index);
  }

  function monotonicVoltage(rows) {
    const blocks = [];
    for (const row of rows) {
      const weight = Number.isFinite(row.weight) && row.weight > 0 ? row.weight : 1;
      blocks.push({ start: row.soc, end: row.soc, weight,
        sum: row.v * weight, rows: [row] });
      while (blocks.length > 1) {
        const right = blocks.at(-1), left = blocks.at(-2);
        if (left.sum / left.weight <= right.sum / right.weight) break;
        blocks.splice(blocks.length - 2, 2, {
          start: left.start, end: right.end, weight: left.weight + right.weight,
          sum: left.sum + right.sum, rows: [...left.rows, ...right.rows],
        });
      }
    }
    return blocks.flatMap(block => {
      const voltage = round(block.sum / block.weight, 1);
      return block.rows.map(row => ({ ...row, v: voltage }));
    });
  }

  function estimate(points, series = null, options = {}) {
    const prepared = prepare(points, options);
    const bins = new Map();
    for (const point of prepared) {
      // 5% 一档足够消除 SOC 整数化和单点电压抖动，又不把中段形状抹平。
      const bin = clamp(Math.round(point.soc / 5) * 5, 0, 100);
      const row = bins.get(bin) || { soc: bin, values: [], staticN: 0, dynamicN: 0, lowLoadN: 0 };
      row.values.push({ value: point.v, weight: point.weight, point });
      if (point.source === 'static') row.staticN++;
      else if (point.source === 'low-load') row.lowLoadN++;
      else row.dynamicN++;
      bins.set(bin, row);
    }
    const curve = [...bins.values()].sort((a, b) => a.soc - b.soc).map(row => {
      const values = row.values.map(v => v.value);
      const staticWeight = row.values.filter(v => v.point.source === 'static').reduce((sum, v) => sum + v.weight, 0);
      const dynamicWeight = row.values.filter(v => v.point.source !== 'static').reduce((sum, v) => sum + v.weight, 0);
      const source = staticWeight > 0 && dynamicWeight > 0 ? 'mixed'
        : staticWeight > 0 ? 'static' : row.lowLoadN > 0 ? 'low-load' : 'dynamic';
      const voltage = round(weightedMedian(row.values), 1);
      return {
        soc: row.soc,
        v: voltage,
        weight: row.values.reduce((sum, value) => sum + value.weight, 0),
        source,
        n: row.values.length,
        staticN: row.staticN,
        dynamicN: row.dynamicN + row.lowLoadN,
        spread: round((Math.max(...values) - Math.min(...values)), 1),
      };
    }).filter(row => row.v !== null);
    const fitted = monotonicVoltage(curve).map((row, index) => ({
      ...row,
      rawV: curve[index].v,
      fitV: row.v,
      cellV: Number.isInteger(series) && series > 0 ? round(row.v / series, 3) : null,
      fitCellV: Number.isInteger(series) && series > 0 ? round(row.v / series, 3) : null,
    }));
    const staticPoints = prepared.filter(point => point.source === 'static');
    const dynamicPoints = prepared.filter(point => point.source !== 'static');
    const socValues = curve.map(point => point.soc);
    const socSpan = socValues.length ? Math.max(...socValues) - Math.min(...socValues) : 0;
    const staticSocSpan = staticPoints.length ? Math.max(...staticPoints.map(point => point.soc))
      - Math.min(...staticPoints.map(point => point.soc)) : 0;
    const limited = incomplete(options);
    const confidence = !limited && staticPoints.length >= 8 && staticSocSpan >= 30 && curve.length >= 5 ? 'high'
      : !limited && staticPoints.length >= 3 && staticSocSpan >= 15 && curve.length >= 3 ? 'medium'
        : prepared.length >= 3 && curve.length >= 2 ? 'low' : 'insufficient';
    const status = confidence === 'high' ? '静置样本较充分'
      : confidence === 'medium' ? '有静置参考，仍需继续积累'
        : confidence === 'low' ? limited ? '历史采样不完整，仅作低置信度参考' : '以动态样本为主，参考性较低'
          : '还没有足够的电压样本';
    return {
      version: 1,
      truncated: options?.truncated === true,
      degraded: !!options?.degraded,
      points: prepared.length,
      staticPoints: staticPoints.length,
      dynamicPo""")
append("""ints: dynamicPoints.length,
      curve: fitted,
      confidence,
      status,
      socSpan: round(socSpan, 0),
      staticSocSpan: round(staticSocSpan, 0),
      series: Number.isInteger(series) && series > 0 ? series : null,
      from: prepared[0]?.t || null,
      to: prepared.at(-1)?.t || null,
    };
  }

  function demo(series = null) {
    const points = Array.from({ length: 17 }, (_, i) => {
      const soc = i * 5 + 20;
      const v = 72.2 + soc * 0.105 + (i % 3 - 1) * 0.08;
      return { t: Date.now() - (17 - i) * 3600000, soc, v, a: 0, state: 0, pwr: 0 };
    });
    const result = estimate(points, series);
    return { ...result, demo: true };
  }

  return Object.freeze({ estimate, classify, prepare, demo, median, weightedMedian });
})();

window.CAPBOOK=(()=>{const num=v=>v===null||v===undefined||v===''||!Number.isFinite(Number(v))?null:Number(v);
  function healthEstimate(cap, nominal) {
    const result = { percent: null, reason: 'no-data', classification: 'no-data', stable: cap?.solid === true,
      confidence: null, caveats: [], fullEnergyWh: null };
    if (cap?.version !== window.CHG?.HEALTH_VERSION || cap?.kind !== 'charge-capacity-reference'
      || !(num(cap.ah) > 0)) return result;
    const policy = window.CHG?.HEALTH_POLICY;
    const sessions = num(cap.n ?? cap.sessions);
    const dSocSum = num(cap.dSocSum ?? cap.dSoc);
    const socCoverage = num(cap.socCoverage ?? cap.dSoc);
    const spread = num(cap.spread);
    // 证据不足时仍返回 reference 供解释性展示；只有 estimate 分支才使用独立场次、总涨幅和覆盖门槛。
    if (!policy || !Number.isInteger(sessions) || sessions < 1
      || dSocSum === null || dSocSum < 0 || socCoverage === null || socCoverage < 0
      || spread === null || spread < 0) return result;
    const estimateEligible = sessions >= policy.minSessions
      && dSocSum >= policy.minTotalDelta && socCoverage >= policy.minSocCoverage
      && spread !== null;
    const ratedAh = num(nominal?.ah);
    const rawPercent = ratedAh > 0 ? cap.ah / ratedAh * 100 : null;
    const boundedPercent = rawPercent === null || !Number.isFinite(rawPercent)
      ? null : Math.max(0, Math.min(100, rawPercent));
    if (!estimateEligible) {
      const caveats = [];
      if (sessions < policy.minSessions) caveats.push('insufficient-independent-sessions');
      if (dSocSum < policy.minTotalDelta || socCoverage < policy.minSocCoverage) caveats.push('insufficient-total-coverage');
      if (!(ratedAh > 0)) caveats.push('missing-rated-capacity');
      return {
        ...result, percent: boundedPercent,
        reason: boundedPercent === null ? 'no-spec' : rawPercent > 100 ? 'range' : 'reference',
        classification: 'reference', stable: false, confidence: 'low', caveats,
      };
    }
    if (!(ratedAh > 0)) return {
      ...result, reason: 'no-spec', classification: 'reference', stable: false,
      confidence: 'low', caveats: ['missing-rated-capacity'],
    };
    // 补算只能来自聚合器已校验的有限预算，不能删掉补算标记伪造实测。
    const repaired = num(cap.estimatedMin);
    if (repaired === null || repaired < 0 || repaired > 525600
      || repaired > 0 && (!(num(cap.estimatedFraction) > 0)
        || num(cap.estimatedFraction) > policy.repairMaxFraction
        || !(num(cap.estimatedAhFraction) >= 0 && num(cap.estimatedAhFraction) <= 1)
        || !Array.isArray(cap.repairs) || !cap.repairs.length)) {
      return { ...result, reason: 'unverified' };
    }
    const percent = boundedPercent;
    if (percent === null) return { ...result, reason: 'range' };
    // 口径标注：不再拒绝，只降级为「估算值」并在界面说明缺哪条证据。
    const caveats = repaired > 0 ? ["含受限补算"] : [];
    if (cap.source !== 'raw-current') caveats.push('电流来源未标为车机原始值');
    if (cap.measurementSide !== 'battery') caveats.push('电流测量位置未确认');
    if (nominal.configuration === 'model-default-unverified') caveats.push('电池规格用车型默认值');
    return {
      percent, reason: rawPercent > 100 ? 'range' : 'estimate', classification: 'estimate',
      stable: cap?.solid === true && caveats.length === 0,
      confidence: caveats.length === 0 ? 'verified' : 'estimated',
      caveats, fullEnergyWh: null,
    };
  }


return {healthEstimate};})();""")
} }
