// 离线编译并执行 MeterPackVerify 的平台区间判定（合成字节数，不构造真实整包、不读取用户文件）。
// 运行：node test/coui-meter-pack-profile-contract.mjs
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const suffix = process.platform === 'win32' ? '.exe' : '';
const java = path.join(javaHome, 'bin', 'java' + suffix);
const javac = path.join(javaHome, 'bin', 'javac' + suffix);
for (const file of [java, javac]) assert.ok(existsSync(file), '缺少本机 JDK：' + file);

const temp = mkdtempSync(path.join(tmpdir(), 'coui-meter-pack-profile-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
function run(command, args) {
  const result = spawnSync(command, args, { encoding: 'utf8', timeout: 120_000, maxBuffer: 4 * 1024 * 1024 });
  if (result.error) throw result.error;
  if (result.status !== 0) throw Error(result.stdout + result.stderr);
  if (result.stdout) process.stdout.write(result.stdout);
}
try {
  run(javac, ['-encoding', 'UTF-8', '-d', classes,
    path.join(source, 'MeterPackVerify.java'), path.join(root, 'test/MeterPackProfileContract.java')]);
  run(java, ['-Dfile.encoding=UTF-8', '-cp', classes, 'io.github.lswlc33.zeehowebnext.MeterPackProfileContract']);

  // 源码约定：放行只按平台区间 + 结构自检，不再按唯一字节数；两处调用点都走统一入口。
  const verify = readFileSync(path.join(source, 'MeterPackVerify.java'), 'utf8');
  assert.match(verify, /static final long MIN_PACK_BYTES = 80L \* 1024 \* 1024;/);
  assert.match(verify, /public boolean covers\(long size\)/);
  assert.doesNotMatch(verify, /p\.packSize == size/, '不再按唯一字节数放行');
  assert.match(verify, /public boolean covers\(long size\)/);
  assert.ok(!verify.includes('ae4Ae5ProfileForSize'), '区间判定不再区分 AE4/AE5 与 AE7 型号');
  const page = readFileSync(path.join(source, 'CouiMeterOtaPage.kt'), 'utf8');
  assert.match(page, /ae5iPack = packReady && MeterPackVerify\.profileForSize\(result\.packSize\) != null/);
  const hostPort = readFileSync(path.join(source, 'AndroidDeviceHostPort.kt'), 'utf8');
  assert.match(hostPort, /MeterOtaPolicy\.modelAllowed\(model\(\)\) \|\| MeterPackVerify\.profileForSize\(verified\.packSize\) == null/);
  console.log('PASS meter pack platform-band contract');
} finally {
  rmSync(temp, { recursive: true, force: true });
}
