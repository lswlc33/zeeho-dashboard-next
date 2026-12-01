// 发布检查只输出路径与结论，不输出凭据内容。
import * as fs from 'node:fs';
import path from 'node:path';
import { inflateRawSync } from 'node:zlib';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
export const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export function command(tool, args, options = {}) {
  const r = spawnSync(tool, args, { encoding: 'utf8', timeout: 120000, windowsHide: true, maxBuffer: 8*1024*1024, ...options });
  if (r.error || r.status !== 0) throw new Error('命令检查失败：' + path.basename(tool));
  return r.stdout;
}
export function zipEntries(bytes) {
  let end = -1;
  for (let i = bytes.length - 22; i >= Math.max(0, bytes.length - 65557); i--) if (bytes.readUInt32LE(i) === 0x06054b50) { end = i; break; }
  if (end < 0) throw new Error('APK ZIP 目录无效');
  const result = new Map(); let offset = bytes.readUInt32LE(end + 16);
  for (let i=0; i<bytes.readUInt16LE(end+10); i++) {
    if (bytes.readUInt32LE(offset) !== 0x02014b50) throw new Error('APK ZIP 条目无效');
    const method = bytes.readUInt16LE(offset+10), compressed = bytes.readUInt32LE(offset+20);
    const n = bytes.readUInt16LE(offset+28), x = bytes.readUInt16LE(offset+30), c = bytes.readUInt16LE(offset+32);
    const name = bytes.toString('utf8',offset+46,offset+46+n), local=bytes.readUInt32LE(offset+42);
    if (result.has(name)) throw new Error('APK 含重复文件');
    const start=local+30+bytes.readUInt16LE(local+26)+bytes.readUInt16LE(local+28);
    const data=bytes.subarray(start,start+compressed);
    result.set(name, () => method===0 ? data : method===8 ? inflateRawSync(data) : (()=>{throw Error('APK 压缩方式无效')})());
    offset += 46+n+x+c;
  }
  return result;
}
export function releaseBuildTools() {
  return process.env.RELEASE_BUILD_TOOLS || 'E:/Android/Sdk/build-tools/37.0.0';
}
export function inspectApk(file, {buildTools=releaseBuildTools(), aapt2=process.env.RELEASE_AAPT2}={}) {
  const bytes=fs.readFileSync(file), entries=zipEntries(bytes);
  const bad=[...entries.keys()].filter(n=>/coui_demo|backgroundprobe|uiprobe|rootprobe|parityprobe|featureprobe|materialprobe|externalprobe|uiaccept20261128|fixture|\.jks$|\.keystore$|keystore\.properties|local\.properties|\.p12$|\.pem$|zeeho_dashboard_alive\.zip/i.test(n));
  if(bad.length) throw Error('正式 APK 含测试/本机文件：'+bad.join(', '));
  const aapt=aapt2 || path.join(buildTools,process.platform==='win32'?'aapt2.exe':'aapt2');
  const manifest=command(aapt,['dump','xmltree',file,'--file','AndroidManifest.xml']);
  const probes=/BackgroundFixtureActivity|CouiUiProbeActivity|CouiUiPolishInstrumentation|RootSupervisorHandshakeInstrumentation|CouiFeatureCompletion|CouiUiAcceptance|uiaccept20261128|CouiMaterialProbe|CouiMaterialInstrumentation|ExternalDeviceUi|backgroundprobe|uiprobe|rootprobe|parityprobe|featureprobe|materialprobe|externalprobe/i;
  if (probes.test(manifest) || /testOnly.*0xffffffff|debuggable.*0xffffffff/.test(manifest)) throw Error('正式 APK 含测试组件或调试标志');
  for(const [name,read] of entries) {
    if(/^classes(?:\d+)?\.dex$/.test(name) && probes.test(read().toString('latin1'))) throw Error('正式 APK 含隔离测试实现：'+name);
  }
  const badging=command(aapt,['dump','badging',file]);
  if (/application-debuggable/.test(badging)) throw Error('正式 APK 仍可调试');
  const m=badging.match(/package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'/);
  if(!m || m[1]!=='io.github.lswlc33.zeehocoui') throw Error('正式包名错误');
  if(!badging.includes("application-label:'几何面板'")) throw Error('正式应用名称错误');
  return {packageName:m[1],versionCode:Number(m[2]),versionName:m[3],size:bytes.length,files:entries.size,manifest};
}
export function inspectSource() {
  const candidates=command('git',['ls-files','-z','--cached','--others','--exclude-standard'],{cwd:ROOT}).split('\0').filter(Boolean);
  const suspicious=[];let scanned=0;
  for(const relative of new Set(candidates)) {
    if(!fs.existsSync(path.join(ROOT,relative))) continue;
    if (/(^|\/)(\.state|build|node_modules|\.gradle)\/|\.(?:jks|keystore|apk|ipa|p12|pfx|pem)$|(?:^|\/)keystore\.properties$|(?:^|\/)local\.properties$/i.test(relative)) { suspicious.push(relative); continue; }
    if (!/\.(?:kt|java|json|xml|properties|mjs|md|yml|yaml|kts|ps1|sh)$/.test(relative)) continue;
    const text=fs.readFileSync(path.join(ROOT,relative),'utf8'); scanned++;
    if(relative.startsWith('test/') || relative.includes('/androidTest/') || relative.includes('/debug/')) continue;
    if(/eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/.test(text)) suspicious.push(relative);
  }
  if(suspicious.length) throw Error('源码含须人工处理的账号/本机材料：'+suspicious.join(', '));
  return {scanned,files:new Set(candidates).size};
}
if(process.argv[1]===fileURLToPath(import.meta.url)) {
  const result=process.argv[2] ? inspectApk(path.resolve(process.argv[2])) : inspectSource();
  delete result.manifest;console.log(JSON.stringify(result,null,2));
}
