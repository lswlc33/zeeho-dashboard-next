// Fully offline: production AccountPool, scheduler, JobService and full Runner; synthetic boundaries.
// No Gradle, downloads, real credentials, URLs, device access, or production ApiClient are used.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync, readdirSync, mkdirSync, mkdtempSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import jsonStubs from './CouiMigrationJsonStubs.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const source = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const pkg = 'io/github/lswlc33/zeehowebnext';
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const executable = name => path.join(javaHome, 'bin', name + (process.platform === 'win32' ? '.exe' : ''));
const cache = path.join(process.env.GRADLE_USER_HOME || path.join(homedir(), '.gradle'), 'caches/modules-2/files-2.1/com.google.code.gson/gson');
function gsonJar() {
  assert.ok(existsSync(cache), 'Cached Gson is required; this harness never downloads dependencies');
  for (const version of readdirSync(cache).sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))) {
    for (const hash of readdirSync(path.join(cache, version))) {
      const file = path.join(cache, version, hash, 'gson-' + version + '.jar');
      if (existsSync(file)) return file;
    }
  }
  throw Error('Missing cached Gson jar');
}
const gson = gsonJar();
for (const name of ['java', 'javac']) assert.ok(existsSync(executable(name)), 'Missing local JDK: ' + name);

// Separate static evidence: the synthetic like recorder below is not a real POST test.
const apiSource = readFileSync(path.join(source, 'ApiClient.java'), 'utf8');
assert.ok(/if \("1026"\.equals\(code\)\) return "like";/.test(apiSource), 'Production synthetic-task action mapping changed');
assert.ok(/Result like\(String postId\)[\s\S]*?return call\("POST", "\/v1\.0\/social\/cfmotoserversocial\/socialCommu\/likeFavoriteInfo", null, body\.toString\(\)\);/.test(apiSource), 'Production like endpoint source contract changed');
const storeSource = readFileSync(path.join(source, 'NativeStore.java'), 'utf8');
const poolAdapter=storeSource.match(/List<AccountPool\.Entry> autoTaskPool\(Context c\)[\s\S]*?\n    \}/)?.[0]||'';
assert.ok(poolAdapter.includes('AccountPool.participants(c)')&&poolAdapter.includes('!CouiAccountRetention.accountAllowed(c, entry.id, entry.token, entry.uid)'), 'Production participants adapter must reject removed canonical credentials');
const entryAdapter=storeSource.match(/AccountPool\.Entry autoTaskPoolEntry\(Context c, String accountId\)[\s\S]*?\n    \}/)?.[0]||'';
assert.ok(entryAdapter.includes('AccountPool.find(c, accountId)')&&entryAdapter.includes('CouiAccountRetention.accountAllowed(c, entry.id, entry.token, entry.uid) ? entry : null'), 'Production pool-entry adapter must reject removed canonical credentials');
// Fixture sameAccount deliberately ignores vehicleEpoch, matching this actual production predicate.
const sameAccount = storeSource.match(/static boolean sameAccount\(Context c, Session s\) \{[\s\S]*?\n    \}/)?.[0] || '';
for (const identity of ['s.epoch == now.epoch', 's.accountId.equals(now.accountId)', 's.token.equals(now.token)', 's.uid.equals(now.uid)'])
  assert.ok(sameAccount.includes(identity), 'Production account identity boundary changed: ' + identity);
assert.ok(!sameAccount.includes('vehicleEpoch'), 'Vehicle-only changes must not invalidate an account task');
const panelSource = readFileSync(path.join(source, 'PanelStore.java'), 'utf8');
assert.ok(/static ReadState readState\(Context c, String key\)/.test(panelSource), 'Production storage read-state boundary changed');
console.log('STATIC: production like -> POST endpoint; NativeStore adapters and PanelStore read-state boundary verified (not a network test)');

