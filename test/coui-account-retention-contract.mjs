// Synthetic offline production Repository contract; no Gradle or network.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdirSync,mkdtempSync,rmSync,existsSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
function method(source,signature) { const start=source.indexOf(signature);assert.ok(start>=0,signature);const open=source.indexOf('{',start);let depth=0;for(let i=open;i<source.length;i++){if(source[i]==='{')depth++;else if(source[i]==='}'&&!--depth)return source.slice(start,i+1);}throw Error(signature); }
function chargeProbe(temp,commands) {
 const source=readFileSync(path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/ChargeLog.java'),'utf8');
 const signatures=['private static boolean validLedger(','private static boolean validSegment(','private static boolean validPoint(',
  'private static JSONObject mergeFrozenHistory(','private static long sessionTime(','private static void retainNewest(',
  'private static JSONObject readLedger(File file, boolean persist)','private static JSONObject readLedger(File file, boolean persist, boolean preserve)',
  'private static JSONObject migrateV2(JSONObject raw)','private static JSONObject migrateV2(JSONObject raw, boolean preserve)',
  'private static JSONObject boundedLegacy(','private static boolean trimHistory(','private static long readFloor(',
  'private static long readClearAllFloor(','private static long readFloorRevision('];
 const methods=signatures.map(sig=>method(source,sig)).join('\n').replaceAll('ChargeLog::sessionTime','RetentionChargeProbe::sessionTime');
 const pkg=path.join(temp,'retention-probe','io/github/lswlc33/zeehowebnext');mkdirSync(pkg,{recursive:true});
 const file=path.join(pkg,'RetentionChargeProbe.java');
 writeFileSync(file,'package io.github.lswlc33.zeehowebnext;\nimport java.io.*;import java.nio.file.*;import java.nio.charset.*;import java.util.*;import org.json.*;\npublic class RetentionChargeProbe {\nprivate static final int VERSION=3,V2_VERSION=2,MAX_POINTS=600,MAX_SESSIONS=12;private static final long HISTORY_MS=31L*86400000,MAX_HISTORY_BYTES=2*1024*1024;private static final String FLOOR_FILE="floor.json";\n'+methods+"\n private static class BatteryReading {static double number(Object v){return v instanceof Number?((Number)v).doubleValue():Double.NaN;}static boolean complete(int soc,double v,double a){return soc>=0&&soc<=100&&Double.isFinite(v)&&Double.isFinite(a);}}\n private static boolean atomicWrite(File f,JSONObject value){try{Files.writeString(f.toPath(),value.toString());return true;}catch(Exception e){return false;}}\n private static boolean writeLedger(File f,JSONObject value){return atomicWrite(f,value);}\n private static void verify(boolean yes,String label){if(!yes)throw new AssertionError(label);}\n public static void verify(File dir)throws Exception {\n  dir.mkdirs();long old=System.currentTimeMillis()-40L*86400000;\n  JSONObject ledger=new JSONObject().put(\"version\",3).put(\"vin\",\"SYNTHETIC_VIN\").put(\"ownerId\",\"SYNTHETIC_OWNER\").put(\"ownerUid\",\"SYNTHETIC_UID\")\n   .put(\"revision\",1).put(\"clearAt\",0).put(\"at\",old+60000).put(\"state\",0).put(\"current\",JSONObject.NULL)\n   .put(\"segments\",new JSONArray().put(new JSONObject().put(\"id\",\"old\").put(\"from\",old).put(\"to\",old+60000))).put(\"legacy\",new JSONArray());\n  File original=new File(dir,\"charge-\"+\"a\".repeat(64)+\".json\");atomicWrite(original,ledger);original.setLastModified(1000);\n  File archive=new File(dir.getParentFile(),\"synthetic-frozen-charge.json\");atomicWrite(archive,ledger);\n  JSONObject normal=readLedger(original,false,false),frozen=readLedger(archive,false,true);\n  verify(normal!=null&&normal.getJSONArray(\"segments\").length()==0,\"normal rolling retention changed\");\n  verify(frozen!=null&&frozen.getJSONArray(\"segments\").length()==1,\"frozen decoder trims old segment\");\n  JSONObject live=new JSONObject(ledger.toString()).put(\"segments\",new JSONArray()).put(\"clearAt\",System.currentTimeMillis());\n  JSONObject merged=mergeFrozenHistory(live,frozen);\n  verify(merged.optBoolean(\"retained\")&&merged.getJSONArray(\"segments\").length()==1&&merged.getLong(\"clearAt\")==0,\"eviction floor hides frozen segment\");\n  for(int i=0;i<12;i++){File f=new File(dir,\"charge-\"+String.format(\"%064x\",i)+\".json\");atomicWrite(f,ledger);f.setLastModified(2000+i);}\n  verify(trimHistory(dir,null),\"thirteen-scope trim failed\");verify(original.exists(),\"live scope must survive more than twelve owners\");\n  verify(readLedger(archive,false,true).getJSONArray(\"segments\").length()==1,\"scope eviction removed frozen archive\");\n }\n}\n");commands[0].args.push(file);
}

const scratch=mkdtempSync(path.join(tmpdir(),'coui-retention-'));let prepared;
function run(command,args) {const r=spawnSync(command,args,{cwd:root,encoding:'utf8',timeout:120000,maxBuffer:4*1024*1024});if(r.error)throw r.error;assert.equal(r.status,0,r.stdout+r.stderr);if(r.stdout)process.stdout.write(r.stdout);}
try {
 const manifest=path.join(scratch,'commands.json');
 run(process.execPath,[path.join(root,'test/coui-account-name-contract.mjs'),'--prepare',manifest]);
 prepared=JSON.parse(readFileSync(manifest,'utf8'));const {commands,temp}=prepared;chargeProbe(temp,commands);
 const atomicFile=commands[0].args.find(value=>value.endsWith('AtomicFile.java'));
 const atomicSource=readFileSync(atomicFile,'utf8');
 const fault=atomicSource.replace('public class AtomicFile {','public class AtomicFile { public static String failFinishName;').replace('out.close();Files.move','out.close();if(file.getName().equals(failFinishName)){failFinishName=null;return;}Files.move');
 assert.notEqual(fault,atomicSource);writeFileSync(atomicFile,fault);
 commands[1].args=commands[1].args.filter(arg=>!arg.endsWith('CouiAccountNameContract.kt'));
 commands[1].args.push(path.join(root,'test/CouiAccountRetentionContract.kt'));
 const helper=path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiAccountRetention.kt');
 if(existsSync(helper)&&!commands[1].args.includes(helper))commands[1].args.push(helper);
 for(const cmd of commands.slice(0,2))run(cmd.command,cmd.args);
 const runtime=commands[2];runtime.args[runtime.args.length-2]='io.github.lswlc33.zeehowebnext.CouiAccountRetentionContractKt';
 runtime.args[runtime.args.length-1]=path.join(temp,'retention-fixtures');run(runtime.command,runtime.args);
} finally {if(prepared?.temp)rmSync(prepared.temp,{recursive:true,force:true});rmSync(scratch,{recursive:true,force:true});}
