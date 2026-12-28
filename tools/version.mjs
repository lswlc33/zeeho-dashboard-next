// 跨平台版本号唯一入口：Android 与 iOS 共用一个 versionName / versionCode。
// 只做规划与写回 gradle.properties；构建、签名、移交产物由发布流程负责。
import fs from 'node:fs';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {planVersion, parseVersion} from './android-version.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const COUI_ANDROID_PACKAGE = 'io.github.lswlc33.zeehocoui';
export const COUI_IOS_BUNDLE = 'io.github.lswlc33.zeehocoui.ios';
const DEFAULT_PUBLISHED = [
  path.resolve(ROOT, '../zeeho-3d-models/app/version3.json'),
  path.resolve(ROOT, '../zeeho-3d-models/app/version2.json'),
];
const LOCAL_CHECKPOINTS = [
  path.resolve(ROOT, '.state/version.json'),
  path.resolve(ROOT, '.state/android-release.json'),
];

/** Android manifest (app/version3.json) → 本应用记录。 */
export function fromAndroidManifest(json) {
  if (!json || json.packageName !== COUI_ANDROID_PACKAGE) return null;
  return {versionCode: Number(json.versionCode), versionName: json.versionName, source: 'version3.json'};
}

/**
 * iOS 源文件 (app/version2.json) → 本应用记录。
 * 只认 bundleIdentifier 匹配的 app 条目；旧面板（dashboard.ios）的构建号不参与本项目高水位。
 */
export function fromIosSource(json) {
  const app = (json?.apps || []).find(item => item?.bundleIdentifier === COUI_IOS_BUNDLE);
  if (!app) return null;
  const builds = [app.buildVersion, ...(app.versions || []).map(item => item?.buildVersion)]
    .map(value => Number(value)).filter(value => Number.isSafeInteger(value) && value > 0);
  if (!builds.length) return null;
  return {versionCode: Math.max(...builds), versionName: app.version, source: 'version2.json'};
}

/** 本机预约/检查点 → 记录（沿用 Android 旧字段名）。 */
export function fromCheckpoint(json, source = 'checkpoint') {
  if (!json) return null;
  const code = Number(json.apkCode ?? json.versionCode);
  if (!Number.isSafeInteger(code) || code < 1) return null;
  return {versionCode: code, versionName: json.versionName, source};
}

const readJson = file => JSON.parse(fs.readFileSync(file, 'utf8'));

/** 把清单/检查点文件映射成记录；无法识别的文件直接报错，不静默忽略。 */
export function recordFrom(file) {
  const json = readJson(file);
  const record = file.endsWith('version2.json') ? fromIosSource(json)
    : file.endsWith('version3.json') ? fromAndroidManifest(json)
    : fromCheckpoint(json, path.basename(file));
  if (!record) throw Error('清单中没有本项目的版本记录：' + path.relative(ROOT, file));
  return record;
}

/** 同步 iOS Xcode 配置与扩展 target 中的版本号，确保 App 本体与发布清单一致。 */
export function syncIosVersionFiles(version) {
  const xcconfigFile = path.join(ROOT, 'ios-shell/Configuration/Base.xcconfig');
  const xcconfig = fs.readFileSync(xcconfigFile, 'utf8');
  fs.writeFileSync(xcconfigFile, xcconfig
    .replace(/^(MARKETING_VERSION\s*=\s*)[^\r\n]+/m, '$1' + version.versionName)
    .replace(/^(CURRENT_PROJECT_VERSION\s*=\s*)[^\r\n]+/m, '$1' + version.versionCode));
  const pbxFile = path.join(ROOT, 'ios-shell/ZeehoCouiApp.xcodeproj/project.pbxproj');
  const pbx = fs.readFileSync(pbxFile, 'utf8');
  fs.writeFileSync(pbxFile, pbx
    .replace(/(\bMARKETING_VERSION\s*=\s*)[^;]+;/g, '$1' + version.versionName + ';')
    .replace(/(\bCURRENT_PROJECT_VERSION\s*=\s*)[^;]+;/g, '$1' + version.versionCode + ';'));
}

function readSource() {
  const text = fs.readFileSync(path.join(ROOT, 'app-shell/gradle.properties'), 'utf8');
  const versionCode = Number(text.match(/^webnext\.versionCode=([0-9]+)/m)?.[1]);
  const versionName = text.match(/^webnext\.versionName=([^\r\n]+)/m)?.[1];
  if (!Number.isSafeInteger(versionCode) || versionCode < 1 || !versionName) throw Error('gradle.properties 版本字段无效');
  parseVersion(versionName);
  return {versionCode, versionName};
}

function collectInputs(explicit) {
  const files = explicit.length ? explicit.map(file => path.resolve(file)) : DEFAULT_PUBLISHED.filter(file => fs.existsSync(file));
  if (!files.length) throw Error('找不到已发布清单；请显式 --published，不能跳过高水位');
  for (const file of LOCAL_CHECKPOINTS) if (fs.existsSync(file)) files.push(file);
  return [...new Set(files)];
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [mode = 'plan', impact = 'patch', ...args] = process.argv.slice(2);
  if (!['plan', 'bump', 'show'].includes(mode)) {
    throw Error('用法：version.mjs show | plan|bump patch|minor|major [--published file ...]');
  }
  const explicit = [];
  for (let i = 0; i < args.length; i += 2) {
    if (args[i] !== '--published' || !args[i + 1]) throw Error('版本输入参数无效');
    explicit.push(args[i + 1]);
  }
  const source = readSource();
  if (mode === 'show') { console.log(JSON.stringify({source, inputs: collectInputs(explicit)}, null, 2)); process.exit(0); }
  const files = collectInputs(explicit);
  const records = files.map(recordFrom);
  const next = planVersion(source, impact, records);
  if (mode === 'bump') {
    const file = path.join(ROOT, 'app-shell/gradle.properties');
    const text = fs.readFileSync(file, 'utf8');
    fs.writeFileSync(file, text
      .replace(/^webnext\.versionCode=[^\r\n]+/m, 'webnext.versionCode=' + next.versionCode)
      .replace(/^webnext\.versionName=[^\r\n]+/m, 'webnext.versionName=' + next.versionName));
    syncIosVersionFiles(next);
  }
  console.log(JSON.stringify({impact, source, next, inputs: files.map(file => path.relative(ROOT, file)), changed: mode === 'bump'}, null, 2));
}
