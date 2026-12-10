// 仪表显示协议契约：生产 MeterDisplayWire 与 test/MeterDisplayWireContract.java 同源编译后运行。
// 覆盖表显/速度卡/自定义键/原车按键回执/离线音效/电池的版本能力门控与回执校验。
// 需要本机 JDK（JAVA_HOME 或 PATH 中的 javac/java）；不需要 Gradle、Android SDK、网络或真实仪表。
// 用法：node test/coui-meter-display-wire-contract.mjs
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const shared = path.join(root, 'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui');
const suffix = process.platform === 'win32' ? '.exe' : '';
const javaHome = process.env.JAVA_HOME;
const java = javaHome ? path.join(javaHome, 'bin', 'java' + suffix) : 'java';
const javac = javaHome ? path.join(javaHome, 'bin', 'javac' + suffix) : 'javac';
if (javaHome) for (const executable of [java, javac]) assert.ok(existsSync(executable), '缺少本机 JDK：' + executable);

function run(executable, args) {
  const result = spawnSync(executable, args, { encoding: 'utf8', timeout: 180_000, maxBuffer: 8 * 1024 * 1024 });
  if (result.error) throw Error('无法执行 ' + executable + '：' + result.error.message + '（需要本机 JDK，可设置 JAVA_HOME）');
  assert.equal(result.status, 0, result.stdout + result.stderr);
  if (result.stdout) process.stdout.write(result.stdout);
}

const temp = mkdtempSync(path.join(tmpdir(), 'coui-meter-display-wire-'));
try {
  const classes = path.join(temp, 'classes');
  mkdirSync(classes, { recursive: true });
  run(javac, ['-encoding', 'UTF-8', '-d', classes,
    path.join(source, 'MeterDisplayWire.java'),
    path.join(root, 'test/MeterDisplayWireContract.java')]);
  run(java, ['-Dfile.encoding=UTF-8', '-cp', classes, 'io.github.lswlc33.zeehowebnext.MeterDisplayWireContract']);

  // 源码层约定：能力门控只按数字比较，任何页面与协议代码都不得再按版本等值放行。
  const wire = readFileSync(path.join(source, 'MeterDisplayWire.java'), 'utf8');
  assert.match(wire, /private static int\[\] parseVersion\(String version\)/);
  assert.match(wire, /static boolean atLeast\(String version, int major, int minor\) \{/);
  for (const [name, threshold] of [['supportsCards', '2, 0'], ['supportsKey', '2, 3'], ['supportsSpeedGesture', '2, 4'], ['supportsAudio', '2, 2']])
    assert.ok(wire.includes('static boolean ' + name + '(String version) { return atLeast(version, ' + threshold + '); }'),
      name + ' 必须按数字阈值 ' + threshold + ' 判断');
  assert.doesNotMatch(wire, /"WS\.[0-9]+\.[0-9]+"\.equals\(version\)/, '能力门控不得再等值匹配固件版本');
  assert.doesNotMatch(wire, /\.04 KEY OEM/, '原车按键回执不得绑定 WS.2.04');
  assert.ok(wire.includes('OEM_KEY_REPLY'), '原车按键回执必须使用不绑版本的匹配');
  assert.doesNotMatch(wire, /substring\(model\.length\(\) \+ 1, model\.length\(\) \+ 8\)/, '版本提取不得再用固定下标');
  assert.ok(!wire.includes('private static String exchange(Socket socket, String command, int responseLength)'),
    '回执读取不得再按固定版本宽度预设长度');
  for (const [name, page] of [
    ['CouiAe5iMeterControls.kt', path.join(source, 'CouiAe5iMeterControls.kt')],
    ['CouiVehicleSettingsPage.kt', path.join(source, 'vehicle/settings/ui/CouiVehicleSettingsPage.kt')],
    ['AndroidDeviceMeterControls.kt', path.join(shared, 'AndroidDeviceMeterControls.kt')],
  ]) {
    const text = readFileSync(page, 'utf8');
    assert.doesNotMatch(text, /== "WS\.2\./, name + ' 不得等值匹配固件版本');
  }
  assert.ok(readFileSync(path.join(source, 'CouiAe5iMeterControls.kt'), 'utf8')
    .includes('MeterDisplayWire.supportsAudio(detected.version())'), '离线音效门控必须按版本区间判断');
  assert.ok(readFileSync(path.join(source, 'vehicle/settings/ui/CouiVehicleSettingsPage.kt'), 'utf8')
    .includes('MeterDisplayWire.atLeast(version, 2, 4)'), '写前切回原车按键必须按版本区间判断');
  assert.ok(readFileSync(path.join(shared, 'AndroidDeviceMeterControls.kt'), 'utf8')
    .includes('meterVersionAtLeast(snapshot.version, 2, 4)'), '共享页手势动作必须按版本区间判断');
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep));
  rmSync(temp, { recursive: true, force: true });
}
