// Real Service -> MonitorPolling -> MonitorQueue, synthetic API + Android only.
import {readFileSync,writeFileSync,mkdirSync,mkdtempSync,rmSync,readdirSync,existsSync} from 'node:fs';
import {tmpdir,homedir} from 'node:os';import path from 'node:path';import {spawnSync} from 'node:child_process';
import json from './CouiMigrationJsonStubs.mjs';
const root=process.cwd(),src=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const harness=readFileSync(path.join(root,'test/run-coui-runtime-regressions.mjs'),'utf8');
const text=harness.slice(harness.indexOf('const stubs = {')+14,harness.indexOf('\n};',harness.indexOf('const stubs = {'))+2);
const android=Function('return ('+text+')')();
const cache=path.join(process.env.GRADLE_USER_HOME||path.join(homedir(),'.gradle'),'caches/modules-2/files-2.1/com.google.code.gson/gson');
function jars(d){return readdirSync(d,{withFileTypes:true}).flatMap(e=>e.isDirectory()?jars(path.join(d,e.name)):e.name.endsWith('.jar')?[path.join(d,e.name)]:[]);}
const gson=jars(cache).sort().at(-1),temp=mkdtempSync(path.join(tmpdir(),'coui-monitor-polling-')),classes=path.join(temp,'classes');mkdirSync(classes);
const jdk=process.env.JAVA_HOME,exe=n=>jdk?path.join(jdk,'bin',n+(process.platform==='win32'?'.exe':'')):n;
function put(n,t){const f=path.join(temp,n);mkdirSync(path.dirname(f),{recursive:true});writeFileSync(f,t);return f;}
function run(n,args){const r=spawnSync(exe(n),args,{encoding:'utf8',timeout:30000,maxBuffer:2e6});if(r.stdout)process.stdout.write(r.stdout);if(r.status!==0)throw Error(r.stderr||String(r.error));}
try {
 const inputs=Object.entries(json).map(([n,t])=>put(n,t));
 for(let [n,t] of Object.entries(android))if(n.startsWith('android/')) {
  if(n.endsWith('SharedPreferences.java'))t=t.replace('public Editor edit()', 'public synchronized int getInt(String k,int d){return (Integer)values.getOrDefault(k,d);} public Editor edit()').replace('public Editor putLong(', 'public Editor putInt(String k,int v){changes.put(k,v);return this;} public Editor putLong(');
  inputs.push(put(n,t));
 }
 for(const n of ['MonitorQueue.java','MonitorPolling.java','MonitorService.java','MonitorWake.java','MonitorAlarm.java'])inputs.push(path.join(src,n));
 for(const n of ['PollingBoundaries.java','PollingTest.java'])inputs.push(path.join(root,'test/monitor',n));
 run('javac',['-J-Dstdout.encoding=UTF-8','-J-Dstderr.encoding=UTF-8','--release','17','-encoding','UTF-8','-classpath',gson,'-d',classes,...inputs]);
 run('java',['-classpath',[classes,gson].join(path.delimiter),'io.github.lswlc33.zeehowebnext.PollingTest']);
}finally{rmSync(temp,{recursive:true,force:true});}
