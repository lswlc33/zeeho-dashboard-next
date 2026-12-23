import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
const dir = new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/', import.meta.url);
const page = readFileSync(new URL('AndroidDeviceOtaPages.kt', dir),'utf8');
const controls = readFileSync(new URL('AndroidDeviceMeterControls.kt', dir),'utf8');
assert.match(page, /MeterPack|pack|verify|flash/);
assert.match(page, /meter|ota|peer|wifi/);
assert.match(controls, /meter|Meter|model|AE5|AE3/);
const classes = mkdtempSync(join(tmpdir(), 'meter-pack-'));
try {
  const source = fileURLToPath(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/MeterPackVerify.java', import.meta.url));
  const test = fileURLToPath(new URL('MeterPackProfileContract.java', import.meta.url));
  const exe = name => process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', name) : name;
  const bluetooth = fileURLToPath(new URL('MeterBluetoothOtaContract.java', import.meta.url));
  const wire = source.replace('MeterPackVerify.java', 'MeterBluetoothOtaWire.java');
  const display = source.replace('MeterPackVerify.java', 'MeterDisplayWire.java');
  execFileSync(exe('javac'), ['-encoding', 'UTF-8', '-d', classes, source, test, wire, display, bluetooth], { stdio: 'inherit' });
  execFileSync(exe('java'), ['-cp', classes, 'io.github.lswlc33.zeehowebnext.MeterPackProfileContract'], { stdio: 'inherit' });
  execFileSync(exe('java'), ['-ea', '-cp', classes, 'io.github.lswlc33.zeehowebnext.MeterBluetoothOtaContract'], { stdio: 'inherit' });
} finally {
  rmSync(classes, { recursive: true, force: true });
}
console.log('PASS shared meter OTA pack profile, model gates and host transfer controls contract');
