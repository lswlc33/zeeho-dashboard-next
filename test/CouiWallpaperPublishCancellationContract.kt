package io.github.lswlc33.zeehowebnext
import java.io.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException

private var checks=0
private fun verify(value:Boolean,label:String){checks++;check(value){label}}
private class Plan {
    val valid=AtomicBoolean(true)
    val connections=CopyOnWriteArrayList<FakeConnection>()
    val guardCalls=AtomicInteger()
    val diagnostics=CopyOnWriteArrayList<CouiWallpaperPublish.Diagnostic>()
    var hook:(String,FakeConnection)->Unit={_,_->}
    var published="{\"id\":\""+"a".repeat(64)+"\",\"ok\":true}"
    var http=200
}
private val plans=ConcurrentHashMap<String,Plan>()
private var hosts=0
private fun plan():Pair<String,Plan>{val base="https://publish-"+(++hosts)+".invalid";val p=Plan();plans[URL(base).host]=p;return base to p}
private class FakeConnection(url:URL,val plan:Plan):HttpURLConnection(url){
    val closed=AtomicBoolean(false)
    val disconnected=CountDownLatch(1)
    val bytes=ByteArrayOutputStream()
    val writes=AtomicInteger()
    val session=url.path=="/session"
    private val kind=if(session)"session" else "publish"
    private fun step(label:String){plan.hook("$kind:$label",this);if(closed.get())throw IOException("fixture disconnected")}
    override fun connect(){step("connect")}
    override fun usingProxy()=false
    override fun disconnect(){closed.set(true);disconnected.countDown()}
    override fun getOutputStream():OutputStream{
        step("output")
        return object:OutputStream(){
            override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
            override fun write(data:ByteArray,offset:Int,count:Int){
                if(closed.get())throw IOException("fixture disconnected")
                bytes.write(data,offset,count);writes.incrementAndGet();step("write")
            }
            override fun flush(){step("flush")}
        }
    }
    override fun getResponseCode():Int{step("headers");return if(session)200 else plan.http}
    override fun getInputStream():InputStream{
        step("input")
        val json=if(session)"""{"token":"fixture-market-ticket-123456789","expiresAt":9999999999999}""" else plan.published
        val input=ByteArrayInputStream(json.toByteArray())
        return object:InputStream(){
            override fun read():Int{step("read");return input.read()}
            override fun read(out:ByteArray,offset:Int,count:Int):Int{step("read");return input.read(out,offset,count)}
        }
    }
    override fun getErrorStream():InputStream=getInputStream()
}
private fun install(){
    URL.setURLStreamHandlerFactory(URLStreamHandlerFactory{protocol->
        if(protocol!="https")throw AssertionError("Unexpected protocol: $protocol")
        object:URLStreamHandler(){
            override fun openConnection(url:URL):URLConnection{
                val plan=plans[url.host]?:throw AssertionError("Real network blocked: $url")
                val connection=FakeConnection(url,plan);plan.connections.add(connection)
                plan.hook((if(connection.session)"session" else "publish")+":open",connection)
                return connection
            }
        }
    })
}
private suspend fun publish(base:String,p:Plan,large:Boolean=false):CouiWallpaperPublish.Outcome=
    CouiWallpaperPublish.publish(base,"fixture-account-token","{}","fixture-challenge","fixture-author","123","2026-11-26",
        CouiWallpaperUpload.Image("fixture.jpg",ByteArray(if(large)100000 else 8){1},1024,600),null,
        guard={p.guardCalls.incrementAndGet();check(p.valid.get()){"fixture stale identity"}}, diagnostic={p.diagnostics.add(it)})
