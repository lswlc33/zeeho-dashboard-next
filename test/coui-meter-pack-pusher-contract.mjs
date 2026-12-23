import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const src = fileURLToPath(new URL('../app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/', import.meta.url));
const test = fileURLToPath(new URL('MeterPackPusherRouteContract.java', import.meta.url));
const dir = mkdtempSync(join(tmpdir(), 'meter-pusher-'));
const run = (name, args) => execFileSync(process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', name) : name,
  args, { stdio: 'inherit', timeout: 120000 });
try {
  const compile = verify => run('javac', ['-encoding', 'UTF-8', '-d', dir, verify,
    join(src, 'InstrumentSocketDiagnostics.java'), join(src, 'MeterPackPusher.java'), test]);
  const main = ['-cp', dir, 'io.github.lswlc33.zeehowebnext.MeterPackPusherRouteContract', dir];
  compile(join(src, 'MeterPackVerify.java'));
  run('java', main);

  // 先验证真实校验器会拒绝小文件。随后仅替换校验器，用 7 字节样本和假 Socket 跑完整收发流程。
  const fixture = join(dir, 'MeterPackVerify.java');
  writeFileSync(fixture, `package io.github.lswlc33.zeehowebnext;
    final class MeterPackVerify {
      static final long AE7_10061_SIZE = 126369792;
      record Result(boolean allOk) {}
      static Result verifyPack(java.io.File file, java.util.function.Consumer<String> log) throws Exception {
        return new Result(java.nio.file.Files.readString(file.toPath()).equals("fixture"));
      }
    }`);
  compile(fixture);
  run('java', [...main, 'flash']);
} finally {
  rmSync(dir, { recursive: true, force: true });
}
