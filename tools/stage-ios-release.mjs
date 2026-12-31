// iOS 正式版移交：把 CI 产出的未签名 IPA 与 app/version2.json 的本应用条目落进产物仓库。
// 只做本地文件事务（校验 + 原子写入），不签名、不推送；推送与线上核对由执行发布的会话完成。
import * as fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';
import {ROOT, zipEntries} from './release-inspect.mjs';

const PACKAGE = 'io.github.lswlc33.zeehocoui.ios';
const IPA_NAME = 'zeehocoui-ios.ipa';
const SOURCE_NAME = 'version2.json';
// 产物仓库默认走 CF 源下载，其余镜像只是同一个仓库的另一种读法。
const DOWNLOAD_BASE = process.env.IOS_DOWNLOAD_BASE || 'https://zhb.xn--fiqz59cpva341l.top/app/';
const MAX_BYTES = 512 * 1024 * 1024;
const MAX_VERSIONS = 30;
const NOTES_FILE = path.join(ROOT, 'ios-shell/release-notes-ios.txt');

const usage = () => console.log([
  '用法：node tools/stage-ios-release.mjs <未签名 IPA> [产物仓库目录]',
  '校验包名、正式通道标记、版本与更新说明后，写入 <产物仓库>/app/' + IPA_NAME + ' 与 app/' + SOURCE_NAME + ' 中的本应用条目。',
  '可用 IOS_DOWNLOAD_BASE 覆盖下载前缀（默认 CF 源）。不执行签名、安装或 git 推送。',
].join('\n'));
const fail = message => {
  console.error('error: ' + message);
  process.exit(69);
};
process.on('uncaughtException', error => {
  console.error('error: ' + (error?.message || error));
  process.exit(69);
});

const [ipaArg, artifactsArg] = process.argv.slice(2);
if (!ipaArg || ipaArg === '-h' || ipaArg === '--help') { usage(); process.exit(ipaArg ? 0 : 64); }
const ipa = path.resolve(ipaArg);
const artifacts = path.resolve(artifactsArg || path.join(ROOT, '../zeeho-3d-models'));

if (!fs.existsSync(ipa)) fail('找不到 IPA 文件');
const bytes = fs.readFileSync(ipa);
if (!(bytes.length > 0 && bytes.length <= MAX_BYTES)) fail('IPA 大小超出正式通道上限');

// 只读取 IPA 里的 Info.plist，不执行包内任何内容。
const entries = zipEntries(bytes);
const names = [...entries.keys()];
const plistEntry = names.find(name => /^Payload\/[^/]+\.app\/Info\.plist$/.test(name));
if (!plistEntry) fail('IPA 缺少 Payload/<App>.app/Info.plist');
const plist = entries.get(plistEntry)().toString('utf8');
const pick = key => {
  const match = plist.match(new RegExp('<key>' + key + '</key>\\s*<(string|integer)>([^<]*)</\\1>'));
  return match ? match[2] : '';
};

if (pick('CFBundleIdentifier') !== PACKAGE) fail('IPA 包名不是 ' + PACKAGE);
const channel = pick('ZeehoUpdateChannel');
if (channel !== 'release') fail('IPA 不是正式通道构建（ZeehoUpdateChannel=' + (channel || '缺失') + '）');
const versionName = pick('ZeehoCiVersionName') || pick('CFBundleShortVersionString');
const versionCode = Number(pick('ZeehoCiVersionCode') || pick('CFBundleVersion'));
if (!/^[0-9][A-Za-z0-9._+-]{0,39}$/.test(versionName)) fail('IPA 版本名无效');
if (!Number.isSafeInteger(versionCode) || versionCode < 1 || versionCode > 2100000000) fail('IPA 构建号无效');

const notes = fs.readFileSync(NOTES_FILE, 'utf8').replace(/\r\n/g, '\n').trim();
const lines = notes ? notes.split('\n') : [];
if (!lines.length) fail('iOS 更新说明为空');
if (lines.some(line => !line.trim() || line !== line.trim() || [...line].length > 40)) {
  fail('iOS 更新说明须每行一句、无首尾空格、每行不超过 40 字');
}

const sha256 = createHash('sha256').update(bytes).digest('hex');
const ipaPath = path.join(artifacts, 'app', IPA_NAME);
const sourcePath = path.join(artifacts, 'app', SOURCE_NAME);
if (!fs.existsSync(sourcePath)) fail('产物仓库缺少 app/' + SOURCE_NAME + '；先确认 iOS 源文件存在');
const source = JSON.parse(fs.readFileSync(sourcePath, 'utf8'));
if (!Array.isArray(source.apps)) fail('app/' + SOURCE_NAME + ' 的 apps 不是数组');
const index = source.apps.findIndex(app => app && app.bundleIdentifier === PACKAGE);
const existing = index >= 0 ? source.apps[index] : null;
const publishedCode = Number(existing?.buildVersion);
if (Number.isSafeInteger(publishedCode) && publishedCode >= versionCode) {
  fail('产物仓库已有同号或更高版本，低版本不能覆盖正式通道');
}

const date = new Date().toISOString().replace(/\.\d{3}Z$/, 'Z');
const downloadURL = DOWNLOAD_BASE + IPA_NAME + '?sha256=' + sha256;
const iconURL = process.env.IOS_ICON_URL || existing?.iconURL || source.sourceicon || source.iconURL || '';
const entry = {
  name: existing?.name || '几何面板',
  type: existing?.type || '1',
  bundleIdentifier: PACKAGE,
  developerName: existing?.developerName || 'lswlc33',
  subtitle: existing?.subtitle || '极核电动车车况与骑行数据面板',
  localizedDescription: existing?.localizedDescription
    || '几何面板是独立的极核电动车数据面板，提供车况、电量、骑行记录和已适配车辆设置。',
  category: existing?.category || 'public.app-category.utilities',
  ...(iconURL ? {iconURL} : {}),
  version: versionName,
  buildVersion: String(versionCode),
  versionDate: date,
  versionDescription: notes,
  downloadURL,
  size: bytes.length,
  versions: [
    {
      version: versionName,
      buildVersion: String(versionCode),
      date,
      localizedDescription: notes,
      downloadURL,
      size: bytes.length,
      minOSVersion: '15.0',
    },
    ...((existing?.versions) || []).filter(item => String(item?.buildVersion) !== String(versionCode)),
  ].slice(0, MAX_VERSIONS),
  ...(existing?.appPermissions ? {appPermissions: existing.appPermissions} : {}),
};

const nextApps = source.apps.slice();
if (index >= 0) nextApps[index] = entry; else nextApps.push(entry);
const nextSource = {...source, apps: nextApps};

fs.mkdirSync(path.dirname(ipaPath), {recursive: true});
const writeAtomic = (target, data) => {
  const temp = target + '.tmp';
  fs.writeFileSync(temp, data);
  fs.renameSync(temp, target);
};
writeAtomic(ipaPath, bytes);
writeAtomic(sourcePath, JSON.stringify(nextSource, null, 2) + '\n');
console.log(JSON.stringify({
  staged: true,
  artifacts,
  ipa: path.relative(artifacts, ipaPath),
  source: path.relative(artifacts, sourcePath),
  entry: 'apps[' + (index >= 0 ? index : nextApps.length - 1) + ']',
  created: index < 0,
  versionName, versionCode, sha256, size: bytes.length, notesLines: lines.length, downloadURL,
  next: '核对后由发布者自行 git add/commit/push 产物仓库',
}, null, 2));
