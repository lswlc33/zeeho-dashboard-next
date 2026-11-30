// Offline: compile real MessageNotifier / StatusFeed, with synthetic account and system boundaries only.
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, isAbsolute, join, relative } from 'node:path';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
const root = dirname(dirname(fileURLToPath(import.meta.url)));
const source = join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const javaHome = process.env.JAVA_HOME || 'E:/Java/jdk-21.0.12.1+1';
const prefix = realpathSync(tmpdir());
const work = realpathSync(mkdtempSync(join(prefix, 'coui-notification-identity-')));
const put = (name, text) => { const file=join(work,name); mkdirSync(dirname(file),{recursive:true}); writeFileSync(file,text); return file; };
const store = readFileSync(join(source, 'NativeStore.java'), 'utf8');
function productionBlock(signature) {
  const start=store.indexOf(signature); assert.ok(start>=0, 'Missing production contract');
  let depth=0, opened=false;
  for(let i=start;i<store.length;i++) {
    if(store[i]==='{'){depth++;opened=true;}
    if(store[i]==='}' && --depth===0 && opened) return store.slice(start,i+1);
  }
  throw Error('Unclosed production contract');
}
const fixture = readFileSync(join(root,'test/CouiNotificationIdentityContract.java'),'utf8')
  .replace('/* PRODUCTION_SESSION */',productionBlock('static final class Session {'))
  .replace('/* PRODUCTION_SAME_ACCOUNT */',productionBlock('static boolean sameAccount(Context c, Session s) {'));
const stubs = {
 'android/content/Context.java': 'package android.content; public class Context { public Context getApplicationContext(){return this;} }',
 'android/util/Log.java': 'package android.util; public final class Log { public static int i(String t,String m){return 0;} public static int w(String t,String m){return 0;} public static int w(String t,String m,Throwable e){return 0;} }',
 'org/json/JSONObject.java': 'package org.json; import java.util.*; public class JSONObject { public static final Object NULL=new Object(); final Map<String,Object> values=new HashMap<>(); public JSONObject(){} public JSONObject(String text){throw new UnsupportedOperationException("Unused JSON text boundary");} public JSONObject put(String k,Object v){values.put(k,v);return this;} public Object opt(String k){return values.get(k);} public boolean has(String k){return values.containsKey(k);} public boolean isNull(String k){return !has(k)||opt(k)==NULL;} public String optString(String k){return optString(k,"");} public String optString(String k,String d){Object v=opt(k);return v==null||v==NULL?d:String.valueOf(v);} public long optLong(String k,long d){try{return Long.parseLong(optString(k));}catch(Exception e){return d;}} public int optInt(String k,int d){return (int)optLong(k,d);} public double optDouble(String k,double d){try{return Double.parseDouble(optString(k));}catch(Exception e){return d;}} public JSONObject optJSONObject(String k){return opt(k) instanceof JSONObject?(JSONObject)opt(k):null;} public JSONArray optJSONArray(String k){return opt(k) instanceof JSONArray?(JSONArray)opt(k):null;} }',
 'org/json/JSONArray.java': 'package org.json; import java.util.*; public class JSONArray { final List<Object> values=new ArrayList<>(); public JSONArray put(Object value){values.add(value);return this;} public int length(){return values.size();} public JSONObject optJSONObject(int i){Object v=values.get(i);return v instanceof JSONObject?(JSONObject)v:null;} }',
};
function run(name,args) {
 const result=spawnSync(join(javaHome,'bin',name+(process.platform==='win32'?'.exe':'')),args,{cwd:root,encoding:'utf8',timeout:60_000,maxBuffer:1024*1024});
 if(result.error) throw result.error;
 if(result.stdout) process.stdout.write(result.stdout);
 if(result.stderr) process.stderr.write(result.stderr);
 return result.status;
}
try {
 const classes=join(work,'classes');
 const inputs=Object.entries(stubs).map(([file,text])=>put(file,text));
 inputs.push(put('io/github/lswlc33/zeehowebnext/CouiNotificationIdentityContract.java',fixture));
 assert.equal(run('javac',['-J-Dstdout.encoding=UTF-8','-J-Dstderr.encoding=UTF-8','-encoding','UTF-8','--release','17','-d',classes,...inputs,join(source,'MessageNotifier.java'),join(source,'StatusFeed.java')]),0,'production compile');
 assert.equal(run('java',['-Dfile.encoding=UTF-8','-cp',classes,'io.github.lswlc33.zeehowebnext.CouiNotificationIdentityContract']),0,'notification identity contract');
} finally {
 const owned=relative(prefix,realpathSync(work));
 assert.ok(!isAbsolute(owned)&&/^coui-notification-identity-[\w-]+$/.test(owned));
 rmSync(work,{recursive:true,force:true});
}
