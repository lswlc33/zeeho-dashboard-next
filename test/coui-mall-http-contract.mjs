// Executes complete production transport/signing/catalog/model sources with synthetic credentials and HTTPS.
// Requires cached dependencies and a local JDK; never invokes Gradle or contacts a network.
import assert from 'node:assert/strict';
import { existsSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jar(group, artifact, version) {
  const folder = path.join(cache, group, artifact);
  for (const candidate of version ? [version] : readdirSync(folder).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(folder, candidate))) {
      const file = path.join(folder, candidate, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact);
}
const executable = name => process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', name + (process.platform === 'win32' ? '.exe' : '')) : name;
const std = jar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
const annotations = jar('org.jetbrains', 'annotations');
const gson = jar('com.google.code.gson', 'gson');
const coroutines = jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
const compiler = [jar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations, coroutines,
  jar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), jar('org.jetbrains.kotlin', 'kotlin-reflect')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-mall-http-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
const put = (name, text) => {
  const file = path.join(temp, name);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, text);
  return file;
};
function run(command, args) {
  const result = spawnSync(command, args, { cwd: root, encoding: 'utf8', timeout: 90000, maxBuffer: 4 * 1024 * 1024, windowsHide: true });
  if (result.error) throw result.error;
  if (result.stdout) process.stdout.write(result.stdout);
  assert.equal(result.status, 0, result.stderr || 'Mall transport contract failed');
}
try {
  const stubs = {
    ...jsonStubs,
    'org/json/JSONException.java': 'package org.json; public class JSONException extends RuntimeException { public JSONException(String message) { super(message); } }',
    'android/net/Uri.java': 'package android.net; public class Uri { public static String decode(String text) { return java.net.URLDecoder.decode(text, java.nio.charset.StandardCharsets.UTF_8); } }',
    'io/github/lswlc33/zeehowebnext/ApiClient.java': 'package io.github.lswlc33.zeehowebnext; public class ApiClient { public static final String APP_ID="synthetic-mall-app", APP_SECRET="synthetic-mall-secret", H5_APP_ID="synthetic-h5-app", H5_SECRET="synthetic-h5-secret"; public static String unlockSecret(String vin, int flag) { throw new UnsupportedOperationException("Not used by mall transport"); } }',
  };
  const javaFiles = Object.entries(stubs).map(([name, text]) => put(name, text));
  run(executable('javac'), ['--release', '17', '-encoding', 'UTF-8', '-cp', gson, '-d', classes, ...javaFiles]);
  const runtime = [classes, std, annotations, gson, coroutines].join(path.delimiter);
  const production = ['CouiApi.kt', 'CouiCredentials.kt', 'CouiEndpoints.kt', 'CouiMallEndpoints.kt', 'CouiTransport.kt', 'CouiModels.kt', 'CouiRangePolicy.kt'];
  run(executable('java'), ['-Dfile.encoding=UTF-8', '-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
    '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', runtime, '-d', classes,
    ...production.map(file => path.join(source, file)), path.join(root, 'test/CouiMallTransportContract.kt')]);
  run(executable('java'), ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', runtime,
    'io.github.lswlc33.zeehowebnext.CouiMallTransportContractKt']);
} finally {
  assert.equal(path.dirname(path.resolve(temp)), path.resolve(tmpdir()));
  assert.ok(path.basename(temp).startsWith('coui-mall-http-'));
  rmSync(temp, { recursive: true, force: true });
}