const temp = mkdtempSync(path.join(tmpdir(), 'coui-account-pool-selection-'));
const sources = [];
function put(relative, text) {
  const file = path.join(temp, relative);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, text);
  sources.push(file);
}
function run(name, args) {
  const result = spawnSync(executable(name), args, { cwd: root, encoding: 'utf8', maxBuffer: 8 * 1024 * 1024, timeout: 90_000 });
  if (result.stdout) process.stdout.write(result.stdout);
  if (result.stderr) process.stderr.write(result.stderr);
  if (result.error) throw result.error;
  return result.status ?? 1;
}
let exit = 1;
try {
  for (const [name, text] of Object.entries(jsonStubs)) put(name, text);
  put('android/content/Context.java', `package android.content;
    public class Context {
      public static final String JOB_SCHEDULER_SERVICE = "jobscheduler";
      private static final android.app.job.JobScheduler jobs = new android.app.job.JobScheduler();
      public Context getApplicationContext() { return this; }
      public Object getSystemService(String name) { return JOB_SCHEDULER_SERVICE.equals(name) ? jobs : null; }
      public android.os.Looper getMainLooper() { return new android.os.Looper(); }
      public String getString(int id, Object... args) { return "synthetic-message-" + id; }
    }`);
  put('android/content/ComponentName.java', 'package android.content; public class ComponentName { public ComponentName(Context context, Class<?> type) {} }');
  put('android/app/job/JobInfo.java', `package android.app.job;
    public class JobInfo {
      public static final int NETWORK_TYPE_ANY = 1;
      public final long delay;
      private JobInfo(long delay) { this.delay = delay; }
      public static class Builder {
        private long delay;
        public Builder(int id, android.content.ComponentName component) {}
        public Builder setMinimumLatency(long value) { delay = value; return this; }
        public Builder setRequiredNetworkType(int type) { return this; }
        public Builder setPersisted(boolean persisted) { return this; }
        public JobInfo build() { return new JobInfo(delay); }
      }
    }`);
  put('android/app/job/JobScheduler.java', `package android.app.job;
    public class JobScheduler {
      public static final int RESULT_SUCCESS = 1;
      private JobInfo pending;
      public long enqueuedAt;
      public JobInfo getPendingJob(int id) { return pending; }
      public void cancel(int id) { pending = null; }
      public int schedule(JobInfo job) { enqueuedAt = System.currentTimeMillis(); pending = job; return RESULT_SUCCESS; }
    }`);
  put('android/app/job/JobParameters.java', 'package android.app.job; public class JobParameters { public int getJobId(){return 7;} public String getJobNamespace(){return "synthetic";} }');
  put('android/app/job/JobService.java', 'package android.app.job; public abstract class JobService extends android.content.Context { public abstract boolean onStartJob(JobParameters p); public abstract boolean onStopJob(JobParameters p); public void jobFinished(JobParameters p,boolean retry){throw new AssertionError("Unexpected worker launch");} public void onDestroy(){} }');
  put('android/os/Build.java', 'package android.os; public class Build { public static class VERSION {public static final int SDK_INT=35;} }');
  put('android/os/Looper.java', 'package android.os; public class Looper {}');
  put('android/os/Handler.java', 'package android.os; public class Handler { public static Runnable pending; public Handler(Looper looper) {} public boolean post(Runnable task) { pending = task; return true; } }');
  put('android/util/Log.java', 'package android.util; public class Log { public static int i(String tag,String text){return 0;} public static int w(String tag,String text){return 0;} public static int w(String tag,String text,Throwable t){return 0;} }');
  const production = ['AccountPool.java', 'AutoTaskJobService.java', 'AutoTaskRunner.java', 'AutoTaskScheduler.java', 'SocialPosts.java'];
  const text = production.map(name => readFileSync(path.join(source, name), 'utf8'));
  production.forEach((name, index) => put(pkg + '/' + name, text[index]));
  const ids = [...new Set(text.join('\n').match(/R\.string\.([A-Za-z0-9_]+)/g))].map(value => value.slice('R.string.'.length));
  put(pkg + '/R.java', 'package io.github.lswlc33.zeehowebnext; final class R {static final class string {' + ids.map((id, index) => 'static final int ' + id + '=' + (index + 1) + ';').join('') + '}}');
  put(pkg + '/CouiAccountPoolSelectionContract.java', readFileSync(path.join(root, 'test/CouiAccountPoolSelectionContract.java'), 'utf8'));
  const classes = path.join(temp, 'classes');
  mkdirSync(classes);
  const args = ['--release', '17', '-encoding', 'UTF-8', '-cp', gson, '-d', classes, ...sources];
  const argfile = path.join(temp, 'javac.args');
  writeFileSync(argfile, args.map(value => '"' + value.replaceAll('\\', '/').replaceAll('"', '\\"') + '"').join('\n'));
  exit = run('javac', ['@' + argfile]);
  assert.equal(exit, 0, 'Offline production compile failed');
  exit = run('java', ['-cp', classes + path.delimiter + gson, 'io.github.lswlc33.zeehowebnext.CouiAccountPoolSelectionContract']);
} finally {
  assert.ok(path.dirname(temp) === path.resolve(tmpdir()) && path.basename(temp).startsWith('coui-account-pool-selection-'));
  rmSync(temp, { recursive: true, force: true });
}
process.exitCode = exit;
