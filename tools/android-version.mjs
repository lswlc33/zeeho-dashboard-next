// 版本单源仍为gradle.properties；这里只计算语义进位和Android严格递增的构建号。
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export function parseVersion(text) {
  if (!/^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$/.test(text)) throw Error('需要完整三段版本号');
  const parts = text.split('.').map(Number);
  if (parts.some(value => !Number.isSafeInteger(value)) || parts[1] > 99 || parts[2] > 99) throw Error('版本字段超出范围');
  return parts;
}
export function nextVersion(text, impact) {
  const parts = parseVersion(text);
  const index = ['major', 'minor', 'patch'].indexOf(impact);
  if (index < 0) throw Error('影响级别应为major、minor或patch');
  parts[index]++;
  for (let i = index + 1; i < 3; i++) parts[i] = 0;
  // 用户约定：次位或末位到99立即向上一位进位，回零；主版本无99上限。
  for (let i = 2; i > 0; i--) if (parts[i] >= 99) { parts[i] = 0; parts[i - 1]++; }
  if (!Number.isSafeInteger(parts[0])) throw Error('主版本超出安全整数范围');
  return parts.join('.');
}
export function planVersion(source, impact, records = []) {
  parseVersion(source.versionName);
  if (!Number.isSafeInteger(source.versionCode) || source.versionCode < 1) throw Error('Android构建号无效');
  let base = source.versionName;
  let floor = source.versionCode;
  for (const record of records.filter(Boolean)) {
    const code = record.apkCode ?? record.versionCode;
    if (!Number.isSafeInteger(code) || code < 1) throw Error('版本检查点或已发布构建号无效');
    floor = Math.max(floor, code);
    if (record.versionName) {
      const current = parseVersion(base), other = parseVersion(record.versionName);
      const cmp = other[0] - current[0] || other[1] - current[1] || other[2] - current[2];
      if (cmp > 0) base = record.versionName;
    }
  }
  if (floor >= 2100000000) throw Error('Android构建号已达平台上限');
  return {versionName: nextVersion(base, impact), versionCode: floor + 1};
}
if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [mode = 'plan', impact = 'patch', ...args] = process.argv.slice(2);
  if (!['plan', 'bump'].includes(mode)) throw Error('用法：android-version.mjs plan|bump patch|minor|major [--checkpoint file] [--published file]');
  const files = [];
  const explicitPublished = args.includes("--published");
  if (!explicitPublished) {
    const configured = process.env.COUI_PUBLISHED_MANIFEST;
    const local = configured || path.resolve(ROOT, "../zeeho-3d-models/app/version3.json");
    if (fs.existsSync(local)) files.push(local);
    else throw Error("找不到已发布清单；请设置COUI_PUBLISHED_MANIFEST或显式--published，不能跳过高水位");
  }
  const checkpoint = process.env.COUI_RELEASE_CHECKPOINT || path.join(ROOT, '.state/android-release.json');
  if (fs.existsSync(checkpoint)) files.push(checkpoint);
  for (let i = 0; i < args.length; i += 2) {
    if (!['--checkpoint', '--published'].includes(args[i]) || !args[i+1]) throw Error('版本输入参数无效');
    files.push(path.resolve(args[i+1]));
  }
  const file = path.join(ROOT, 'app-shell/gradle.properties');
  const text = fs.readFileSync(file, 'utf8');
  const source = {versionCode: Number(text.match(/^webnext.versionCode=([0-9]+)/m)?.[1]), versionName: text.match(/^webnext.versionName=([^\r\n]+)/m)?.[1]};
  const next = planVersion(source, impact, [...new Set(files)].map(item => JSON.parse(fs.readFileSync(item, 'utf8'))));
  if (mode === 'bump') fs.writeFileSync(file, text.replace(/^webnext.versionCode=[^\r\n]+/m, 'webnext.versionCode='+next.versionCode).replace(/^webnext.versionName=[^\r\n]+/m, 'webnext.versionName='+next.versionName));
  console.log(JSON.stringify({impact, source, next, changed: mode === 'bump'}, null, 2));
}