private suspend fun expectCancelled(label:String,block:suspend()->Unit){
    try{block();error("$label: cancellation was swallowed")}
    catch(expected:CancellationException){verify(true,label)}
}
private suspend fun normalCases(){
    val(base,p)=plan();val first=publish(base,p)
    verify(first.ok&&first.marketId=="a".repeat(64),"正常发布保留成功回执")
    verify(p.connections.size==2&&p.connections.count{!it.session}==1,"一次发布只发送一个session和一个作品POST")
    verify(p.connections.all{it.closed.get()},"正常响应后释放全部连接")
    publish(base,p)
    verify(p.connections.count{it.session}==1&&p.connections.count{!it.session}==2,"缓存session正常复用")
    val before=p.connections.size;p.valid.set(false)
    expectCancelled("缓存命中仍校验身份"){publish(base,p)}
    verify(p.connections.size==before,"失效身份不使用缓存发新请求")
    val(invalidBase,invalid)=plan();invalid.valid.set(false)
    expectCancelled("初始guard失败明确取消"){publish(invalidBase,invalid)}
    verify(invalid.connections.isEmpty(),"初始失效不触发网络")
    for(field in listOf("data","ok")){
        val(url,p)=plan();p.published="{\"id\":\""+"b".repeat(64)+"\",\""+field+"\":false}"
        val result=publish(url,p);verify(!result.ok&&!result.unknown,"保留否定业务回执拒绝")
    }
    val(badUrl,bad)=plan();bad.published="not-json";val result=publish(badUrl,bad)
    verify(!result.ok&&result.unknown&&bad.connections.count{!it.session}==1,"不可解析回执保持未知且不重试")
}
private suspend fun diagnosticCases(){
    val(url,p)=plan();publish(url,p,true)
    verify(p.diagnostics.any{it.phase=="publish_start"&&it.fileBytes==100000L},"发布记录文件总字节数")
    val upload=p.diagnostics.single{it.phase=="upload_complete"}
    verify(upload.httpStatus==200&&upload.sentBytes==p.connections.last().bytes.size().toLong()&&upload.responseBytes>0&&upload.attempt==2,"HTTP状态和实际字节计数保留")
    verify(p.diagnostics.all{it.transport=="https"&&it.elapsedMs>=0&&it.retries==0},"真实transport耗时和无自动重试语义")
    val privateValues=listOf("192.0.2.123","12:34:56:78:9a:bc","fixture-private-ssid","fixture-private-vin","/private/media.jpg","fixture-account-token","fixture-market-ticket-123456789","fixture.jpg","fixture-challenge","fixture-author",url)
    val(badUrl,bad)=plan();bad.http=503;bad.published="{\"error\":\""+privateValues.joinToString("|")+"\"}"
    val result=publish(badUrl,bad)
    verify(!result.ok&&bad.diagnostics.any{it.phase=="upload_complete"&&it.httpStatus==503&&it.error=="http_rejected"},"HTTP拒绝保持状态和固定错误")
    val(timeoutUrl,timeout)=plan();timeout.hook={stage,_->if(stage=="publish:headers")throw SocketTimeoutException(privateValues.joinToString("|"))}
    val unknown=publish(timeoutUrl,timeout)
    verify(unknown.unknown&&timeout.diagnostics.any{it.phase=="upload_failed"&&it.timeout&&it.error=="timeout"},"超时保持结果未知并记录固定错误")
    verify(timeout.connections.count{!it.session}==1,"超时不隐式重发作品")
    val exported=(p.diagnostics+bad.diagnostics+timeout.diagnostics).joinToString()
    for(value in privateValues)verify(!exported.contains(value),"发布日志不包含敏感输入/响应/异常："+value.substringBefore(':'))
}
private suspend fun guardBoundaryCases(){
    for(stage in listOf("session:headers","session:input","session:read","publish:open","publish:output","publish:write","publish:flush","publish:headers","publish:input","publish:read")){
        val(url,p)=plan();p.hook={event,_->if(event==stage)p.valid.set(false)}
        expectCancelled("guard失效不能被网络兜底吞掉：$stage"){publish(url,p,true)}
        verify(p.connections.all{it.closed.get()},"guard失败断开连接：$stage")
        if(stage.startsWith("session:"))verify(p.connections.none{!it.session},"session失效后不发送作品：$stage")
        if(stage in listOf("publish:open","publish:output"))verify(p.connections.filter{!it.session}.all{it.bytes.size()==0},"正文前失效不能写正文：$stage")
        if(stage=="publish:write")verify(p.connections.last().writes.get()==1&&p.connections.last().bytes.size()==32768,"第一块后失效不能继续第二块")
    }
}
private suspend fun CoroutineScope.cancellationCases(){
    for(stage in listOf("session:headers","session:read","publish:output","publish:write","publish:headers","publish:read")){
        val(url,p)=plan();val reached=CountDownLatch(1);val released=CountDownLatch(1)
        p.hook={event,connection->if(event==stage){
            reached.countDown();try{connection.disconnected.await(2,TimeUnit.SECONDS)}catch(_:InterruptedException){}
            released.countDown()
        }}
        val result=async(Dispatchers.Default){publish(url,p,true)}
        verify(withContext(Dispatchers.IO){reached.await(3,TimeUnit.SECONDS)},"任务到达阻塞步骤：$stage")
        result.cancel();result.join()
        verify(withContext(Dispatchers.IO){released.await(2,TimeUnit.SECONDS)},"取消解除阻塞：$stage")
        verify(p.connections.all{it.closed.get()},"取消断开当前连接：$stage")
        verify(result.isCancelled,"取消不能变成成功或可重试失败：$stage")
        verify(p.diagnostics.any{it.error=="cancelled"},"取消记录固定终止事件：$stage")
        if(stage.startsWith("session:"))verify(p.connections.none{!it.session},"取消session后不发布作品：$stage")
        if(stage=="publish:output")verify(p.connections.last().bytes.size()==0,"取消output获取时不写正文")
        if(stage=="publish:write")verify(p.connections.last().writes.get()==1,"取消部分发送后不补发剩余正文")
    }
    val(firstUrl,first)=plan();val(secondUrl,second)=plan()
    val firstReached=CountDownLatch(1);val secondReached=CountDownLatch(1)
    for((p,reached)in listOf(first to firstReached,second to secondReached))p.hook={event,connection->if(event=="publish:headers"){
        reached.countDown();try{connection.disconnected.await(2,TimeUnit.SECONDS)}catch(_:InterruptedException){}
    }}
    val one=async(Dispatchers.Default){publish(firstUrl,first)};val two=async(Dispatchers.Default){publish(secondUrl,second)}
    verify(withContext(Dispatchers.IO){firstReached.await(3,TimeUnit.SECONDS)&&secondReached.await(3,TimeUnit.SECONDS)},"并发任务均建立独立连接")
    one.cancelAndJoin();verify(!second.connections.last().closed.get(),"取消旧发布不能断开另一任务连接");two.cancelAndJoin()
}
fun main()=runBlocking{
    install();normalCases();diagnosticCases();guardBoundaryCases();cancellationCases()
    println("PASS wallpaper publish cancellation: $checks checks; full production Kotlin, fake HTTPS only; no Gradle/device/network")
}
