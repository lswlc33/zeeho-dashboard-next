#!/usr/bin/env node
// 把两组高德静态地图身份（几何源 / 韭菜源）同步到「本机」构建配置（~/.config/zeehocoui/build.env）。
//
// 为什么需要这个：CI 从 GitHub Actions secret / variable 注入高德身份，而本地新克隆、worktree
// 和 Android Studio 临时检出都不会带上被 .gitignore 的仓库根 .env.build.local，于是
// BuildConfig 身份为空，两个静态地图源整块空白。Gradle 现在会先读环境变量，再读
// 仓库根 .env.build.local，最后读这份机器级文件；一次写入，所有本地检出共用。
//
// 关于「从 GitHub secret 获取」：GitHub 的 Actions secret 是只写的，没有任何 API/CLI 能读回。
// 所以这个脚本只做三件事：
//   1) 从本地已有配置（默认仓库根 .env.build.local）复制两组身份；
//   2) 接受显式 --key/--identity/--package（由密钥所有者粘贴一次）；
//   3) 打印当前哪一层配置生效（绝不打印具体值）。
//
// 用法：
//   node tools/sync-amap-build-env.mjs                 # 从 .env.build.local 同步
//   node tools/sync-amap-build-env.mjs --from <file>    # 从指定文件同步
//   node tools/sync-amap-build-env.mjs --key <k> --identity <i> --package <p>
//   node tools/sync-amap-build-env.mjs --ninebot-key <k> --ninebot-identity <i> --ninebot-package <p>
//   node tools/sync-amap-build-env.mjs --check          # 只看配置来源，不写入
import { chmodSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const names = [
  'AMAP_API_KEY', 'AMAP_APP_IDENTITY', 'AMAP_PACKAGE_NAME',
  'NINEBOT_AMAP_API_KEY', 'NINEBOT_AMAP_APP_IDENTITY', 'NINEBOT_AMAP_PACKAGE_NAME',
];
const machineFile = path.join(homedir(), '.config', 'zeehocoui', 'build.env');
const args = process.argv.slice(2);
const flag = name => {
  const index = args.indexOf(name);
  return index >= 0 ? args[index + 1] : undefined;
};
const checkOnly = args.includes('--check');

function parse(file) {
  const values = {};
  if (!existsSync(file)) return values;
  for (const line of readFileSync(file, 'utf8').split(/\r?\n/)) {
    const text = line.trim();
    if (!text || text.startsWith('#') || !text.includes('=')) continue;
    const index = text.indexOf('=');
    values[text.slice(0, index)] = text.slice(index + 1);
  }
  return values;
}
const merge = (values, next) => {
  for (const name of names) if (next[name]) values[name] = next[name];
  return values;
};

const repoValues = parse(path.join(root, '.env.build.local'));
const machineValues = parse(machineFile);
const from = flag('--from');
const source = from ? parse(path.resolve(from)) : repoValues;
const explicit = {
  AMAP_API_KEY: flag('--key'), AMAP_APP_IDENTITY: flag('--identity'), AMAP_PACKAGE_NAME: flag('--package'),
  NINEBOT_AMAP_API_KEY: flag('--ninebot-key'), NINEBOT_AMAP_APP_IDENTITY: flag('--ninebot-identity'), NINEBOT_AMAP_PACKAGE_NAME: flag('--ninebot-package'),
};
const merged = merge(merge({}, machineValues), merge({}, source));
merge(merged, explicit);
const complete = names.every(name => merged[name]);
const sourceLabel = (values, label) => names.filter(name => values[name]).map(name => label).at(0) || '—';

if (checkOnly) {
  console.log(JSON.stringify({
    machineFile,
    machineFilePresent: existsSync(machineFile),
    fromRepoEnv: !!sourceLabel(repoValues, 'repo'),
    fromMachineEnv: !!sourceLabel(machineValues, 'machine'),
    complete,
    note: 'GitHub Actions secrets are write-only; values are never printed by this tool.',
  }));
  process.exit(complete ? 0 : 1);
}

if (!complete) {
  console.error('缺少 AMAP_* 或 NINEBOT_AMAP_*：请提供 --from <env> 或对应的 --key/--identity/--package 参数。');
  process.exit(1);
}
mkdirSync(path.dirname(machineFile), { recursive: true, mode: 0o700 });
writeFileSync(machineFile, [
  '# 几何面板本机构建配置；权限 600，不进仓库。',
  ...names.map(name => name + '=' + merged[name]),
  '',
].join('\n'), { mode: 0o600 });
chmodSync(machineFile, 0o600);
console.log(JSON.stringify({ written: true, machineFile, keys: names, complete: true }));
