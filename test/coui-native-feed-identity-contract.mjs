// Offline compile of the production native feed against synthetic boundaries only.
import assert from 'node:assert/strict';
import { existsSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync, readFileSync } from 'node:fs';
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
const java = path.join(javaHome,'bin',process.platform === 'win32' ? 'java.exe' : 'java');
assert.ok(existsSync(java),'Missing local JDK: '+java);
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const annotations = jar('org.jetbrains','annotations');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'),std,annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'),jar('org.jetbrains.kotlin','kotlin-reflect'),coroutines].join(path.delimiter);
const legacy = process.argv.includes('--legacy-entrypoint');
const temp = mkdtempSync(path.join(tmpdir(),'coui-native-feed-identity-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const context = path.join(temp,'Context.kt');
writeFileSync(context, 'package android.content\nclass Context\n');
const json = path.join(temp,'JSONObject.kt');
writeFileSync(json, "package org.json\nclass JSONObject {\n private val values = mutableMapOf<String, Any?>()\n fun put(k: String, v: Any?): JSONObject { values[k] = v; return this }\n fun has(k: String) = values.containsKey(k)\n fun optString(k: String) = values[k]?.toString().orEmpty()\n fun optLong(k: String) = (values[k] as? Number)?.toLong() ?: 0L\n}\n");
const entry = path.join(temp,'FeedCall.kt');
writeFileSync(entry, 'package io.github.lswlc33.zeehowebnext\n' +
  'internal suspend fun applyCaptured(c: android.content.Context, s: CouiState, captured: NativeStore.Session) = ' +
  'CouiNativeFeed.apply(c, s' + (legacy ? '' : ', captured') + ')\n');
const runtime = [classes,std,coroutines,annotations].join(path.delimiter);
try {
  const compile = spawnSync(java,['-Dfile.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib','-no-reflect','-jvm-target','17','-classpath',runtime,'-d',classes,
    path.join(source,'CouiNativeFeed.kt'),context,json,entry,path.join(root,'test/CouiNativeFeedIdentityContract.kt')],
    {encoding:'utf8',timeout:120000,maxBuffer:2*1024*1024});
  if (compile.error || compile.status !== 0) throw Error(compile.error?.message || compile.stderr || 'Feed compilation failed: '+compile.status);
  const run = spawnSync(java,['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8',
    '-Dkotlinx.coroutines.io.parallelism=1','-Dkotlinx.coroutines.scheduler.core.pool.size=1','-Dkotlinx.coroutines.scheduler.max.pool.size=2',
    '-cp',runtime,'io.github.lswlc33.zeehowebnext.CouiNativeFeedIdentityContractKt'],
    {encoding:'utf8',timeout:30000,maxBuffer:2*1024*1024});
  if (run.stdout) process.stdout.write(run.stdout);
  if (run.error || run.status !== 0) throw Error(run.error?.message || run.stderr || 'Feed contract failed: '+run.status);
  if (!legacy) {
    const repository = readFileSync(path.join(source,'CouiRepository.kt'),'utf8');
    assert.match(repository, /val nativeProjection = withContext\(Dispatchers\.IO\)\s*\{\s*mutex\.withLock\s*\{[\s\S]*?currentLocked\(frame, true\)[\s\S]*?mutableState\.value to NativeStore\.snapshot\(app\)/);
    assert.match(repository, /CouiNativeFeed\.apply\(app, projection\.first, projection\.second\)/);
    console.log('PASS repository feed wiring: IO capture of state + native session under the same current frame mutex gate');
  }
} finally {
  const resolved = path.resolve(temp);
  assert.equal(path.dirname(resolved), path.resolve(tmpdir()));
  assert.ok(path.basename(resolved).startsWith('coui-native-feed-identity-'));
  rmSync(resolved,{recursive:true,force:true});
}
