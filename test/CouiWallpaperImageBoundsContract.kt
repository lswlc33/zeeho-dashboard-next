package io.github.lswlc33.zeehowebnext

import android.graphics.GraphicsFixture as G
import android.graphics.Bitmap
import java.net.URL
import java.net.HttpURLConnection
import java.net.URLStreamHandler
import java.io.InputStream
import java.io.IOException
import org.json.JSONObject
import org.json.JSONArray

private const val LIMIT = 24 * 1024 * 1024
private class ImagePlan(val width:Int=1024,val height:Int=600,var size:Int=32) {
    var declared=size.toLong();var status=200;var failure="";var opens=0;var closes=0;var disconnects=0;var bytes=0;var connections=0;var statusReads=0
    val redirects=mutableListOf<Boolean>()
    val header=java.nio.ByteBuffer.allocate(12).putInt(0x53594E49).putInt(width).putInt(height).array()
    fun summary()="http=$status declared=$declared bytes=$bytes connections=$connections opens=$opens closes=$closes disconnects=$disconnects bounds=${G.boundsDecodes} pixels=${G.pixelDecodes} bitmaps=${G.bitmaps.map { "${it.kind}:${it.width}x${it.height}/recycled=${it.recycled}" }}"
    fun released(opened:Int=1){check(opens==opened&&closes==opened&&disconnects==connections){"Resource release mismatch: ${summary()}"}}
    fun connection(url:URL):HttpURLConnection {
        connections++
        return object:HttpURLConnection(url) {
            override fun connect()=Unit
            override fun usingProxy()=false
            override fun disconnect(){disconnects++}
            override fun setRequestProperty(key:String,value:String){if(failure=="configure")throw IOException("SYNTHETIC_CONFIGURE");super.setRequestProperty(key,value)}
            override fun getResponseCode():Int {statusReads++;redirects.add(instanceFollowRedirects);if(failure=="status")throw IOException("SYNTHETIC_STATUS");return status}
            override fun getContentLengthLong():Long {if(failure=="length")throw IOException("SYNTHETIC_LENGTH");return declared}
            override fun getInputStream():InputStream {
                if(failure=="open")throw IOException("SYNTHETIC_OPEN")
                opens++;redirects.add(instanceFollowRedirects)
                return object:InputStream(){
                    var position=0
                    override fun read():Int {val buffer=ByteArray(1);return if(read(buffer,0,1)<0)-1 else buffer[0].toInt() and 255}
                    override fun read(target:ByteArray,offset:Int,length:Int):Int {
                        if(failure=="read")throw IOException("SYNTHETIC_READ")
                        if(position>=size)return -1
                        val count=minOf(length,size-position)
                        target.fill(0,offset,offset+count)
                        for(i in 0 until minOf(count,(header.size-position).coerceAtLeast(0)))target[offset+i]=header[position+i]
                        position+=count;bytes+=count;return count
                    }
                    override fun close(){closes++;if(failure=="close")throw IOException("SYNTHETIC_CLOSE")}
                }
            }
        }
    }
}
private val plans=mutableMapOf<String,ImagePlan>()
private fun document(main:String="https://synthetic.invalid/main",speed:String?=null):JSONObject {
    val rows=JSONArray().put(JSONObject().put("type",2).put("url",main))
    if(speed!=null)rows.put(JSONObject().put("type",1).put("url",speed))
    return JSONObject().put("wallpaperContent",rows)
}
private fun publish(raw:JSONObject=document(),canvas:WallpaperCanvas=WallpaperCanvas(1024,600))=executePublishImages(raw,canvas)
private fun reset(plan:ImagePlan=ImagePlan()):ImagePlan {G.reset();plans.clear();plans["/main"]=plan;return plan}
private fun recycled(){check(G.bitmaps.all{it.recycled==1}){"Bitmap leak or duplicate recycle"}}

