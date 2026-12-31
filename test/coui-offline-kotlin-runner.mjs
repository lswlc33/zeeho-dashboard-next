// Cached Kotlin/JVM runner for offline contracts. No Gradle, downloads, Android or network.
import assert from 'node:assert/strict';
import { existsSync, readdirSync, mkdtempSync, mkdirSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

export function cachedJar(group, artifact, version) {
  const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
  const directory = path.join(cache, group, artifact);
  assert.ok(existsSync(directory), 'Missing cached dependency: ' + group + ':' + artifact);
  for (const candidate of version ? [version] : readdirSync(directory).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    const versionDir = path.join(directory, candidate);
    if (!existsSync(versionDir)) continue;
    for (const hash of readdirSync(versionDir)) {
      const file = path.join(versionDir, hash, artifact + '-' + candidate + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached jar: ' + artifact + (version ? ':' + version : ''));
}

/**
 * Resolve a JDK home without assuming one platform's layout: JAVA_HOME, then the
 * JDK behind `java` on PATH, then the usual Linux install roots, and finally the
 * historical Windows default so an existing workstation keeps working unchanged.
 */
export function resolveJavaHome() {
  const exe = process.platform === 'win32' ? '.exe' : '';
  const usable = home => typeof home === 'string' && home.length > 0 && existsSync(path.join(home, 'bin', 'java' + exe));
  const candidates = [process.env.JAVA_HOME];
  const lookup = spawnSync(process.platform === 'win32' ? 'where' : 'which', ['java'], { encoding: 'utf8' });
  if (lookup.status === 0) {
    const found = lookup.stdout.split(/\r?\n/).map(line => line.trim()).find(Boolean);
    if (found) {
      try { candidates.push(path.dirname(path.dirname(fsRealpath(found)))); } catch { /* not a real path */ }
    }
  }
  for (const root of ['/usr/lib/jvm']) {
    if (!existsSync(root)) continue;
    for (const entry of readdirSync(root).sort().reverse()) candidates.push(path.join(root, entry));
  }
  candidates.push('E:/Java/jdk-21.0.12.1+1');
  return candidates.find(usable) ?? '';
}

function fsRealpath(target) {
  try { return realpathSync(target); } catch { return target; }
}

export function compileKotlinOffline({ sources, generated = {}, javaSources = {}, extraClasspath = [], moduleName, mainClass, prefix = 'coui-kotlin-contract-' }) {
  const javaHome = resolveJavaHome();
  const executable = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
  const java = executable('java');
  assert.ok(existsSync(java), 'Missing local JDK: ' + java);
  const std = cachedJar('org.jetbrains.kotlin', 'kotlin-stdlib', '2.4.20');
  const annotations = cachedJar('org.jetbrains', 'annotations');
  const coroutines = cachedJar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm');
  const gson = cachedJar('com.google.code.gson', 'gson');
  const compiler = [cachedJar('org.jetbrains.kotlin', 'kotlin-compiler-embeddable', '2.4.20'), std, annotations,
    cachedJar('org.jetbrains.kotlin', 'kotlin-script-runtime', '2.4.20'), cachedJar('org.jetbrains.kotlin', 'kotlin-reflect'), coroutines].join(path.delimiter);
  const temp = mkdtempSync(path.join(tmpdir(), prefix));
  const classes = path.join(temp, 'classes'); mkdirSync(classes);
  const classpath = [classes, std, annotations, coroutines, gson, ...extraClasspath].join(path.delimiter);
  const invoke = (command, args, label) => {
    const result = spawnSync(command, args, { encoding: 'utf8', timeout: 90000, maxBuffer: 8 * 1024 * 1024 });
    if (result.error) throw result.error;
    if (result.stderr) process.stderr.write(result.stderr);
    assert.equal(result.status, 0, label + (result.stdout ? '\n' + result.stdout : ''));
    return result.stdout;
  };
  const materialize = entries => Object.entries(entries).map(([relative, text]) => {
    const file = path.join(temp, relative); mkdirSync(path.dirname(file), { recursive: true }); writeFileSync(file, text); return file;
  });
  try {
    const javaFiles = materialize(javaSources);
    if (javaFiles.length) invoke(executable('javac'), ['-encoding', 'UTF-8', '-cp', gson, '-d', classes, ...javaFiles], 'Offline Java boundary compilation failed');
    const kotlinFiles = materialize(generated);
    invoke(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', compiler,
      'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17', '-classpath', classpath,
      ...(moduleName ? ['-module-name', moduleName] : []), '-d', classes, ...sources, ...kotlinFiles], 'Production Kotlin contract compilation failed');
    let disposed = false;
    return {
      run(args = []) {
        assert.ok(!disposed, 'Compiled contract was disposed');
        return invoke(java, ['-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', classpath, mainClass, ...args], 'Production Kotlin contract failed');
      },
      dispose() { if (!disposed) { disposed = true; rmSync(temp, { recursive: true, force: true }); } },
    };
  } catch (error) { rmSync(temp, { recursive: true, force: true }); throw error; }
}
