// Executes production MonitorIdentity.kt and MonitorQueue.java with synthetic identities and an offline clock.
import {mkdtempSync,mkdirSync,readFileSync,writeFileSync,readdirSync,rmSync,existsSync} from 'node:fs';
import {tmpdir,homedir} from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
const root=process.cwd(), src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jars(dir) { if(!existsSync(dir))return []; return readdirSync(dir,{withFileTypes:true}).flatMap(e=>e.isDirectory()?jars(path.join(dir,e.name)):e.name.endsWith('.jar')?[path.join(dir,e.name)]:[]); }
function latest(group,name){const all=jars(path.join(cache,group,name));if(!all.length)throw Error('Missing cached '+name);return all.sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))[0];}
const std=latest('org.jetbrains.kotlin','kotlin-stdlib'), gson=latest('com.google.code.gson','gson');
const compiler=[latest('org.jetbrains.kotlin','kotlin-compiler-embeddable'),std,latest('org.jetbrains.kotlin','kotlin-script-runtime'),latest('org.jetbrains.kotlin','kotlin-reflect'),latest('org.jetbrains.kotlinx','kotlinx-coroutines-core-jvm'),latest('org.jetbrains','annotations')].join(path.delimiter);
const temp=mkdtempSync(path.join(tmpdir(),'coui-monitor-core-')), classes=path.join(temp,'classes');mkdirSync(classes);
function put(name,text){const f=path.join(temp,name);mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,text);return f;}
function run(cmd,args){const r=spawnSync(cmd,args,{encoding:'utf8',timeout:90000,maxBuffer:2e6});if(r.stdout)process.stdout.write(r.stdout);if(r.status!==0)throw Error(r.stderr||String(r.error));}
const jdk=process.env.JAVA_HOME, exe=n=>jdk?path.join(jdk,'bin',n+(process.platform==='win32'?'.exe':'')):n;
try {
const javaSources=Object.entries(json).map(([n,t])=>put(n,n.endsWith('JSONArray.java')?t.replace('public int length()', 'public JSONArray put(int index,Object item) { while(value.size()<=index)value.add(com.google.gson.JsonNull.INSTANCE); value.set(index,JSONObject.element(item)); return this; } public String optString(int index) {Object item=opt(index);return item==null||item==JSONObject.NULL?"":String.valueOf(item);} public int length()'):t));
javaSources.push(put('android/content/SharedPreferences.java',
'package android.content; import java.util.*; public class SharedPreferences { final Map<String,Object> values=new HashMap<>(); public long getLong(String k,long d){return (Long)values.getOrDefault(k,d);} public String getString(String k,String d){return (String)values.getOrDefault(k,d);} public Editor edit(){return new Editor();} public class Editor {public Editor putString(String k,String v){values.put(k,v);return this;} public Editor putLong(String k,long v){values.put(k,v);return this;} public void apply(){} } }'));
javaSources.push(put('android/content/Context.java',
'package android.content; import java.io.*; import java.util.*; public class Context { public static final int MODE_PRIVATE=0; final File files; final Map<String,SharedPreferences> prefs=new HashMap<>(); public Context(String p){files=new File(p);} public File getFilesDir(){return files;} public Context getApplicationContext(){return this;} public SharedPreferences getSharedPreferences(String n,int m){return prefs.computeIfAbsent(n,k->new SharedPreferences());} }'));
javaSources.push(path.join(src,'HistoryClear.java'));
run(exe('javac'),['-cp',gson,'-d',classes,...javaSources]);
const domain=path.join(root,'test/monitor/Domain.kt'), identity=path.join(root,'test/monitor/IdentityTest.kt');
const cp=[classes,gson,std].join(path.delimiter);
run(exe('java'),['-cp',compiler,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-jvm-target','17','-classpath',cp,'-d',classes,path.join(src,'MonitorIdentity.kt'),path.join(src,'CouiBatteryTelemetry.kt'),path.join(src,'CouiBatteryNative.kt'),path.join(src,'vehicle/settings/CouiVehicleSettingPolicy.kt'),path.join(root,'app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/VehicleSettingsPolicy.kt'),domain,identity,path.join(root,'test/monitor/RevocationTest.kt'),path.join(root,'test/monitor/TelemetryTest.kt'),path.join(root,'test/monitor/VinSelectionTest.kt'),path.join(root,'test/monitor/NotificationAuthorityTest.kt')]);
run(exe('java'),['-cp',cp,'io.github.lswlc33.zeehowebnext.VinSelectionTest']);
run(exe('java'),['-cp',cp,'io.github.lswlc33.zeehowebnext.NotificationAuthorityTest']);
run(exe('java'),['-cp',cp,'io.github.lswlc33.zeehowebnext.IdentityTest']);
run(exe('java'),['-cp',cp,'io.github.lswlc33.zeehowebnext.RevocationTest']);
run(exe('javac'),['-cp',cp,'-d',classes,path.join(root,'test/monitor/RevocationJavaContract.java')]);
run(exe('java'),['-cp',cp,'io.github.lswlc33.zeehowebnext.RevocationJavaContract']);
run(exe('java'),['-Dtest.telemetry.root='+path.join(temp,'telemetry-files'),'-cp',cp,'io.github.lswlc33.zeehowebnext.TelemetryTest']);
run(exe('javac'),['-d',classes,path.join(src,'MonitorQueue.java'),path.join(root,'test/monitor/QueueTest.java')]);
run(exe('java'),['-cp',classes,'io.github.lswlc33.zeehowebnext.QueueTest']);
} finally {rmSync(temp,{recursive:true,force:true});}
