// Full production writers, binary reader and ledger exercised on temporary synthetic files.
import {mkdtempSync,mkdirSync,readFileSync,writeFileSync,readdirSync,rmSync,existsSync} from 'node:fs';
import {tmpdir,homedir} from 'node:os';
import path from 'node:path';
import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
const root=process.cwd(),src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1');
function jars(dir){return existsSync(dir)?readdirSync(dir,{withFileTypes:true}).flatMap(e=>e.isDirectory()?jars(path.join(dir,e.name)):e.name.endsWith('.jar')?[path.join(dir,e.name)]:[]):[];}
const latest=(g,n)=>jars(path.join(cache,g,n)).sort((a,b)=>b.localeCompare(a,'en',{numeric:true}))[0];
const gson=latest('com.google.code.gson','gson'),std=latest('org.jetbrains.kotlin','kotlin-stdlib');
const android=process.env.ANDROID_JAR||'/opt/android-sdk/platforms/android-37.0/android.jar';
if(!existsSync(android))throw Error('Set ANDROID_JAR to compile the unused legacy keystore boundary');
const shared=path.join(root,'native-shared/build/libs/zeeho-native-shared-jvm-1.0.0.jar');
if(!existsSync(shared))throw Error('Build native-shared first');
const temp=mkdtempSync(path.join(tmpdir(),'coui-charge-history-')),classes=path.join(temp,'classes');mkdirSync(classes);
function put(n,t){const f=path.join(temp,n);mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,t);return f;}
const jdk=process.env.JAVA_HOME,exe=n=>jdk?path.join(jdk,'bin',n+(process.platform==='win32'?'.exe':'')):n;
function run(n,args){const r=spawnSync(exe(n),args,{encoding:'utf8',timeout:90000,maxBuffer:3e6});if(r.stdout)process.stdout.write(r.stdout);if(r.status!==0)throw Error(r.stderr||String(r.error));}
try{
 const inputs=Object.entries(json).map(([n,t])=>put(n,t));
 inputs.push(put('android/content/Context.java','package android.content;import java.io.*;public class Context {final File root;public Context(String s){root=new File(s);root.mkdirs();}public File getFilesDir(){return root;}public Context getApplicationContext(){return this;}}'));
 inputs.push(put('android/util/Log.java','package android.util;public class Log{public static int w(String t,String m){System.err.println(m);return 0;}public static int w(String t,String m,Throwable e){System.err.println(m+": "+e);return 0;}}'));
 inputs.push(path.join(root,'test/monitor/HistoryBoundaries.java'),path.join(root,'test/monitor/HistoryTest.java'),path.join(root,'test/coui-charge-history-io.java'));
 for(const n of ['BatteryReading.java','BatteryHistory.java','ChargeLog.java','MonitorFiles.java','HistoryClear.java','AccountBackupCodec.java','StatusFeed.java'])inputs.push(path.join(src,n));
 const cp=[classes,gson,std,shared,android].join(path.delimiter);
 run('javac',['--release','17','-encoding','UTF-8','-classpath',cp,'-d',classes,...inputs]);
 run('java',['-classpath',cp,'io.github.lswlc33.zeehowebnext.ChargeHistoryTest',path.join(temp,'files')]);
}finally{rmSync(temp,{recursive:true,force:true});}