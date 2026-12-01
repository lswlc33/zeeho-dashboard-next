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
 public static void main(String[] args)throws Exception{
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
