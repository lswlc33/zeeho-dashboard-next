// 直接编译并执行生产 helper 的离线契约；无 Gradle、网络、设备或账号数据。
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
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
const gson = jar('com.google.code.gson','gson');
const javac = path.join(path.dirname(java),process.platform === 'win32' ? 'javac.exe' : 'javac');
const std = jar('org.jetbrains.kotlin','kotlin-stdlib','2.4.20');
const annotations = jar('org.jetbrains','annotations');
const coroutines = jar('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin','kotlin-compiler-embeddable','2.4.20'), std, annotations,
  jar('org.jetbrains.kotlin','kotlin-script-runtime','2.4.20'), jar('org.jetbrains.kotlin','kotlin-reflect'), coroutines].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(),'coui-access-contract-'));
const classes = path.join(temp,'classes'); mkdirSync(classes);
const source = path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAccessSession.kt');
const contract = path.join(root,'test/CouiAccessParityContract.kt');
const javaFiles = [];
for (const [name,text] of Object.entries({...jsonStubs,
  'org/json/JSONException.java':'package org.json; public class JSONException extends RuntimeException { public JSONException(String message){super(message);} }',
  'android/net/Uri.java':'package android.net; public class Uri { public static String decode(String value){return java.net.URLDecoder.decode(value.replace("+","%2B"),java.nio.charset.StandardCharsets.UTF_8);} }',
  'io/github/lswlc33/zeehowebnext/ApiClient.java':'package io.github.lswlc33.zeehowebnext; public class ApiClient { public static final String APP_ID="fixture-app",APP_SECRET="fixture-app-secret",H5_APP_ID="fixture-h5",H5_SECRET="fixture-h5-secret"; public static String unlockSecret(String vin,int flag){return "fixture";} }',
})) {
  const target=path.join(temp,name); mkdirSync(path.dirname(target),{recursive:true}); writeFileSync(target,text); javaFiles.push(target);
}
const sourceDir=path.dirname(source);
const commands = [
  ['-J-Dfile.encoding=UTF-8','-encoding','UTF-8','-cp',gson,'-d',classes,...javaFiles],
  ['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect',
    '-classpath',[classes,gson,std,annotations,coroutines].join(path.delimiter),'-d',classes,source,contract,
    ...['CouiApi.kt','CouiTransport.kt','CouiCredentials.kt','CouiModels.kt', 'CouiRangePolicy.kt','CouiEndpoints.kt','CouiMallEndpoints.kt'].map(name=>path.join(sourceDir,name))],
  ['-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',[classes,gson,std,coroutines].join(path.delimiter),'io.github.lswlc33.zeehowebnext.CouiAccessParityContractKt'],
];
try {
  for (const args of commands) {
    const result = spawnSync(args===commands[0] ? javac : java,args,{encoding:'utf8',timeout:60_000,maxBuffer:2*1024*1024});
    if (result.stdout) process.stdout.write(result.stdout);
    if (result.stderr) process.stderr.write(result.stderr);
    if (result.error) throw result.error;
    assert.equal(result.status,0,'Kotlin access contract failed');
  }
} finally {
  assert.ok(path.resolve(temp).startsWith(path.resolve(tmpdir()) + path.sep + 'coui-access-contract-'));
  rmSync(temp,{recursive:true,force:true});
}