fun main() {
    URL.setURLStreamHandlerFactory { scheme -> if(scheme!="https")null else object:URLStreamHandler(){
        override fun openConnection(url:URL):HttpURLConnection {check(url.host=="synthetic.invalid"){"REAL_NETWORK_DISABLED"};return (plans[url.path]?:error("UNPLANNED_URL")).connection(url)}
    } }
    var passed=0;val failures=mutableListOf<String>()
    fun case(name:String,block:()->Unit){try{block();passed++}catch(error:Throwable){val detail="$name: ${error.message}; ${plans.values.joinToString { it.summary() }}";failures.add(detail);println("FAIL wallpaper image: $detail")}}
    case("header over limit rejected before opening") {val p=reset().apply{declared=LIMIT+1L};check(publish()==null&&p.opens==0&&G.pixelDecodes==0);p.released(0)}
    case("huge Content-Length uses Long") {val p=reset().apply{declared=Long.MAX_VALUE};check(publish()==null&&p.opens==0);p.released(0)}
    for(declared in listOf(-1L,1L))case("chunked or lying body hard cap $declared") {
        val p=reset(ImagePlan(size=LIMIT+8192)).apply{this.declared=declared}
        check(publish()==null&&p.bytes<=LIMIT+1&&G.boundsDecodes==0&&G.pixelDecodes==0){"Encoded cap bypassed"};p.released()
    }
    case("exact encoded cap accepted") {val p=reset(ImagePlan(size=LIMIT));check(publish()!=null&&p.bytes==LIMIT&&G.boundsDecodes==1&&G.pixelDecodes==1);p.released();recycled()}
    case("20000 by 12000 preflight") {val p=reset(ImagePlan(20_000,12_000));check(publish()==null&&G.boundsDecodes==1&&G.pixelDecodes==0){"Huge header reached pixel decoder"};p.released();recycled()}
    case("dimension multiplication cannot overflow Int") {val p=reset(ImagePlan(65_536,65_536));check(publish()==null&&G.pixelDecodes==0);p.released();recycled()}
    case("exact 32 million pixels allowed") {val p=reset(ImagePlan(8000,4000));check(publish()!=null&&G.pixelDecodes==1);p.released();recycled()}
    case("32 million plus pixels rejected") {val p=reset(ImagePlan(8001,4000));check(publish()==null&&G.pixelDecodes==0);p.released()}
    for(dimensions in listOf(0 to 600,-1 to 600,600 to 0))case("invalid dimensions $dimensions") {val p=reset(ImagePlan(dimensions.first,dimensions.second));check(publish()==null&&G.pixelDecodes==0);p.released()}
    case("empty input") {val p=reset(ImagePlan(size=0));check(publish()==null&&G.pixelDecodes==0);p.released()}
    case("invalid image bytes") {val p=reset(ImagePlan(size=8));check(publish()==null&&G.boundsDecodes==1&&G.pixelDecodes==0);p.released()}
    for(status in listOf(204,301,302,307,308,404,500))case("HTTP status $status") {val p=reset().apply{this.status=status};check(publish()==null&&p.opens==0&&G.pixelDecodes==0);p.released(0);check(p.redirects.all{!it})}
    case("ordinary two-image JPEG92 and speed dimensions") {
        val p=reset(ImagePlan(1600,900));val speed=ImagePlan(307,460);plans["/speed"]=speed
        val images=checkNotNull(publish(document(speed="https://synthetic.invalid/speed")))
        check(images.first.width==1024&&images.first.height==600&&images.first.fileName=="wallpaper-1024x600.jpg")
        check(images.second?.width==307&&images.second?.height==460&&G.encodings.all{it.first==Bitmap.CompressFormat.JPEG&&it.second==92})
        check(G.events.indexOf("bounds")<G.events.indexOf("pixel"));p.released();speed.released();recycled();check(p.redirects.all{!it})
    }
    for(size in listOf(1 to 32_000,32_000 to 1))case("extreme cover $size no scaled allocation") {
        val p=reset(ImagePlan(size.first,size.second));check(publish()!=null)
        check(G.bitmaps.none{it.kind=="scaled"}&&G.bitmaps.filter{it.kind=="target"}.all{it.width==1024&&it.height==600}){"Giant scaled intermediate attempted"}
        val rect=G.rectangles.single();check(kotlin.math.abs((rect.left+rect.right)/2-512f)<1&&kotlin.math.abs((rect.top+rect.bottom)/2-300f)<1)
        p.released();recycled()
    }
    case("normal cover geometry centered") {val p=reset(ImagePlan(1600,900));check(publish()!=null);val r=G.rectangles.single();check(kotlin.math.abs(r.left+21.333334f)<0.01f&&r.top==0f&&r.bottom==600f);p.released();recycled()}
    case("all legitimate canvas edges retained") {
        for(size in listOf(4096 to 4096,1 to 4096,4096 to 1,1 to 1)) {val p=reset();val canvas=checkNotNull(CouiWallpaperCanvasPolicy.resolve("SYNTHETIC",size.first,size.second,true));val image=checkNotNull(publish(canvas=canvas)).first;check(image.width==size.first&&image.height==size.second);p.released();recycled()}
    }
    for(failure in listOf("configure","status","length","open","read","close"))case("HTTP exception releases $failure") {
        val p=reset().apply{this.failure=failure};check(publish()==null);p.released(if(failure in listOf("read","close"))1 else 0);recycled()
    }
    for(failure in listOf("bounds","pixel","create","draw","compress"))case("image exception releases $failure") {
        val p=reset();G.fail=failure;check(publish()==null);p.released();recycled()
    }
    case("compression false releases") {val p=reset();G.compressOk=false;check(publish()==null);p.released();recycled()}
    for(output in listOf(0,4*1024*1024+1))case("invalid encoded JPEG size $output") {val p=reset();G.outputSize=output;check(publish()==null);p.released();recycled()}
    case("exact 4 MiB JPEG accepted") {val p=reset();G.outputSize=4*1024*1024;check(publish()?.first?.bytes?.size==G.outputSize);p.released();recycled()}
    case("bad second image rejects pair and recycles main") {val p=reset();val speed=ImagePlan(20_000,12_000);plans["/speed"]=speed;check(publish(document(speed="https://synthetic.invalid/speed"))==null&&G.pixelDecodes==1);p.released();speed.released();recycled()}
    case("first failure never opens second") {val p=reset().apply{status=500};val speed=ImagePlan();plans["/speed"]=speed;check(publish(document(speed="https://synthetic.invalid/speed"))==null&&speed.connections==0);p.released(0)}
    for(url in listOf("http://synthetic.invalid/main","https://user@synthetic.invalid/main","https:/main",""))case("URL validation $url") {val p=reset();check(publish(document(main=url))==null&&p.connections==0)}
    println("Wallpaper image bounds: $passed passed, ${failures.size} failed; real extracted production function, synthetic HTTP and Android graphics only")
    check(failures.isEmpty()){failures.joinToString("\n")}
}
