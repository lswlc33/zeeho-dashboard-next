// Standalone offline integration: production MonitorIdentity + MonitorPolling + MonitorQueue.
// Needs cached Kotlin/Gson jars and a JDK; never resolves Android.jar or Gradle dependencies.
import {mkdtempSync, mkdirSync, writeFileSync, readdirSync, rmSync, existsSync} from 'node:fs';
import {tmpdir, homedir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1');
function jars(dir) {
  if (!existsSync(dir)) return [];
  return readdirSync(dir, {withFileTypes: true}).flatMap(entry => entry.isDirectory()
    ? jars(path.join(dir, entry.name)) : entry.name.endsWith('.jar') ? [path.join(dir, entry.name)] : []);
}
function latest(group, name) {
  const found = jars(path.join(cache, group, name));
  if (!found.length) throw Error('Missing cached ' + name + '; populate the existing Gradle cache first.');
  return found.sort((a, b) => b.localeCompare(a, 'en', {numeric: true}))[0];
}
const std = latest('org.jetbrains.kotlin', 'kotlin-stdlib');
const gson = latest('com.google.code.gson', 'gson');
const compiler = [latest('org.jetbrains.kotlin', 'kotlin-compiler-embeddable'), std,
  latest('org.jetbrains.kotlin', 'kotlin-script-runtime'), latest('org.jetbrains.kotlin', 'kotlin-reflect'),
  latest('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm'), latest('org.jetbrains', 'annotations')].join(path.delimiter);
const temp = mkdtempSync(path.join(tmpdir(), 'coui-monitor-vin-'));
const classes = path.join(temp, 'classes');
mkdirSync(classes);
const exe = name => process.env.JAVA_HOME
  ? path.join(process.env.JAVA_HOME, 'bin', name + (process.platform === 'win32' ? '.exe' : '')) : name;
function put(name, text) {
  const file = path.join(temp, name);
  mkdirSync(path.dirname(file), {recursive: true});
  writeFileSync(file, text);
  return file;
}
function run(name, args) {
  const result = spawnSync(exe(name), args, {encoding: 'utf8', timeout: 90_000, maxBuffer: 2e6});
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  if (result.status !== 0) throw Error(name + ' failed: exit=' + result.status
    + ', signal=' + result.signal + (result.error ? ', ' + result.error.message : ''));
}
try {
  const stubs = Object.entries(json).map(([name, text]) => put(name, text));
  stubs.push(put('android/content/SharedPreferences.java',
    'package android.content; import java.util.*; import java.util.concurrent.*; public class SharedPreferences { final Map<String,Object> values=new ConcurrentHashMap<>(); public long getLong(String k,long d){return (Long)values.getOrDefault(k,d);} public int getInt(String k,int d){return (Integer)values.getOrDefault(k,d);} public String getString(String k,String d){return (String)values.getOrDefault(k,d);} public Editor edit(){return new Editor();} public class Editor { final Map<String,Object> changes=new HashMap<>(); public Editor putString(String k,String v){changes.put(k,v);return this;} public Editor putLong(String k,long v){changes.put(k,v);return this;} public Editor putInt(String k,int v){changes.put(k,v);return this;} public void apply(){values.putAll(changes);} } }'));
  stubs.push(put('android/content/Context.java',
    'package android.content; import java.io.*; import java.util.*; import java.util.concurrent.*; public class Context { public static final int MODE_PRIVATE=0; final File files; final Map<String,SharedPreferences> prefs=new ConcurrentHashMap<>(); public Context(String p){files=new File(p);} public File getFilesDir(){return files;} public Context getApplicationContext(){return this;} public SharedPreferences getSharedPreferences(String n,int m){return prefs.computeIfAbsent(n,k->new SharedPreferences());} }'));
  run('javac', ['--release', '17', '-encoding', 'UTF-8', '-cp', gson, '-d', classes, ...stubs]);
  const cp = [classes, gson, std].join(path.delimiter);
  const java = [path.join(root, 'test/monitor/VinPollingBoundaries.java'),
    path.join(source, 'MonitorPolling.java'), path.join(source, 'MonitorQueue.java')];
  // The main and internal MonitorIdentity belong to the same Kotlin module. Java boundaries
  // are symbol sources here, then javac emits them against the actual compiled Kotlin classes.
  run('java', ['-cp', compiler, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
    '-jvm-target', '17', '-classpath', cp, '-d', classes, path.join(source, 'MonitorIdentity.kt'),
    path.join(root, 'test/monitor/VinPollingDomain.kt'), path.join(root, 'test/monitor/VinPollingTest.kt'), ...java]);
  run('javac', ['--release', '17', '-encoding', 'UTF-8', '-cp', cp, '-d', classes, ...java]);
  run('java', ['-ea', '-cp', cp, 'io.github.lswlc33.zeehowebnext.VinPollingTest']);
} finally { rmSync(temp, {recursive: true, force: true}); }
