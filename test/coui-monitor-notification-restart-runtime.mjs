// Real MonitorIdentity + PendingEvents with the production Notify charge caller.
// Retains synthetic SharedPreferences across actual identity State reconstruction.
import {mkdtempSync,mkdirSync,readFileSync,writeFileSync,readdirSync,rmSync,existsSync} from 'node:fs';
import {tmpdir,homedir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jars(dir){return existsSync(dir)?readdirSync(dir,{withFileTypes:true}).flatMap(e=>e.isDirectory()?jars(path.join(dir,e.name)):e.name.endsWith('.jar')?[path.join(dir,e.name)]:[]):[];}
function latest(g,n){const all=jars(path.join(cache,g,n));if(!all.length)throw Error('Missing cached '+n);return all.sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))[0];}
const std=latest('org.jetbrains.kotlin','kotlin-stdlib'),gson=latest('com.google.code.gson','gson');
const compiler=[latest('org.jetbrains.kotlin','kotlin-compiler-embeddable'),std,latest('org.jetbrains.kotlin','kotlin-script-runtime'),latest('org.jetbrains.kotlin','kotlin-reflect'),latest('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm'),latest('org.jetbrains','annotations')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-notification-restart-')),classes=path.join(temp,'classes');mkdirSync(classes);
const exe=n=>process.env.JAVA_HOME?path.join(process.env.JAVA_HOME,'bin',n+(process.platform==='win32'?'.exe':'')):n;
function put(n,t){const f=path.join(temp,n);mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,t);return f;}
function run(n,a){const r=spawnSync(exe(n),a,{encoding:'utf8',timeout:90000,maxBuffer:2e6});if(r.stdout)process.stdout.write(r.stdout);if(r.stderr)process.stderr.write(r.stderr);if(r.status!==0)throw Error(n+' failed: '+r.status);}
function method(file,start){const text=readFileSync(path.join(source,file),'utf8'),at=text.indexOf(start);if(at<0)throw Error('Missing production method '+start);const open=text.indexOf('{',at);let depth=0;for(let i=open;i<text.length;i++){if(text[i]==='{')depth++;if(text[i]==='}'&&--depth===0)return text.slice(at,i+1);}throw Error('Unclosed production method '+start);}
try {
 const android=Object.entries(json).map(([n,t])=>put(n,t));
 android.push(put('android/content/SharedPreferences.java',
 'package android.content;import java.util.*;public class SharedPreferences{private final Map<String,Object> values=new HashMap<>();public Map<String,?> getAll(){return new HashMap<>(values);}public boolean contains(String k){return values.containsKey(k);}public String getString(String k,String d){return (String)values.getOrDefault(k,d);}public long getLong(String k,long d){return ((Number)values.getOrDefault(k,d)).longValue();}public Editor edit(){return new Editor();}public class Editor{private final Map<String,Object> changes=new HashMap<>();public Editor putString(String k,String v){changes.put(k,v);return this;}public Editor putLong(String k,long v){changes.put(k,v);return this;}public Editor remove(String k){changes.put(k,null);return this;}public Editor clear(){values.clear();return this;}public boolean commit(){apply();return true;}public void apply(){for(var e:changes.entrySet()){if(e.getValue()==null)values.remove(e.getKey());else values.put(e.getKey(),e.getValue());}}}}'));
 android.push(put('android/content/Context.java',
 'package android.content;import java.io.*;import java.util.*;public class Context{public static final int MODE_PRIVATE=0;private final File root;private final Map<String,SharedPreferences> prefs=new HashMap<>();public Context(String p){root=new File(p);}public File getFilesDir(){return root;}public Context getApplicationContext(){return this;}public SharedPreferences getSharedPreferences(String n,int m){return prefs.computeIfAbsent(n,k->new SharedPreferences());}}'));
 run('javac',['--release','17','-cp',gson,'-d',classes,...android]);
 const cp=[classes,gson,std].join(path.delimiter);
 const fixture=readFileSync(path.join(root,'test/monitor/NotificationRestartBoundaries.java'),'utf8')
  .replace('/* PRODUCTION_RAISE_MONITOR */',method('Alerts.java','static void raiseMonitor('))
  .replace('/* PRODUCTION_DIGEST */',method('Notify.java','static String digest('))
  .replace('/* PRODUCTION_MONITOR_VEHICLE */',method('Notify.java','private static void monitorVehicle('));
 const boundaries=put('io/github/lswlc33/zeehowebnext/NotificationRestartBoundaries.java',fixture);
 const java=[boundaries,path.join(source,'PendingEvents.java')];
 const kotlin=[path.join(source,'MonitorIdentity.kt'),...['NotificationRestartDomain.kt','NotificationAuthorityTest.kt','NotificationRestartTest.kt'].map(n=>path.join(root,'test/monitor',n))];
 run('java',['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',classes,...kotlin,...java]);
 run('javac',['--release','17','-encoding','UTF-8','-cp',cp,'-d',classes,...java]);
 run('java',['-ea','-cp',cp,'io.github.lswlc33.zeehowebnext.NotificationAuthorityTest']);
 run('java',['-ea','-cp',cp,'io.github.lswlc33.zeehowebnext.NotificationRestartTest']);
} finally {rmSync(temp,{recursive:true,force:true});}
