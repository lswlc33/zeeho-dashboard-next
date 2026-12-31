package io.github.lswlc33.zeehowebnext;
import java.lang.reflect.*;import java.util.*;import java.util.concurrent.*;import java.util.concurrent.atomic.*;import java.util.function.BooleanSupplier;
public class QueueTest {
 static void ok(boolean b){if(!b)throw new AssertionError();}
 static class Workers implements Executor { List<Runnable> tasks=new ArrayList<>();public void execute(Runnable r){tasks.add(r);}void done(){tasks.remove(0).run();} }
 static MonitorQueue.Task task(String key,String account,String version,List<String> order,boolean success,boolean auth){return new MonitorQueue.Task(key,account,version,()->{order.add(key);return new MonitorQueue.Result(success,auth,60000);});}
 static void await(CountDownLatch latch) {
  try {ok(latch.await(3,TimeUnit.SECONDS));}
  catch (InterruptedException e) {Thread.currentThread().interrupt();throw new AssertionError(e);}
 }
 static MonitorQueue.Result normal(){return new MonitorQueue.Result(true,false,60000);}
 static Object field(Object target,String name)throws ReflectiveOperationException{
  Field f=target.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(target);
 }
 public static void scanJoin() throws Exception {
  ExecutorService worker=Executors.newSingleThreadExecutor();
  MonitorQueue queue=new MonitorQueue(worker,()->1000);
  CountDownLatch scanning=new CountDownLatch(1),release=new CountDownLatch(1);
  AtomicInteger ran=new AtomicInteger();
  try {
   var old=new MonitorQueue.Task("shared","A","v1",()->{ok(!Thread.holdsLock(queue));scanning.countDown();await(release);return false;},live->{ran.incrementAndGet();ok(live.getAsBoolean());return normal();});
   var first=queue.submit(List.of(old),false).get(0);await(scanning);
   var service=new MonitorQueue.Task("shared","A","v1",()->true,live->{throw new AssertionError("duplicate work");});
   ok(queue.submit(List.of(service),false).get(0)==first);
   var callback=first.thenRun(()->ok(!Thread.holdsLock(queue)));
   release.countDown();ok(first.get(3,TimeUnit.SECONDS).interval==60000);callback.get(3,TimeUnit.SECONDS);ok(ran.get()==1);
   System.out.println("PASS valid join during cancellation scan: same future, one real execution, guard and completion outside queue lock");
  }finally{release.countDown();worker.shutdownNow();}
 }
 public static void boundedSubscribers() throws Exception {
  Workers worker=new Workers();MonitorQueue queue=new MonitorQueue(worker,()->1000);
  // One stable guard represents a Service generation; each tick may construct a new Task.
  BooleanSupplier service=()->true;
  var initial=new MonitorQueue.Task("shared","A","v1",service,live->normal());
  var result=queue.submit(List.of(initial),false).get(0);
  for(int i=0;i<10000;i++)ok(queue.submit(List.of(initial),true).get(0)==result);
  for(int i=0;i<10000;i++)ok(queue.submit(List.of(new MonitorQueue.Task("shared","A","v1",service,live->normal())),true).get(0)==result);
  Object entry=((Map<?,?>)field(queue,"entries")).get("shared"),cycle=field(entry,"running");
  ok(((Collection<?>)field(cycle,"consumers")).size()==1&&worker.tasks.size()==1);
  worker.done();ok(result.get(3,TimeUnit.SECONDS).interval==60000);ok(((Collection<?>)field(cycle,"consumers")).isEmpty());
  System.out.println("PASS repeated same Task bounded consumer count: 10,000 same Task and 10,000 same-generation new Tasks retain one subscriber");
 }
 static void closedCycleGetsSuccessor()throws Exception {
  ExecutorService worker=Executors.newSingleThreadExecutor();MonitorQueue queue=new MonitorQueue(worker,()->1000);
  CountDownLatch started=new CountDownLatch(1),scan=new CountDownLatch(1),closed=new CountDownLatch(1),settle=new CountDownLatch(1);
  AtomicBoolean oldActive=new AtomicBoolean(true);
  try {
   var old=new MonitorQueue.Task("shared","A","v1",oldActive::get,live->{started.countDown();await(scan);ok(!live.getAsBoolean());closed.countDown();await(settle);return new MonitorQueue.Result(true,false,0);});
   var first=queue.submit(List.of(old),false).get(0);await(started);oldActive.set(false);scan.countDown();await(closed);
   var fresh=new MonitorQueue.Task("shared","A","v1",()->true,live->normal());
   var second=queue.submit(List.of(fresh),false).get(0);ok(second!=first&&queue.snapshot().running==1&&queue.snapshot().queued==1);
   ok(queue.submit(List.of(old),false).get(0)==second); // A stale generation cannot replace the new guard.
   settle.countDown();ok(first.get(3,TimeUnit.SECONDS).interval==0&&second.get(3,TimeUnit.SECONDS).interval==60000);
  }finally{scan.countDown();settle.countDown();worker.shutdownNow();}
 }
 static void sourceHandoff()throws Exception {
  ExecutorService worker=Executors.newFixedThreadPool(2);AtomicLong clock=new AtomicLong(1000);
  MonitorQueue queue=new MonitorQueue(worker,clock::get);
  CountDownLatch aStarted=new CountDownLatch(1),settleA=new CountDownLatch(1);
  CountDownLatch messageStarted=new CountDownLatch(1),settleMessage=new CountDownLatch(1);
  AtomicInteger vehicles=new AtomicInteger(),maxVehicles=new AtomicInteger(),bRuns=new AtomicInteger();
  AtomicBoolean oldLive=new AtomicBoolean(true),messageRunning=new AtomicBoolean(),overlappedMessage=new AtomicBoolean();
  BooleanSupplier bConsumer=()->true;
  try {
   var old=new MonitorQueue.Task("vehicle|shared","A","v1",()->true,live->{
    maxVehicles.accumulateAndGet(vehicles.incrementAndGet(),Math::max);aStarted.countDown();
    try {await(settleA);oldLive.set(live.getAsBoolean());return new MonitorQueue.Result(false,true,1_800_000);}
    finally {vehicles.decrementAndGet();}
   });
   var first=queue.submit(List.of(old),false).get(0);await(aStarted);
   var fresh=new MonitorQueue.Task("vehicle|shared","B","v1",bConsumer,live->{
    maxVehicles.accumulateAndGet(vehicles.incrementAndGet(),Math::max);
    try {overlappedMessage.set(messageRunning.get());bRuns.incrementAndGet();return normal();}
    finally {vehicles.decrementAndGet();}
   });
   var second=queue.submit(List.of(fresh),false).get(0);
   if(second==first)throw new AssertionError("new source B joined running source A with the same credential version");
   // A free global worker must not let the same physical VIN overlap A.
   ok(queue.snapshot().running==1&&queue.snapshot().queued==1&&bRuns.get()==0&&!first.isDone());
   ok(queue.submit(List.of(new MonitorQueue.Task("vehicle|shared","B","v1",bConsumer,live->{throw new AssertionError("duplicate B work");})),true).get(0)==second);
   var message=new MonitorQueue.Task("message|B","B","v1",()->true,live->{
    messageRunning.set(true);messageStarted.countDown();
    try {await(settleMessage);return normal();}finally{messageRunning.set(false);}
   });
   var messageFuture=queue.submit(List.of(message),false).get(0);await(messageStarted);
   ok(queue.snapshot().running==2&&queue.snapshot().queued==1&&bRuns.get()==0&&!first.isDone());
   settleA.countDown();ok(first.get(3,TimeUnit.SECONDS).interval==0&&!oldLive.get());
   // A has settled, but B's message still owns B's account budget.
   ok(queue.snapshot().running==1&&queue.snapshot().queued==1&&bRuns.get()==0&&!second.isDone());
   ok(queue.snapshot().auth==0&&queue.snapshot().retrying==0);
   settleMessage.countDown();messageFuture.get(3,TimeUnit.SECONDS);
   ok(second.get(3,TimeUnit.SECONDS).interval==60000&&bRuns.get()==1);
   ok(maxVehicles.get()==1&&!overlappedMessage.get());
   // A's late auth response must not leave B under a 30-minute ban.
   clock.addAndGet(59999);ok(queue.submit(List.of(fresh),false).isEmpty());clock.incrementAndGet();
   ok(queue.submit(List.of(fresh),false).get(0).get(3,TimeUnit.SECONDS).interval==60000&&bRuns.get()==2);
   System.out.println("PASS source handoff: A/B same v1 use separate cycles, VIN settles before reuse, B account budget and auth ownership, cancelled old Future and repeated B join");
  }finally{settleA.countDown();settleMessage.countDown();worker.shutdown();if(!worker.awaitTermination(3,TimeUnit.SECONDS))worker.shutdownNow();}
 }
 static void sameAccountAbaGeneration()throws Exception {
  ExecutorService worker=Executors.newSingleThreadExecutor();AtomicLong clock=new AtomicLong(1000);
  MonitorQueue queue=new MonitorQueue(worker,clock::get);
  CountDownLatch oldStarted=new CountDownLatch(1),settleOld=new CountDownLatch(1);
  CountDownLatch freshStarted=new CountDownLatch(1),settleFresh=new CountDownLatch(1);
  AtomicInteger freshRuns=new AtomicInteger();BooleanSupplier consumer=()->true;
  try {
   var old=new MonitorQueue.Task("vehicle|shared","A","v1","A-before-B",consumer,live->{
    oldStarted.countDown();await(settleOld);return new MonitorQueue.Result(false,false,60000);
   });
   var first=queue.submit(List.of(old),false).get(0);await(oldStarted);
   // The selected account and credential returned to A/v1, but its source generation changed.
   var fresh=new MonitorQueue.Task("vehicle|shared","A","v1","A-after-B",consumer,live->{
    freshRuns.incrementAndGet();freshStarted.countDown();await(settleFresh);return new MonitorQueue.Result(false,false,60000);
   });
   var second=queue.submit(List.of(fresh),false).get(0);
   if(second==first)throw new AssertionError("A after ABA joined A's earlier source generation");
   ok(queue.submit(List.of(new MonitorQueue.Task("vehicle|shared","A","v1","A-after-B",consumer,live->{throw new AssertionError("duplicate generation work");})),true).get(0)==second);
   ok(queue.snapshot().running==1&&queue.snapshot().queued==1&&freshRuns.get()==0&&!first.isDone());
   settleOld.countDown();ok(first.get(3,TimeUnit.SECONDS).interval==0);await(freshStarted);
   ok(queue.snapshot().retrying==0&&queue.snapshot().nextRetry==0);
   settleFresh.countDown();ok(!second.get(3,TimeUnit.SECONDS).success&&freshRuns.get()==1);
   // Only the new generation's first failure counts: 60 seconds, not 120 seconds.
   ok(queue.snapshot().retrying==1&&queue.snapshot().nextRetry==61000);
   ok(queue.submit(List.of(fresh),true).isEmpty());
   clock.addAndGet(59999);ok(queue.submit(List.of(fresh),false).isEmpty());clock.incrementAndGet();
   ok(!queue.submit(List.of(fresh),false).get(0).get(3,TimeUnit.SECONDS).success&&freshRuns.get()==2);
   ok(queue.snapshot().nextRetry==181000);
   System.out.println("PASS same-account ABA: source generation separates cycles, same generation joins, stale failure cannot change successor next/backoff");
  }finally{settleOld.countDown();settleFresh.countDown();worker.shutdown();if(!worker.awaitTermination(3,TimeUnit.SECONDS))worker.shutdownNow();}
 }
 static void credentialAuthSharedAcrossGenerations()throws Exception {
  Workers worker=new Workers();AtomicLong clock=new AtomicLong(1000);MonitorQueue queue=new MonitorQueue(worker,clock::get);
  BooleanSupplier consumer=()->true;AtomicInteger ran=new AtomicInteger();
  var auth=new MonitorQueue.Task("vehicle|shared","A","v1","A-before-B",consumer,live->new MonitorQueue.Result(false,true,1_800_000));
  var first=queue.submit(List.of(auth),false).get(0);worker.done();ok(first.get(3,TimeUnit.SECONDS).auth);
  var fresh=new MonitorQueue.Task("vehicle|shared","A","v1","A-after-B",consumer,live->{ran.incrementAndGet();return normal();});
  var message=new MonitorQueue.Task("message|A","A","v1","message-generation",consumer,live->{ran.incrementAndGet();return normal();});
  var other=new MonitorQueue.Task("vehicle|other","B","v1","A-after-B",consumer,live->normal());
  var admitted=queue.submit(List.of(fresh,message,other),true);ok(admitted.size()==1&&worker.tasks.size()==1);
  worker.done();ok(admitted.get(0).get(3,TimeUnit.SECONDS).success&&ran.get()==0);
  ok(queue.snapshot().auth==2&&queue.snapshot().nextRetry==1_801_000);
  clock.addAndGet(1_799_999);ok(queue.submit(List.of(fresh,message),true).isEmpty());
  clock.incrementAndGet();var ready=queue.submit(List.of(fresh,message),false);ok(ready.size()==2);
  worker.done();worker.done();ok(ready.get(0).get(3,TimeUnit.SECONDS).success&&ready.get(1).get(3,TimeUnit.SECONDS).success&&ran.get()==2);
  System.out.println("PASS auth30min: same A/v1 shares credential ban across vehicle source generations and message work; B/v1 remains independent");
 }
 public static void main(String[] args)throws Exception{
  sourceHandoff();sameAccountAbaGeneration();credentialAuthSharedAcrossGenerations();
  scanJoin();boundedSubscribers();closedCycleGetsSuccessor();
  AtomicLong clock=new AtomicLong(1000);Workers w=new Workers();MonitorQueue q=new MonitorQueue(w,clock::get);List<String> order=new ArrayList<>();
  var a1=task("A1","A","v1",order,true,false);var a2=task("A2","A","v1",order,true,false);var b1=task("B1","B","v1",order,true,false);var c1=task("C1","C","v1",order,true,false);var all=List.of(a1,a2,b1,c1);
  var futures=q.submit(all,false);ok(w.tasks.size()==2);ok(q.snapshot().running==2);ok(q.snapshot().queued==2);
  var merged=q.submit(all,true);ok(merged.get(0)==futures.get(0));ok(w.tasks.size()==2);
  w.done();ok(w.tasks.size()==2);w.done();w.done();w.done();ok(order.equals(List.of("A1","B1","A2","C1")));ok(q.submit(all,false).isEmpty());
  clock.addAndGet(60000);q.submit(all,false);while(!w.tasks.isEmpty())w.done();ok(order.size()==8);
  Workers fw=new Workers();MonitorQueue f=new MonitorQueue(fw,clock::get);var bad=task("bad","A","v1",order,false,false);long[] gaps={60000,120000,300000,900000,900000};
  for(long gap:gaps){ok(f.submit(List.of(bad),false).size()==1);fw.done();ok(f.submit(List.of(bad),true).isEmpty());clock.addAndGet(gap-1);ok(f.submit(List.of(bad),false).isEmpty());clock.incrementAndGet();}
  Workers aw=new Workers();MonitorQueue aq=new MonitorQueue(aw,clock::get);var auth=task("auth","A","v1",order,false,true);var next=task("next","A","v1",order,true,false);var other=task("other","B","v1",order,true,false);
  var af=aq.submit(List.of(auth,next,other),false);aw.done();ok(af.get(1).isDone());aw.done();ok(aq.submit(List.of(auth,next),true).isEmpty());
  var rotated=task("next","A","v2",order,true,false);ok(aq.submit(List.of(rotated),false).size()==1);aw.done();
  ok(MonitorQueue.vehicleInterval(1,1,true)==150000);ok(MonitorQueue.vehicleInterval(0,0,true)==60000);ok(MonitorQueue.vehicleInterval(0,1,true)==300000);ok(MonitorQueue.vehicleInterval(-1,-1,false)==60000);
  // A Job begins the shared work, then Service subscribes and the first caller stops.
  Workers sw=new Workers(); MonitorQueue sq=new MonitorQueue(sw,clock::get);
  AtomicBoolean job=new AtomicBoolean(true),service=new AtomicBoolean(true),committed=new AtomicBoolean();
  var jt=new MonitorQueue.Task("shared","A","v1",job::get,live->{committed.set(live.getAsBoolean());return new MonitorQueue.Result(true,false,60000);});
  var jfuture=sq.submit(List.of(jt),false).get(0);
  var st=new MonitorQueue.Task("shared","A","v1",service::get,live->{throw new AssertionError("duplicate work");});
  ok(sq.submit(List.of(st),false).get(0)==jfuture);job.set(false);sw.done();ok(committed.get());
  clock.addAndGet(60000);committed.set(false);sq.submit(List.of(jt),false);sq.submit(List.of(st),false);service.set(false);sw.done();ok(!committed.get());
  System.out.println("PASS queue: global2/account1, coalescing, fair due order, intervals, manual-safe 1/2/5/15min backoff, isolated auth30min and credential reset");
 }
}
