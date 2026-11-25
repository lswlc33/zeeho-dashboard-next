// 仅由 DEV_BROWSER=1 开发服务器提供；模拟配置与账号使用独立命名空间。
(() => {
  if (window.ZeehoShell) return;
  const json = JSON.stringify;
  const key = 'zeeho.dev.shell.v1';
  let data = {};
  try {
    const stored = JSON.parse(localStorage.getItem(key) || '{}');
    if (stored && typeof stored === 'object' && !Array.isArray(stored)) data = stored;
  } catch { /* 损坏的模拟配置不阻塞页面，也不回退读取原账号空间。 */ }
  const save = next => { localStorage.setItem(key, json(next)); data = next; return true; };
  const patch = values => save({ ...data, ...values });
  const notice = name => {
    const U = window.UI, A = window.APP;
    if (U && A) U.sheet(A.phone(), { key: 'dev-native', title: name, body:
      '<div class="note info">开发预览：已开放此入口。此操作需要手机或车辆硬件，浏览器不会执行真实操作。</div>' });
  };
  const widgets = id => ({ id: Number(id), bound: true, size: Number(id) === 1 ? '4x2' : '4x4',
    dark: -1, vin: '', currentVin: window.APP?.state.vin || '', showName: true, showTime: true, timeMode: 0, tap: 0,
    ids: [1, 2], stats4x2: [], stats4x4: [], instances: [{ id: 1, size: '4x2' }, { id: 2, size: '4x4' }],
    ...(data['widget.' + id] || {}) });
  const groups = ['service', 'message', 'charge_start', 'charge_progress', 'charge_full', 'charge_stop',
    'task', 'low', 'offline', 'tire', 'auth', 'capture', 'action'];
  const noop = () => {};
  const tones = Object.fromEntries([0, 10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 99, 100]
    .map(t => [t, '#' + Math.round(t * 2.55).toString(16).padStart(2, '0').repeat(3)]));
  window.__zeehoDevPreview = true;
  window.__zeehoDevNativePage = notice;
  // 固定业务域名走测试服同源转发，避开局域网 Origin 的 CORS 限制。
  const browserFetch = window.fetch.bind(window);
  const upstreams = { 'https://zeeho.wintsa123.top': 'market', 'https://tapi.zeehoev.com': 'app', 'https://h5.zeehoev.com': 'h5' };
  window.fetch = (input, init) => {
    const url = new URL(input instanceof Request ? input.url : input, location.href);
    const name = upstreams[url.origin];
    if (!name) return browserFetch(input, init);
    const target = location.origin + '/__dev/proxy/' + name + url.pathname + url.search;
    return browserFetch(input instanceof Request ? new Request(target, input) : target,
      { ...init, credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error' });
  };
  // 仅测试页使用浏览器请求；沿用 API 的签名、鉴权和 read 回调，不模拟真实接口成功。
  window.__zeehoDevFetch = async function (url, opts = {}, read = null) {
    if (!this.isCurrent()) throw this.retiredError();
    this.transport = 'web';
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(new DOMException('请求超时', 'TimeoutError')), 20000);
    try {
      const r = await fetch(url, { ...opts, signal: controller.signal });
      const body = await r.text();
      if (!this.isCurrent()) throw this.retiredError();
      const response = { http: r.status, status: r.status, ok: r.ok, body, text: async () => body };
      const result = read ? await read(response) : response;
      if (!this.isCurrent()) throw this.retiredError();
      return result;
    } finally { clearTimeout(timer); }
  };
  const url = new URL(location.href);
  url.searchParams.set('_shellNav', 'dev-preview');
  history.replaceState(history.state, '', url);
  window.ZeehoShell = {
    appVersion: () => 'DEV 浏览器预览',
    insets: () => json({ top: 0, bottom: 0 }),
    dynamicColors: () => json({ available: true, palettes: Object.fromEntries(
      ['primary', 'secondary', 'tertiary', 'neutral', 'neutralVariant'].map(name => [name, tones])) }),
    pageReady: noop, pageReadyV2: noop, setDark: noop, setThemeColors: noop, setInductiveTheme: noop,
    syncSession: noop, syncSessionV2: noop, syncStatus: noop,
    storeVersion: () => 2,
    // 阻止正式 App 的旧账号迁移流程读取或删除浏览器原账号副本。
    storeAll: () => json({ 'zeeho.session.cleared.v1': '1', ...data.store }),
    storeBootstrap: () => json({ 'zeeho.session.cleared.v1': '1', ...data.store }),
    storeCommit: text => {
      const { puts = {}, removes = [] } = JSON.parse(text), store = { ...data.store, ...puts };
      for (const name of removes) delete store[name];
      return patch({ store });
    },
    background: () => data.background !== false,
    setBackground: value => patch({ background: value === true || value === '1' }),
    backgroundStatus: () => json({ enabled: data.background !== false, configured: false,
      service: false, serviceRunning: false, foreground: false, notifications: true,
      authFailed: false, lastError: '开发预览：浏览器没有后台服务', batteryExempt: true }),
    autoTask: () => json({ enabled: false, time: '09:00', ...(data.autoTask || {}) }),
    setAutoTask: text => patch({ autoTask: { ...data.autoTask, ...JSON.parse(text) } }),
    autoTaskScope: id => json(data['auto.' + id] || { sign: true, tasks: true }),
    setAutoTaskScope: text => { const value = JSON.parse(text); return patch({ ['auto.' + value.accountId]: value }); },
    notifyGroups: () => json({ ok: true, allowed: true, groups: groups.map(id => ({ id, on: data['notify.' + id] !== false })) }),
    setNotifyGroup: (id, on) => patch({ ['notify.' + id]: on === true || on === '1' }),
    widgetSettings: () => json(widgets(0)),
    widgetSettingsFor: id => json(widgets(id)),
    widgetSettingsForSize: (id, size) => json({ ...widgets(id), size }),
    setWidgetSetting: (name, value) => window.ZeehoShell.setWidgetSettingFor(0, name, value),
    setWidgetSettingFor: (id, name, value) => patch({ ['widget.' + id]: { ...widgets(id),
      [name]: name === 'vin' ? value : ['showName', 'showTime'].includes(name) ? value === '1' || value === 'true' : Number(value) } }),
    resetWidgetSettings: id => { const next = { ...data }; delete next['widget.' + id]; save(next); return json({ ok: true }); },
    batteryHistory: () => json({ ok: true, points: [], stats: {} }),
    batteryOcvHistory: () => json({ ok: true, from: 0, to: 0, count: 0, truncated: false, samples: [] }),
    chargeLog: () => json({ ok: true, sessions: [] }),
    autoReviveBackground: noop,
    captureStatus: () => json({ active: false, running: false, state: 'idle', message: '开发预览不抓取真实凭据' }),
    stopCapture: noop, clearCapture: noop, captureDiag: () => 'DEV：模拟抓取入口，无真实 VPN',
    updateStatus: () => json({ ok: true }),
    keepaliveModuleInfo: () => json({ ok: true, installed: false, message: '开发预览' }),
    panelLineVersion: () => 1,
    panelLineInfo: () => json({ ok: true, line: 'github', navigationId: 'dev-preview' }),
    wallpaperLocalCapabilities: () => json({ version: 2, singleImage: true, displayWallpaperSet: '1', numberMin: 1, numberMax: 10 }),
  };
  // 原生页面可检查入口；不将未发生的设备操作报告为成功。
  for (const [method, name] of Object.entries({
    openRecovery: '欢迎与恢复', openMeterOta: '仪表固件升级', openWallpaperTransfer: '车机壁纸传输',
    openSettings: '系统设置', openShellSettings: '系统设置', launchOfficialApp: '打开极核 App', openOfficialApp: '打开极核 App',
    startCapture: '登录态抓取', restartBackground: '后台服务', downloadAppUpdate: '下载 App 更新',
    beginAppUpdate: '软件更新', beginPageUpdate: '面板更新', beginPanelLine: '面板线路切换',
    beginWallpaperTransfer: '车机壁纸传输', beginWallpaperTransferLocal: '车机壁纸传输',
    beginInductiveSession: '感应解锁与孪生仪表', beginRideRecording: '骑行记录',
  })) window.ZeehoShell[method] = () => { notice(name); return ''; };
  window.ZeehoShell.openRecovery = () => { notice('欢迎与恢复'); return true; };
  for (const method of ['cancelInductiveSession', 'inductiveSessionAction', 'rideRecordingAction',
    'detachRideRecording', 'cancelWallpaperTransfer', 'wallpaperTransferAction', 'cancelPanelLine']) window.ZeehoShell[method] = noop;
  for (const method of ['pollInductiveSession', 'pollRideRecording', 'pollAppUpdate', 'pollPageUpdate',
    'pollPanelLine', 'pollWallpaperTransfer']) window.ZeehoShell[method] = () => json({ done: true, ok: false, error: '开发预览没有原生设备' });
  window.ZeehoCast = {
    version: () => 'dev-preview',
    available: () => json({ ok: true, available: true }),
    getStatus: () => json({ ok: true, phase: 'idle', projectionReady: false }),
    getDiagnostics: () => json({ ok: true, entries: [], message: 'DEV：不连接车机、不录屏' }),
    requestProjection: () => { notice('录屏授权与车机投屏'); return json({ ok: false, error: '开发预览不录屏' }); },
    pair: () => { notice('车机配对'); return json({ ok: false, error: '开发预览不连接车机' }); },
    start: () => { notice('车机投屏'); return json({ ok: false, error: '开发预览不投屏' }); },
    stop: () => json({ ok: true, phase: 'idle' }), forgetProfile: () => json({ ok: true }),
  };
  document.addEventListener('DOMContentLoaded', () => {
    const tag = document.createElement('div');
    tag.textContent = 'DEV · 同源转发 · 原生硬件模拟';
    tag.style.cssText = 'position:fixed;top:0;left:50%;transform:translateX(-50%);z-index:100000;font:10px sans-serif;color:#795000;background:#fff0bd;border-radius:0 0 6px 6px;padding:2px 8px;pointer-events:none';
    document.body.append(tag);
  });
})();
