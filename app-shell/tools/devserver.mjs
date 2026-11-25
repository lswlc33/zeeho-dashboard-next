// 本机测试服：给 debug 壳用（adb reverse 到设备 localhost）。
//
//   node tools/devserver.mjs <网页产物目录> [端口]        （在 dashboard/app-shell/ 下跑）
//   THROTTLE=40000 node tools/devserver.mjs <网页产物目录> 8787   # 限速，方便截首启进度条
//   DEV_BROWSER=1 HOST=0.0.0.0 node tools/devserver.mjs ../../public 8788
//
// 默认只服务静态文件；DEV_BROWSER=1 额外转发固定业务域名，所有响应 no-store。
// 对文本资源按 Accept-Encoding 返回 gzip，和 GitHub Pages 的真实行为一致。
import http from 'node:http';
import https from 'node:https';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const dir = path.resolve(process.argv[2] || '.');
const port = Number(process.argv[3] || 8787);
const throttle = Number(process.env.THROTTLE || 0);
const host = process.env.HOST || '127.0.0.1';
const browserPreview = process.env.DEV_BROWSER === '1';
const upstreams = { market: 'https://zeeho.wintsa123.top', app: 'https://tapi.zeehoev.com', h5: 'https://h5.zeehoev.com' };
const mime = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
  '.png': 'image/png',
  '.css': 'text/css; charset=utf-8',
};
const compressible = new Set(['.html', '.js', '.json', '.webmanifest', '.css']);

