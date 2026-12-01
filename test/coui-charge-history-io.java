package io.github.lswlc33.zeehowebnext;
import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

// Synthetic identity/Android boundaries; complete production ledger and binary IO.
class ChargeHistoryTest extends HistoryTest {
 static JSONObject read(File file)throws Exception {
  return (JSONObject)call(ChargeLog.class,"readLedger",new Class[]{File.class},file);
 }
 static void write(File file,JSONObject value)throws Exception {
  check((Boolean)call(ChargeLog.class,"writeLedger",new Class[]{File.class,JSONObject.class},file,value),"production atomic ledger write");
 }
 static JSONObject snapshot(Context c,MonitorIdentity.VehicleTicket ticket)throws Exception {
  NativeStore.selected=ticket.session;
  JSONObject result=new JSONObject(ChargeLog.historySnapshot(c,ticket.session));
  check(result.optBoolean("ok",false),"production scoped history snapshot succeeds");
  return result;
 }
 static JSONObject merged(JSONObject packet,NativeStore.Status old)throws Exception {
  Object result=call(StatusFeed.class,"merge",new Class[]{JSONObject.class,NativeStore.Status.class,boolean.class,boolean.class},packet,old,true,false);
  Field json=result.getClass().getDeclaredField("json");json.setAccessible(true);return (JSONObject)json.get(result);
 }
 public static void main(String[] args)throws Exception {
  Context c=new Context(args[0]);HistoryClear.prepareCharge(c);
  long now=System.currentTimeMillis(),minute=60_000L,day=24*60*minute;
  ExecutorService cw=writer(ChargeLog.class,"HISTORY_WRITER"),bw=writer(BatteryHistory.class,"WRITER");
  var ticket=new MonitorIdentity.VehicleTicket("synthetic-reload","synthetic-vin");
  NativeStore.selected=ticket.session;
  File file=ledgerFile(c,ticket);
  JSONObject root=(JSONObject)call(ChargeLog.class,"emptyHistory",new Class[]{Context.class,NativeStore.Session.class},c,ticket.session);
  JSONArray segments=new JSONArray();
  for(int i=0;i<101;i++)segments.put(new JSONObject().put("id","synthetic-session-"+i).put("from",now-day+i*2*minute).put("to",now-day+(i*2+1)*minute));
  root.put("segments",segments).put("at",now-day+202*minute).put("state",0);
  write(file,root);
  check(read(file).getJSONArray("segments").length()==101,"101 scoped segments survive production reload");
  check(snapshot(c,ticket).getJSONArray("sessions").length()==101,"hydration preserves every record beyond UI's former 100 limit");
  check(ChargeLog.recordHistory(c,ticket,null,-1,1,now-20*minute,now-20*minute,new AppLog.Scope()),"new start admitted");drain(cw);
  check(ledger(c,ticket).getJSONArray("segments").length()==101,"opening next session does not drop old records");
  check(ChargeLog.recordHistory(c,ticket,null,-1,0,now-10*minute,now-10*minute,new AppLog.Scope()),"new stop admitted");drain(cw);
  JSONObject after=read(file);
  check(after.getJSONArray("segments").length()==102&&after.optJSONObject("current")==null,"close/writeback retains 101 old plus new finished record");
  check(ChargeLog.recordHistory(c,ticket,null,-1,0,now-10*minute,now-10*minute,new AppLog.Scope()),"duplicate stop accepted idempotently");drain(cw);
  check(read(file).getJSONArray("segments").length()==102,"duplicate response cannot manufacture or remove a segment");
  check(snapshot(c,ticket).getJSONArray("sessions").length()==102,"reloaded snapshot retains older sessions after a complete new cycle");
  JSONObject frozen=new JSONObject(root.toString()),live=new JSONObject(root.toString());
  JSONObject dedup=(JSONObject)call(ChargeLog.class,"mergeFrozenHistory",new Class[]{JSONObject.class,JSONObject.class},live,frozen);
  check(dedup.getJSONArray("segments").length()==101,"live and retained copies deduplicate by stable session id");
  JSONObject dedupTwice=(JSONObject)call(ChargeLog.class,"mergeFrozenHistory",new Class[]{JSONObject.class,JSONObject.class},dedup,frozen);
  check(dedupTwice.getJSONArray("segments").length()==101,"repeated retained hydration is idempotent");
  // Existing 31-day policy is tested, deliberately unchanged by this repair.
  JSONObject retention=new JSONObject(root.toString());
  retention.getJSONArray("segments").put(new JSONObject().put("id","synthetic-expired").put("from",now-33*day).put("to",now-32*day));
  File retentionFile=new File(c.getFilesDir(),"synthetic-retention.json");write(retentionFile,retention);
  check(read(retentionFile).getJSONArray("segments").length()==101,"31-day policy prunes expired boundary only");
  check(new JSONObject(Files.readString(retentionFile.toPath())).getJSONArray("segments").length()==102,"read-time retention does not rewrite source file");
  var legacyTicket=new MonitorIdentity.VehicleTicket("synthetic-v2","synthetic-vin");
  JSONObject legacy=(JSONObject)call(ChargeLog.class,"emptyHistory",new Class[]{Context.class,NativeStore.Session.class},c,legacyTicket.session);
  JSONArray pts=new JSONArray();for(int i=0;i<3;i++)pts.put(new JSONObject().put("t",now-(10-i*5)*minute).put("soc",60+i*5).put("v",72).put("a",6).put("w",432));
  legacy.put("version",2).put("sessions",new JSONArray().put(new JSONObject().put("id","synthetic-v2-session").put("pts",pts))).put("state",1).put("current",new JSONObject().put("id","synthetic-v2-current").put("pts",pts));
  File legacyFile=ledgerFile(c,legacyTicket);write(legacyFile,legacy);
  JSONObject migrated=read(legacyFile);
  check(migrated.optInt("version")==3&&migrated.optInt("state")==-1,"v2 migration writes v3 and resets old charging state");
  check(migrated.getJSONArray("legacy").length()==2&&migrated.optJSONObject("current")==null,"migration preserves closed and prior open curves as history");
  check(read(legacyFile).getJSONArray("legacy").length()==2,"migration writeback/reload does not duplicate or lose old curves");
  var corruptTicket=new MonitorIdentity.VehicleTicket("synthetic-corrupt","synthetic-vin");
  File corruptFile=ledgerFile(c,corruptTicket);corruptFile.getParentFile().mkdirs();
  byte[] broken="{synthetic truncated history".getBytes(java.nio.charset.StandardCharsets.UTF_8);Files.write(corruptFile.toPath(),broken);
  NativeStore.selected=corruptTicket.session;
  JSONObject failed=new JSONObject(ChargeLog.historySnapshot(c,corruptTicket.session));
  check(!failed.optBoolean("ok",true)&&failed.optString("error").equals("history_unreadable"),"corrupt ledger is an explicit failure, never an empty success");
  check(ChargeLog.recordHistory(c,corruptTicket,null,-1,1,now-5*minute,now-5*minute,new AppLog.Scope()),"writer admission precedes IO validation");drain(cw);
  check(Arrays.equals(broken,Files.readAllBytes(corruptFile.toPath())),"failed read/writeback leaves corrupt source bytes intact");
  var batteryTicket=new MonitorIdentity.VehicleTicket("synthetic-elapsed","synthetic-vin");NativeStore.selected=batteryTicket.session;
  NativeStore.Status stale=new NativeStore.Status();stale.chargedMin=120;
  BatteryHistory.record(c,batteryTicket,stale,packet(now-minute,60),new AppLog.Scope());drain(bw);
  check(rows(c,batteryTicket).size()==1&&rows(c,batteryTicket).get(0).chargedMin==-1,"real binary record/reload never inherits cached elapsed minutes");
  NativeStore.Status old=new NativeStore.Status();old.updatedAt=now-4*minute;old.batteryAt=now-3*minute;
  JSONObject delayed=new JSONObject().put("vehicleAt",now-minute).put("batteryAt",now-3*minute).put("fullMin",30).put("fullMinAt",now-3*minute).put("fullMinSource","battery");
  check(!merged(delayed,old).has("fullMin"),"new home clock cannot renew a rejected old battery countdown");
  JSONObject accepted=new JSONObject(delayed.toString()).put("fullMinSource","vehicle").put("fullMinAt",now-minute);
  check(merged(accepted,old).optLong("fullMinAt")==now-minute,"new vehicle source retains its exact accepted countdown clock");
  JSONObject rejectedHome=new JSONObject().put("vehicleAt",old.updatedAt).put("batteryAt",now-minute).put("chargedMin",120);
  check(!merged(rejectedHome,old).has("chargedMin"),"fresh battery cannot launder rejected home elapsed duration");
  System.out.println("PASS production charge history IO: "+checks+" assertions; 101→102 reload/writeback, segmentation, dedup, v2 migration, unchanged 31-day retention, corrupt-source preservation and source-domain clocks; synthetic files only");
 }
}
