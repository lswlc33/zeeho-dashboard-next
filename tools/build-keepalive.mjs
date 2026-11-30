// 把 app-shell/keepalive-module/module/ 打成可安装 zip（store 无压缩，确定性输出），
// 供 .legacyprobe 隔离验证包按需内嵌。KernelSU / Magisk 通用 zip 格式（META-INF + module.prop + service.sh）。
//
// 用法：node tools/build-keepalive.mjs [输出路径]
//       node tools/build-keepalive.mjs --check [内嵌 zip 路径]
//       node tools/build-keepalive.mjs --apk <APK 路径>
// 默认输出：app-shell/build/coui-legacy-probe-assets/zeeho_dashboard_alive.zip
import { readFileSync, writeFileSync, readdirSync, statSync, mkdirSync } from 'node:fs';
import { join, dirname, relative, sep, isAbsolute, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { inflateRawSync } from 'node:zlib';

const here = dirname(fileURLToPath(import.meta.url));
const repoRoot = join(here, '..');
const srcDir = join(repoRoot, 'app-shell', 'keepalive-module', 'module');
const args = process.argv.slice(2);
const mode = args[0] === '--check' || args[0] === '--apk' ? args.shift() : 'build';
if (args.length > 1 || args.some(arg => arg.startsWith('--')) || (mode === '--apk' && !args[0])) {
  throw new Error('用法：build-keepalive.mjs [输出路径] | --check [zip 路径] | --apk <APK 路径>');
}
const outPath = args[0]
  ? (isAbsolute(args[0]) ? args[0] : resolve(process.cwd(), args[0]))
  : join(repoRoot, 'app-shell', 'build', 'coui-legacy-probe-assets', 'zeeho_dashboard_alive.zip');

// 模块脚本与壳版本**无功能依赖**（通杀所有壳版本）；version 只是「这份 zip 从哪个壳导出」的展示口径
// （看门狗写进心跳标记、面板 root 增强卡显示）。2026-11-13 起改为打包时从 gradle.properties
// 现读壳版本注入 module.prop：壳升版 zip 自动带新号，源文件里不再有需要手动同步的版本行。
// 逐字节校验（--check / --apk）照旧有效：版本变了 zip 字节就变，旧 APK 不可能通过校验。
const readModuleText = file => readFileSync(file, 'utf8').replace(/\r\n/g, '\n');
const propSource = readModuleText(join(srcDir, 'module.prop'));
const gradle = readFileSync(join(repoRoot, 'app-shell', 'gradle.properties'), 'utf8');
const version = gradle.match(/^webnext\.versionName=([^\r\n]+)$/m)?.[1];
const versionCode = gradle.match(/^webnext\.versionCode=(\d+)\r?$/m)?.[1];
if (!version || !versionCode) throw new Error('gradle.properties 缺少 webnext.versionName/versionCode');
if (!/^id=zeeho_dashboard_alive$/m.test(propSource)) throw new Error('keepalive module id 异常，拒绝打包');
// version 行可写可不写（写了就替换、没写就在 description 后补一行），两种源文件形态都接受；
// 注释行不会进 zip，避免「zip 里的 module.prop」与「源文件」字面上不一致造成困惑。
let prop = propSource
  .replace(/^# version \/ versionCode 不写在这里.*\n(.*\n)?^# .*$\n?/gm, '')
  .replace(/^(version=).*$/m, `$1${version}`)
  .replace(/^(versionCode=).*$/m, `$1${versionCode}`);
if (!/^version=/m.test(prop)) prop = prop.replace(/^(description=.*)$/m, `$1\nversion=${version}\nversionCode=${versionCode}`);
if (!prop.includes(`version=${version}`) || !prop.includes(`versionCode=${versionCode}`)) {
  throw new Error('module.prop 版本注入失败，拒绝打包');
}

// ---- CRC32 ----
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();
function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

// 固定时间戳（2026-01-01 00:00:00），让构建可复现，不含本机时间。
const DOS_DATE = ((2026 - 1980) << 9) | (1 << 5) | 1;
const DOS_TIME = 0;

function walk(dir) {
  const out = [];
  for (const name of readdirSync(dir).sort()) {
    const p = join(dir, name);
    const st = statSync(p);
    if (st.isDirectory()) out.push(...walk(p));
    else out.push(p);
  }
  return out;
}

const files = walk(srcDir).map((abs) => {
  const name = relative(srcDir, abs).split(sep).join('/');
  // Windows 检出可能转为 CRLF；设备上的 shell 安装脚本需要 LF。
  const data = name === 'module.prop' ? Buffer.from(prop, 'utf8')
    : /(?:\.sh|\/update-binary|\/updater-script)$/.test(name) ? Buffer.from(readModuleText(abs), 'utf8') : readFileSync(abs);
  return { name, data };
});
if (files.length === 0) throw new Error('keepalive module 源目录为空：' + srcDir);

const chunks = [];
const central = [];
let offset = 0;
for (const f of files) {
  const name = Buffer.from(f.name, 'utf8');
  const crc = crc32(f.data);
  const size = f.data.length;
  const local = Buffer.alloc(30);
  local.writeUInt32LE(0x04034b50, 0);
  local.writeUInt16LE(20, 4);            // version needed
  local.writeUInt16LE(0, 6);             // flags
  local.writeUInt16LE(0, 8);             // method 0 = store
  local.writeUInt16LE(DOS_TIME, 10);
  local.writeUInt16LE(DOS_DATE, 12);
  local.writeUInt32LE(crc, 14);
  local.writeUInt32LE(size, 18);
  local.writeUInt32LE(size, 22);
  local.writeUInt16LE(name.length, 26);
  local.writeUInt16LE(0, 28);
  chunks.push(local, name, f.data);

  const cd = Buffer.alloc(46);
  cd.writeUInt32LE(0x02014b50, 0);
  cd.writeUInt16LE(20, 4);               // version made by
  cd.writeUInt16LE(20, 6);               // version needed
  cd.writeUInt16LE(0, 8);
  cd.writeUInt16LE(0, 10);
  cd.writeUInt16LE(DOS_TIME, 12);
  cd.writeUInt16LE(DOS_DATE, 14);
  cd.writeUInt32LE(crc, 16);
  cd.writeUInt32LE(size, 20);
  cd.writeUInt32LE(size, 24);
  cd.writeUInt16LE(name.length, 28);
  cd.writeUInt16LE(0, 30);               // extra
  cd.writeUInt16LE(0, 32);               // comment
  cd.writeUInt16LE(0, 34);               // disk start
  cd.writeUInt16LE(0, 36);               // internal attrs
  cd.writeUInt32LE(0, 38);               // external attrs
  cd.writeUInt32LE(offset, 42);
  central.push(cd, name);
  offset += local.length + name.length + size;
}
const cdBuf = Buffer.concat(central);
const eocd = Buffer.alloc(22);
eocd.writeUInt32LE(0x06054b50, 0);
eocd.writeUInt16LE(0, 4);
eocd.writeUInt16LE(0, 6);
eocd.writeUInt16LE(files.length, 8);
eocd.writeUInt16LE(files.length, 10);
eocd.writeUInt32LE(cdBuf.length, 12);
eocd.writeUInt32LE(offset, 16);
eocd.writeUInt16LE(0, 20);

const zip = Buffer.concat([...chunks, cdBuf, eocd]);

// APK 中的资产可能经过 deflate；只读固定条目并比较完整字节，不执行或解压到磁盘。
function apkAsset(path) {
  const limit = 1024 * 1024;
  const st = statSync(path);
  if (!st.isFile() || st.size > 64 * limit) throw new Error('APK 不存在或超过校验上限');
  const apk = readFileSync(path);
  let end = -1;
  for (let i = apk.length - 22; i >= Math.max(0, apk.length - 65557); i--) {
    if (apk.readUInt32LE(i) === 0x06054b50 && i + 22 + apk.readUInt16LE(i + 20) === apk.length) {
      end = i; break;
    }
  }
  if (end < 0 || apk.readUInt16LE(end + 4) !== 0 || apk.readUInt16LE(end + 6) !== 0
      || apk.readUInt16LE(end + 8) !== apk.readUInt16LE(end + 10)) throw new Error('APK ZIP 结构不支持');
  const count = apk.readUInt16LE(end + 10);
  const centralSize = apk.readUInt32LE(end + 12);
  const centralOffset = apk.readUInt32LE(end + 16);
  if (centralOffset + centralSize > end) throw new Error('APK ZIP 目录越界');
  let cursor = centralOffset, entry = null;
  for (let i = 0; i < count; i++) {
    if (cursor + 46 > centralOffset + centralSize || apk.readUInt32LE(cursor) !== 0x02014b50) {
      throw new Error('APK ZIP 条目损坏');
    }
    const nameLength = apk.readUInt16LE(cursor + 28);
    const next = cursor + 46 + nameLength + apk.readUInt16LE(cursor + 30) + apk.readUInt16LE(cursor + 32);
    if (next > centralOffset + centralSize) throw new Error('APK ZIP 条目越界');
    const name = apk.toString('utf8', cursor + 46, cursor + 46 + nameLength);
    if (name === 'assets/zeeho_dashboard_alive.zip') {
      if (entry !== null) throw new Error('APK 包含重复保活资产');
      const flags = apk.readUInt16LE(cursor + 8);
      const method = apk.readUInt16LE(cursor + 10);
      const compressed = apk.readUInt32LE(cursor + 20);
      const size = apk.readUInt32LE(cursor + 24);
      const local = apk.readUInt32LE(cursor + 42);
      if ((flags & 1) || ![0, 8].includes(method) || size > limit || compressed > limit
          || local + 30 > centralOffset || apk.readUInt32LE(local) !== 0x04034b50) {
        throw new Error('APK 保活资产格式或大小不支持');
      }
      const localNameLength = apk.readUInt16LE(local + 26);
      const start = local + 30 + localNameLength + apk.readUInt16LE(local + 28);
      if (start + compressed > centralOffset || apk.readUInt16LE(local + 8) !== method
          || apk.toString('utf8', local + 30, local + 30 + localNameLength) !== name) {
        throw new Error('APK 保活资产越界或头信息不一致');
      }
      const packed = apk.subarray(start, start + compressed);
      entry = method === 0 ? packed : inflateRawSync(packed, { maxOutputLength: limit });
      if (entry.length !== size || crc32(entry) !== apk.readUInt32LE(cursor + 16)) {
        throw new Error('APK 保活资产长度或 CRC 不一致');
      }
    }
    cursor = next;
  }
  if (entry === null) throw new Error('APK 未包含保活资产');
  return entry;
}

if (mode === '--check' || mode === '--apk') {
  if (mode === '--check' && statSync(outPath).size > 1024 * 1024) throw new Error('保活资产超过校验上限');
  const actual = mode === '--apk' ? apkAsset(outPath) : readFileSync(outPath);
  if (!zip.equals(actual)) throw new Error('内嵌保活资产与当前源码不一致：' + outPath);
  console.log(`verified keepalive ${version}(${versionCode}), ${files.length} files -> ${outPath}`);
} else {
  mkdirSync(dirname(outPath), { recursive: true });
  writeFileSync(outPath, zip);
  console.log(`packed ${files.length} files, ${zip.length} bytes -> ${outPath}`);
}
