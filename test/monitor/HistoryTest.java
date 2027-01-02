package io.github.lswlc33.zeehowebnext;
import android.content.Context;import java.io.*;import java.nio.file.*;import java.lang.reflect.*;import java.util.*;import java.util.concurrent.*;import org.json.*;
public class HistoryTest {
 static int checks;static void check(boolean b,String m){checks++;if(!b)throw new AssertionError(m);}
 static Object field(Class<?> c,String n)throws Exception{Field f=c.getDeclaredField(n);f.setAccessible(true);return f.get(null);}
 static Object call(Class<?> c,String n,Class<?>[] types,Object... args)throws Exception{Method m=c.getDeclaredMethod(n,types);m.setAccessible(true);return m.invoke(null,args);}
 static ExecutorService writer(Class<?> c,String n)throws Exception{return (ExecutorService)field(c,n);}
 static CountDownLatch block(ExecutorService e)throws Exception{CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);e.submit(()->{entered.countDown();try{release.await();}catch(InterruptedException x){Thread.currentThread().interrupt();}});check(entered.await(5,TimeUnit.SECONDS),"writer latch entered");return release;}
 static void drain(ExecutorService e)throws Exception{e.submit(()->{}).get(10,TimeUnit.SECONDS);}
 static JSONObject packet(long t,int soc){return new JSONObject().put("batteryAt",t).put("vehicleAt",t).put("sample",new JSONObject().put("batteryAt",t).put("vehicleAt",t).put("soc",soc).put("voltage",72).put("current",-1).put("power",-72).put("charging",0));}
 static void battery(Context c,MonitorIdentity.VehicleTicket t,long at,int soc){BatteryHistory.record(c,t,new NativeStore.Status(),packet(at,soc),new AppLog.Scope());}
 static List<BatteryHistory.Rec> rows(Context c,MonitorIdentity.VehicleTicket t)throws Exception{File f=(File)call(BatteryHistory.class,"fileFor",new Class[]{Context.class,String.class},c,t.vehicleKey);return (List<BatteryHistory.Rec>)call(BatteryHistory.class,"readAll",new Class[]{File.class,boolean.class},f,true);}
 static File ledgerFile(Context c,MonitorIdentity.VehicleTicket t)throws Exception{return (File)call(ChargeLog.class,"historyFile",new Class[]{Context.class,NativeStore.Session.class},c,t.session);}
 static JSONObject ledger(Context c,MonitorIdentity.VehicleTicket t)throws Exception{return new JSONObject(Files.readString(ledgerFile(c,t).toPath()));}
 static long after(long time){long next;while((next=System.currentTimeMillis())<=time)Thread.yield();return next;}
 static JSONObject chargePacket(long sampleAt,long batteryRequest,long homeRequest,String source,int state){
  return packet(sampleAt,40).put("soc",40).put("charging",state)
   .put("vehicleRequestAt",homeRequest).put("batteryRequestAt",batteryRequest)
   .put("sample",packet(sampleAt,40).optJSONObject("sample").put("charging",state)
    .put("chargeCode",Integer.toString(state)).put("chargeSource",source));
 }
 static void chargeClears(Context c,ExecutorService writer)throws Exception{
  var a=new MonitorIdentity.VehicleTicket("synthetic-charge-A","same-vin");
  var b=new MonitorIdentity.VehicleTicket("synthetic-charge-B","same-vin");
  NativeStore.selected=a.session;
  long start=after(0),before=start-1;
  StatusFeed.apply(c,chargePacket(start,before,before,"battery",1),a,new AppLog.Scope());
  StatusFeed.apply(c,chargePacket(start,before,before,"battery",1),b,new AppLog.Scope());
  drain(writer);
  check(ledger(c,a).optInt("state",-1)==1&&ledger(c,b).optInt("state",-1)==1,"real feed opens both charge ledgers");
  check(new JSONObject(ChargeLog.clearHistory(c,a.session)).optBoolean("ok",false),"scoped ledger clear succeeds");
  long clearAt=HistoryClear.chargeWatermark(c,a.vehicleKey),late=after(clearAt+1);
  check(!ChargeLog.recordHistory(c,a,null,-1,1,late,before,new AppLog.Scope()),"late charge request rejected at admission despite a fresh response timestamp");
  a.scoped=new NativeStore.Status();
  StatusFeed.apply(c,chargePacket(late,before,late-1,"battery",1),a,new AppLog.Scope());
  drain(writer);
  check(a.scoped.batteryAt==late&&a.scoped.chargeKnown,"late battery passes status merge independently of ledger");
  check(ledger(c,a).optJSONObject("current")==null&&ledger(c,b).optInt("state",-1)==1,"battery source uses battery request; target clears without clearing the other owner");
  ((Map<?,?>)field(HistoryClear.class,"chargeRoots")).clear();
  long homeLate=after(late+1);
  NativeStore.shown=new NativeStore.Status();
  StatusFeed.apply(c,chargePacket(homeLate,homeLate-1,before,"vehicle",1),a.session,true,false);
  drain(writer);
  check(NativeStore.shown.batteryAt==homeLate&&NativeStore.shown.chargeKnown,"UI fallback passes status merge with both domains");
  check(ledger(c,a).optJSONObject("current")==null,"UI vehicle fallback preserves real home request after reload");
  long fresh=after(homeLate+1);
  StatusFeed.apply(c,chargePacket(fresh,fresh-1,fresh-1,"battery",1),a,new AppLog.Scope());
  drain(writer);
  check(ledger(c,a).optJSONObject("current")!=null,"fresh source request can reopen the scoped ledger");
  ChargeLog.clearHistoryStored(c);
  long global=HistoryClear.chargeWatermark(c,"*"),globalLate=after(global+1);
  ((Map<?,?>)field(HistoryClear.class,"chargeRoots")).clear();
  var unseen=new MonitorIdentity.VehicleTicket("synthetic-unseen","same-vin");
  StatusFeed.apply(c,chargePacket(globalLate,globalLate-1,before,"vehicle",1),unseen,new AppLog.Scope());
  b.scoped=new NativeStore.Status();
  StatusFeed.apply(c,chargePacket(globalLate,before,globalLate-1,"battery",1),b,new AppLog.Scope());
  drain(writer);
  check(unseen.scoped.chargeKnown&&b.scoped.chargeKnown,"full-clear responses are accepted by status before ledger gate");
  check(ledger(c,b).optJSONObject("current")==null&&!ledgerFile(c,unseen).exists(),"full clear reload rejects old requests for known and previously empty scopes");
  long finalAt=after(globalLate+1);
  StatusFeed.apply(c,chargePacket(finalAt,finalAt-1,finalAt-1,"vehicle",1),unseen,new AppLog.Scope());
  drain(writer);
  check(ledger(c,unseen).optJSONObject("current")!=null,"new home-source request records after global clear");
 }
 static void project(Context c,String label,Runnable revoke)throws Exception{
  MonitorIdentity.background(true);
  var ticket=new MonitorIdentity.VehicleTicket("synthetic-projection","vehicle");
  NativeStore.selected=ticket.session;NativeStore.shown=new NativeStore.Status();NativeStore.writes=0;
  NativeStore.shown.noRead=7;NativeStore.shown.msgTitle="synthetic-unread";
  CountDownLatch reached=new CountDownLatch(1),release=new CountDownLatch(1);
  CouiBatteryTelemetryStore.duringRecord=()->{
   reached.countDown();
   try{if(!release.await(4,TimeUnit.SECONDS))throw new AssertionError("projection release timeout");}
   catch(InterruptedException e){throw new AssertionError(e);}
  };
  var run=CompletableFuture.runAsync(()->StatusFeed.apply(c,new JSONObject().put("vehicleAt",System.currentTimeMillis())
    .put("batteryAt",0).put("soc",62),ticket,new AppLog.Scope()));
  try{
   check(reached.await(4,TimeUnit.SECONDS),label+": reaches after scoped save");
   check(ticket.scoped.soc==62&&NativeStore.writes==0,label+": scoped-only write before release");
   revoke.run();release.countDown();run.get(4,TimeUnit.SECONDS);
   check(NativeStore.writes==0,label+": background sample never persists display projection");
   check(NativeStore.shown.soc==-1&&NativeStore.shown.noRead==7
    &&NativeStore.shown.msgTitle.equals("synthetic-unread"),label+": source sample leaves page and account fields untouched");
  }finally{release.countDown();CouiBatteryTelemetryStore.duringRecord=null;}
 }
 static void projection(Context c)throws Exception{
  project(c,"background off",()->MonitorIdentity.background(false));
  project(c,"background off/on",()->{MonitorIdentity.background(false);MonitorIdentity.background(true);});
  project(c,"UI ABA",()->{var old=NativeStore.selected;synchronized(NativeStore.LOCK){
   NativeStore.selected=new NativeStore.Session("synthetic-away","other-uid","other-vin");
   NativeStore.selected=new NativeStore.Session(old.accountId,old.uid,old.vin);
  }});
  project(c,"canonical and UI still current",()->{});
 }
 public static void main(String[] a)throws Exception{
 Context c=new Context(a[0]);HistoryClear.prepareCharge(c);ExecutorService bw=writer(BatteryHistory.class,"WRITER"),cw=writer(ChargeLog.class,"HISTORY_WRITER");long at=System.currentTimeMillis()-600000;
 MonitorIdentity.VehicleTicket first=new MonitorIdentity.VehicleTicket("synthetic-A","same-vin"),other=new MonitorIdentity.VehicleTicket("synthetic-B","same-vin");
 CountDownLatch hold=block(bw);battery(c,first,at,40);battery(c,other,at,80);battery(c,first,at+60000,41);battery(c,other,at+60000,81);battery(c,first,at+60000,41);first.lease=false;other.lease=false;hold.countDown();drain(bw);
 List<BatteryHistory.Rec> ar=rows(c,first),br=rows(c,other);check(ar.size()==2&&ar.get(0).soc==40&&ar.get(1).soc==41,"A FIFO accepted samples survive expiry in order and duplicate skipped");check(br.size()==2&&br.get(0).soc==80&&br.get(1).soc==81,"same VIN B owner has independent watermarks and binary file");
 battery(c,first,at+120000,42);drain(bw);check(rows(c,first).size()==2,"expired ticket cannot admit a new sample");
 MonitorIdentity.VehicleTicket removed=new MonitorIdentity.VehicleTicket("synthetic-removed","vin");hold=block(bw);battery(c,removed,at,20);removed.member=false;hold.countDown();drain(bw);check(rows(c,removed).isEmpty(),"destructive membership removal rejects queued publish");
 // Charge FIFO must retain each frozen owner when UI is elsewhere and its lease expires.
 // Recorded samples are ten minutes old. No live charge timer accompanies the historical packets.
 first.lease=true;other.lease=true;hold=block(cw);
 check(ChargeLog.recordHistory(c,first,packet(at,40),-1,1,at,at,new AppLog.Scope()),"background charge A accepted off selected UI");
 check(ChargeLog.recordHistory(c,other,packet(at,80),-1,1,at,at,new AppLog.Scope()),"background charge B accepted");
 check(ChargeLog.recordHistory(c,first,packet(at+60000,41),0,0,at+60000,at+60000,new AppLog.Scope()),"A end accepted");
 check(ChargeLog.recordHistory(c,other,packet(at+120000,81),0,0,at+120000,at+120000,new AppLog.Scope()),"B end accepted");
 first.lease=false;other.lease=false;hold.countDown();drain(cw);
 check(ledger(c,first).getJSONArray("segments").length()==1&&ledger(c,first).getString("ownerId").equals("synthetic-A"),"charge A frozen FIFO settles after lease expiry");
 check(ledger(c,other).getJSONArray("segments").getJSONObject(0).optLong("to",0)==at+120000,"charge B independent owner and end timestamp");
 // More than twelve verified vehicles must all retain both earlier closed and active segments.
 List<MonitorIdentity.VehicleTicket> many=new ArrayList<>();
 for(int i=0;i<18;i++){MonitorIdentity.VehicleTicket t=new MonitorIdentity.VehicleTicket("synthetic-many","vin-"+i);many.add(t);check(ChargeLog.recordHistory(c,t,packet(at,30),0,1,at,at,new AppLog.Scope()),"scope accepted "+i);}
 drain(cw);for(var t:many)check(ledgerFile(c,t).isFile()&&ledger(c,t).optInt("state",-1)==1,"all >12 scope files and active current retained");
 // Clear installs the production generation barrier; a queued pre-clear battery cannot return.
 MonitorIdentity.VehicleTicket clear=new MonitorIdentity.VehicleTicket("synthetic-clear","vin");hold=block(bw);battery(c,clear,at,25);
 long beforeGeneration=(Long)field(BatteryHistory.class,"generation");
 CompletableFuture<Void> clearing=CompletableFuture.runAsync(()->{try{BatteryHistory.clearStored(c);}catch(Exception x){throw new CompletionException(x);}});
 long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);boolean isolated=false;
 while(System.nanoTime()<deadline){synchronized(field(BatteryHistory.class,"LOCK")){isolated=(Long)field(BatteryHistory.class,"generation")>beforeGeneration;}if(isolated)break;Thread.yield();}
 check(isolated,"clear generation barrier installed before writer release");hold.countDown();clearing.get(5,TimeUnit.SECONDS);drain(bw);check(rows(c,clear).isEmpty(),"clear generation prevents queued pre-clear resurrection");
 // A response from a request sent before clear must fail even if its sample clock is newer.
 long fresh=System.currentTimeMillis();while(HistoryClear.capture(c,clear.vehicleKey,fresh,fresh)==null)fresh=System.currentTimeMillis();
 JSONObject late=packet(fresh,26).put("batteryRequestAt",at);
 BatteryHistory.record(c,clear,new NativeStore.Status(),late,new AppLog.Scope());drain(bw);check(rows(c,clear).isEmpty(),"late pre-clear request cannot resurrect newer sample");
 battery(c,clear,fresh,27);drain(bw);check(rows(c,clear).size()==1,"post-clear fresh request can record normally");
 // Reload the actual persisted tombstone to model process reconstruction.
 ((Map<?,?>)field(HistoryClear.class,"roots")).clear();
 BatteryHistory.record(c,clear,new NativeStore.Status(),packet(fresh+1,28).put("batteryRequestAt",at),new AppLog.Scope());drain(bw);check(rows(c,clear).size()==1,"restart still rejects pre-clear request clock");
 MonitorIdentity.VehicleTicket scoped=new MonitorIdentity.VehicleTicket("synthetic-scope","vin"),kept=new MonitorIdentity.VehicleTicket("synthetic-kept","vin");
 fresh=System.currentTimeMillis();while(HistoryClear.capture(c,scoped.vehicleKey,fresh,fresh)==null)fresh=System.currentTimeMillis();
 battery(c,scoped,fresh,30);battery(c,kept,fresh,60);drain(bw);
 HistoryClear.Mark admitted=HistoryClear.capture(c,scoped.vehicleKey,fresh,fresh);
 File staged=new File(c.getFilesDir(),"synthetic-staged"),target=new File(c.getFilesDir(),"synthetic-target");Files.writeString(staged.toPath(),"old accepted sample");
 BatteryHistory.clearScope(c,scoped);check(rows(c,scoped).isEmpty()&&rows(c,kept).size()==1,"scope clear preserves other owner same VIN");
 check(!MonitorFiles.publish(c,scoped,admitted,staged,target)&&!target.exists(),"final atomic rename rejects accepted block after scoped clear");
 long next=System.currentTimeMillis();while(HistoryClear.capture(c,scoped.vehicleKey,next,next)==null)next=System.currentTimeMillis();
 battery(c,scoped,next,31);drain(bw);check(rows(c,scoped).size()==1,"scope clear permits new request and resets watermark");
 BatteryHistory.clearScope(c,scoped);check(BatteryHistory.recentLocked(scoped.vehicleKey).isEmpty()&&rows(c,kept).size()==1,"scoped clear removes recent cache and preserves other scope");
 // Hold the actual admission lock after request capture, clear that scope, then release.
 MonitorIdentity.VehicleTicket racing=new MonitorIdentity.VehicleTicket("synthetic-race","vin");
 long raceAt=System.currentTimeMillis();while(HistoryClear.capture(c,racing.vehicleKey,raceAt,raceAt)==null)raceAt=System.currentTimeMillis();
 final long capturedAt=raceAt;Thread lateAdmission=new Thread(()->battery(c,racing,capturedAt,45));
 synchronized(field(BatteryHistory.class,"LOCK")){
  lateAdmission.start();long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
  while(lateAdmission.getState()!=Thread.State.BLOCKED&&System.nanoTime()<limit)Thread.yield();
  check(lateAdmission.getState()==Thread.State.BLOCKED,"admission captured before waiting on real history lock");
  BatteryHistory.clearScope(c,racing);
 }
 lateAdmission.join(2000);check(!lateAdmission.isAlive(),"late admission completes");drain(bw);
 check(BatteryHistory.recentLocked(racing.vehicleKey).isEmpty()&&rows(c,racing).isEmpty(),"clear racing admission cannot resurrect memory recent or file");
 chargeClears(c,cw);projection(c);
 System.out.println("PASS full production BatteryHistory/ChargeLog/MonitorFiles/StatusFeed: "+checks+" assertions; owner FIFO, 18 scopes, durable clear, source clocks and no display writeback; synthetic Android/identity boundaries");
 }
}
