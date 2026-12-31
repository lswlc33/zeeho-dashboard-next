// 离线执行真实日志分页扫描器及协程取消；不运行 Gradle、不读取真实日志或账号。
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const directory = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a,b) => b.localeCompare(a,'en',{numeric:true}))) {
    for (const hash of readdirSync(path.join(directory,candidate))) {
      const file = path.join(directory,candidate,hash,artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const java = path.join(process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1','bin',process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java), 'Missing local JDK: ' + java);
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const coroutineTest = jar('org.jetbrains.kotlinx','kotlinx-coroutines-test-jvm', path.basename(coroutines).match(/^kotlinx-coroutines-core-jvm-(.+)\.jar$/)[1]);
const gson = jar('com.google.code.gson','gson');
const javac = path.join(path.dirname(java), process.platform === 'win32' ? 'javac.exe' : 'javac');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'),
  jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-log-search-contract-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const source = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiLogSearch.kt');
const readerPath = path.join(path.dirname(source), 'CouiLogReader.kt');
const readerSource = readFileSync(readerPath, 'utf8');
// 仅隔离同文件中不相关的存储/自动化类型；日志读写及搜索逻辑来自生产源码。
const rowStart = readerSource.indexOf('internal data class CouiJournalRow(');
const rowEnd = readerSource.indexOf('internal data class CouiStorageSize(');
const readerStart = readerSource.indexOf('internal object CouiLogReader {');
const readerEnd = readerSource.indexOf('internal object CouiUtilityStorage {');
assert.ok(0 < rowStart && rowStart < rowEnd && rowEnd < readerStart && readerStart < readerEnd);
const queryPath = path.join(path.dirname(source), 'CouiLogQuery.kt');
const query = path.join(temp, 'CouiLogQuery.kt');
writeFileSync(query, readFileSync(queryPath, 'utf8'));
const reader = path.join(temp, 'CouiLogReader.kt');
writeFileSync(reader, readerSource.slice(0, rowStart) + readerSource.slice(rowStart, rowEnd) + readerSource.slice(readerStart, readerEnd));
const context = path.join(temp, 'Context.kt');
writeFileSync(context, `package android.content
class Context {
    var stringReads = 0
    fun getString(id: Int): String { check(id == 1); stringReads++; return "[hidden]" }
}`);
const bridge = path.join(temp, 'JournalBoundary.kt');
writeFileSync(bridge, `package io.github.lswlc33.zeehowebnext
object R { object string { const val cu_token_hidden = 1 } }
object AppLog {
    var fixture = "{}"
    fun readJson(context: android.content.Context, after: String, limit: Int) = fixture
    fun exportText(context: android.content.Context) = fixture
    fun sanitize(text: String) = text.take(128 * 1024)
    fun sanitizeJournalField(text: String) = text
}`);
const json = [];
for (const [name, text] of Object.entries(jsonStubs)) {
  const file = path.join(temp, name);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, name.endsWith('/JSONObject.java')
    ? text.replace('public String toString() { return value.toString(); }', 'public String toString(int indent) { return value.toString(); } public String toString() { return value.toString(); }') : text);
  json.push(file);
}
const contract = path.join(root,'test/CouiLogSearchContract.kt');
const commands = [
  { command:javac, args:['-encoding','UTF-8','-cp',gson,'-d',classes,...json] },
  { command:java, args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',[classes,std,annotations,coroutines,coroutineTest,gson].join(path.delimiter),'-d',classes,source,reader,query,context,bridge,contract] },
  { command:java, args:['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,std,coroutines,coroutineTest,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiLogSearchContractKt'] },
];
if (process.argv[2] === '--prepare') {
  assert.ok(process.argv[3], 'Provide the command manifest path');
  writeFileSync(process.argv[3],JSON.stringify(commands,null,2));
  console.log('Prepared offline compiler commands:',process.argv[3]);
} else {
  try {
    for (const {command,args} of commands) {
      const result = spawnSync(command,args,{encoding:'utf8',timeout:60000,maxBuffer:2*1024*1024});
      if (result.error) throw result.error;
      if (result.stdout) process.stdout.write(result.stdout);
      if (result.stderr) process.stderr.write(result.stderr);
      assert.equal(result.status,0,'Kotlin log search contract failed');
    }
  } finally { rmSync(temp,{recursive:true,force:true}); }
}
