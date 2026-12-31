// 离线编译真实协议源码与合成帧断言；不运行 Gradle、不访问设备或账号。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory, candidate))) {
      const file = path.join(directory, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1', 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK');
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect'),
  jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-external-protocol-'));
const classes = path.join(temp, 'classes'); mkdirSync(classes);
const dir = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
try {
  const compile = spawnSync(java, ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-classpath', [std, annotations].join(path.delimiter), '-d', classes,
    path.join(dir, 'ExternalDeviceModels.kt'), path.join(dir, 'ExternalDeviceProtocol.kt'), path.join(root, 'test/coui-external-protocol-contract.kt'),
    path.join(root, 'test/coui-external-connection-contract.kt'), path.join(root, 'test/coui-external-scan-contract.kt')],
    {encoding:'utf8', timeout:90000, maxBuffer:2*1024*1024});
  if (compile.error) throw compile.error;
  process.stdout.write(compile.stdout || ''); process.stderr.write(compile.stderr || '');
  assert.equal(compile.status, 0, 'External protocol Kotlin compilation failed');
  for (const entry of ['Coui_external_protocol_contractKt', 'Coui_external_connection_contractKt', 'Coui_external_scan_contractKt']) {
    const run = spawnSync(java, ['-Dfile.encoding=UTF-8', '-cp', [classes,std].join(path.delimiter),
      'io.github.lswlc33.zeehowebnext.' + entry], {encoding:'utf8',timeout:30000,maxBuffer:2*1024*1024});
    if (run.error) throw run.error;
    process.stdout.write(run.stdout || ''); process.stderr.write(run.stderr || '');
    assert.equal(run.status, 0, 'External synthetic regression failed: ' + entry);
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
