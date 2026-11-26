#!/usr/bin/env node
// 第三方声明专用入口；只使用本机 Node/Python 标准库，不调用 Gradle 或安装依赖。
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
const self = fileURLToPath(import.meta.url);
if (process.argv[2] === '--fetch-evidence-url') {
  const url = new URL(process.argv[3]);
  if (url.protocol !== 'https:' || !['repo.maven.apache.org', 'dl.google.com', 'raw.githubusercontent.com'].includes(url.hostname)) {
    throw Error('不支持的上游证据地址');
  }
  let error;
  for (let i = 0; i < 3; i++) {
    try {
      const response = await fetch(url, { signal: AbortSignal.timeout(18000) });
      if (!response.ok) throw Error('HTTP ' + response.status + ' ' + url);
      const bytes = Buffer.from(await response.arrayBuffer());
      if (bytes.length > 16 * 1024 * 1024) throw Error('证据超过 16 MiB');
      process.stdout.write(bytes); error = undefined; break;
    } catch (e) { error = e; }
  }
  if (error) { console.error(error.message); process.exitCode = 1; }
} else {
  const helper = fileURLToPath(new URL('./coui-third-party-notices.py', import.meta.url));
  const result = spawnSync(process.env.COUI_NOTICES_PYTHON || 'python', ['-X', 'utf8', helper, ...process.argv.slice(2)], {
    stdio: 'inherit', windowsHide: true, env: { ...process.env, COUI_NOTICES_NODE: process.execPath, COUI_NOTICES_FETCH_HELPER: self },
  });
  if (result.error) { console.error('无法启动本机 Python 3：' + result.error.message); process.exitCode = 1; }
  else process.exitCode = result.status ?? 1;
}
