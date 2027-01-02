package io.github.lswlc33.zeehowebnext;
import android.os.Handler;import java.lang.reflect.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.function.*;
public final class PollingTest {
 static int checks;static void check(boolean b,String why){checks++;if(!b)throw new AssertionError(why);}
 static Object get(Class<?> k,Object o,String n)throws Exception{Field f=k.getDeclaredField(n);f.setAccessible(true);return f.get(o);}
 static void set(Class<?> k,Object o,String n,Object v)throws Exception{Field f=k.getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
 static void waitFor(BooleanSupplier condition,String why)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!condition.getAsBoolean()){if(System.nanoTime()>until)throw new AssertionError(why);Thread.yield();}}
 static int commits(String id){AtomicInteger n=StatusFeed.commits.get(id);return n==null?0:n.get();}
 static void settle(MonitorService s)throws Exception{for(int i=0;i<3;i++){Handler.drain();ExecutorService io=(ExecutorService)get(MonitorService.class,s,"io");if(io!=null&&!io.isShutdown())io.submit(()->{}).get(3,TimeUnit.SECONDS);}}
 static void coldVehicle(android.content.Context c)throws Exception{
  var t=new MonitorIdentity.VehicleTicket();t.vin="sample-car";t.vehicleKey="sample-key";t.accountTicket=MonitorIdentity.B;
  long now=System.currentTimeMillis();
  NativeStore.scopeSp(c,t.vehicleKey).edit().putLong("rideFetchedAt",now).putLong("rideMonthFetchedAt",now).putLong("tireFetchedAt",now).apply();
  Method fetch=MonitorPolling.class.getDeclaredMethod("vehicle",android.content.Context.class,MonitorIdentity.VehicleTicket.class,BooleanSupplier.class,AppLog.Scope.class,boolean.class);
  fetch.setAccessible(true);
  fetch.invoke(null,c,t,(BooleanSupplier)()->true,new AppLog.Scope(),false);
  check(ApiClient.rides==1&&ApiClient.months==1&&ApiClient.tires==1,"empty snapshot refills even with previous cooldowns");
  fetch.invoke(null,c,t,(BooleanSupplier)()->true,new AppLog.Scope(),false);
  check(ApiClient.rides==1&&ApiClient.months==1&&ApiClient.tires==1,"restored vehicle respects cooldowns");
 }
 public static void main(String[] args)throws Exception{
  MonitorService service=new MonitorService();AtomicLong time=new AtomicLong(1000000);AtomicBoolean jobActive=new AtomicBoolean(true);
  coldVehicle(service);
  set(MonitorPolling.class,null,"clockSource",(LongSupplier)time::get);
  Thread job=new Thread(()->MonitorPolling.run(service,false,jobActive::get,"monitor-job"),"synthetic-job");job.start();
  try {
   check(ApiClient.entered.await(3,TimeUnit.SECONDS),"Job starts slow A");waitFor(()->commits("B")==1&&MonitorPolling.snapshot().running==1,"initial B commits and rearms due time");
   set(MonitorService.class,null,"activeService",service);set(MonitorService.class,null,"running",true);set(MonitorService.class,service,"cancelled",false);set(MonitorService.class,service,"pollGeneration",1L);
   Method read=MonitorService.class.getDeclaredMethod("readAndStart",long.class);read.setAccessible(true);read.invoke(service,1L);settle(service);
   Object subscriber=get(MonitorService.class,service,"pollSubscription");
   jobActive.set(false);job.interrupt();job.join(3000);check(!job.isAlive(),"stopped Job wait ends");
   check(ApiClient.requests.get("A").get()==1,"Service joins the same A request");
   for(int i=1;i<=2;i++){
    time.addAndGet(60000);Handler.advance(60000);settle(service);final int expected=i+1;waitFor(()->commits("B")>=expected&&MonitorPolling.snapshot().running==1,"B replenishes while A blocked at "+i+" minutes");
    check(commits("B")==expected,"one B cycle per minute");check(ApiClient.release.getCount()==1,"slow A still held");
    check(get(MonitorService.class,service,"pollSubscription")==subscriber,"same Service generation uses the same subscriber across ticks");
   }
   check(ApiClient.maximum.get()==2,"global concurrency reaches but never exceeds two");check(ApiClient.ownerMax.values().stream().allMatch(n->n.get()==1),"same owner never overlaps");
   ApiClient.release.countDown();waitFor(()->commits("A")==1,"Service consumer retains A result after Job stop");
   check(ApiClient.requests.get("A").get()==1,"A was merged through both ticks");
   System.out.println("PASS real MonitorService + MonitorPolling + MonitorQueue: "+checks+" checks; Job stop preserves Service consumer; B repeats at 60/120s while A blocked; global2/account1");
  }finally{ApiClient.release.countDown();jobActive.set(false);job.interrupt();job.join(3000);service.onDestroy();Handler.clear();}
 }
}
