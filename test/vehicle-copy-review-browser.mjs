#!/usr/bin/env node
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync, existsSync, mkdirSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL, fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const output = path.join(root, 'artifacts/vehicle-copy-review');
const browser = process.env.COPY_REVIEW_CHROMIUM;
assert.ok(browser && existsSync(browser), 'Set COPY_REVIEW_CHROMIUM to Chromium/Edge executable');
const profile = mkdtempSync(path.join(os.tmpdir(), 'vehicle-copy-review-'));
const child = spawn(browser, ['--headless=new', '--no-first-run', '--no-default-browser-check', '--disable-gpu', '--remote-debugging-port=0', '--user-data-dir=' + profile, 'about:blank'], { stdio: 'ignore' });
let socket, browserError;
child.on('error', error => { browserError = error; });
try {
  const portFile = path.join(profile, 'DevToolsActivePort');
  for (let attempt = 0; !existsSync(portFile) && attempt < 120; attempt++) {
    if (browserError) throw browserError;
    if (child.exitCode !== null) throw Error('Browser exited: ' + child.exitCode);
    await delay(100);
  }
  const port = readFileSync(portFile, 'utf8').split('\n')[0];
  const targets = await (await fetch('http://127.0.0.1:' + port + '/json/list')).json();
  const target = targets.find(item => item.type === 'page');
  assert.ok(target, 'Missing browser page target');
  socket = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.addEventListener('open', resolve, { once: true }); socket.addEventListener('error', reject, { once: true }); });
  let sequence = 0;
  const pending = new Map(), errors = [];
  socket.addEventListener('message', event => {
    const message = JSON.parse(event.data);
    if (message.id) { const call = pending.get(message.id); pending.delete(message.id); if (message.error) call?.reject(Error(message.error.message)); else call?.resolve(message.result); }
    if (message.method === 'Runtime.exceptionThrown') errors.push(message.params.exceptionDetails.text + ': ' + (message.params.exceptionDetails.exception?.description ?? ''));
    if (message.method === 'Page.javascriptDialogOpening') send('Page.handleJavaScriptDialog', { accept: true }).catch(() => {});
  });
  function send(method, params = {}) {
    return new Promise((resolve, reject) => {
      const id = ++sequence; const timer = setTimeout(() => { pending.delete(id); reject(Error('CDP timeout: ' + method)); }, 15000);
      pending.set(id, { resolve: value => { clearTimeout(timer); resolve(value); }, reject: error => { clearTimeout(timer); reject(error); } });
      socket.send(JSON.stringify({ id, method, params }));
    });
  }
  async function evaluate(expression) {
    const result = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    if (result.exceptionDetails) throw Error(result.exceptionDetails.exception?.description ?? result.exceptionDetails.text);
    return result.result.value;
  }
  async function loaded() {
    for (let attempt = 0; attempt < 100; attempt++) {
      if (await evaluate('Boolean(window.COPY_REVIEW)')) return;
      if (errors.length) throw Error(errors.join('\n'));
      await delay(60);
    }
    throw Error('Review did not initialize: ' + await evaluate('document.body.innerText.slice(-1500)'));
  }
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Emulation.setDeviceMetricsOverride', { width: 1440, height: 1000, deviceScaleFactor: 1, mobile: false });
  await send('Page.navigate', { url: pathToFileURL(path.join(output, 'index.html')).href });
  await loaded();
  assert.equal(await evaluate('COPY_REVIEW.data.entries.length'), 69);
  assert.equal(await evaluate('COPY_REVIEW.getDraft().changes.length'), 0);
  const fixture = await evaluate("(() => { const shared = COPY_REVIEW.data.entries.flatMap(e => e.variants).filter(v => v.key === 'csd_not_loaded'); return { first: shared[0], second: shared[1] }; })()");
  assert.ok(fixture.second);
  const first = JSON.stringify(fixture.first.id), second = JSON.stringify(fixture.second.id);
  await evaluate('COPY_REVIEW.selectUsage(' + first + ')');
  await evaluate("document.getElementById('scope-resource').click(); var f=document.getElementById('draft-zh'); f.value='审校测试：正在读取车辆设置'; f.dispatchEvent(new Event('input',{bubbles:true})); document.getElementById('save-zh').click();");
  assert.equal(await evaluate('COPY_REVIEW.effectiveText(' + second + ", 'zh')"), '审校测试：正在读取车辆设置');
  await evaluate("document.getElementById('scope-usage').click(); var f=document.getElementById('draft-zh'); f.value='审校测试：本项等待加载'; f.dispatchEvent(new Event('input',{bubbles:true})); document.getElementById('save-zh').click();");
  assert.equal(await evaluate('COPY_REVIEW.effectiveText(' + first + ", 'zh')"), '审校测试：本项等待加载');
  assert.equal(await evaluate('COPY_REVIEW.effectiveText(' + second + ", 'zh')"), '审校测试：正在读取车辆设置');
  await evaluate("document.getElementById('delete-zh').click()");
  assert.equal(await evaluate('COPY_REVIEW.effectiveText(' + first + ", 'zh')"), '');
  await evaluate("document.getElementById('undo').click()");
  assert.equal(await evaluate('COPY_REVIEW.effectiveText(' + first + ", 'zh')"), '审校测试：本项等待加载');
  await evaluate("document.getElementById('redo').click()");
  assert.equal(await evaluate('COPY_REVIEW.effectiveText(' + first + ", 'zh')"), '');
  const draft = await evaluate('COPY_REVIEW.getDraft()');
  assert.equal(draft.changes.length, 2);
  const downloadDirectory = path.join(profile, 'downloads');
  mkdirSync(downloadDirectory);
  await send('Browser.setDownloadBehavior', { behavior: 'allow', downloadPath: downloadDirectory });
  await evaluate("document.getElementById('export-json').click()");
  const exportedPath = path.join(downloadDirectory, 'vehicle-copy-review-changes.json');
  for (let attempt = 0; !existsSync(exportedPath) && attempt < 100; attempt++) await delay(50);
  const exported = JSON.parse(readFileSync(exportedPath, 'utf8'));
  assert.deepEqual(exported.changes, draft.changes);
  assert.equal(exported.review.length, 2);
  await evaluate("document.getElementById('reset-all').click()");
  assert.equal(await evaluate('COPY_REVIEW.getDraft().changes.length'), 0);
  const dom = await send('DOM.getDocument');
  const input = await send('DOM.querySelector', { nodeId: dom.root.nodeId, selector: '#import-file' });
  await send('DOM.setFileInputFiles', { nodeId: input.nodeId, files: [exportedPath] });
  for (let attempt = 0; attempt < 100; attempt++) {
    if (await evaluate('COPY_REVIEW.getDraft().changes.length === 2')) break;
    await delay(50);
  }
  assert.deepEqual(await evaluate('COPY_REVIEW.getDraft()'), draft);
  assert.equal(await evaluate('COPY_REVIEW.validateImport(COPY_REVIEW.getDraft()).ok'), true);
  assert.equal(await evaluate("COPY_REVIEW.validateImport({...COPY_REVIEW.getDraft(),fingerprint:'other'}).ok"), false);
  await send('Page.reload');
  await loaded();
  assert.deepEqual(await evaluate('COPY_REVIEW.getDraft()'), draft);
  const timed = await evaluate("COPY_REVIEW.data.entries.flatMap(e=>e.variants).find(v=>v.key==='cvp_phone_state').id");
  await evaluate('COPY_REVIEW.selectUsage(' + JSON.stringify(timed) + "); var f=document.getElementById('draft-zh'); f.value='时段占位符丢失'; f.dispatchEvent(new Event('input',{bubbles:true})); document.getElementById('save-zh').click();");
  assert.deepEqual(await evaluate('COPY_REVIEW.getDraft()'), draft);
  assert.match(await evaluate("document.getElementById('status').innerText"), /占位符/);
  await evaluate("COPY_REVIEW.selectResource('csd_not_loaded'); document.getElementById('view-settings').click()");
  await evaluate("const s=document.getElementById('search'); s.value='胎压'; s.dispatchEvent(new Event('input',{bubbles:true}));");
  assert.match(await evaluate("document.getElementById('entry-list').innerText"), /胎压/);
  await evaluate("document.getElementById('search').value=''; document.getElementById('search').dispatchEvent(new Event('input',{bubbles:true})); document.getElementById('reset-all').click();");
  assert.equal(await evaluate('COPY_REVIEW.getDraft().changes.length'), 0);
  const desktop = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
  writeFileSync(path.join(output, 'preview-desktop.png'), Buffer.from(desktop.data, 'base64'));
  await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 1, mobile: true });
  const mobileSize = await evaluate('({scroll:document.documentElement.scrollWidth,width:innerWidth})');
  assert.ok(mobileSize.scroll <= mobileSize.width + 1, 'Mobile overflow: ' + JSON.stringify(mobileSize));
  const mobile = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
  writeFileSync(path.join(output, 'preview-mobile.png'), Buffer.from(mobile.data, 'base64'));
  assert.deepEqual(errors, []);
  console.log('PASS: 69 entries; shared/usage edits; delete/undo/redo; placeholders; JSON export/import and validation; persistence; search; responsive layout; screenshots.');
} finally {
  socket?.close();
  child.kill();
  await Promise.race([new Promise(resolve => child.once('exit', resolve)), delay(3000)]);
  try { rmSync(profile, { recursive: true, force: true, maxRetries: 4, retryDelay: 200 }); } catch { /* Disposable profile may be briefly locked on Windows. */ }
}
