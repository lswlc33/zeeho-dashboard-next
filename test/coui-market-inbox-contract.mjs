// 只编译真实 inbox 核心与合成边界；离线运行，不调用 Gradle、不联网、不使用真实账号。
import assert from 'node:assert/strict';
import { existsSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const dir = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(dir).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(dir,candidate))) {
      const file = path.join(dir,candidate,hash,artifact+'-'+candidate+'.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing local jar: '+artifact);
}
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const java = path.join(javaHome,'bin/java.exe');
assert.ok(existsSync(java),'Missing local JDK: '+java);
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains','annotations');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-market-inbox-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const stubs = path.join(temp,'ComposeInboxState.kt');
writeFileSync(stubs, `package androidx.compose.runtime
import kotlin.reflect.KProperty
class MutableState<T>(var value: T)
fun <T> mutableStateOf(value: T) = MutableState(value)
fun mutableIntStateOf(value: Int) = MutableState(value)
operator fun <T> MutableState<T>.getValue(receiver: Any?, property: KProperty<*>): T = value
operator fun <T> MutableState<T>.setValue(receiver: Any?, property: KProperty<*>, next: T) { value = next }
`);
const runtime = [classes,std,coroutines,annotations].join(path.delimiter);
const commands = [
  {command:java,args:['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,
    path.join(source,'CouiMarketInbox.kt'),stubs,path.join(root,'test/CouiMarketInboxContract.kt')]},
  {command:java,args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',runtime,
    'io.github.lswlc33.zeehowebnext.CouiMarketInboxContractKt']},
];
try {
  for (const {command,args} of commands) {
    const result = spawnSync(command,args,{encoding:'utf8',timeout:120000,maxBuffer:2*1024*1024});
    if (result.error) throw result.error;
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.status !== 0) throw Error(result.stderr || 'Inbox contract failed: '+result.status);
  }
} finally { rmSync(temp,{recursive:true,force:true}); }
