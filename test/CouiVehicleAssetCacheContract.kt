package io.github.lswlc33.zeehowebnext

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a2ioAAAAASUVORK5CYII=")
private const val imageUrl = "https://cdn.example.org/art.png?signature=synthetic"
private fun dir() = Files.createTempDirectory("vehicle-cache-contract-").toFile().also { it.deleteOnExit() }
private fun response(bytes: ByteArray = png, mime: String = "image/png", length: Long? = bytes.size.toLong()) =
    VehicleAssetResponse(mime,length,ByteArrayInputStream(bytes))
private fun requireFails(block: () -> Unit) { check(runCatching(block).isFailure) }
private fun glb(json: String = """{"asset":{"version":"2.0"}}"""): ByteArray {
    val padded = json.padEnd((json.length + 3) / 4 * 4,' ').toByteArray()
    return ByteBuffer.allocate(20 + padded.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("glTF".toByteArray()); putInt(2); putInt(capacity()); putInt(padded.size); putInt(0x4e4f534a); put(padded)
    }.array()
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "restart") {
        val root = File(args[1]); val core = VehicleAssetDiskCache(root,{ error("restart_must_not_fetch") })
        check(core.cached(imageUrl,VehicleAssetKind.Image)?.readBytes()?.contentEquals(png) == true)
        println("cross-process persistent hit: OK"); return
    }
    if (args.firstOrNull() == "seed") {
        check(VehicleAssetDiskCache(File(args[1]),{response()}).file(imageUrl,VehicleAssetKind.Image) != null)
        return
    }
    val roots = mutableListOf<File>()
    fun folder() = dir().also { roots.add(it) }
    try {
        val calls = AtomicInteger(); val root = folder()
        val core = VehicleAssetDiskCache(root,{ calls.incrementAndGet(); response() })
        val first = checkNotNull(core.file(imageUrl,VehicleAssetKind.Image))
        check(first.name == VehicleAssetDiskCache.sha256(imageUrl.toByteArray()) + ".asset")
        val another = VehicleAssetDiskCache(root,{ error("instance_must_not_fetch") })
        check(another.file(imageUrl,VehicleAssetKind.Image) == first && calls.get() == 1)
        check(core.cached(imageUrl + "2",VehicleAssetKind.Image) == null && calls.get() == 1)
        check(core.cached(imageUrl,VehicleAssetKind.Model) == null && first.exists())
        check(core.cached(imageUrl,VehicleAssetKind.Resource) != null)
        check(!core.invalidate(imageUrl,VehicleAssetKind.Image,File(root,"unrelated")))
        check(core.invalidate(imageUrl,VehicleAssetKind.Image,first) && !first.exists())
        check(core.file(imageUrl,VehicleAssetKind.Image) != null && calls.get() == 2)
        val thumbnailRoot = folder()
        val signed = "https://images.example.com/thumb.webp?ticket=first"
        val renewed = signed.replace("first", "renewed")
        val fetched = mutableListOf<String>()
        val thumbnails = VehicleAssetDiskCache(thumbnailRoot, { fetched.add(it); response() })
        val thumbnail = checkNotNull(thumbnails.file(signed, VehicleAssetKind.Image, "account1/version1"))
        check(thumbnails.file(renewed, VehicleAssetKind.Image, "account1/version1") == thumbnail)
        check(thumbnails.file(renewed, VehicleAssetKind.Image, "account2/version1") != thumbnail)
        check(fetched == listOf(signed, renewed))
        check(thumbnails.invalidate(renewed, VehicleAssetKind.Image, thumbnail, "account1/version1") && !thumbnail.exists())
        // Same-size local corruption must fail SHA-256, then one fresh request repairs it.
        first.writeBytes(png.clone().also { it[35] = (it[35].toInt() xor 1).toByte() })
        check(core.cached(imageUrl,VehicleAssetKind.Image) == null && !first.exists())
        check(core.file(imageUrl,VehicleAssetKind.Image) != null && calls.get() == 3)
        first.writeBytes(png.copyOf(30))
        check(core.file(imageUrl,VehicleAssetKind.Image)?.length() == png.size.toLong() && calls.get() == 4)
        File(root,first.name.removeSuffix(".asset") + ".meta").writeText("broken")
        check(core.cached(imageUrl,VehicleAssetKind.Image) == null)
        check(core.file(imageUrl,VehicleAssetKind.Image) != null && calls.get() == 5)
        Thread.currentThread().interrupt()
        try {check(core.cached(imageUrl,VehicleAssetKind.Image)==null && first.exists())}
        finally {Thread.interrupted()}
        check(core.cached(imageUrl,VehicleAssetKind.Image)!=null && calls.get()==5)
        println("hit, cross-instance, kind isolation, invalidation, cancellation, truncation/hash/metadata repair: OK")

        fun rejected(factory: () -> VehicleAssetResponse) {
            val location = folder(); val store = VehicleAssetDiskCache(location,{factory()})
            check(store.file(imageUrl,VehicleAssetKind.Image) == null)
            check(location.listFiles().orEmpty().isEmpty())
        }
        rejected { response(mime="text/html") }
        rejected { response(bytes=png.copyOf(35)) }
        rejected { response(length=png.size + 1L) }
        rejected { response(length=png.size - 1L) }
        rejected { response(length=VehicleAssetKind.Image.limit + 1) }
        rejected { VehicleAssetResponse("image/png",null,object:InputStream() {
            var left=VehicleAssetKind.Image.limit+1
            override fun read():Int = if(left-- > 0) 0 else -1
            override fun read(bytes:ByteArray,offset:Int,length:Int):Int {
                if(left <= 0) return -1; val count=minOf(left,length.toLong()).toInt()
                bytes.fill(0,offset,offset+count); left-=count; return count
            }
        }) }
        val failRoot=folder(); val failing=VehicleAssetDiskCache(failRoot,{throw IllegalStateException("synthetic")})
        check(failing.file(imageUrl,VehicleAssetKind.Image)==null && failRoot.listFiles().orEmpty().isEmpty())
        println("MIME, framing-length, unknown-length oversize, transport failure leave no cache: OK")
        val boundedStart = System.nanoTime()
        val bounded = CouiVehicleAssetCache.withDeadline(40) { Thread.sleep(2_000); File("unreachable") }
        check(bounded == null && (System.nanoTime() - boundedStart) / 1_000_000 < 1_000) { "total deadline must bound blocked transport and DNS" }
        println("Total deadline includes a blocked transport: OK")

        val pool=Executors.newFixedThreadPool(8)
        try {
            val busy = CountDownLatch(4)
            val free = CountDownLatch(1)
            val active = (1..4).map {
                pool.submit<File?> {
                    CouiVehicleAssetCache.withDeadline(5_000) {
                        busy.countDown()
                        check(free.await(4, TimeUnit.SECONDS))
                        File("active")
                    }
                }
            }
            try {
                check(busy.await(3, TimeUnit.SECONDS))
                val timedOut = AtomicInteger()
                check(CouiVehicleAssetCache.withDeadline(40) { timedOut.incrementAndGet(); File("expired") } == null)
                val queued = pool.submit<File?> { CouiVehicleAssetCache.withDeadline(3_000) { File("queued") } }
                try {
                    queued.get(100, TimeUnit.MILLISECONDS)
                    error("The fifth request must wait for a slot")
                } catch (_: java.util.concurrent.TimeoutException) { /* Still waiting on the saturated pool. */ }
                free.countDown()
                check(queued.get(2, TimeUnit.SECONDS)?.name == "queued")
                check(active.all { it.get(2, TimeUnit.SECONDS)?.name == "active" })
                check(timedOut.get() == 0)
            } finally { free.countDown() }
            println("Saturated downloads queue and discard expired work: OK")

            val location=folder(); val entered=CountDownLatch(1); val release=CountDownLatch(1); val fetched=AtomicInteger()
            val slow=VehicleAssetDiskCache(location,{
                fetched.incrementAndGet(); entered.countDown(); check(release.await(5,TimeUnit.SECONDS)); response()
            })
            val work=(1..8).map { pool.submit<File?> { slow.file(imageUrl,VehicleAssetKind.Image) } }
            check(entered.await(3,TimeUnit.SECONDS))
            check(slow.cached(imageUrl,VehicleAssetKind.Image)==null)
            check(!slow.invalidate(imageUrl,VehicleAssetKind.Image,null))
            check(location.listFiles().orEmpty().none { it.name.endsWith(".asset") || it.name.endsWith(".meta") })
            release.countDown(); check(work.all { it.get(5,TimeUnit.SECONDS)!=null }); check(fetched.get()==1)
            check(location.listFiles().orEmpty().size==2)

            val barrier=CountDownLatch(2); val together=VehicleAssetDiskCache(folder(),{
                barrier.countDown(); check(barrier.await(3,TimeUnit.SECONDS)); response()
            })
            val one=pool.submit<File?> { together.file(imageUrl,VehicleAssetKind.Image) }
            val two=pool.submit<File?> { together.file(imageUrl+"other",VehicleAssetKind.Image) }
            check(one.get(5,TimeUnit.SECONDS)!=null && two.get(5,TimeUnit.SECONDS)!=null)

            val writingRoot=folder(); val halfway=CountDownLatch(1); val finish=CountDownLatch(1)
            val writing=VehicleAssetDiskCache(writingRoot,{
                VehicleAssetResponse("image/png",png.size.toLong(),object:InputStream() {
                    var position=0
                    override fun read():Int=error("bulk_only")
                    override fun read(bytes:ByteArray,offset:Int,length:Int):Int {
                        if(position==0) { png.copyInto(bytes,offset,0,16); position=16; halfway.countDown(); return 16 }
                        check(finish.await(5,TimeUnit.SECONDS)); if(position==png.size) return -1
                        val count=minOf(length,png.size-position); png.copyInto(bytes,offset,position,position+count);position+=count;return count
                    }
                })
            })
            val pending=pool.submit<File?> {writing.file(imageUrl,VehicleAssetKind.Image)}
            check(halfway.await(3,TimeUnit.SECONDS)); check(writingRoot.listFiles().orEmpty().any {".part-" in it.name})
            check(writingRoot.listFiles().orEmpty().none {it.name.endsWith(".asset") || it.name.endsWith(".meta")})
            check(VehicleAssetDiskCache(writingRoot,{error("duplicate")}).cached(imageUrl,VehicleAssetKind.Image)==null)
            finish.countDown(); check(pending.get(5,TimeUnit.SECONDS)!=null)
            println("same URL single download, distinct URL overlap, atomic publication and invalidation race: OK")
        } finally {pool.shutdownNow()}

        val waiters=java.util.concurrent.CopyOnWriteArrayList<Thread>()
        val failedPool=Executors.newFixedThreadPool(8) { job -> Thread(job,"cache-failed-flight").also {waiters.add(it)} }
        try {
            val waiting=CountDownLatch(1); val release=CountDownLatch(1); val started=CountDownLatch(8); val start=CountDownLatch(1)
            val fetched=AtomicInteger(); val location=folder()
            val sharedFailure=VehicleAssetDiskCache(location,{
                if(fetched.incrementAndGet()==1) {waiting.countDown();check(release.await(5,TimeUnit.SECONDS));error("synthetic_failure")}
                response()
            })
            val failed=(1..8).map {failedPool.submit<File?> {started.countDown();start.await();sharedFailure.file(imageUrl,VehicleAssetKind.Image)}}
            check(started.await(3,TimeUnit.SECONDS));start.countDown();check(waiting.await(3,TimeUnit.SECONDS))
            val deadline=System.nanoTime()+3_000_000_000L
            while(waiters.count {thread -> thread.stackTrace.any {it.className=="java.util.concurrent.CompletableFuture"}}<7 && System.nanoTime()<deadline) Thread.yield()
            check(waiters.count {thread -> thread.stackTrace.any {it.className=="java.util.concurrent.CompletableFuture"}}==7)
            release.countDown();check(failed.all {it.get(3,TimeUnit.SECONDS)==null});check(fetched.get()==1)
            check(location.listFiles().orEmpty().isEmpty())
            check(sharedFailure.file(imageUrl,VehicleAssetKind.Image)!=null && fetched.get()==2)

            val budgetRoot=folder(); val entered=CountDownLatch(1); val done=CountDownLatch(1); val count=AtomicInteger()
            val bounded=VehicleAssetDiskCache(budgetRoot,{
                count.incrementAndGet(); entered.countDown();check(done.await(5,TimeUnit.SECONDS));response()
            },VehicleAssetKind.Image.limit+1024)
            val pending=failedPool.submit<File?> {bounded.file(imageUrl,VehicleAssetKind.Image)}
            check(entered.await(3,TimeUnit.SECONDS))
            check(bounded.file(imageUrl+"concurrent",VehicleAssetKind.Image)==null && count.get()==1)
            done.countDown();check(pending.get(3,TimeUnit.SECONDS)!=null)
            println("same URL failure fanout/retry and concurrent reservation budget: OK")
        } finally {failedPool.shutdownNow()}

        var now=10_000L
        val lruRoot=folder(); val cap=VehicleAssetKind.Image.limit+1024+png.size+32
        val lru=VehicleAssetDiskCache(lruRoot,{response()},cap,{now},120_000)
        check(lru.file(imageUrl,VehicleAssetKind.Image)!=null)
        check(lru.file(imageUrl+"new",VehicleAssetKind.Image)==null) // No victim during delivery grace.
        now+=120_001
        check(lru.file(imageUrl+"new",VehicleAssetKind.Image)!=null)
        check(lru.cached(imageUrl,VehicleAssetKind.Image)==null)
        check(lruRoot.listFiles().orEmpty().sumOf {it.length()} <= cap)
        // Old crash leftovers are cleaned; a fresh incomplete file is never adopted as a hit.
        val orphanRoot=folder(); val orphanKey=VehicleAssetDiskCache.sha256(imageUrl.toByteArray())
        File(orphanRoot,"$orphanKey.asset").writeBytes(png)
        val orphan=VehicleAssetDiskCache(orphanRoot,{response()})
        check(orphan.cached(imageUrl,VehicleAssetKind.Image)==null)
        val old=File(orphanRoot,"$orphanKey.part-00000000-0000-0000-0000-000000000000");old.writeText("partial");old.setLastModified(1)
        check(orphan.file(imageUrl,VehicleAssetKind.Image)!=null && !old.exists())
        println("reservation limit, protected delivery, LRU eviction and crash leftovers: OK")

        val models=VehicleAssetDiskCache(folder(),{ url -> when {
            url.endsWith(".glb") -> response(glb(),"model/gltf-binary")
            url.endsWith(".gltf") -> response("""{"asset":{"version":"2.0"},"buffers":[{"uri":"mesh.bin","byteLength":4}],"images":[{"uri":"texture.png"}]}""".toByteArray(),"text/plain")
            else -> response(byteArrayOf(1,2,3,4),"application/octet-stream")
        }})
        check(models.file("https://cdn.example.org/model.glb",VehicleAssetKind.Model)!=null)
        check(models.file("https://cdn.example.org/model.gltf",VehicleAssetKind.Model)!=null)
        check(models.file("https://cdn.example.org/mesh.bin",VehicleAssetKind.Resource)!=null)
        val invalidJson=listOf("{}","{\"asset.version\":\"2.0\"}","""{"asset":{"version":"1.0"}}""",
            """{"asset":{"version":"2.0"},"x":01}""","""{"asset":{"version":"2.0"},"x":1,"x":2}""",
            """{"asset":{"version":"2.0","minVersion":"3.0"}}""","""{"asset":{"version":"2.0"}} garbage""",
            """{"asset":{"version":"2.0"},"x":[1,]}""","""{"asset":{"version":"2.0"},"x":"\q"}""")
        for(json in invalidJson) check(VehicleAssetDiskCache(folder(),{response(json.toByteArray(),"application/json")})
            .file("https://cdn.example.org/bad.gltf",VehicleAssetKind.Model)==null)
        for(bytes in listOf(glb().also {it[4]=1},glb().copyOf(21),glb().also {it[8]=0},glb("{}")))
            check(VehicleAssetDiskCache(folder(),{response(bytes,"model/gltf-binary")}).file("https://cdn.example.org/bad.glb",VehicleAssetKind.Model)==null)
        println("GLB headers/length/chunks, strict glTF asset JSON, external bin resources: OK")

        val unsafe=listOf("http://cdn.example.org/a.png","https://user:pass@cdn.example.org/a.png",
            "https://cdn.example.org:444/a.png","https://127.0.0.1/a.png","https://10.0.0.1/a.png",
            "https://100.64.1.1/a.png","https://192.168.1.1/a.png","https://[::1]/a.png",
            "https://[::ffff:127.0.0.1]/a.png","https://[fd00::1]/a.png","https://cdn.example.org/a.png#fragment",
            "https://localhost/a.png","https://cdn.local/a.png","https://cdn.example.org/a.png\r\nX:bad")
        unsafe.forEach {check(VehicleAssetUrls.parse(it)==null) {it}}
        check(VehicleAssetUrls.parse(imageUrl)!=null)
        listOf("8.8.8.8","1.1.1.1","2606:4700:4700::1111").forEach { check(VehicleAssetUrls.isPublic(InetAddress.getByName(it))) }
        listOf("169.254.169.254","172.16.2.1","198.18.0.1","192.0.0.1","203.0.113.1","2001:db8::1","2002:7f00:1::").forEach {check(!VehicleAssetUrls.isPublic(InetAddress.getByName(it)))}
        println("public HTTPS URL and SSRF address rejection: OK")

        fun headers(text:String)=VehicleAssetHttpHeaders.read(ByteArrayInputStream(text.toByteArray()))
        val h=headers("HTTP/1.1 200 OK\r\nContent-Type: image/png; q=1\r\nContent-Length: 3\r\n\r\n")
        check(h.status==200 && h.mime=="image/png" && h.length==3L)
        for(extra in listOf("Content-Length: 3\r\nContent-Length: 3","Content-Length: 3\r\nTransfer-Encoding: chunked",
            "Content-Encoding: gzip\r\nContent-Length: 3","Transfer-Encoding: gzip","Content-Length: -1","X Bad: no\r\nContent-Length: 3"))
            requireFails {headers("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n$extra\r\n\r\n")}
        val body=VehicleAssetHttpBody(ByteArrayInputStream("3\r\nabc\r\n2\r\nde\r\n0\r\n\r\n".toByteArray()),null,true)
        check(body.readBytes().decodeToString()=="abcde" && body.complete)
        requireFails {VehicleAssetHttpBody(ByteArrayInputStream("ab".toByteArray()),3,false).readBytes()}
        requireFails {VehicleAssetHttpBody(ByteArrayInputStream("3\r\nab".toByteArray()),null,true).readBytes()}
        requireFails {VehicleAssetHttpBody(ByteArrayInputStream("z\r\n".toByteArray()),null,true).readBytes()}
        println("production HTTP header and fixed/chunked framing validation: OK")
        println("All offline vehicle asset contracts passed")
    } finally {roots.forEach {it.deleteRecursively()}}
}