http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  let p = decodeURIComponent(u.pathname);
  if (p === '/') p = '/index.html';
  if (p.startsWith('/__dev/proxy/')) {
    const [, , , name, ...parts] = u.pathname.split('/');
    if (!browserPreview || !Object.hasOwn(upstreams, name)) { res.writeHead(404); res.end(); return; }
    if (req.headers.origin && req.headers.origin !== 'http://' + req.headers.host) {
      res.writeHead(403); res.end(); return;
    }
    const target = new URL(upstreams[name]);
    target.pathname = '/' + parts.join('/'); target.search = u.search;
    const headers = { ...req.headers };
    for (const key of Object.keys(headers)) {
      if (['host', 'connection', 'cookie', 'origin', 'referer', 'transfer-encoding', 'upgrade', 'expect'].includes(key)
        || key.startsWith('sec-') || key.startsWith('proxy-')) delete headers[key];
    }
    const upstream = https.request(target, { method: req.method, headers }, response => {
      const output = { ...response.headers, 'cache-control': 'no-store' };
      for (const key of ['set-cookie', 'connection', 'transfer-encoding', 'access-control-allow-origin', 'access-control-allow-credentials']) delete output[key];
      res.writeHead(response.statusCode, output);
      response.on('error', () => res.destroy());
      response.pipe(res);
    });
    upstream.setTimeout(60000, () => upstream.destroy(new Error('timeout')));
    upstream.on('error', () => {
      if (res.destroyed) return;
      if (res.headersSent) { res.destroy(); return; }
      res.writeHead(502, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
      res.end('{"error":"开发转发失败，请检查测试服务器网络"}');
    });
    req.on('aborted', () => upstream.destroy());
    res.on('close', () => upstream.destroy());
    req.pipe(upstream);
    return;
  }
  if (p === '/__dev/browser.js') {
    if (!browserPreview) { res.writeHead(404); res.end(); return; }
    res.writeHead(200, { 'Content-Type': mime['.js'], 'Cache-Control': 'no-store' });
    res.end(fs.readFileSync(fileURLToPath(new URL('./dev-browser.js', import.meta.url))));
    return;
  }
  if (p === '/api/status' || p.startsWith('/api/')) {
    res.writeHead(404, { 'Content-Type': 'application/json' });
    res.end('{}');
    return;
  }
  const f = path.join(dir, p);
  if (!f.startsWith(dir + path.sep)) {
    res.writeHead(403);
    res.end();
    return;
  }
  fs.stat(f, (e, st) => {
    if (e || !st.isFile()) {
      res.writeHead(404, { 'Content-Type': 'text/plain' });
      res.end('not found');
      return;
    }
    fs.readFile(f, (err, raw) => {
      if (err) {
        res.writeHead(500);
        res.end();
        return;
      }
      // 只改开发服响应：预览可使用 demo 或浏览器直连，生产入口和真实 API 鉴权保持原样。
      // shortcut: 仅支持 public 多文件源码，预览签名单文件时需使用原生壳。
      if (browserPreview && p === '/index.html') {
        raw = Buffer.from(raw.toString().replace(/<script id="zeeho-platform-entry">[\s\S]*?<\/script>/,
          '<script src="/__dev/browser.js"></script>'));
      }
      if (browserPreview && p === '/js/api.js') {
        raw = Buffer.from(raw.toString().replace('async fetchT(url, opts = {}, read = null) {',
          'async fetchT(url, opts = {}, read = null) { if (window.__zeehoDevPreview) return window.__zeehoDevFetch.call(this, url, opts, read);'));
      }
      if (browserPreview && p === '/js/app.js') {
        raw = Buffer.from(raw.toString().replace(/function featuresEnabled\(\) \{[\s\S]*?\n  \}/,
          'function featuresEnabled() { return true; }')
          .replace("if (controls) {\n      if (controls.hasAttribute", "if (controls) {\n      if (compact && controls.contains(document.activeElement)) document.activeElement.blur();\n      if (controls.hasAttribute")
          .replace('function isIOS() {', 'function isIOS() { if (window.__zeehoDevPreview) return false;')
          // 模拟车辆没有真实账号，不能向空的原生账号列表写入车辆缓存。
          .replace('if (accAvail()) {\n      if (passive)', "if (accAvail() && !(window.__zeehoDevPreview && API.source === 'demo')) {\n      if (passive)")
          .replace('function openWallpaperTransfer(spec) {',
            "function openWallpaperTransfer(spec) { if (window.__zeehoDevPreview) { window.__zeehoDevNativePage('车机壁纸传输'); return true; }")
          .replace("function getInductiveUiContext(mode = 'pair2') {",
            "function getInductiveUiContext(mode = 'pair2') { if (window.__zeehoDevPreview) return { navId: 'dev-preview', vin: S.vin, frame: 1, vehicleName: '开发预览', isCurrent: () => true };"));
      }
      if (browserPreview && p === '/js/app/inductive.js') {
        raw = Buffer.from(raw.toString().replace("function available(mode = 'pair2') {",
          "function available(mode = 'pair2') { if (window.__zeehoDevPreview) return true;"));
      }
      if (browserPreview && p === '/js/app/shell.js') {
        raw = Buffer.from(raw.toString().replace('function openRecovery() {',
          "function openRecovery() { if (window.__zeehoDevPreview) { window.__zeehoDevNativePage('欢迎与恢复'); return true; }"));
      }
      const ext = path.extname(f).toLowerCase();
      const wantsGzip = /\bgzip\b/.test(req.headers['accept-encoding'] || '');
      let body = raw;
      const headers = {
        'Content-Type': mime[ext] || 'application/octet-stream',
        'Cache-Control': 'no-store',
      };
      if (wantsGzip && compressible.has(ext) && raw.length > 1024) {
        body = zlib.gzipSync(raw);
        headers['Content-Encoding'] = 'gzip';
      }
      headers['Content-Length'] = body.length;
      res.writeHead(200, headers);
      if (!throttle) {
        res.end(body);
        return;
      }
      const chunk = 16 * 1024;
      const delay = Math.max(20, chunk / throttle * 1000);
      let off = 0;
      const timer = setInterval(() => {
        if (off >= body.length) {
          clearInterval(timer);
          res.end();
          return;
        }
        res.write(body.subarray(off, off + chunk));
        off += chunk;
      }, delay);
      res.on('close', () => clearInterval(timer));
    });
  });
}).listen(port, host, () => {
  console.log('serving ' + dir + ' on ' + host + ':' + port
    + (browserPreview ? ' browser-preview (demo)' : '') + (throttle ? ' throttle=' + throttle : ''));
});
