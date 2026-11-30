// Synthetic offline regression: compiles actual BatteryHistory read pipeline; no Gradle, network, or existing fixture changes.
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {spawnSync} from 'node:child_process';
const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const source=readFileSync(path.join(root,'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/BatteryHistory.java'),'utf8');
function fragment(signature) {
 const start=source.indexOf(signature);assert.ok(start>=0,signature);const open=source.indexOf('{',start);let depth=0;
 for(let i=open;i<source.length;i++){if(source[i]==='{')depth++;else if(source[i]==='}'&&!--depth)return source.slice(start,i+1);}
 throw Error('Unclosed production fragment: '+signature);
}
const signatures=[
 'private static List<Rec> samplesFor(', 'private static List<Rec> unique(',
 'private static final class ReadResult {', 'private static ReadResult readAllStatus(',
 'private static boolean isKeyUnavailable(', 'private static List<Rec> readAll(File file, boolean strict)',
 'private static List<Rec> readAll(File file, boolean strict, ScanStats stats)',
 'private static boolean chunkHeaderOk(', 'private static byte[] readChunkBody(', 'private static byte[] inflate(',
 'private static List<Rec> decodeAll(byte[] plain)', 'private static List<Rec> decodeAll(byte[] plain, int version)',
 'private static int recSize(', 'private static Rec decode(', 'private static double undeci(', 'private static double unwatt(',
 'private static final class ScanStats {', 'static final class Rec {'
];
const constants=['TAG','MAGIC','VERSION','V1_REC_SIZE','V2_REC_SIZE','REC_SIZE','MAX_CHUNK_RECORDS','MAX_READ_BYTES','MAX_READ_RECORDS'].map(name=>{
 const found=source.match(new RegExp('private static final (?:String|int|long) '+name+'\\s*=[^;]+;'));assert.ok(found,name);return found[0];
}).join('\n');
const javaHome=process.env.JAVA_HOME||'E:/Java/jdk-21.0.12.1+1';
const temp=mkdtempSync(path.join(tmpdir(),'coui-frozen-battery-read-'));
function run(name,args) {const r=spawnSync(path.join(javaHome,'bin',name+(process.platform==='win32'?'.exe':'')),args,{cwd:root,encoding:'utf8',timeout:60000,maxBuffer:4*1024*1024});if(r.error)throw r.error;assert.equal(r.status,0,r.stdout+r.stderr);if(r.stdout)process.stdout.write(r.stdout);}
try {
 const file=path.join(temp,'FrozenBatteryReadProbe.java');
 writeFileSync(file,'import java.io.*;import java.nio.*;import java.nio.file.*;import java.util.*;import java.util.zip.*;import java.security.*;\npublic class FrozenBatteryReadProbe {\n'+constants+'\n'+signatures.map(fragment).join('\n')+String.raw`
 private static final Object LOCK=new Object(),IO_LOCK=new Object();
 private static final Map<String,String> READ_STATUS=new LinkedHashMap<>();
 private static long generation;private static String pendingVin="";private static int pendingCount;
 private static final ByteArrayOutputStream pending=new ByteArrayOutputStream();
 private static final List<PendingBlock> stalledBlocks=new ArrayList<>();
 private static class PendingBlock {String vin;byte[] plain;}
 private static class Context {final File live;Context(File f){live=f;}Context getApplicationContext(){return this;}}
 private static class CouiAccountRetention {static File[] files=new File[0];static File[] frozenFiles(Context c,String key,String category){return files;}}
 private static class Log {static void w(String tag,String message,Throwable error){}}
 private static class BatteryReading {
  static boolean complete(int soc,double v,double a){return soc>=0&&soc<=100&&Double.isFinite(v)&&Double.isFinite(a);}
  static double powerWatt(double v,double a,double declared){return Double.isFinite(declared)?declared:v*a;}
 }
 private static long generation(){return generation;}
 private static void retryStalled(Context c){}
 private static boolean awaitWrites(long millis){return true;}
 private static File fileFor(Context c,String key){return c.live;}
 private static boolean authFailure;
 private static byte[] decrypt(byte[] bytes,byte[] iv)throws Exception {
  if(authFailure)throw new javax.crypto.AEADBadTagException("SYNTHETIC_AUTH_FAILURE");
  throw new GeneralSecurityException("SYNTHETIC_KEY_UNAVAILABLE");
 }
 private static void verify(boolean condition,String label){if(!condition)throw new AssertionError(label);}
 private static File plain(File root,String name,long time,boolean truncated)throws Exception {
  File file=new File(root,name);ByteArrayOutputStream raw=new ByteArrayOutputStream();
  try(DataOutputStream row=new DataOutputStream(raw)){row.writeLong(time);row.writeByte(50);row.writeShort(720);row.writeShort(10);row.writeShort(72);row.writeByte(25);row.writeByte(1);row.writeByte(0);row.writeInt(1000);row.writeShort(1);}
  ByteArrayOutputStream compressed=new ByteArrayOutputStream();try(DeflaterOutputStream zip=new DeflaterOutputStream(compressed)){zip.write(raw.toByteArray());}
  try(DataOutputStream out=new DataOutputStream(new FileOutputStream(file))){out.writeInt(MAGIC);out.writeInt(VERSION);out.writeInt(REC_SIZE);out.writeInt(compressed.size());out.writeInt(0);out.write(compressed.toByteArray());if(truncated){out.writeByte(0);out.writeByte(0);out.writeByte(0);}}
  return file;
 }
 private static File encrypted(File root)throws Exception {
  File file=new File(root,"SYNTHETIC_ENCRYPTED.bin");try(DataOutputStream out=new DataOutputStream(new FileOutputStream(file))){out.writeInt(MAGIC);out.writeInt(3);out.writeInt(REC_SIZE);out.writeInt(4);out.writeInt(12);out.write(new byte[12+4+16]);}return file;
 }
 public static void main(String[] args)throws Exception {
  File root=new File(args[0]);root.mkdirs();String key="SYNTHETIC_SCOPE";
  Context context=new Context(plain(root,"SYNTHETIC_LIVE.bin",2000,false));
  File good=plain(root,"SYNTHETIC_FROZEN.bin",1000,false),broken=plain(root,"SYNTHETIC_TRUNCATED.bin",500,true);
  CouiAccountRetention.files=new File[]{good};List<Rec> records=samplesFor(context,key);
  verify(records.size()==2&&records.get(0).t==1000&&records.get(1).t==2000&&!READ_STATUS.containsKey(key),"healthy retained samples not merged");
  System.out.println("PASS actual samplesFor merges and sorts valid frozen binary records");
  byte[] before=Files.readAllBytes(broken.toPath());CouiAccountRetention.files=new File[]{broken};records=samplesFor(context,key);
  verify(records.size()==2&&records.get(0).t==500&&"unreadable".equals(READ_STATUS.get(key)),"truncated archive lost prefix or hid degradation");
  verify(Arrays.equals(before,Files.readAllBytes(broken.toPath())),"read mutated frozen bytes");
  System.out.println("PASS truncated frozen binary salvages valid prefix and visibly reports unreadable");
  File invalid=new File(root,"SYNTHETIC_INVALID.bin");Files.write(invalid.toPath(),new byte[]{0,0,0,0,0,0,0,4});
  CouiAccountRetention.files=new File[]{invalid};records=samplesFor(context,key);
  verify(records.size()==1&&records.get(0).t==2000&&"unreadable".equals(READ_STATUS.get(key)),"invalid archive disguised as healthy empty history");
  System.out.println("PASS invalid archive preserves live samples and visible failure");
  CouiAccountRetention.files=new File[]{encrypted(root)};records=samplesFor(context,key);
  verify(records.size()==1&&"legacy_key_unavailable".equals(READ_STATUS.get(key)),"missing legacy key was not reported");
  System.out.println("PASS actual legacy binary reader reports unavailable key without losing live records");
  authFailure=true;records=samplesFor(context,key);authFailure=false;
  verify(records.size()==1&&"unreadable".equals(READ_STATUS.get(key)),"authentication failure mislabeled as unavailable key");
  System.out.println("PASS legacy authentication failure stays unreadable rather than claiming a changed key");
  Context damagedLive=new Context(broken);CouiAccountRetention.files=new File[]{good};records=samplesFor(damagedLive,key);
  verify(records.size()==2&&"unreadable".equals(READ_STATUS.get(key)),"healthy archive cleared existing live degradation");
  System.out.println("PASS healthy frozen records do not clear existing live-file degradation");
  CouiAccountRetention.files=new File[]{broken,good};records=samplesFor(context,key);
  verify(records.size()==3&&"unreadable".equals(READ_STATUS.get(key)),"later healthy archive cleared earlier failure");
  System.out.println("PASS later healthy frozen file cannot mask an earlier archive read failure");
  CouiAccountRetention.files=new File[]{good};samplesFor(context,key);
  verify(!READ_STATUS.containsKey(key),"healthy subsequent read retained stale degradation");
  System.out.println("PASS a fully healthy subsequent read clears stale degradation");
  System.out.println("Frozen battery production read regression: 8 synthetic offline scenarios passed");
 }
}
`);
 run('javac',['-encoding','UTF-8','-d',temp,file]);run('java',['-cp',temp,'FrozenBatteryReadProbe',path.join(temp,'synthetic')]);
} finally {rmSync(temp,{recursive:true,force:true});}
